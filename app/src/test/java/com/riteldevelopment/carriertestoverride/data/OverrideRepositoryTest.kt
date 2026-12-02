package com.riteldevelopment.carriertestoverride.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverrideRepositoryTest {
    @Test
    fun countryReloadRequiresRestoringLiveOrPendingNetworkFirst() {
        val country = LayerSelection(false, true, false)
        assertTrue(requiresNetworkRestoreBeforeApply(OverrideStore.Flags(true, false), country))
        assertTrue(requiresNetworkRestoreBeforeApply(OverrideStore.Flags(false, false, true), country))
        assertFalse(requiresNetworkRestoreBeforeApply(OverrideStore.Flags(false, true), country))
        assertFalse(requiresNetworkRestoreBeforeApply(OverrideStore.Flags(true, false), LayerSelection(true, false, false)))
    }

    @Test
    fun pendingNetworkIsTreatedAsPossiblyLive() {
        assertTrue(
            networkMayBeLive(
                OverrideStore.Flags(
                    simIdentity = false,
                    appCountry = false,
                    simPending = true,
                )
            )
        )
    }

    @Test
    fun confirmedNetworkFlagIsTreatedAsLive() {
        assertTrue(
            networkMayBeLive(
                OverrideStore.Flags(simIdentity = true, appCountry = false)
            )
        )
    }

    @Test
    fun networkIsKnownRealOnlyWithoutLiveOrPendingState() {
        assertFalse(
            networkMayBeLive(
                OverrideStore.Flags(simIdentity = false, appCountry = true)
            )
        )
    }
}
