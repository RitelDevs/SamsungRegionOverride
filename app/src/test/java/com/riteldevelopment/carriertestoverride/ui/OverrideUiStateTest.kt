package com.riteldevelopment.carriertestoverride.ui

import android.telephony.TelephonyManager
import com.riteldevelopment.carriertestoverride.R
import com.riteldevelopment.carriertestoverride.data.LayerSelection
import com.riteldevelopment.carriertestoverride.data.OverrideRepository
import com.riteldevelopment.carriertestoverride.data.OverrideStore
import com.riteldevelopment.carriertestoverride.data.SimInfo
import com.riteldevelopment.carriertestoverride.data.TargetApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class OverrideUiStateTest {
    private val first = SimInfo(
        0, 11, TelephonyManager.SIM_STATE_READY, "46001", "Carrier", "cn",
        OverrideStore.Flags(false, false), OverrideStore.Snapshot(null, null, null, null, -1),
        cardFingerprint = "first",
    )
    private val second = first.copy(slotIndex = 1, subId = 22, isDefaultData = true, cardFingerprint = "second")
    private val ready = OverrideUiState(
        sims = listOf(first, second), selectedSubId = first.subId, device = DeviceInfo("", "", 36, "test"),
    )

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
        val missing = SimSelection(first).afterScan(listOf(second))
        assertEquals(11, missing.subId)
        assertEquals(11, missing.afterScan(listOf(first, second)).subId)
    }

    @Test
    fun initialSimSelectionPrefersTheVisibleDataSimThenTheFirstVisibleSim() {
        assertEquals(22, SimSelection().afterScan(listOf(first, second)).subId)
        assertEquals(11, SimSelection().afterScan(listOf(first)).subId)
        assertEquals(-1, SimSelection().afterScan(emptyList()).subId)
    }

    @Test
    fun automaticFallbackPromotesTheDataSimWhenItAppearsInALaterScan() {
        val firstScan = SimSelection().afterScan(listOf(first))
        assertEquals(11, firstScan.subId)
        assertEquals(22, firstScan.afterScan(listOf(first, second)).subId)
        assertEquals(11, firstScan.afterScan(listOf(second.copy(isDefaultData = false), first)).subId)
    }

    @Test
    fun explicitSelectionTracksVerifiedCardAcrossReusedSubscriptionIds() {
        val chosen = SimSelection(first)
        val replacement = first.copy(cardFingerprint = "replacement", isDefaultData = true)
        val originalMoved = first.copy(slotIndex = 1, subId = 33)
        val removed = chosen.afterScan(listOf(replacement))
        assertEquals(-1, removed.subId)
        assertEquals(33, removed.afterScan(listOf(replacement, originalMoved)).subId)
        assertEquals(33, chosen.afterScan(listOf(replacement, originalMoved)).subId)
    }

    @Test
    fun verificationLearnsTheCardOnceAndDoesNotForgetItDuringTemporaryBinderLoss() {
        val unverified = first.copy(cardFingerprint = null)
        val pinned = SimSelection(unverified).afterScan(listOf(first, second))
        assertEquals(11, pinned.subId)
        val disconnected = pinned.afterScan(listOf(unverified, second)).pinForAction(unverified)
        assertEquals(11, disconnected.subId)
        assertEquals(-1, disconnected.afterScan(listOf(first.copy(cardFingerprint = "replacement"))).subId)
    }

    @Test
    fun openingAnActionPinsTheAutomaticChoiceUntilAnotherCardIsChosen() {
        val automatic = SimSelection().afterScan(listOf(first))
        assertEquals(11, automatic.pinForAction(first).afterScan(listOf(first, second)).subId)
    }

    @Test
    fun waitingForServicesIsCancellableButTheProtectedWriteIsNot() {
        assertTrue(BusyState(OverrideRepository.Stage.SHIZUKU).cancellable)
        assertTrue(BusyState(OverrideRepository.Stage.PERMISSION).cancellable)
        assertTrue(BusyState(OverrideRepository.Stage.BINDING).cancellable)
        assertTrue(BusyState(OverrideRepository.Stage.HOST).cancellable)
        assertFalse(BusyState(OverrideRepository.Stage.RUNNING).cancellable)
    }

    @Test
    fun confirmationRejectsStaleCardAndLayerStateButAllowsHarmlessMetadataChanges() {
        fun errorAfterScan(sim: SimInfo) = ready.copy(sims = listOf(sim)).simActionError(first)
        assertNull(errorAfterScan(first.copy(operatorName = "New label", isDefaultData = true)))
        assertEquals(R.string.error_sim_removed, ready.copy(selectedSubId = second.subId).simActionError(first))
        assertEquals(R.string.error_sim_removed, errorAfterScan(first.copy(slotIndex = 1)))
        assertEquals(R.string.error_sim_changed, errorAfterScan(first.copy(cardFingerprint = "replacement")))
        assertEquals(R.string.unverified_sim, errorAfterScan(first.copy(cardFingerprint = null)))
        assertEquals(R.string.unverified_sim, errorAfterScan(first.copy(needsVerification = true)))
        assertEquals(R.string.error_recovery_changed, errorAfterScan(first.copy(flags = OverrideStore.Flags(true, false))))
        assertEquals(R.string.error_recovery_changed, errorAfterScan(first.copy(recoveryRevision = "next")))
        assertEquals(R.string.error_recovery_changed, errorAfterScan(first.copy(original = first.original.copy(countryIso = "jp"))))
    }

    @Test
    fun identicalReopenedPickerRejectsLateResultsFromTheDismissedRequest() {
        val dismissed = DialogRequest.ChooseTargetApps(emptyList(), setOf("saved"), loading = true)
        val current = dismissed.copy()
        val state = ready.copy(dialog = current)
        val available = listOf(TargetApp("app", "App", true))
        assertSame(state, state.withLoadedApps(dismissed, available))
        assertSame(ready, ready.withLoadedApps(current, available))
        val loaded = state.withLoadedApps(current, available)
        assertEquals(current.copy(available = available, loading = false), loaded.dialog)
        assertSame(loaded, loaded.withLoadedApps(current, emptyList()))
    }

    @Test
    fun resultKeepsTheSlotThatIssuedTheAction() {
        val headline = LocalizedText.resource(R.string.result_cancelled)
        assertSame(headline, headline.forSim(null))
        assertEquals(
            LocalizedText.resource(R.string.result_for_sim, LocalizedText.resource(R.string.sim_number, 2), headline),
            headline.forSim(second.slotIndex),
        )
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
        assertTrue(ready.canApply)
        assertTrue(ready.canClearAll)
        val unverified = ready.copy(sims = listOf(first.copy(cardFingerprint = null)))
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
        val pending = ready.copy(sims = listOf(first.copy(flags = OverrideStore.Flags(false, false, simPending = true))))
        assertFalse(pending.canApply)
        assertTrue(pending.canRestore)
        assertFalse(pending.canClearAll)
    }
}
