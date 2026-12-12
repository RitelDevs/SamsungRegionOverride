package com.riteldevelopment.carriertestoverride.ui

import com.riteldevelopment.carriertestoverride.data.countryIsoForMccMnc
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RegionPresetsTest {
    @Test fun everyPresetCanBeRecoveredByItsStableId() {
        for (preset in RegionPresets.ALL) {
            assertSame(preset, RegionPresets.byId(preset.id))
            assertEquals(preset.countryIso, countryIsoForMccMnc(preset.mccMnc))
        }
        assertNull(RegionPresets.byId(null))
        assertNull(RegionPresets.byId("removed"))
    }

    @Test fun searchCombinesAliasesAndNumbersAcrossWhitespaceAndKeepsCatalogOrder() {
        assertSame(RegionPresets.ALL, RegionPresets.search(" \t\n"))
        val expected = RegionPresets.ALL.filter { it.countryIso == "gb" && it.mccMnc.startsWith("234") }
        assertEquals(expected, RegionPresets.search("  UK\t 234\u3000", Locale.US))
        assertEquals("23430", RegionPresets.search("uk\u3000Ee 23430", Locale.US).single().mccMnc)
        assertTrue(RegionPresets.search("uk 46001", Locale.US).isEmpty())
    }

    @Test fun changingLocaleReplacesTheLocalizedSearchText() {
        val chinese = Locale.SIMPLIFIED_CHINESE
        val germany = RegionPresets.byId("26201@de")!!
        val query = "${germany.displayCountry(chinese)} 26201"
        assertEquals(listOf(germany), RegionPresets.search(query, chinese))
        assertTrue(RegionPresets.search(query, Locale.US).isEmpty())
        assertEquals(listOf(germany), RegionPresets.search(query, chinese))
    }
}
