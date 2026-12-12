package com.riteldevelopment.carriertestoverride.ui

import com.riteldevelopment.carriertestoverride.R
import com.riteldevelopment.carriertestoverride.data.SimInfo

internal data class SimSelection(
    val subId: Int = -1,
    private val explicit: Boolean = false,
    private val fingerprint: String? = null,
) {
    constructor(sim: SimInfo) : this(sim.subId, true, sim.cardFingerprint)

    fun pinForAction(sim: SimInfo): SimSelection =
        if (explicit && subId == sim.subId && sim.cardFingerprint == null) this else SimSelection(sim)

    fun afterScan(sims: List<SimInfo>): SimSelection {
        if (!explicit) {
            val preferred = sims.firstOrNull { it.isDefaultData }
                ?: sims.firstOrNull { it.subId == subId }
                ?: sims.firstOrNull()
            return SimSelection(preferred?.subId ?: -1)
        }
        if (fingerprint != null) {
            sims.singleOrNull { it.cardFingerprint == fingerprint }?.let { return SimSelection(it) }
        }
        val sameId = sims.singleOrNull { it.subId == subId } ?: return this
        if (sameId.cardFingerprint == null) return this
        return if (fingerprint == null) SimSelection(sameId) else copy(subId = -1)
    }
}

internal fun OverrideUiState.simActionError(expected: SimInfo): Int? {
    val current = selectedSim ?: return R.string.error_sim_removed
    return when {
        current.subId != expected.subId || current.slotIndex != expected.slotIndex -> R.string.error_sim_removed
        current.cardFingerprint == null && expected.cardFingerprint != null -> R.string.unverified_sim
        current.cardFingerprint != expected.cardFingerprint -> R.string.error_sim_changed
        current.needsVerification != expected.needsVerification || current.legacyRecovery != expected.legacyRecovery -> R.string.unverified_sim
        current.flags != expected.flags || current.original != expected.original ||
            current.recoveryRevision != expected.recoveryRevision ||
            current.incompleteNetworkRecord != expected.incompleteNetworkRecord -> R.string.error_recovery_changed
        else -> null
    }
}
