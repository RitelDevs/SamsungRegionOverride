package com.riteldevelopment.carriertestoverride.data

import com.riteldevelopment.carriertestoverride.ICarrierOverrideService
import com.riteldevelopment.carriertestoverride.OperationReport
import com.riteldevelopment.carriertestoverride.OperationReport.Layer
import com.riteldevelopment.carriertestoverride.R
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale

/** Inputs for the two independently selectable telephony layers. */
data class RegionTarget(val mccMnc: String, val countryIso: String, val carrierName: String) {
    val testImsi: String get() = mccMnc.padEnd(14, '0') + '1'
}

data class LayerSelection(val simIdentity: Boolean, val appCountry: Boolean, val carrierNameOverride: Boolean) {
    val none: Boolean get() = !simIdentity && !appCountry
}

internal fun networkMayBeLive(flags: OverrideStore.Flags): Boolean = flags.simIdentity || flags.simPending
internal fun requiresNetworkRestoreBeforeApply(flags: OverrideStore.Flags, layers: LayerSelection): Boolean =
    layers.appCountry && networkMayBeLive(flags)

enum class OperationKind { APPLY, RESTORE, CLEAR_ALL, REFRESH_APPS }

data class OperationOutcome(
    val kind: OperationKind,
    val subId: Int,
    val message: String,
    val probe: String?,
    val isError: Boolean,
    val simLayerFailed: Boolean = false,
    val countryLayerFailed: Boolean = false,
    val imsUnregistered: Boolean = false,
    val imsRecoveryUnconfirmed: Boolean = false,
    val receipt: OperationReport? = null,
)

/** A connection and a live subscription scan can be substituted in end-to-end journal tests. */
class OverrideRepository internal constructor(
    private val store: OverrideStore,
    private val scan: (Int, String) -> SimScan,
    private val connectService: suspend ((Stage) -> Unit) -> ICarrierOverrideService,
    private val attachCountryHost: suspend (ICarrierOverrideService) -> Unit,
    private val io: CoroutineDispatcher,
    private val afterTelephonyChange: () -> Unit,
) {
    constructor(
        shizuku: ShizukuController,
        host: InstrumentationHost,
        store: OverrideStore,
        sims: SimRepository,
        io: CoroutineDispatcher = Dispatchers.IO,
        afterTelephonyChange: () -> Unit = {},
    ) : this(
        store,
        { id, fingerprint -> sims.scan { observedId -> fingerprint.takeIf { id == observedId } } },
        { stage ->
            stage(Stage.SHIZUKU)
            shizuku.awaitBinder()
            shizuku.requireModernApi()
            stage(Stage.PERMISSION)
            if (!shizuku.requestPermission()) throw OverrideException(R.string.error_shizuku_not_granted)
            stage(Stage.BINDING)
            shizuku.bindService()
        },
        { service ->
            val binder = host.ensureBound()
            withContext(io) { service.setInstrumentationHost(binder) }
        },
        io,
        afterTelephonyChange,
    )

    enum class Stage { SHIZUKU, PERMISSION, BINDING, HOST, RUNNING }

    suspend fun apply(sim: SimInfo, target: RegionTarget, layers: LayerSelection, onStage: (Stage) -> Unit): OperationOutcome {
        if (layers.none) throw OverrideException(R.string.error_enable_layer)
        return withSession(sim, layers.appCountry, onStage) { session ->
            val id = sim.subId
            val current = session.current
            val before = store.flags(id)
            if (before.uncertain) throw OverrideException(R.string.error_restore_pending_first)
            if (requiresNetworkRestoreBeforeApply(before, layers)) throw networkRestoreRequired()
            if (layers.simIdentity && !current.isReady) throw OverrideException(
                R.string.error_network_needs_ready, current.displayName, current.stateLabel,
            )
            if (layers.simIdentity && !before.any && current.operatorNumeric == target.mccMnc) {
                throw OverrideException(R.string.error_target_already_reported)
            }
            if (layers.appCountry) requireSuccess(session.service.checkCountryAvailable(false))
            if (!before.any) {
                store.beginCapture(id)
                store.captureSimSnapshot(id, current.operatorNumeric, current.operatorName)
                store.captureCountrySnapshot(id, current.countryIso.ifBlank { countryIsoForMccMnc(current.operatorNumeric) })
                val label = session.service.readDisplayName(id)
                store.captureDisplayNameSnapshot(id, label?.getOrNull(0),
                    label?.getOrNull(1)?.toIntOrNull() ?: OverrideStore.DISPLAY_NAME_SOURCE_NONE)
            }
            if (layers.simIdentity && !store.hasSimSnapshot(id)) throw OverrideException(R.string.error_real_sim_identity_unavailable)
            if (layers.appCountry && !store.hasCountrySnapshot(id)) throw OverrideException(R.string.error_original_country_unavailable)
            val rename = layers.appCountry && layers.carrierNameOverride
            val snapshot = store.snapshot(id)
            if (rename && (snapshot.displayName.isNullOrBlank() || snapshot.displayNameSource < 0)) {
                throw OverrideException(R.string.error_original_display_name_unavailable)
            }
            verifyCard(session.service, id, session.fingerprint)
            store.markApplyPending(id, layers.simIdentity, layers.appCountry, rename)
            receive(session, OperationKind.APPLY, layers.simIdentity, layers.appCountry) {
                session.service.applyVerified(id, session.fingerprint, session.token, target.mccMnc,
                    target.testImsi, target.carrierName, target.countryIso.lowercase(Locale.ROOT),
                    layers.simIdentity, layers.appCountry, rename)
            }.also { outcome ->
                outcome.receipt?.let { report ->
                    store.finishApply(id, layers.simIdentity, report.sim == Layer.SUCCESS,
                        layers.appCountry, report.country == Layer.SUCCESS,
                        simSkipped = report.sim == Layer.SKIPPED, countrySkipped = report.country == Layer.SKIPPED,
                        previous = before)
                }
            }
        }
    }

    suspend fun restore(sim: SimInfo, restoreSimIdentity: Boolean, clearAppCountry: Boolean, onStage: (Stage) -> Unit): OperationOutcome =
        withSession(sim, clearAppCountry, onStage, restoreSimIdentity) { session ->
            restoreLayers(session, restoreSimIdentity, clearAppCountry)
        }

    private fun restoreLayers(session: Session, network: Boolean, country: Boolean): OperationOutcome {
        val id = session.current.subId
        val before = store.flags(id)
        val snapshot = store.snapshot(id)
        val restoreName = before.displayNamePending && (country || !before.appCountry && !before.appCountryPending)
        if (!network && !country && !restoreName) throw OverrideException(R.string.error_enable_layer)
        if (country && !network && networkMayBeLive(before)) throw networkRestoreRequired()
        verifyCard(session.service, id, session.fingerprint)
        store.markRestorePending(id, network, country)
        val outcome = receive(session, OperationKind.RESTORE, network, country) {
            session.service.restoreVerified(id, session.fingerprint, session.token, snapshot.mccMnc,
                snapshot.operatorName, snapshot.countryIso, snapshot.displayName, snapshot.displayNameSource,
                networkMayBeLive(before), network, country, restoreName)
        }
        outcome.receipt?.let {
            store.finishRestore(id, before, it.sim, it.country, restoreName && it.displayNameRestored)
        }
        return outcome
    }

    suspend fun clearAllCarrierConfig(sim: SimInfo, onStage: (Stage) -> Unit): OperationOutcome =
        withSession(sim, true, onStage) { session ->
            val id = sim.subId
            val before = store.flags(id)
            if (networkMayBeLive(before)) throw networkRestoreRequired()
            requireSuccess(session.service.checkCountryAvailable(true))
            if (before.any) {
                val restored = restoreLayers(session, false, before.appCountry || before.appCountryPending)
                if (restored.isError || store.flags(id).any) return@withSession restored
            }
            verifyCard(session.service, id, session.fingerprint)
            val clean = store.flags(id)
            store.markRestorePending(id, false, true)
            receive(session, OperationKind.CLEAR_ALL, false, true) {
                session.service.clearAllVerified(id, session.fingerprint, session.token)
            }.also { result -> result.receipt?.let { store.finishRestore(id, clean, it.sim, it.country, false) } }
        }

    suspend fun refreshApps(packages: List<String>, wipeMode: WipeMode, relaunch: Boolean, onStage: (Stage) -> Unit): OperationOutcome =
        operationLock.withLock {
            val service = connectService(onStage)
            onStage(Stage.RUNNING)
            withContext(io + NonCancellable) {
                val message = service.refreshTargetApps(packages.toTypedArray(), wipeMode.wireValue, relaunch)
                OperationOutcome(OperationKind.REFRESH_APPS, -1, message, null, message.startsWith("ERROR:"))
            }
        }

    private data class Session(val service: ICarrierOverrideService, val current: SimInfo, val fingerprint: String, val token: String)

    /** Hold device-wide ownership from before snapshot capture until the final local recovery record is cleared. */
    private suspend fun withSession(
        requested: SimInfo,
        country: Boolean,
        onStage: (Stage) -> Unit,
        allowNetworkRecoveryWithoutHost: Boolean = false,
        operation: (Session) -> OperationOutcome,
    ): OperationOutcome = operationLock.withLock {
        val service = connectService(onStage)
        if (country) {
            onStage(Stage.HOST)
            try {
                attachCountryHost(service)
            } catch (ex: Exception) {
                if (ex is kotlinx.coroutines.CancellationException || !allowNetworkRecoveryWithoutHost) throw ex
                // Network recovery is independent. The service will report any unavailable Country step.
            }
        }
        onStage(Stage.RUNNING)
        withContext(io + NonCancellable) {
            val id = requested.subId
            val fingerprint = fingerprint(service, id)
            val intended = requested.cardFingerprint ?: store.boundFingerprint(id)
            if (intended != null && intended != fingerprint) throw OverrideException(R.string.error_sim_changed)
            if (store.hasLegacyUnboundState(id)) throw OverrideException(R.string.error_sim_identity_unbound)
            store.bindCard(id, fingerprint)
            val token = store.ensureSessionToken(id)
            requireSuccess(service.acquireSession(id, fingerprint, token))
            try {
                val current = when (val result = scan(id, fingerprint)) {
                    is SimScan.Failure -> throw OverrideException(result.message)
                    is SimScan.Success -> result.sims.firstOrNull { it.subId == id && it.slotIndex == requested.slotIndex }
                        ?: throw OverrideException(R.string.error_sim_removed)
                }
                verifyCard(service, id, fingerprint)
                operation(Session(service, current, fingerprint, token))
            } finally {
                try {
                    if (!store.flags(id).any) {
                        val release = service.releaseSession(id, fingerprint, token)
                        requireSuccess(release)
                        store.clearSessionToken(id, token)
                    }
                } finally {
                    afterTelephonyChange()
                }
            }
        }
    }

    private fun receive(session: Session, kind: OperationKind, network: Boolean, country: Boolean, call: () -> Array<String>): OperationOutcome {
        val id = session.current.subId
        val probe = runCatching { session.service.inspectRuntime() }.getOrNull()
        val report = try {
            OperationReport.parse(call(), kind.name, id, network, country)
        } catch (failure: Exception) {
            // A transport failure cannot prove a write was skipped. Leave the write-ahead journal intact.
            return OperationOutcome(kind, id, failure.message ?: failure.javaClass.simpleName, probe, true)
        }
        val simFailed = network && report.sim != Layer.SUCCESS
        val countryFailed = country && report.country != Layer.SUCCESS
        return OperationOutcome(kind, id, report.detail, probe, simFailed || countryFailed || !report.displayNameRestored,
            simFailed, countryFailed, report.ims == OperationReport.Ims.UNREGISTERED,
            report.ims == OperationReport.Ims.UNCONFIRMED, report)
    }

    private fun requireSuccess(reason: String?) {
        if (reason == null) throw IllegalStateException("Missing response from privileged service")
        if (reason.isNotEmpty()) throw OverrideException(reason)
    }

    private fun fingerprint(service: ICarrierOverrideService, subId: Int): String =
        service.readSimFingerprint(subId)?.takeIf { it.isNotBlank() }
            ?: throw OverrideException(R.string.error_sim_identity_unavailable)

    private fun verifyCard(service: ICarrierOverrideService, subId: Int, expected: String) {
        if (fingerprint(service, subId) != expected) throw OverrideException(R.string.error_sim_changed)
    }

    private fun networkRestoreRequired() = OverrideException(R.string.error_restore_network_before_country)

    private companion object {
        val operationLock = Mutex()
    }
}
