package com.riteldevelopment.carriertestoverride.data

import android.content.Context
import android.content.SharedPreferences
import android.os.RemoteException
import android.telephony.TelephonyManager
import androidx.test.platform.app.InstrumentationRegistry
import com.riteldevelopment.carriertestoverride.ICarrierOverrideService
import com.riteldevelopment.carriertestoverride.R
import java.util.UUID
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Real repository and disk-backed journal, with no access to a device subscription or Shizuku. */
class OverrideSessionIntegrationTest {
    private val id = 41
    private val fingerprint = "0123456789abcdef0123456789abcdef"
    private val target = RegionTarget("23430", "gb", "Target")
    private val both = LayerSelection(true, true, true)
    private val network = LayerSelection(true, false, false)
    private val namespace = "session_integration_${UUID.randomUUID()}"
    private lateinit var prefs: SharedPreferences
    private lateinit var store: OverrideStore
    private lateinit var service: RecordingService
    private lateinit var repository: OverrideRepository
    private val changes = mutableListOf<OverrideStore.Flags>()
    private val events = mutableListOf<String>()
    private var numeric = "310260"
    private var operator = "Original network"
    private var iso = "us"
    private var label = "Work"
    private var failNotification = false
    private var cancelAtHost = false
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun setup() {
        prefs = context.getSharedPreferences(namespace, Context.MODE_PRIVATE)
        service = RecordingService()
        reopenRepository()
    }

    @After fun removeIsolatedPreferences() { context.deleteSharedPreferences(namespace) }

    private fun reopenRepository() {
        store = OverrideStore(prefs)
        repository = OverrideRepository(
            store = store,
            scan = { requested, verified ->
                assertEquals(id, requested)
                assertEquals(fingerprint, verified)
                events += "scan"
                SimScan.Success(listOf(card()), 1)
            },
            connectService = { service },
            attachCountryHost = {
                events += "host"
                if (cancelAtHost) currentCoroutineContext().cancel()
            },
            io = Dispatchers.Unconfined,
            afterTelephonyChange = {
                changes += store.flags(id)
                if (failNotification) throw IllegalStateException("Failed to post notification")
            },
        )
    }

    private fun card(): SimInfo {
        val saved = store.viewCard(id, fingerprint)
        return SimInfo(0, id, TelephonyManager.SIM_STATE_READY, numeric, operator, iso,
            saved.flags, saved.snapshot, isDefaultData = true, cardFingerprint = fingerprint,
            recoveryRevision = saved.revision, incompleteNetworkRecord = saved.incompleteNetworkRecord)
    }

    private inner class RecordingService : ICarrierOverrideService.Default() {
        var acquireFailure = ""
        var countryUnavailable = ""
        var simulateLostReply = false
        var loseAcquireReply = false
        var loseReleaseReply = false
        var changeCardDuringProbe = false
        var observedCard = fingerprint
        var probes = 0
        var applyReply: Array<String>? = null
        var restoreReply: Array<String>? = null
        var lease: String? = null
        var applyFlags: OverrideStore.Flags? = null
        var restoreFlags: OverrideStore.Flags? = null
        var restoreSnapshot: OverrideStore.Snapshot? = null
        var restoreArguments: List<Boolean>? = null

        override fun readSimFingerprint(subId: Int): String = observedCard
        override fun inspectRuntime(): String {
            probes++
            if (changeCardDuringProbe) observedCard = "replacement"
            return "runtime fixture"
        }
        override fun readDisplayName(subId: Int): Array<String> {
            events += "read name"
            return arrayOf(label, "2")
        }
        override fun checkCountryAvailable(persistent: Boolean): String {
            events += "country capability"
            return countryUnavailable
        }
        override fun acquireSession(subId: Int, expectedFingerprint: String, token: String): String {
            events += "acquire"
            assertEquals(fingerprint, expectedFingerprint)
            if (acquireFailure.isNotEmpty()) return acquireFailure
            if (lease != null) assertEquals(lease, token)
            lease = token
            if (loseAcquireReply) throw RemoteException("lost acquire reply")
            return ""
        }
        override fun releaseSession(subId: Int, expectedFingerprint: String, token: String): String {
            events += "release"
            assertFalse(store.flags(subId).any)
            if (loseReleaseReply) throw RemoteException("lost release reply")
            if (lease == token) lease = null
            return ""
        }

        override fun clearAllVerified(subId: Int, expectedFingerprint: String, token: String): Array<String> {
            events += "clear all"
            assertEquals(lease, token)
            assertEquals(fingerprint, expectedFingerprint)
            assertTrue(store.flags(subId).appCountryPending)
            assertNull(store.snapshot(subId).countryIso)
            return wire("CLEAR_ALL", "NOT_REQUESTED", "SUCCESS")
        }

        override fun applyVerified(subId: Int, expectedFingerprint: String, token: String,
            mccMnc: String, imsi: String, carrierName: String, countryIso: String,
            sim: Boolean, country: Boolean, overrideName: Boolean): Array<String> {
            events += "apply"
            assertEquals(lease, token)
            assertEquals(fingerprint, expectedFingerprint)
            applyFlags = OverrideStore(prefs).flags(subId)
            if (simulateLostReply) throw RemoteException("lost apply reply")
            return applyReply ?: wire("APPLY", selected(sim), selected(country))
        }

        override fun restoreVerified(subId: Int, expectedFingerprint: String, token: String,
            mccMnc: String?, spn: String?, countryIso: String?, displayName: String?, source: Int,
            networkWasLive: Boolean, sim: Boolean, country: Boolean, restoreName: Boolean): Array<String> {
            events += "restore"
            assertEquals(lease, token)
            assertEquals(fingerprint, expectedFingerprint)
            restoreFlags = OverrideStore(prefs).flags(subId)
            restoreSnapshot = OverrideStore.Snapshot(mccMnc, spn, countryIso, displayName, source)
            restoreArguments = listOf(networkWasLive, sim, country, restoreName)
            return restoreReply ?: wire("RESTORE", selected(sim), selected(country))
        }
    }

    private fun selected(enabled: Boolean) = if (enabled) "SUCCESS" else "NOT_REQUESTED"
    private fun wire(kind: String, sim: String, country: String, name: Boolean = true) =
        arrayOf("SRO/1", kind, id.toString(), sim, country, "NOT_CHECKED", name.toString(), "fixture")

    @Test fun applyRestoreAndNewSessionCaptureTheCurrentOriginals() = runBlocking {
        assertFalse(repository.apply(card(), target, both) {}.isError)
        assertTrue(service.applyFlags!!.simPending && service.applyFlags!!.appCountryPending)
        assertTrue(service.applyFlags!!.displayNamePending)
        assertEquals(listOf("host", "acquire", "scan", "country capability", "read name", "apply"), events)
        assertEquals(OverrideStore.Flags(true, true, displayNamePending = true), changes.single())
        val original = store.snapshot(id)
        numeric = target.mccMnc
        iso = target.countryIso
        operator = target.carrierName
        label = "Disguise"
        reopenRepository()
        assertFalse(repository.restore(card(), true, true) {}.isError)
        assertEquals(original, service.restoreSnapshot)
        assertEquals(listOf(true, true, true, true), service.restoreArguments)
        assertTrue(service.restoreFlags!!.simPending && service.restoreFlags!!.appCountryPending)
        assertFalse(changes.last().any)
        assertNull(service.lease)
        assertNull(store.snapshot(id).displayName)
        numeric = "26201"
        iso = "de"
        operator = "New network"
        label = "Personal"
        assertFalse(repository.apply(card(), target, both) {}.isError)
        assertEquals(OverrideStore.Snapshot(numeric, operator, iso, label, 2), store.snapshot(id))
    }

    @Test fun skippedBeforeWriteRemovesOnlyNewPendingFlagsAndNotifiesAfterCommit() = runBlocking {
        service.applyReply = wire("APPLY", "SKIPPED", "SKIPPED")
        val result = repository.apply(card(), target, both) {}
        assertTrue(result.isError)
        assertTrue(service.applyFlags!!.uncertain)
        assertFalse(changes.single().any)
        assertFalse(OverrideStore(prefs).flags(id).any)
        assertNull(service.lease)
        assertNull(store.snapshot(id).mccMnc)
    }

    @Test fun lostApplyReplyKeepsTheJournalAndCanRestoreAfterReopening() = runBlocking {
        service.simulateLostReply = true
        val result = repository.apply(card(), target, network) {}
        assertTrue(result.isError)
        assertNull(result.receipt)
        assertTrue(changes.single().simPending)
        val token = service.lease
        assertNotNull(token)
        reopenRepository()
        assertEquals(token, store.sessionToken(id))
        assertTrue(store.flags(id).simPending)
        assertFalse(repository.restore(card(), true, false) {}.isError)
        assertFalse(changes.last().any)
        assertNull(service.lease)
    }

    @Test fun mismatchedRestoreReceiptKeepsEveryAttemptedLayerPending() = runBlocking {
        assertFalse(repository.apply(card(), target, both) {}.isError)
        service.restoreReply = wire("RESTORE", "SUCCESS", "SUCCESS").also { it[2] = "99" }
        val failed = repository.restore(card(), true, true) {}
        assertTrue(failed.isError)
        assertNull(failed.receipt)
        assertTrue(changes.last().simPending && changes.last().appCountryPending)
        assertTrue(changes.last().displayNamePending)
        reopenRepository()
        assertTrue(store.flags(id).uncertain)
        assertNotNull(service.lease)
    }

    @Test fun ownershipDenialComesBeforeCaptureAndWrites() = runBlocking {
        service.acquireFailure = "Another installation owns the session"
        service.lease = "another-owner"
        val failure = runCatching { repository.apply(card(), target, both) {} }.exceptionOrNull()
        assertTrue(failure is OverrideException)
        assertEquals("another-owner", service.lease)
        assertNull(store.sessionToken(id))
        assertFalse(events.contains("scan"))
        assertFalse(events.contains("read name"))
        assertFalse(events.contains("apply"))
        assertNull(store.snapshot(id).mccMnc)
        assertFalse(store.flags(id).any)
    }

    @Test fun unsupportedCountryStopsBeforeCapturingOrJournaling() = runBlocking {
        service.countryUnavailable = "Country is unavailable on this host"
        val failure = runCatching { repository.apply(card(), target, both) {} }.exceptionOrNull()
        assertTrue(failure is OverrideException)
        assertFalse(events.contains("read name"))
        assertFalse(events.contains("apply"))
        assertNull(store.snapshot(id).mccMnc)
        assertFalse(changes.single().any)
        assertNull(service.lease)
    }

    @Test fun restoreWithoutNetworkOriginalNeverJournalsOrClearsCountry() = runBlocking {
        val failure = runCatching { repository.restore(card(), true, true) {} }.exceptionOrNull()
        assertEquals(R.string.error_network_snapshot_missing, (failure as OverrideException).messageRes)
        assertNull(service.restoreFlags)
        assertEquals(0, service.probes)
        assertFalse(changes.single().any)
        assertNull(service.lease)
        reopenRepository()
        assertFalse(repository.apply(card(), target, network) {}.isError)
    }

    @Test fun markerlessCountryRestoreNeverWarmsAnInterruptedPreflightValue() = runBlocking {
        val token = store.bindCard(id, fingerprint)
        service.lease = token
        assertTrue(prefs.edit().putString("original_country_card_$fingerprint", "kr").commit())
        reopenRepository()
        assertFalse(repository.restore(card(), false, true) {}.isError)
        assertNull(service.restoreSnapshot!!.countryIso)
        assertEquals(listOf(false, false, true, false), service.restoreArguments)
        assertFalse(store.flags(id).any)
        assertNull(service.lease)
    }

    @Test fun changeDuringProbeLeavesNoJournalOrWrite() = runBlocking {
        service.changeCardDuringProbe = true
        val failure = runCatching { repository.apply(card(), target, both) {} }.exceptionOrNull()
        assertEquals(R.string.error_sim_changed, (failure as OverrideException).messageRes)
        assertNull(service.applyFlags)
        assertFalse(changes.single().any)
        assertNull(store.sessionToken(id))
    }

    @Test fun lostAcquisitionAndReleaseRepliesKeepTheRetryTokenAndFirstError() = runBlocking {
        service.loseAcquireReply = true
        service.loseReleaseReply = true
        val failure = runCatching { repository.apply(card(), target, network) {} }.exceptionOrNull()
        assertEquals("lost acquire reply", failure?.message)
        assertEquals("lost release reply", failure?.suppressed?.single()?.message)
        val token = service.lease
        assertNotNull(token)
        assertEquals(token, store.sessionToken(id))
        assertFalse(store.viewCard(id, null).needsVerification)
        assertFalse(events.contains("apply"))
        service.loseAcquireReply = false
        service.loseReleaseReply = false
        reopenRepository()
        assertFalse(repository.apply(card(), target, network) {}.isError)
        assertEquals(token, service.lease)
    }

    @Test fun staleConfirmationCannotStartAnotherOperationAfterACommittedChange() = runBlocking {
        val stale = card()
        assertFalse(repository.apply(stale, target, network) {}.isError)
        val token = service.lease
        val failure = runCatching { repository.apply(stale, target, network) {} }.exceptionOrNull()
        assertTrue(failure is OverrideException)
        assertEquals(1, events.count { it == "apply" })
        assertEquals(token, service.lease)
        assertTrue(store.flags(id).simIdentity)
    }

    @Test fun identicalNewSessionRejectsThePreviousSessionsConfirmation() = runBlocking {
        assertFalse(repository.apply(card(), target, network) {}.isError)
        val stale = card()
        assertFalse(repository.restore(stale, true, false) {}.isError)
        assertFalse(repository.apply(card(), target, network) {}.isError)
        reopenRepository()
        val second = card()
        assertEquals(stale.flags, second.flags)
        assertEquals(stale.original, second.original)
        assertNotEquals(stale.recoveryRevision, second.recoveryRevision)
        assertNotEquals(service.lease, second.recoveryRevision)
        val failure = runCatching { repository.restore(stale, true, false) {} }.exceptionOrNull()
        assertEquals(R.string.error_recovery_changed, (failure as OverrideException).messageRes)
        assertEquals(1, events.count { it == "restore" })
        assertEquals(second, card())
    }

    @Test fun failedReleasePreservesTheConfirmedRestoreReceiptAndRetriesOnlyCleanup() = runBlocking {
        assertFalse(repository.apply(card(), target, network) {}.isError)
        val token = service.lease
        service.loseReleaseReply = true
        val result = repository.restore(card(), true, false) {}
        assertTrue(result.releaseUnconfirmed)
        assertFalse(result.isError)
        assertEquals(1, result.receipt!!.succeededCount())
        assertEquals(1, events.count { it == "restore" })
        assertEquals(2, events.count { it == "release" })
        assertFalse(store.flags(id).any)
        assertEquals(token, store.sessionToken(id))
        service.loseReleaseReply = false
        reopenRepository()
        assertFalse(repository.apply(card(), target, network) {}.isError)
        assertEquals(token, service.lease)
    }

    @Test fun acknowledgingAnIncompleteOldOperatorRecordLeavesOtherLayersAndDoesNotWrite() = runBlocking {
        val token = store.bindCard(id, fingerprint)
        service.lease = token
        val key = "card_$fingerprint"
        assertTrue(prefs.edit().putBoolean("sim_layer_pending_$key", true)
            .putBoolean("country_layer_applied_$key", true).putBoolean("display_name_pending_$key", true)
            .putString("original_country_$key", "us").putString("original_display_name_$key", label)
            .putInt("original_display_source_$key", 2).commit())
        val incomplete = card()
        assertTrue(incomplete.incompleteNetworkRecord)
        assertFalse(repository.forgetIncompleteNetwork(incomplete) {}.isError)
        assertEquals(listOf("acquire", "scan"), events)
        reopenRepository()
        assertFalse(card().incompleteNetworkRecord)
        assertEquals(OverrideStore.Flags(false, true, displayNamePending = true), card().flags)
        assertEquals("us", card().original.countryIso)
        assertEquals(label, card().original.displayName)
        assertEquals(token, service.lease)
        assertFalse(repository.restore(card(), false, true) {}.isError)
        assertNull(service.lease)
    }

    @Test fun cancellationWhileConnectingNeverEntersRunningOrWrites() = runBlocking {
        cancelAtHost = true
        val stages = mutableListOf<OverrideRepository.Stage>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) { repository.apply(card(), target, both, stages::add) }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(listOf(OverrideRepository.Stage.HOST), stages)
        assertEquals(listOf("host"), events)
        assertNull(store.sessionToken(id))
        assertFalse(store.flags(id).any)
    }

    @Test fun notificationFailureCannotReplaceSuccessfulReceipt() = runBlocking {
        failNotification = true
        assertFalse(repository.apply(card(), target, network) {}.isError)
        assertTrue(store.flags(id).simIdentity)
        assertFalse(repository.restore(card(), true, false) {}.isError)
        assertFalse(store.flags(id).any)
        assertNull(service.lease)
    }

    @Test fun advancedClearKeepsOneLeaseAndStopsWhenLabelNeedsRetry() = runBlocking {
        val country = LayerSelection(false, true, true)
        assertFalse(repository.apply(card(), target, country) {}.isError)
        val token = service.lease
        service.restoreReply = wire("RESTORE", "NOT_REQUESTED", "SUCCESS", name = false)
        assertTrue(repository.clearAllCarrierConfig(card()) {}.isError)
        assertEquals(token, service.lease)
        assertEquals(OverrideStore.Flags(false, false, displayNamePending = true), store.flags(id))
        assertFalse(events.contains("clear all"))
        reopenRepository()
        events.clear()
        service.restoreReply = null
        service.probes = 0
        assertFalse(repository.clearAllCarrierConfig(card()) {}.isError)
        assertEquals(listOf(false, false, false, true), service.restoreArguments)
        assertEquals(listOf("host", "acquire", "scan", "country capability", "restore", "clear all", "release"), events)
        assertEquals(1, service.probes)
        assertNull(service.lease)
        assertFalse(store.flags(id).any)
    }
}
