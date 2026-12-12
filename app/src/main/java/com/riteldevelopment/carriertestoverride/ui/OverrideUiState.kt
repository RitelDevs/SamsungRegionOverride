package com.riteldevelopment.carriertestoverride.ui

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.riteldevelopment.carriertestoverride.R
import com.riteldevelopment.carriertestoverride.data.LayerSelection
import com.riteldevelopment.carriertestoverride.data.RegionTarget
import com.riteldevelopment.carriertestoverride.data.OperationKind
import com.riteldevelopment.carriertestoverride.data.OperationOutcome
import com.riteldevelopment.carriertestoverride.data.OverrideRepository
import com.riteldevelopment.carriertestoverride.data.ShizukuStatus
import com.riteldevelopment.carriertestoverride.data.SimInfo
import com.riteldevelopment.carriertestoverride.data.TargetApp
import com.riteldevelopment.carriertestoverride.data.WipeMode

/** How a result should read: this drives colour and iconography, never the copy itself. */
enum class ResultTone { IDLE, SUCCESS, PARTIAL, ERROR }

/** A restored identity and an IMS registration do not establish that calls work. */
internal fun OperationOutcome.resultTone(): ResultTone = when {
    releaseUnconfirmed && !isError -> ResultTone.PARTIAL
    receipt != null && receipt.succeededCount() < receipt.requestedCount() ->
        if (receipt.succeededCount() == 0) ResultTone.ERROR else ResultTone.PARTIAL
    kind == OperationKind.RESTORE && receipt?.requestedCount() == 0 ->
        if (receipt.displayNameRestored) ResultTone.SUCCESS else ResultTone.ERROR
    kind == OperationKind.RESTORE && receipt?.displayNameRestored == false -> ResultTone.PARTIAL
    isError -> ResultTone.ERROR
    kind == OperationKind.RESTORE || diagnosticFailure() == DiagnosticFailure.IMS -> ResultTone.PARTIAL
    else -> ResultTone.SUCCESS
}

@StringRes
internal fun OperationOutcome.resultHeadlineRes(): Int = when {
    simLayerFailed && countryLayerFailed -> R.string.result_operation_failed
    countryLayerFailed -> R.string.result_country_layer_failed
    simLayerFailed -> R.string.result_network_layer_failed
    kind == OperationKind.RESTORE && receipt?.displayNameRestored == false -> R.string.saved_label_pending
    isError -> R.string.result_operation_failed
    kind == OperationKind.RESTORE && receipt?.requestedCount() == 0 -> R.string.result_label_restored
    kind == OperationKind.RESTORE && diagnosticIms() != DiagnosticIms.REGISTERED -> R.string.result_restore_unconfirmed
    diagnosticIms() == DiagnosticIms.UNREGISTERED -> R.string.result_disguise_ims_unregistered
    kind == OperationKind.APPLY && diagnosticIms() == DiagnosticIms.UNCONFIRMED -> R.string.result_disguise_ims_unconfirmed
    kind == OperationKind.RESTORE -> R.string.result_restore_voice_unverified
    kind == OperationKind.APPLY -> R.string.result_disguise_active
    kind == OperationKind.REFRESH_APPS -> R.string.result_apps_refreshed
    kind == OperationKind.FORGET_INCOMPLETE_NETWORK -> R.string.result_network_record_forgotten
    else -> R.string.result_all_carrier_config_cleared
}

/**
 * The text shown in the result panel. [detail] is the multi-line report produced by the privileged
 * service; [probe] is the runtime capability dump, kept separate so it can be collapsed.
 */
data class ResultState(
    val headline: LocalizedText,
    val detail: String? = null,
    val probe: String? = null,
    val tone: ResultTone = ResultTone.IDLE,
    val diagnostic: DiagnosticReport? = null,
) {
    companion object {
        val Initial = ResultState(LocalizedText.Empty, tone = ResultTone.IDLE)
    }
}

/** Text that stays tied to a resource until Compose resolves it under the current app locale. */
sealed interface LocalizedText {
    @Composable
    fun resolve(): String

    @Composable
    fun ifBlank(defaultValue: @Composable () -> String): String {
        val resolved = resolve()
        return if (resolved.isBlank()) defaultValue() else resolved
    }

    fun resolveWith(resolver: (id: Int, args: List<Any>) -> String): String

    data class Resource(
        @param:StringRes val id: Int,
        val args: List<Any> = emptyList(),
    ) : LocalizedText {
        @Composable
        override fun resolve(): String {
            val resolvedArgs = ArrayList<Any>(args.size)
            for (arg in args) {
                resolvedArgs += if (arg is LocalizedText) arg.resolve() else arg
            }
            return stringResource(id, *resolvedArgs.toTypedArray())
        }

        override fun resolveWith(resolver: (id: Int, args: List<Any>) -> String): String {
            val resolvedArgs = args.map { arg ->
                if (arg is LocalizedText) arg.resolveWith(resolver) else arg
            }
            return resolver(id, resolvedArgs)
        }
    }

    data class Literal(val value: String) : LocalizedText {
        @Composable
        override fun resolve(): String = value

        override fun resolveWith(resolver: (id: Int, args: List<Any>) -> String): String = value
    }

    data object Empty : LocalizedText {
        @Composable
        override fun resolve(): String = ""

        override fun resolveWith(resolver: (id: Int, args: List<Any>) -> String): String = ""
    }

    companion object {
        fun resource(@StringRes id: Int, vararg args: Any): LocalizedText =
            Resource(id, args.toList())
    }
}

internal fun LocalizedText.forSim(slotIndex: Int?): LocalizedText =
    if (slotIndex == null) this else LocalizedText.resource(
        R.string.result_for_sim, LocalizedText.resource(R.string.sim_number, slotIndex + 1), this,
    )

/** A modal request that needs an explicit user decision. */
sealed interface DialogRequest {
    /** This tool has no record of an override on this SIM, but the user asked to restore anyway. */
    data class RestoreWithoutMarkers(val sim: SimInfo, val layers: LayerSelection) : DialogRequest

    data class ApplyCountry(val sim: SimInfo, val target: RegionTarget, val layers: LayerSelection, val presetId: String?) : DialogRequest
    data class RestoreCountry(val sim: SimInfo, val restoreNetwork: Boolean) : DialogRequest
    data class ForgetLegacy(val sim: SimInfo) : DialogRequest
    data class ForgetIncompleteNetwork(val sim: SimInfo) : DialogRequest

    /** Wipes persistent CarrierConfig overrides too, including other tools'. */
    data class ConfirmClearAll(val sim: SimInfo) : DialogRequest

    /** Erasing an app's data signs the user out of it, so it is never one tap away. */
    data class ConfirmWipeData(val apps: List<TargetApp>, val relaunch: Boolean) : DialogRequest

    /**
     * Choosing which apps apply, restore and the panel act on.
     *
     * [available] arrives asynchronously — enumerating and labelling every launchable app is too slow
     * for the main thread — so the dialog opens empty with [loading] set and fills in. Opening it
     * immediately and admitting it is still reading beats a button that appears dead for a second.
     *
     * [selected] is the working set, not the saved one: it changes as boxes are ticked and is only
     * written to storage when the user confirms, so dismissing the dialog changes nothing.
     */
    data class ChooseTargetApps(
        val available: List<TargetApp>,
        val selected: Set<String>,
        val loading: Boolean,
    ) : DialogRequest
}

/**
 * A one-tap region above the picker.
 *
 * [recent] separates "you applied this before" from "this is a common destination", which the chip row
 * shows differently — the first is the user's own history and earns the front of the row.
 */
data class QuickPick(val preset: RegionPreset, val recent: Boolean)

/** Progress narration while an operation walks through its preconditions. */
data class BusyState(val stage: OverrideRepository.Stage) {
    @get:StringRes
    val labelRes: Int
        get() = when (stage) {
            OverrideRepository.Stage.HOST -> R.string.busy_host
            OverrideRepository.Stage.SHIZUKU -> R.string.busy_shizuku
            OverrideRepository.Stage.PERMISSION -> R.string.busy_permission
            OverrideRepository.Stage.BINDING -> R.string.busy_binding
            OverrideRepository.Stage.RUNNING -> R.string.busy_running
        }

    val cancellable: Boolean
        get() = stage != OverrideRepository.Stage.RUNNING
}

/** Static facts about the phone and this build, shown once at the foot of the screen. */
data class DeviceInfo(
    val manufacturer: String,
    val model: String,
    val apiLevel: Int,
    val appVersion: String,
)

data class OverrideUiState(
    val shizuku: ShizukuStatus = ShizukuStatus.NotRunning,
    val sims: List<SimInfo> = emptyList(),
    /** Hardware slots, not subscriptions found — an unused slot still gets a placeholder. */
    val slotCount: Int = 2,
    val selectedSubId: Int = -1,
    val simScanError: String? = null,
    /** The chosen catalog entry, or null once the user has typed a value of their own. */
    val presetId: String? = RegionPresets.DEFAULT.id,
    val mccMnc: String = RegionPresets.DEFAULT.mccMnc,
    val countryIso: String = RegionPresets.DEFAULT.countryIso,
    val carrierName: String = RegionPresets.DEFAULT.carrier,
    val layers: LayerSelection = LayerSelection(
        simIdentity = true,
        appCountry = true,
        carrierNameOverride = true,
    ),
    /** Preset ids applied before, newest first. Hand-typed targets have no id and are not recorded. */
    val recentPresetIds: List<String> = emptyList(),
    val targetApps: List<TargetApp> = emptyList(),
    /** False once the user has chosen their own target list, which is when "reset" starts meaning something. */
    val targetAppsAreDefault: Boolean = true,
    val wipeMode: WipeMode = WipeMode.NONE,
    val relaunchApps: Boolean = true,
    /**
     * A SIM is disguised, the ongoing notice cannot be posted, and the user has never been asked.
     *
     * Carried in state rather than checked when the screen resumes, because the moment it first becomes
     * true is usually an apply performed with the screen already open — no resume follows it, so a
     * resume-driven prompt would never fire on the run that needed it.
     */
    val notificationPromptDue: Boolean = false,
    val notice: LocalizedText? = null,
    val resultRevision: Long = 0,
    val verifyingSim: Boolean = false,
    val busy: BusyState? = null,
    val result: ResultState = ResultState.Initial,
    val dialog: DialogRequest? = null,
    val device: DeviceInfo,
) {
    val selectedSim: SimInfo? get() = sims.firstOrNull { it.subId == selectedSubId }

    val preset: RegionPreset? get() = RegionPresets.byId(presetId)

    /**
     * The chip row: what this user reached for last, then the common destinations they have not.
     *
     * History wins the front of the row and the duplicates, because a region you have already applied
     * is a region you are more likely to want again than one the catalog merely thinks is popular. A
     * recent id that no longer resolves — a catalog entry removed between versions — is dropped rather
     * than rendered as a dead chip.
     */
    val quickPicks: List<QuickPick>
        get() {
            val recent = recentPresetIds.mapNotNull(RegionPresets::byId)
            val recentIds = recent.mapTo(HashSet()) { it.id }
            return recent.map { QuickPick(it, recent = true) } +
                RegionPresets.COMMON
                    .filterNot { it.id in recentIds }
                    .map { QuickPick(it, recent = false) }
        }

    val isBusy: Boolean get() = busy != null || verifyingSim

    val supportsCountry get() = device.apiLevel >= Build.VERSION_CODES.S

    /**
     * The SIM identity layer rewrites IccRecords, which only exist once the SIM is fully loaded — so
     * READY is required only when that layer is actually part of the operation. The app country layer
     * writes CarrierConfig against a subId and does not care what state the card is in.
     *
     * This used to demand READY unconditionally, which blocked a legitimate App-country-only apply on a
     * PIN-locked SIM and explained itself only inside the SIM identity section, which is collapsed
     * whenever that switch is off.
     */
    val canApply: Boolean
        get() {
            val sim = selectedSim ?: return false
            if (isBusy || simScanError != null || sim.cardFingerprint == null || sim.needsVerification || sim.flags.uncertain || layers.none) return false
            if (layers.simIdentity && (!sim.isReady || !isValidMccMnc(mccMnc))) return false
            if (layers.appCountry && (!supportsCountry || sim.simLayerLive || !countryIso.matches(Regex("[a-z]{2}")))) return false
            return !(layers.simIdentity || layers.appCountry && layers.carrierNameOverride) || carrierName.isNotBlank()
        }

    val canRestore: Boolean get() = !isBusy && simScanError == null && selectedSim?.cardFingerprint != null && selectedSim?.needsVerification == false &&
        (selectedSim?.flags?.any == true || !layers.none)

    val canClearAll: Boolean get() = supportsCountry && !isBusy && simScanError == null &&
        selectedSim?.cardFingerprint != null && selectedSim?.needsVerification == false && selectedSim?.simLayerLive == false
}

internal fun OverrideUiState.withLoadedApps(
    request: DialogRequest.ChooseTargetApps,
    available: List<TargetApp>,
): OverrideUiState = if (dialog === request && request.loading) {
    copy(dialog = request.copy(available = available, loading = false))
} else this
