package com.riteldevelopment.carriertestoverride.data

import android.content.Context
import android.content.SharedPreferences
import android.os.RemoteException
import android.telephony.TelephonyManager
import androidx.test.platform.app.InstrumentationRegistry
import com.riteldevelopment.carriertestoverride.ICarrierOverrideService
import java.util.UUID
import kotlinx.coroutines.Dispatchers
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
            attachCountryHost = { events += "host" },
            io = Dispatchers.Unconfined,
            afterTelephonyChange = { changes += store.flags(id) },
        )
    }

    private fun card() = SimInfo(0, id, TelephonyManager.SIM_STATE_READY, numeric, operator, iso,
        store.flags(id), store.snapshot(id), isDefaultData = true, cardFingerprint = fingerprint)

    private inner class RecordingService : ICarrierOverrideService.Default() {
        var acquireFailure = ""
        var countryUnavailable = ""
        var simulateLostReply = false
        var applyReply: Array<String>? = null
        var restoreReply: Array<String>? = null
        var lease: String? = null
        var applyFlags: OverrideStore.Flags? = null
        var restoreFlags: OverrideStore.Flags? = null
        var restoreSnapshot: OverrideStore.Snapshot? = null
        var restoreArguments: List<Boolean>? = null

        override fun readSimFingerprint(subId: Int): String = fingerprint
        override fun inspectRuntime() = "runtime fixture"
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
            return ""
        }
        override fun releaseSession(subId: Int, expectedFingerprint: String, token: String): String {
            events += "release"
            assertEquals(lease, token)
            assertFalse(store.flags(subId).any)
            lease = null
            return ""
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
        val failure = runCatching { repository.apply(card(), target, both) {} }.exceptionOrNull()
        assertTrue(failure is OverrideException)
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

    @Test fun restoreWithoutMarkersPassesBothRequestsAndHonorsProvenSkips() = runBlocking {
        // The service ordering test independently checks that a missing Network original skips Country.
        service.restoreReply = wire("RESTORE", "SKIPPED", "SKIPPED")
        val result = repository.restore(card(), true, true) {}
        assertTrue(result.isError)
        assertEquals(listOf(false, true, true, false), service.restoreArguments)
        assertNull(service.restoreSnapshot!!.mccMnc)
        assertNull(service.restoreSnapshot!!.countryIso)
        assertTrue(service.restoreFlags!!.simPending && service.restoreFlags!!.appCountryPending)
        assertFalse(changes.single().any)
        assertNull(service.lease)
    }
}
