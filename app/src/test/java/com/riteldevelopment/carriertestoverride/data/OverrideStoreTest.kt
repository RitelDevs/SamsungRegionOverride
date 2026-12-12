package com.riteldevelopment.carriertestoverride.data

import android.content.SharedPreferences
import com.riteldevelopment.carriertestoverride.OperationReport.Layer
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class OverrideStoreTest {
    private val original = OverrideStore.Snapshot("46001", "Original", "cn", "First", 2)
    private val network = LayerSelection(true, false, false)
    private val both = LayerSelection(true, true, true)

    @Test fun cardSurvivesIdReuseAndCanReturnOnAnotherSubscription() {
        val store = OverrideStore(testPreferences())
        val token = store.bindCard(1, "cardA")
        store.markApplyPending(1, network, original)
        store.bindCard(1, "cardB")
        assertFalse(store.flags(1).any)
        assertNotEquals(token, store.sessionToken(1))
        assertNull(store.viewCard(1, "cardB").snapshot.mccMnc)
        val returning = store.viewCard(17, "cardA")
        assertTrue(returning.flags.simPending)
        assertEquals("46001", returning.snapshot.mccMnc)
        store.bindCard(17, "cardA")
        assertEquals(token, store.sessionToken(17))
        assertNull(store.snapshot(1).mccMnc)
    }

    @Test fun successfulRestoreRetiresOnlyThisSessionsOriginals() {
        val store = OverrideStore(testPreferences())
        val token = store.bindCard(2, "owner")
        val before = store.flags(2)
        store.markApplyPending(2, both, original)
        store.finishApply(2, before, Layer.SUCCESS, Layer.SUCCESS)
        store.finishRestore(2, store.flags(2), Layer.SUCCESS, Layer.UNCERTAIN, false)
        assertFalse(store.flags(2).simIdentity)
        assertTrue(store.flags(2).appCountryPending)
        store.finishRestore(2, store.flags(2), Layer.NOT_REQUESTED, Layer.SUCCESS, false)
        assertTrue(store.flags(2).displayNamePending)
        assertEquals("First", store.snapshot(2).displayName)
        store.finishRestore(2, store.flags(2), Layer.NOT_REQUESTED, Layer.NOT_REQUESTED, true)
        assertFalse(store.flags(2).any)
        assertNull(store.snapshot(2).displayName)
        assertEquals(token, store.sessionToken(2))
        store.clearSessionToken(2, "another-session")
        assertEquals(token, store.sessionToken(2))
        store.clearSessionToken(2, token)
        assertNull(store.sessionToken(2))
        store.bindCard(2, "owner")
        store.markApplyPending(2, both, original.copy(displayName = "Renamed"))
        assertEquals("Renamed", store.snapshot(2).displayName)
    }

    @Test fun skippedLayersUndoOnlyNewIntentAndKeepPriorUncertainty() {
        val store = OverrideStore(testPreferences())
        store.bindCard(3, "owner")
        store.markApplyPending(3, LayerSelection(false, true, false), original)
        val previous = store.flags(3)
        store.markApplyPending(3, both, null)
        store.finishApply(3, previous, Layer.SKIPPED, Layer.SKIPPED)
        assertEquals(previous, store.flags(3))
        store.markRestorePending(3, true, true)
        store.finishRestore(3, previous, Layer.SKIPPED, Layer.UNCERTAIN, false)
        assertEquals(previous, store.flags(3))
    }

    @Test fun captureCommitsOriginalsAndPendingTogetherAndNeverRecapturesLiveValues() {
        var commits = 0
        val prefs = testPreferences { commits++; true }
        val store = OverrideStore(prefs)
        store.bindCard(1, "cardA")
        assertEquals(1, commits)
        store.markApplyPending(1, both, original)
        assertEquals(2, commits)
        val reopened = OverrideStore(prefs)
        assertEquals(original, reopened.snapshot(1))
        assertTrue(reopened.flags(1).simPending && reopened.flags(1).appCountryPending)
        assertThrows(IllegalStateException::class.java) {
            reopened.markApplyPending(1, network, original.copy(mccMnc = "23430"))
        }
        assertEquals(original, store.snapshot(1))
    }

    @Test fun tokenAloneNeverPublishesOrResurrectsAnInterruptedPreflightSnapshot() {
        val prefs = testPreferences(mapOf(
            "bound_card_1" to "owner", "session_token_card_owner" to "token",
            "original_numeric_card_owner" to "23430", "original_country_card_owner" to "gb",
        ))
        val store = OverrideStore(prefs)
        assertFalse(store.viewCard(1, null).needsVerification)
        assertNull(store.viewCard(1, "owner").snapshot.mccMnc)
        assertNull(store.snapshot(1).countryIso)
        store.markRestorePending(1, false, true)
        assertNull(OverrideStore(prefs).snapshot(1).countryIso)
        assertNull(OverrideStore(prefs).snapshot(1).mccMnc)
    }

    @Test fun failedReconciliationRestoresInMemoryPendingRecordEvenIfDiskRemainsFull() {
        var diskAvailable = true
        val prefs = testPreferences { diskAvailable }
        val store = OverrideStore(prefs)
        val token = store.bindCard(1, "owner")
        store.markApplyPending(1, both, original)
        val before = store.flags(1)
        diskAvailable = false
        assertThrows(IllegalStateException::class.java) {
            store.finishRestore(1, before, Layer.SUCCESS, Layer.SUCCESS, true)
        }
        assertEquals(original, OverrideStore(prefs).snapshot(1))
        assertEquals(before, store.flags(1))
        assertEquals(token, store.sessionToken(1))
        assertThrows(IllegalStateException::class.java) { store.clearSessionToken(1, token) }
        diskAvailable = true
        store.finishRestore(1, before, Layer.SUCCESS, Layer.SUCCESS, true)
        assertFalse(store.flags(1).any)
    }

    @Test fun failedWriteAheadCommitCannotExposeAnUnsentMutation() {
        var diskAvailable = true
        val prefs = testPreferences { diskAvailable }
        val store = OverrideStore(prefs)
        val token = store.bindCard(1, "owner")
        diskAvailable = false
        assertThrows(IllegalStateException::class.java) { store.markApplyPending(1, both, original) }
        assertFalse(store.flags(1).any)
        assertNull(store.snapshot(1).mccMnc)
        assertEquals(token, store.sessionToken(1))
    }

    @Test fun forgettingRequiresOldUnconfirmedNetworkWithoutAnOriginal() {
        val base = mapOf("bound_card_1" to "owner", "sim_layer_pending_card_owner" to true)
        val protected = listOf(
            "original_numeric_card_owner" to "46001",
            "sim_layer_applied_card_owner" to true,
            "overridden_card_owner" to true,
            "journal_revision_card_owner" to "current",
        )
        for (field in protected) {
            val store = OverrideStore(testPreferences(base + field))
            store.bindCard(1, "owner")
            assertFalse(store.viewCard(1, "owner").incompleteNetworkRecord)
            assertThrows(IllegalStateException::class.java) { store.forgetIncompleteNetwork(1) }
            assertTrue(store.flags(1).simPending)
        }
        val store = OverrideStore(testPreferences(base))
        store.bindCard(1, "owner")
        assertTrue(store.viewCard(1, "owner").incompleteNetworkRecord)
        store.forgetIncompleteNetwork(1)
        assertFalse(store.flags(1).any)
        assertFalse(store.viewCard(1, "owner").incompleteNetworkRecord)
    }

    @Test fun migratesVerifiedLiveLegacyCardAndDiscardsIdleOriginals() {
        val store = OverrideStore(testPreferences(mapOf(
            "sim_fingerprint_4" to "legacyA", "original_numeric_4" to "46001",
            "country_layer_pending_4" to true, "original_display_name_4" to "First", "original_display_source_4" to 2,
            "sim_fingerprint_7" to "idle", "original_numeric_7" to "23430",
        )))
        assertTrue(store.viewCard(10, "legacyA").flags.appCountryPending)
        store.bindCard(4, "replacement")
        assertFalse(store.flags(4).any)
        store.bindCard(10, "legacyA")
        assertEquals("46001", store.snapshot(10).mccMnc)
        assertTrue(store.flags(10).displayNamePending)
        store.bindCard(7, "idle")
        assertNull(store.snapshot(7).mccMnc)
    }

    @Test fun unboundLegacyRecoveryNeedsIndependentAcknowledgementForThatIdOnly() {
        val store = OverrideStore(testPreferences(mapOf(
            "sim_layer_pending_4" to true, "sim_fingerprint_unavailable_4" to true,
            "overridden_5" to true, "original_numeric_6" to "46001",
        )))
        assertTrue(store.viewCard(4, "new").needsVerification)
        assertFalse(store.viewCard(4, "new").flags.any)
        assertThrows(IllegalStateException::class.java) { store.bindCard(4, "new") }
        store.forgetLegacyAfterRecovery(4)
        store.bindCard(4, "new")
        assertFalse(store.flags(4).any)
        assertTrue(store.hasLegacyUnboundState(5))
        store.bindCard(6, "idle")
        assertNull(store.snapshot(6).mccMnc)
    }
}

/** In-memory preferences with staged commits, so migration tests exercise the store's real keys. */
private fun testPreferences(seed: Map<String, Any> = emptyMap(), commit: () -> Boolean = { true }): SharedPreferences {
    val data = seed.toMutableMap()
    return Proxy.newProxyInstance(SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
        when (method.name) {
            "getAll" -> data.toMap()
            "getString", "getInt", "getBoolean" -> data[args[0] as String] ?: args[1]
            "contains" -> data.containsKey(args[0])
            "edit" -> {
                val changes = mutableMapOf<String, Any?>()
                Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { editor, operation, values ->
                    when (operation.name) {
                        "putString", "putInt", "putBoolean" -> { changes[values[0] as String] = values[1]; editor }
                        "remove" -> { changes[values[0] as String] = null; editor }
                        "commit", "apply" -> {
                            for ((key, value) in changes) {
                                if (value == null) data.remove(key) else data[key] = value
                            }
                            commit()
                        }
                        else -> error(operation.name)
                    }
                }
            }
            else -> error(method.name)
        }
    } as SharedPreferences
}
