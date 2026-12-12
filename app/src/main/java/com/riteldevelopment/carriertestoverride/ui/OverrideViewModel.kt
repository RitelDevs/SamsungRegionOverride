package com.riteldevelopment.carriertestoverride.ui

import android.app.Application
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.riteldevelopment.carriertestoverride.BuildConfig
import com.riteldevelopment.carriertestoverride.R
import com.riteldevelopment.carriertestoverride.data.InstrumentationHost
import com.riteldevelopment.carriertestoverride.data.LayerSelection
import com.riteldevelopment.carriertestoverride.data.OperationKind
import com.riteldevelopment.carriertestoverride.data.OperationOutcome
import com.riteldevelopment.carriertestoverride.data.OverrideException
import com.riteldevelopment.carriertestoverride.data.OverrideNotifier
import com.riteldevelopment.carriertestoverride.data.OverrideRepository
import com.riteldevelopment.carriertestoverride.data.OverrideStore
import com.riteldevelopment.carriertestoverride.data.RegionTarget
import com.riteldevelopment.carriertestoverride.data.ShizukuStatus
import com.riteldevelopment.carriertestoverride.data.ShizukuController
import com.riteldevelopment.carriertestoverride.data.SimInfo
import com.riteldevelopment.carriertestoverride.data.SimRepository
import com.riteldevelopment.carriertestoverride.data.SimScan
import com.riteldevelopment.carriertestoverride.data.TargetApp
import com.riteldevelopment.carriertestoverride.data.TargetAppRepository
import com.riteldevelopment.carriertestoverride.data.WipeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Holds the whole screen's state and owns the single privileged operation that may be in flight.
 *
 * In the 2.x Java build an operation was a `pendingAction` field re-entered from five different
 * callbacks; here it is one coroutine in [operationJob], which is why it can be cancelled and why the
 * preconditions read as a sequence instead of a graph.
 */
class OverrideViewModel(application: Application) : AndroidViewModel(application) {

    private val store = OverrideStore(application)
    private val sims = SimRepository(application, store)
    private val apps = TargetAppRepository(application, store)
    private val notifier = OverrideNotifier(application)
    private val shizuku = ShizukuController.shared
    private val host = InstrumentationHost(application)
    private val repository = OverrideRepository(shizuku, host, store, sims, afterTelephonyChange = {
        val scan = scanAndNotify()
        activeOperation?.committedScan = scan
    })
    private val scanMutex = Mutex()
    private val noticeMutex = Mutex()
    private val initialRecentPresetIds = store.recentPresetIds()
    private val initialPreset = RegionPresets.lastUsedOrDefault(initialRecentPresetIds)

    private val _state = MutableStateFlow(
        OverrideUiState(
            device = DeviceInfo(
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
                apiLevel = Build.VERSION.SDK_INT,
                appVersion = BuildConfig.VERSION_NAME,
            ),
            layers = LayerSelection(true, Build.VERSION.SDK_INT >= Build.VERSION_CODES.S, true),
            presetId = initialPreset.id,
            mccMnc = initialPreset.mccMnc,
            countryIso = initialPreset.countryIso,
            carrierName = initialPreset.carrier,
            recentPresetIds = initialRecentPresetIds,
        )
    )
    val state: StateFlow<OverrideUiState> = _state.asStateFlow()

    private var operationJob: Job? = null
    private var verificationJob: Job? = null
    private var refreshJob: Job? = null
    private var selection = SimSelection()
    private var scanRevision = 0L
    private var pickerLoad: Job? = null
    @Volatile
    private var activeOperation: OperationControl? = null
    private var activeDiagnosticContext: DiagnosticContext? = null
    private var lastStage: OverrideRepository.Stage? = null
    private var operationStartedAt: Long = 0L
    private val resourcesReleased = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    init {
        shizuku.start()
        viewModelScope.launch {
            shizuku.status.collect { status ->
                _state.update { it.copy(shizuku = status) }
                refreshSims()
            }
        }
    }

    override fun onCleared() {
        val running = operationJob
        running?.cancel()
        refreshJob?.cancel()
        if (running != null && !running.isCompleted) {
            // The Binder write and its flag reconciliation run in NonCancellable. Releasing either
            // dependency here can kill the instrumentation host halfway through that protected tail.
            running.invokeOnCompletion { mainHandler.post { releaseResources() } }
        } else {
            releaseResources()
        }
    }

    private fun releaseResources() {
        if (!resourcesReleased.compareAndSet(false, true)) return
        shizuku.stop()
        host.release()
    }

    // ---------------------------------------------------------------- environment

    /** Shizuku can be started, stopped or re-authorised while this screen is backgrounded. */
    fun refreshShizuku() = shizuku.refreshStatus()

    /** Re-reads what every SIM currently reports. Called on resume and repeatedly after an operation. */
    fun refreshSims() { viewModelScope.launch { refreshScan() } }

    private fun scanAndNotify(): SimScan {
        val service = shizuku.connectedService()
        return notifier.scanAndSync {
            sims.scan { subId -> runCatching { service?.readSimFingerprint(subId) }.getOrNull() }
        }
    }

    private suspend fun refreshScan(): Boolean {
        val revision = scanRevision
        val status = shizuku.status.value
        if (status is ShizukuStatus.Connected && status.granted && shizuku.connectedService() == null) {
            try { shizuku.bindService() } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { /* Public observations remain available. */ }
        }
        return scanMutex.withLock {
            if (revision != scanRevision) return@withLock false
            val scan = withContext(Dispatchers.IO) { scanAndNotify() }
            if (revision != scanRevision) return@withLock false
            publishScan(scan)
        }
    }

    private fun publishScan(scan: SimScan): Boolean {
        when (scan) {
            is SimScan.Success -> {
                // The ongoing notice tracks the scan rather than the operations, so it stays right
                // whatever put the phone in this state: an apply here, a restore from the notification
                // itself, or a reboot that quietly dropped every override while the app was closed.
                val promptDue = scan.sims.any { it.flags.any || it.needsVerification } &&
                    !store.notificationPromptShown() && notifier.needsPermissionPrompt()
                selection = selection.afterScan(scan.sims)
                _state.update { current ->
                    current.copy(
                        sims = scan.sims,
                        slotCount = scan.slotCount,
                        selectedSubId = selection.subId,
                        simScanError = null,
                        notificationPromptDue = promptDue,
                    )
                }
            }

            is SimScan.Failure -> {
                _state.update { it.copy(simScanError = scan.message, sims = emptyList(), notificationPromptDue = false) }
                return false
            }
        }
        return true
    }

    /** A target app can be installed or removed while this screen is backgrounded. */
    private var appsScan: Job? = null

    fun refreshTargetApps() {
        appsScan?.cancel()
        appsScan = viewModelScope.launch {
            val (targets, defaults) = withContext(Dispatchers.IO) { apps.scan() to apps.usingDefaults() }
            _state.update { it.copy(targetApps = targets, targetAppsAreDefault = defaults) }
        }
    }

    /**
     * Opens Shizuku, which is the answer to most of the states this screen can be stuck in.
     *
     * Resolving a launch intent rather than naming an activity: Shizuku's entry point has moved between
     * releases, and a hardcoded component would break on the next one while still looking installed.
     * A missing intent is reported as advice, not as an [android.content.ActivityNotFoundException] —
     * "not installed" is a thing a user can act on.
     */
    fun openShizuku() {
        val context = getApplication<Application>()
        val intent = context.packageManager.getLaunchIntentForPackage(KnownPackages.SHIZUKU)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent == null) {
            return fail(R.string.error_shizuku_missing)
        }
        runCatching { context.startActivity(intent) }.onFailure { throwable ->
            fail(R.string.error_open_shizuku, throwable.javaClass.simpleName)
        }
    }

    /** Opens Android's per-app language page on 13+, and the system language page on older releases. */
    fun openLanguageSettings() {
        val context = getApplication<Application>()
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Intent(Settings.ACTION_APP_LOCALE_SETTINGS).setData(
                "package:${context.packageName}".toUri()
            )
        } else {
            Intent(Settings.ACTION_LOCALE_SETTINGS)
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure { throwable ->
            fail(R.string.error_open_language_settings, throwable.javaClass.simpleName)
        }
    }

    fun openGitHubProject() = openExternalUrl(GITHUB_PROJECT_URL)

    fun openGitHubIssue() = openExternalUrl(GITHUB_ISSUE_URL)

    private fun openExternalUrl(url: String) {
        val context = getApplication<Application>()
        val intent = Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure { throwable ->
            fail(R.string.error_open_github, throwable.javaClass.simpleName)
        }
    }

    /**
     * Telephony state settles asynchronously after an override, so poll for a few seconds instead of
     * showing a stale identity. Mirrors the 2.x behaviour of 7 reads spread over ~4.8s.
     */
    private fun refreshSimsUntilSettled() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            repeat(SIM_REFRESH_ATTEMPTS - 1) {
                delay(SIM_REFRESH_INTERVAL_MS)
                refreshScan()
            }
        }
    }

    // ---------------------------------------------------------------- editing

    fun selectSim(subId: Int) {
        if (actionOccupied()) return
        val sim = _state.value.sims.singleOrNull { it.subId == subId } ?: return
        selection = SimSelection(sim)
        _state.update { it.copy(selectedSubId = subId) }
    }

    private fun selectedForAction(expected: SimInfo?): SimInfo? {
        if (actionOccupied()) return null
        val current = _state.value
        if (expected == null) {
            fail(R.string.error_no_sim_selected)
            return null
        }
        current.simActionError(expected)?.let {
            fail(it)
            return null
        }
        val sim = current.selectedSim ?: return null
        selection = selection.pinForAction(sim)
        return sim
    }

    fun selectPreset(preset: RegionPreset) = _state.update {
        it.copy(
            presetId = preset.id,
            mccMnc = preset.mccMnc,
            countryIso = preset.countryIso,
            carrierName = preset.carrier,
        )
    }

    fun setMccMnc(value: String) = _state.update {
        it.copy(mccMnc = normalizeMccMncInput(value), presetId = null)
    }

    fun setCountryIso(value: String) = _state.update {
        it.copy(
            countryIso = value.filter(Char::isLetter).take(MAX_ISO).lowercase(Locale.ROOT),
            presetId = null,
        )
    }

    fun setCarrierName(value: String) = _state.update {
        it.copy(carrierName = value.take(MAX_NAME), presetId = null)
    }

    fun setSimIdentityLayer(enabled: Boolean) = _state.update {
        it.copy(layers = it.layers.copy(simIdentity = enabled))
    }

    fun setAppCountryLayer(enabled: Boolean) = _state.update {
        it.copy(layers = it.layers.copy(appCountry = enabled))
    }

    fun setCarrierNameOverride(enabled: Boolean) = _state.update {
        it.copy(layers = it.layers.copy(carrierNameOverride = enabled))
    }

    fun setWipeMode(mode: WipeMode) = _state.update { it.copy(wipeMode = mode) }

    fun setRelaunchApps(enabled: Boolean) = _state.update { it.copy(relaunchApps = enabled) }

    // ---------------------------------------------------------------- intents

    /** Validates the current selection, then starts the temporary override. */
    fun requestApply(expected: SimInfo?) {
        val sim = selectedForAction(expected) ?: return
        val current = _state.value

        val layers = current.layers
        if (layers.none) return fail(R.string.error_enable_layer)
        // Only the SIM identity layer needs loaded IccRecords, so only it needs a READY card. Naming the
        // layer and the actual state beats "the selected SIM is not READY yet", which left the user to
        // guess which of the two switches was the problem.
        if (layers.simIdentity && !sim.isReady) {
            return fail(
                R.string.error_network_needs_ready,
                LocalizedText.resource(R.string.sim_number, sim.slotIndex + 1),
                LocalizedText.resource(SimInfo.simStateNameRes(sim.simState)),
            )
        }

        val mccMnc = current.mccMnc.trim()
        if (layers.simIdentity && !isValidMccMnc(mccMnc)) {
            return fail(R.string.error_invalid_mcc_mnc)
        }
        val iso = current.countryIso.trim().lowercase(Locale.ROOT)
        if (layers.appCountry && !iso.matches(ISO_PATTERN)) {
            return fail(R.string.error_invalid_iso)
        }
        val name = current.carrierName.trim()
        if ((layers.simIdentity || (layers.appCountry && layers.carrierNameOverride)) && name.isEmpty()) {
            return fail(R.string.error_carrier_name_required)
        }

        // Applying the target MCC/MNC over a SIM that already reports it, with no snapshot on file,
        // would freeze the fake value in as the "original". Refuse rather than lose the real one.
        if (layers.simIdentity && mccMnc == sim.operatorNumeric && sim.original.mccMnc == null) {
            return fail(R.string.error_target_already_reported)
        }

        val presetId = current.presetId
        val target = RegionTarget(mccMnc, iso, name)
        if (!current.canApply) return
        if (layers.appCountry) {
            _state.update { it.copy(dialog = DialogRequest.ApplyCountry(sim, target, layers, presetId)) }
        } else startApply(sim, target, layers, presetId)
    }

    private fun startApply(sim: SimInfo, target: RegionTarget, layers: LayerSelection, presetId: String?) {
        runOperation(
            DiagnosticContext(
                operation = OperationKind.APPLY,
                slotIndex = sim.slotIndex,
                layers = layers,
                targetCountry = target.countryIso,
            )
        ) {
            repository.apply(sim, target, layers, ::reportStage)
                .also { outcome -> if (!outcome.isError) rememberApplied(presetId) }
        }
    }

    fun requestRestore(expected: SimInfo?) {
        val sim = selectedForAction(expected) ?: return
        val current = _state.value
        if (!current.canRestore) return
        if (!sim.flags.any) {
            if (current.layers.simIdentity) return fail(R.string.error_network_snapshot_missing)
            _state.update { it.copy(dialog = DialogRequest.RestoreWithoutMarkers(sim, current.layers)) }
        } else requestMarkedRestore(sim)
    }

    private fun requestMarkedRestore(sim: SimInfo) {
        if (sim.countryLayerLive) {
            _state.update { it.copy(dialog = DialogRequest.RestoreCountry(sim, sim.simLayerLive)) }
        } else startRestore(sim, sim.simLayerLive, false)
    }

    fun openNotification(subId: Int, restore: Boolean, expectedCard: String?, expectedRevision: String?) {
        if (subId < 0) return
        viewModelScope.launch {
            noticeMutex.withLock {
                if (actionOccupied()) return@withLock showBusyNotice()
                if (!refreshScan()) return@withLock
                if (actionOccupied()) return@withLock showBusyNotice()
                val observed = _state.value.sims
                val target = SimSelection(subId, explicit = true, fingerprint = expectedCard).afterScan(observed)
                if (target.subId < 0) return@withLock fail(R.string.error_sim_changed)
                val sim = observed.singleOrNull { it.subId == target.subId } ?: return@withLock fail(R.string.error_sim_removed)
                selection = target
                _state.update { it.copy(selectedSubId = target.subId) }
                if (restore) {
                    when {
                        sim.needsVerification || sim.cardFingerprint == null -> fail(R.string.unverified_sim)
                        !sim.flags.any -> Unit
                        expectedRevision != sim.recoveryRevision -> fail(R.string.error_recovery_changed)
                        expectedCard == sim.cardFingerprint -> requestMarkedRestore(sim)
                        else -> fail(R.string.unverified_sim)
                    }
                }
            }
        }
    }

    private fun actionOccupied() = operationJob?.isCompleted == false || _state.value.isBusy || _state.value.dialog != null

    private fun showBusyNotice() = _state.update { it.copy(notice = LocalizedText.resource(R.string.operation_in_progress)) }

    fun dismissNotice() = _state.update { it.copy(notice = null) }

    fun verifySim(expected: SimInfo?) {
        val sim = selectedForAction(expected) ?: return
        _state.update { it.copy(verifyingSim = true, busy = BusyState(OverrideRepository.Stage.PERMISSION)) }
        verificationJob = viewModelScope.launch {
            try {
                if (shizuku.status.value !is ShizukuStatus.Connected) return@launch fail(R.string.shizuku_not_running)
                shizuku.requireModernApi()
                if (!shizuku.requestPermission()) return@launch fail(R.string.error_shizuku_not_granted)
                _state.update { it.copy(busy = BusyState(OverrideRepository.Stage.BINDING)) }
                shizuku.bindService()
                if (!refreshScan()) return@launch
                val observed = _state.value.selectedSim
                when {
                    observed == null || observed.subId != sim.subId || observed.slotIndex != sim.slotIndex -> fail(R.string.error_sim_removed)
                    observed.cardFingerprint == null || observed.needsVerification -> fail(R.string.unverified_sim)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                fail(R.string.error_shizuku_unreachable, error.javaClass.simpleName, error.message.orEmpty())
            } finally {
                _state.update { it.copy(busy = null, verifyingSim = false) }
            }
        }
    }

    fun requestForgetLegacy(expected: SimInfo?) {
        val sim = selectedForAction(expected) ?: return
        val request = when {
            sim.legacyRecovery -> DialogRequest.ForgetLegacy(sim)
            sim.incompleteNetworkRecord -> DialogRequest.ForgetIncompleteNetwork(sim)
            else -> return
        }
        _state.update { it.copy(dialog = request) }
    }

    fun confirmDialog(request: DialogRequest) {
        if (_state.value.dialog != request) return
        dismissDialog()
        when (request) {
            is DialogRequest.ApplyCountry -> {
                val sim = selectedForAction(request.sim) ?: return
                startApply(sim, request.target, request.layers, request.presetId)
            }
            is DialogRequest.RestoreCountry -> {
                val sim = selectedForAction(request.sim) ?: return
                startRestore(sim, request.restoreNetwork, true)
            }
            is DialogRequest.ForgetLegacy -> {
                val sim = selectedForAction(request.sim) ?: return
                store.forgetLegacyAfterRecovery(sim.subId)
                refreshSims()
            }
            is DialogRequest.ForgetIncompleteNetwork -> {
                val sim = selectedForAction(request.sim) ?: return
                runOperation(DiagnosticContext(OperationKind.FORGET_INCOMPLETE_NETWORK, sim.slotIndex)) {
                    repository.forgetIncompleteNetwork(sim, ::reportStage)
                }
            }
            else -> Unit
        }
    }

    /**
     * Records that the notification permission has been asked for, and stops asking.
     *
     * Called by the screen as it launches the system dialog rather than when the answer comes back. A
     * refusal and a grant are the same thing here — the app asked once, and the flag has to be set
     * before the state next recomputes, or the same dialog is requested again on the next scan.
     */
    fun markNotificationPromptShown() {
        store.markNotificationPromptShown()
        _state.update { it.copy(notificationPromptDue = false) }
    }

    fun requestClearAll(expected: SimInfo?) {
        val sim = selectedForAction(expected) ?: return
        if (!_state.value.canClearAll) return
        _state.update { it.copy(dialog = DialogRequest.ConfirmClearAll(sim)) }
    }

    /** Wiping data signs the user out of the app, so that one variant needs an answer first. */
    fun requestRefreshApps(app: TargetApp) {
        if (actionOccupied()) return
        val current = _state.value
        if (app !in current.targetApps) return
        if (!app.installed) return fail(R.string.error_app_not_installed, app.label)
        if (current.wipeMode.destructive) {
            _state.update { it.copy(dialog = DialogRequest.ConfirmWipeData(listOf(app), current.relaunchApps)) }
            return
        }
        startRefreshApps(listOf(app), current.wipeMode, current.relaunchApps)
    }

    /**
     * Opens the target-app chooser, then fills it in.
     *
     * The dialog is shown before its contents exist. Labelling every launchable app takes long enough
     * to notice, and a button that does nothing for a second reads as broken — so the dialog opens
     * immediately and says it is still reading.
     */
    fun requestChooseTargetApps() {
        if (actionOccupied()) return
        pickerLoad?.cancel()
        val request = DialogRequest.ChooseTargetApps(
            available = emptyList(),
            selected = apps.selectedPackages().toSet(),
            loading = true,
        )
        _state.update { it.copy(dialog = request) }
        pickerLoad = viewModelScope.launch {
            val available = apps.installedApps()
            _state.update { it.withLoadedApps(request, available) }
        }
    }

    fun toggleTargetApp(packageName: String) = _state.update { current ->
        val dialog = current.dialog as? DialogRequest.ChooseTargetApps ?: return@update current
        if (dialog.loading || dialog.available.none { it.packageName == packageName }) return@update current
        val selected = if (packageName in dialog.selected) {
            dialog.selected - packageName
        } else {
            dialog.selected + packageName
        }
        current.copy(dialog = dialog.copy(selected = selected))
    }

    /**
     * Saves the choice, ordered as the picker showed it so the panel does not reshuffle on save.
     *
     * An empty selection is saved as an empty selection. It means "stop nothing", and answering it by
     * quietly falling back to the defaults would be the tool overruling the user.
     */
    fun confirmTargetApps(dialog: DialogRequest.ChooseTargetApps) {
        if (dialog.loading || _state.value.dialog != dialog) return
        dismissDialog()
        val ordered = dialog.available.map { it.packageName }.filter { it in dialog.selected }
        // available unions the current selection in, so this should always be empty. Appending rather
        // than dropping means that if it ever is not, the tool keeps acting on what the user ticked.
        val unlisted = dialog.selected - ordered.toSet()
        apps.select(ordered + unlisted)
        refreshTargetApps()
    }

    /** Forgets the custom list so the built-in defaults apply again. */
    fun resetTargetApps() {
        if (_state.value.dialog !is DialogRequest.ChooseTargetApps) return
        dismissDialog()
        apps.resetToDefaults()
        refreshTargetApps()
    }

    fun dismissDialog() {
        pickerLoad?.cancel()
        pickerLoad = null
        _state.update { it.copy(dialog = null) }
    }

    /**
     * Only reports a cancellation that actually happened.
     *
     * Claiming "cancelled" over an operation that had in fact already completed would be the worst lie
     * this screen can tell: the user would leave a live telephony override in place believing nothing was
     * written, and never run a restore. So a job that is no longer active keeps its real result.
     */
    fun cancelOperation() {
        if (_state.value.verifyingSim && _state.value.busy?.cancellable == true) {
            verificationJob?.cancel()
            return
        }
        val control = activeOperation ?: return
        val job = control.job ?: return
        if (_state.value.busy?.cancellable != true) return
        if (!job.isActive || !control.cancellationRequested.compareAndSet(false, true)) return
        val context = activeDiagnosticContext
        val diagnostic = context?.let {
            diagnosticFor(
                context = it,
                result = ResultTone.IDLE,
                failure = DiagnosticFailure.CANCELLED,
            )
        }
        // Result publication and cancellation race on different dispatcher threads. Whichever side
        // wins this CAS owns the visible result; the other side must leave it untouched.
        if (control.resultPublished.compareAndSet(false, true) && activeOperation === control) {
            _state.update {
                it.copy(
                    busy = null,
                    resultRevision = it.resultRevision + 1,
                    result = ResultState(
                        LocalizedText.resource(R.string.result_cancelled).forSim(context?.slotIndex),
                        tone = ResultTone.IDLE,
                        diagnostic = diagnostic,
                    ),
                )
            }
        }
        job.cancel()
    }

    // ---------------------------------------------------------------- confirmed actions

    /** The user chose to restore using the current layer switches despite having no markers. */
    fun confirmRestoreWithoutMarkers(sim: SimInfo) {
        val request = _state.value.dialog as? DialogRequest.RestoreWithoutMarkers ?: return
        if (sim != request.sim) return
        dismissDialog()
        val current = selectedForAction(sim) ?: return
        val layers = request.layers
        startRestore(current, restoreSim = layers.simIdentity, clearCountry = layers.appCountry)
    }

    fun confirmClearAll(sim: SimInfo) {
        val request = _state.value.dialog as? DialogRequest.ConfirmClearAll ?: return
        if (request.sim != sim) return
        dismissDialog()
        val current = selectedForAction(sim) ?: return
        if (!_state.value.canClearAll) return
        runOperation(
            DiagnosticContext(operation = OperationKind.CLEAR_ALL, slotIndex = current.slotIndex)
        ) { repository.clearAllCarrierConfig(current, ::reportStage) }
    }

    fun confirmWipeData(apps: List<TargetApp>) {
        val request = _state.value.dialog as? DialogRequest.ConfirmWipeData ?: return
        if (request.apps != apps) return
        dismissDialog()
        startRefreshApps(apps, WipeMode.DATA, request.relaunch)
    }

    private fun startRestore(sim: SimInfo, restoreSim: Boolean, clearCountry: Boolean) {
        if (!restoreSim && !clearCountry && !sim.flags.displayNamePending) return fail(R.string.error_enable_layer)
        runOperation(
            DiagnosticContext(
                operation = OperationKind.RESTORE,
                slotIndex = sim.slotIndex,
                layers = LayerSelection(
                    simIdentity = restoreSim,
                    appCountry = clearCountry,
                    carrierNameOverride = false,
                ),
            )
        ) { repository.restore(sim, restoreSim, clearCountry, ::reportStage) }
    }

    /**
     * Records an applied region for the chip row.
     *
     * Presets only: a chip renders a country, a carrier and a code, and a hand-typed target has no
     * catalog entry to render from. Successful applies only: the row is a shortcut to things that
     * worked, not a log of what was attempted.
     */
    private fun rememberApplied(presetId: String?) {
        if (presetId == null) return
        store.rememberPreset(presetId)
        _state.update { it.copy(recentPresetIds = store.recentPresetIds()) }
    }

    private fun startRefreshApps(targets: List<TargetApp>, wipeMode: WipeMode, relaunch: Boolean) {
        runOperation(
            DiagnosticContext(
                operation = OperationKind.REFRESH_APPS,
                targetAppCount = targets.size,
            )
        ) {
            repository.refreshApps(
                packages = targets.map { it.packageName },
                wipeMode = wipeMode,
                relaunch = relaunch,
                onStage = ::reportStage,
            )
        }
    }

    // ---------------------------------------------------------------- execution

    private fun runOperation(context: DiagnosticContext, block: suspend () -> OperationOutcome) {
        // A cancelling job is no longer active, but its protected Binder/reconciliation tail may
        // still be running. Keep the slot occupied until that job has actually completed.
        if (operationJob?.isCompleted == false) return showBusyNotice()
        // Started lazily so `self` is assigned before the body can reach its own `finally`. Without the
        // identity check below, a cancelled job unwinding late would clear the handle of whichever
        // operation started after it, and the guard above would then wave a second concurrent operation
        // through onto the same subId.
        var self: Job? = null
        val control = OperationControl()
        if (context.slotIndex != null) refreshJob?.cancel()
        activeOperation = control
        activeDiagnosticContext = context
        lastStage = null
        operationStartedAt = SystemClock.elapsedRealtime()
        reportStage(OverrideRepository.Stage.SHIZUKU)
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val outcome = block()
                publishResult(control) {
                    _state.update { it.copy(busy = null, result = outcome.toResultState(context), resultRevision = it.resultRevision + 1) }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (expected: OverrideException) {
                publishResult(control) {
                    _state.update {
                        it.copy(
                            busy = null,
                            resultRevision = it.resultRevision + 1,
                            result = ResultState(
                                expected.localizedText().forSim(context.slotIndex),
                                tone = ResultTone.ERROR,
                                diagnostic = diagnosticFor(
                                    context = context,
                                    result = ResultTone.ERROR,
                                    failure = DiagnosticFailure.VALIDATION,
                                    exception = expected.javaClass.simpleName,
                                ),
                            ),
                        )
                    }
                }
            } catch (throwable: Throwable) {
                publishResult(control) {
                    _state.update {
                        it.copy(
                            busy = null,
                            resultRevision = it.resultRevision + 1,
                            result = ResultState(
                                headline = LocalizedText.resource(R.string.result_operation_failed).forSim(context.slotIndex),
                                detail = "${throwable.javaClass.name}: ${throwable.message.orEmpty()}",
                                tone = ResultTone.ERROR,
                                diagnostic = diagnosticFor(
                                    context = context,
                                    result = ResultTone.ERROR,
                                    failure = DiagnosticFailure.OPERATION,
                                    exception = throwable.javaClass.simpleName,
                                ),
                            ),
                        )
                    }
                }
            } finally {
                if (operationJob === self && activeOperation === control) {
                    val needsRescan = context.slotIndex != null && lastStage == OverrideRepository.Stage.RUNNING
                    operationJob = null
                    activeOperation = null
                    activeDiagnosticContext = null
                    lastStage = null
                    operationStartedAt = 0L
                    if (control.committedScan != null) refreshSimsUntilSettled()
                    else if (needsRescan) refreshSims()
                }
            }
        }
        self = job
        control.job = job
        operationJob = job
        job.start()
    }

    /** Publishes at most one terminal result for this operation, winning against cancellation atomically. */
    private inline fun publishResult(control: OperationControl, publish: () -> Unit) {
        if (activeOperation !== control || control.cancellationRequested.get()) return
        if (!control.resultPublished.compareAndSet(false, true)) return
        try {
            control.committedScan?.let { scan ->
                scanRevision++
                publishScan(scan)
            }
        } finally {
            publish()
        }
    }

    private fun reportStage(stage: OverrideRepository.Stage) {
        lastStage = stage
        _state.update { it.copy(busy = BusyState(stage)) }
    }

    private fun fail(@StringRes messageRes: Int, vararg args: Any) {
        _state.update {
            it.copy(
                resultRevision = it.resultRevision + 1,
                result = ResultState(
                    LocalizedText.resource(messageRes, *args),
                    tone = ResultTone.ERROR,
                    diagnostic = diagnosticFor(
                        context = null,
                        result = ResultTone.ERROR,
                        failure = DiagnosticFailure.VALIDATION,
                    ),
                )
            )
        }
    }

    private fun OperationOutcome.toResultState(context: DiagnosticContext): ResultState {
        val tone = resultTone()
        val headlineRes = resultHeadlineRes()
        return ResultState(
            headline = LocalizedText.resource(headlineRes).forSim(context.slotIndex),
            detail = message,
            probe = probe,
            tone = tone,
            diagnostic = diagnosticFor(
                context = context,
                result = tone,
                failure = diagnosticFailure(),
                ims = diagnosticIms(),
                runtime = DiagnosticReport.runtime(
                    probe = probe,
                    requested = kind != OperationKind.REFRESH_APPS && kind != OperationKind.FORGET_INCOMPLETE_NETWORK,
                ),
            ),
        )
    }

    private fun diagnosticFor(
        context: DiagnosticContext?,
        result: ResultTone,
        failure: DiagnosticFailure,
        ims: DiagnosticIms = DiagnosticIms.UNKNOWN,
        runtime: DiagnosticRuntime = DiagnosticRuntime.NOT_REQUESTED,
        exception: String? = null,
    ): DiagnosticReport = DiagnosticReport(
        appVersion = _state.value.device.appVersion,
        manufacturer = _state.value.device.manufacturer,
        model = _state.value.device.model,
        apiLevel = _state.value.device.apiLevel,
        operation = context?.operation,
        slotIndex = context?.slotIndex?.plus(1),
        layers = DiagnosticReport.layers(context?.layers),
        targetCountry = context?.targetCountry,
        targetAppCount = context?.targetAppCount ?: 0,
        result = result,
        ims = ims,
        shizuku = DiagnosticReport.shizuku(_state.value.shizuku),
        stage = lastStage,
        failure = failure,
        runtime = runtime,
        exception = exception,
        durationMs = operationStartedAt.takeIf { it > 0L }
            ?.let { (SystemClock.elapsedRealtime() - it).coerceAtLeast(0L) },
    )

    private class OperationControl {
        @Volatile
        var job: Job? = null
        @Volatile
        var committedScan: SimScan? = null
        val cancellationRequested = AtomicBoolean(false)
        val resultPublished = AtomicBoolean(false)
    }

    private fun OverrideException.localizedText(): LocalizedText =
        messageRes?.let { LocalizedText.resource(it, *formatArgs) }
            ?: LocalizedText.Literal(message.orEmpty())

    private companion object {
        val ISO_PATTERN = Regex("[a-z]{2}")
        const val MAX_ISO = 2
        const val MAX_NAME = 80
        const val SIM_REFRESH_ATTEMPTS = 7
        const val SIM_REFRESH_INTERVAL_MS = 800L
        const val GITHUB_PROJECT_URL = "https://github.com/RitelDevs/SamsungRegionOverride"
        const val GITHUB_ISSUE_URL = "$GITHUB_PROJECT_URL/issues/new?template=bug-report.yml"
    }
}

private val MCC_MNC_PATTERN = Regex("[0-9]{5,6}")
private const val MAX_MCC_MNC = 6

internal fun isValidMccMnc(value: String): Boolean = MCC_MNC_PATTERN.matches(value)

/** Converts every Unicode decimal digit, including supplementary-plane digits, to ASCII. */
internal fun normalizeMccMncInput(value: String): String = buildString(MAX_MCC_MNC) {
    var offset = 0
    while (offset < value.length && length < MAX_MCC_MNC) {
        val codePoint = value.codePointAt(offset)
        offset += Character.charCount(codePoint)
        if (Character.getType(codePoint) != Character.DECIMAL_DIGIT_NUMBER.toInt()) continue
        val digit = Character.digit(codePoint, 10)
        if (digit in 0..9) append('0' + digit)
    }
}
