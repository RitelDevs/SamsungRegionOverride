package com.riteldevelopment.carriertestoverride.data

import android.content.SharedPreferences
import com.riteldevelopment.carriertestoverride.OperationReport.Layer
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class OverrideStoreTest {
    @Test fun cardSurvivesIdReuseAndCanReturnOnAnotherSubscription() {
        val store = OverrideStore(testPreferences())
        store.bindCard(1, "cardA")
        store.captureSimSnapshot(1, "46001", "Original")
        val token = store.ensureSessionToken(1)
        store.markApplyPending(1, true, false)
        store.bindCard(1, "cardB")
        assertFalse(store.flags(1).any)
        assertNull(store.sessionToken(1))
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
        store.bindCard(2, "owner")
        store.captureDisplayNameSnapshot(2, "First", 2)
        val token = store.ensureSessionToken(2)
        val before = store.flags(2)
        store.markApplyPending(2, true, true, true)
        store.finishApply(2, true, true, true, true, previous = before)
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
        store.captureDisplayNameSnapshot(2, "Renamed", 2)
        assertEquals("Renamed", store.snapshot(2).displayName)
    }

    @Test fun skippedLayersUndoOnlyNewIntentAndKeepPriorUncertainty() {
        val store = OverrideStore(testPreferences())
        store.bindCard(3, "owner")
        store.markApplyPending(3, false, true)
        val previous = store.flags(3)
        store.markApplyPending(3, true, true, true)
        store.finishApply(3, true, false, true, false, true, true, previous)
        assertEquals(previous, store.flags(3))
        store.markRestorePending(3, true, true)
        store.finishRestore(3, previous, Layer.SKIPPED, Layer.UNCERTAIN, false)
        assertEquals(previous, store.flags(3))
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
private fun testPreferences(seed: Map<String, Any> = emptyMap()): SharedPreferences {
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
                            true
                        }
                        else -> error(operation.name)
                    }
                }
            }
            else -> error(method.name)
        }
    } as SharedPreferences
}
