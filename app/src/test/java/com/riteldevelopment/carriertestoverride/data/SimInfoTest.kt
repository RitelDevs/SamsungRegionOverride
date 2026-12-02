package com.riteldevelopment.carriertestoverride.data

import android.telephony.TelephonyManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SimInfoTest {
    @Test
    fun equalPublicIdentityCannotHideLiveOrUncertainOverride() {
        val sim = SimInfo(
            slotIndex = 0, subId = 1, simState = TelephonyManager.SIM_STATE_READY,
            operatorNumeric = "46009", operatorName = "China Unicom", countryIso = "cn",
            flags = OverrideStore.Flags(simIdentity = true, appCountry = true),
            original = OverrideStore.Snapshot("46009", "China Unicom", "cn", null, -1),
        )
        assertTrue(sim.simLayerLive)
        assertTrue(sim.countryLayerLive)
        assertTrue(sim.disguised)
        val uncertain = sim.copy(flags = OverrideStore.Flags(false, false, true, true))
        assertTrue(uncertain.simLayerLive)
        assertTrue(uncertain.countryLayerLive)
        assertTrue(uncertain.disguised)
    }

    @Test
    fun networkFirstUsesSavedMccForRealCountry() {
        val sim = SimInfo(
            slotIndex = 1,
            subId = 4,
            simState = TelephonyManager.SIM_STATE_READY,
            operatorNumeric = "23430",
            operatorName = "EE",
            countryIso = "gb",
            flags = OverrideStore.Flags(simIdentity = true, appCountry = false),
            original = OverrideStore.Snapshot(
                mccMnc = "46009",
                operatorName = "China Unicom",
                countryIso = null,
                displayName = null,
                displayNameSource = OverrideStore.DISPLAY_NAME_SOURCE_NONE,
            ),
        )

        assertEquals("cn", sim.realCountryIso)
    }
}
