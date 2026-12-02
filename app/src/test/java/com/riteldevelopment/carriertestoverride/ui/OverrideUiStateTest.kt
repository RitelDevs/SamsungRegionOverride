package com.riteldevelopment.carriertestoverride.ui

import android.telephony.TelephonyManager
import com.riteldevelopment.carriertestoverride.data.LayerSelection
import com.riteldevelopment.carriertestoverride.data.OverrideStore
import com.riteldevelopment.carriertestoverride.data.SimInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverrideUiStateTest {
    @Test
    fun coldStartRestoresTheFirstUsableRecentPreset() {
        val expected = RegionPresets.COMMON.last()

        assertEquals(
            expected,
            RegionPresets.lastUsedOrDefault(listOf("removed@zz", expected.id)),
        )
        assertEquals(RegionPresets.DEFAULT, RegionPresets.lastUsedOrDefault(emptyList()))
    }

    @Test
    fun explicitSimSelectionSurvivesATransientMissingScan() {
        val selectedWhileMissing = resolveSelectedSubIdAfterScan(
            currentSelectedSubId = 11,
            scannedSubIds = listOf(22),
            defaultDataSubId = 22,
            selectionIsExplicit = true,
        )
        val selectedAfterReturn = resolveSelectedSubIdAfterScan(
            currentSelectedSubId = selectedWhileMissing,
            scannedSubIds = listOf(11, 22),
            defaultDataSubId = 22,
            selectionIsExplicit = true,
        )

        assertEquals(11, selectedWhileMissing)
        assertEquals(11, selectedAfterReturn)
    }

    @Test
    fun initialSimSelectionPrefersTheVisibleDataSimThenTheFirstVisibleSim() {
        assertEquals(
            22,
            resolveSelectedSubIdAfterScan(
                currentSelectedSubId = -1,
                scannedSubIds = listOf(11, 22),
                defaultDataSubId = 22,
                selectionIsExplicit = false,
            ),
        )
        assertEquals(
            11,
            resolveSelectedSubIdAfterScan(
                currentSelectedSubId = -1,
                scannedSubIds = listOf(11),
                defaultDataSubId = 22,
                selectionIsExplicit = false,
            ),
        )
        assertEquals(
            -1,
            resolveSelectedSubIdAfterScan(
                currentSelectedSubId = -1,
                scannedSubIds = emptyList(),
                defaultDataSubId = 22,
                selectionIsExplicit = false,
            ),
        )
    }

    @Test
    fun automaticFallbackPromotesTheDataSimWhenItAppearsInALaterScan() {
        val firstScan = resolveSelectedSubIdAfterScan(
            currentSelectedSubId = -1,
            scannedSubIds = listOf(11),
            defaultDataSubId = 22,
            selectionIsExplicit = false,
        )
        val secondScan = resolveSelectedSubIdAfterScan(
            currentSelectedSubId = firstScan,
            scannedSubIds = listOf(11, 22),
            defaultDataSubId = 22,
            selectionIsExplicit = false,
        )

        assertEquals(11, firstScan)
        assertEquals(22, secondScan)
    }

    @Test
    fun mccMncInputNormalizesEveryDecimalDigitToAscii() {
        val input = "\u0662\u06F3\u096A\uFF14\u0E55\uD835\uDFD4A\u2167\u00B2-7"

        assertEquals("234456", normalizeMccMncInput(input))
        assertTrue(isValidMccMnc(normalizeMccMncInput(input)))
        assertFalse(isValidMccMnc("\u0662\u0663\u0664\u0663\u0660"))
    }

    @Test
    fun headlineResourceResolvesAgainForEachLocale() {
        val headline = LocalizedText.resource(
            10,
            LocalizedText.resource(11, 1),
        )

        val english = headline.resolveWith { id, args ->
            when (id) {
                10 -> "Error on ${args.single()}"
                11 -> "SIM ${args.single()}"
                else -> error("Unexpected resource $id")
            }
        }
        // Word order differs from English, so a cached format string would fail here.
        val german = headline.resolveWith { id, args ->
            when (id) {
                10 -> "${args.single()} meldet einen Fehler"
                11 -> "SIM ${args.single()}"
                else -> error("Unexpected resource $id")
            }
        }

        assertEquals("Error on SIM 1", english)
        assertEquals("SIM 1 meldet einen Fehler", german)
    }

    @Test
    fun onlyVerifiedCardsAndSupportedLayersEnablePrivilegedActions() {
        val sim = SimInfo(0, 7, TelephonyManager.SIM_STATE_READY, "46001", "Carrier", "cn",
            OverrideStore.Flags(false, false), OverrideStore.Snapshot(null, null, null, null, -1),
            cardFingerprint = "verified-card")
        val ready = OverrideUiState(sims = listOf(sim), selectedSubId = 7, device = DeviceInfo("", "", 36, "test"))
        assertTrue(ready.canApply)
        assertTrue(ready.canClearAll)
        val unverified = ready.copy(sims = listOf(sim.copy(cardFingerprint = null)))
        assertFalse(unverified.canApply)
        assertFalse(unverified.canClearAll)
        assertFalse(unverified.canRestore)
        assertFalse(ready.copy(layers = LayerSelection(false, false, false)).canApply)
        assertFalse(ready.copy(mccMnc = "123").canApply)
        assertFalse(ready.copy(countryIso = "g").canApply)
        val oldPlatform = ready.copy(device = DeviceInfo("", "", 30, "test"))
        assertFalse(oldPlatform.canApply)
        assertFalse(oldPlatform.canClearAll)
        assertTrue(oldPlatform.copy(layers = LayerSelection(true, false, false)).canApply)
        val pending = ready.copy(sims = listOf(sim.copy(flags = OverrideStore.Flags(false, false, simPending = true))))
        assertFalse(pending.canApply)
        assertTrue(pending.canRestore)
        assertFalse(pending.canClearAll)
    }
}
