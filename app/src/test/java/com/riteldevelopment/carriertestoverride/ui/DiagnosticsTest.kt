package com.riteldevelopment.carriertestoverride.ui

import com.riteldevelopment.carriertestoverride.data.OperationKind
import com.riteldevelopment.carriertestoverride.data.OperationOutcome
import com.riteldevelopment.carriertestoverride.data.OverrideRepository
import com.riteldevelopment.carriertestoverride.OperationReport
import com.riteldevelopment.carriertestoverride.R
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsTest {
    @Test
    fun failedRuntimeProbeTextIsNotEvidenceOfAvailability() {
        for (probe in listOf(null, "", "<binder call failed>",
            "SIM identity probe unavailable: SecurityException: uid=2000", "unknown report")) {
            assertEquals(DiagnosticRuntime.UNAVAILABLE, DiagnosticReport.runtime(probe, true))
        }
        val probe = "uid=2000\nproxy=com.android.internal.telephony.ITelephony.Stub.Proxy\n" +
            "methods=void setCarrierTestOverride(int,java.lang.String)"
        assertEquals(DiagnosticRuntime.AVAILABLE, DiagnosticReport.runtime(probe, true))
        assertEquals(DiagnosticRuntime.NOT_REQUESTED, DiagnosticReport.runtime(probe, false))
        // A completed runtime inspection may find no supported override methods.
        assertEquals(DiagnosticRuntime.AVAILABLE,
            DiagnosticReport.runtime("uid=2000\nproxy=Proxy\nmethods=<none>", true))
        assertEquals(DiagnosticRuntime.UNAVAILABLE,
            DiagnosticReport.runtime("uid=2000\nmethods=<none>", true))
    }
    private fun outcome(
        sim: OperationReport.Layer,
        country: OperationReport.Layer,
        ims: OperationReport.Ims = OperationReport.Ims.NOT_CHECKED,
        restoredName: Boolean = true,
        kind: OperationKind = OperationKind.RESTORE,
    ): OperationOutcome {
        val receipt = OperationReport.parse(
            arrayOf("SRO/1", kind.name, "1", sim.name, country.name, ims.name, restoredName.toString(), "detail"),
            kind.name, 1, sim != OperationReport.Layer.NOT_REQUESTED, country != OperationReport.Layer.NOT_REQUESTED,
        )
        val simFailed = sim == OperationReport.Layer.UNCERTAIN || sim == OperationReport.Layer.SKIPPED
        val countryFailed = country == OperationReport.Layer.UNCERTAIN || country == OperationReport.Layer.SKIPPED
        return OperationOutcome(kind, 1, receipt.detail, null, simFailed || countryFailed,
            simFailed, countryFailed, receipt = receipt)
    }

    @Test
    fun resultToneUsesTheNumberOfRequestedLayersThatSucceeded() {
        val single = outcome(OperationReport.Layer.NOT_REQUESTED, OperationReport.Layer.UNCERTAIN)
        assertEquals(ResultTone.ERROR, single.resultTone())
        assertEquals(DiagnosticFailure.COUNTRY_LAYER, single.diagnosticFailure())
        assertEquals(R.string.result_country_layer_failed, single.resultHeadlineRes())
        val partial = outcome(OperationReport.Layer.UNCERTAIN, OperationReport.Layer.SUCCESS)
        assertEquals(ResultTone.PARTIAL, partial.resultTone())
        assertEquals(R.string.result_network_layer_failed, partial.resultHeadlineRes())
        val both = outcome(OperationReport.Layer.SKIPPED, OperationReport.Layer.UNCERTAIN)
        assertEquals(ResultTone.ERROR, both.resultTone())
        assertEquals(DiagnosticFailure.MULTIPLE_LAYERS, both.diagnosticFailure())
    }

    @Test
    fun stableImsStillRequiresRealCallsAndAConfirmedLabelAfterRestore() {
        val restored = outcome(OperationReport.Layer.SUCCESS, OperationReport.Layer.SUCCESS,
            OperationReport.Ims.REGISTERED)
        assertEquals(DiagnosticIms.REGISTERED, restored.diagnosticIms())
        assertEquals(ResultTone.PARTIAL, restored.resultTone())
        assertEquals(R.string.result_restore_voice_unverified, restored.resultHeadlineRes())
        val missingName = outcome(OperationReport.Layer.SUCCESS, OperationReport.Layer.SUCCESS,
            OperationReport.Ims.REGISTERED, restoredName = false)
        assertEquals(DiagnosticFailure.DISPLAY_NAME, missingName.diagnosticFailure())
        assertEquals(R.string.saved_label_pending, missingName.resultHeadlineRes())
        val labelOnly = outcome(OperationReport.Layer.NOT_REQUESTED, OperationReport.Layer.NOT_REQUESTED)
        assertEquals(ResultTone.SUCCESS, labelOnly.resultTone())
        assertEquals(R.string.result_label_restored, labelOnly.resultHeadlineRes())
        val stillPending = outcome(OperationReport.Layer.NOT_REQUESTED, OperationReport.Layer.NOT_REQUESTED,
            restoredName = false)
        assertEquals(ResultTone.ERROR, stillPending.resultTone())
        assertEquals(DiagnosticFailure.DISPLAY_NAME, stillPending.diagnosticFailure())
    }

    @Test
    fun sessionCleanupDoesNotChangeTheTelephonyReceiptOrHideARealFailure() {
        val restored = outcome(OperationReport.Layer.SUCCESS, OperationReport.Layer.NOT_REQUESTED,
            OperationReport.Ims.REGISTERED).copy(releaseUnconfirmed = true)
        assertEquals(ResultTone.PARTIAL, restored.resultTone())
        assertEquals(DiagnosticFailure.SESSION_RELEASE, restored.diagnosticFailure())
        assertEquals(R.string.result_restore_voice_unverified, restored.resultHeadlineRes())
        val skipped = outcome(OperationReport.Layer.SKIPPED, OperationReport.Layer.NOT_REQUESTED)
            .copy(releaseUnconfirmed = true)
        assertEquals(ResultTone.ERROR, skipped.resultTone())
        assertEquals(DiagnosticFailure.SIM_LAYER, skipped.diagnosticFailure())
    }

    @Test
    fun localDetailCannotInjectAnImsObservation() {
        val noReceipt = OperationOutcome(OperationKind.APPLY, 1,
            "IMS: registered at the time of restore.", null, true, false, false)
        assertEquals(DiagnosticIms.UNKNOWN, noReceipt.diagnosticIms())
        assertEquals(ResultTone.ERROR, noReceipt.resultTone())
        val missing = outcome(OperationReport.Layer.SUCCESS, OperationReport.Layer.NOT_REQUESTED,
            OperationReport.Ims.UNCONFIRMED).copy(message = noReceipt.message)
        assertEquals(DiagnosticIms.UNCONFIRMED, missing.diagnosticIms())
        assertEquals(R.string.result_restore_unconfirmed, missing.resultHeadlineRes())
        val uncheckedApply = outcome(OperationReport.Layer.SUCCESS, OperationReport.Layer.NOT_REQUESTED,
            OperationReport.Ims.UNCONFIRMED, kind = OperationKind.APPLY)
        assertEquals(R.string.result_disguise_ims_unconfirmed, uncheckedApply.resultHeadlineRes())
        val dropped = outcome(OperationReport.Layer.SUCCESS, OperationReport.Layer.NOT_REQUESTED,
            OperationReport.Ims.UNREGISTERED, kind = OperationKind.APPLY)
        assertEquals(DiagnosticIms.UNREGISTERED, dropped.diagnosticIms())
        assertEquals(ResultTone.PARTIAL, dropped.resultTone())
        assertEquals(R.string.result_disguise_ims_unregistered, dropped.resultHeadlineRes())
    }

    @Test
    fun safeTextKeepsSupportFieldsButDropsPrivateIdentifiers() {
        val text = DiagnosticReport(
            appVersion = "3.8.0-debug",
            manufacturer = "Samsung",
            model = "SM-S938B",
            apiLevel = 37,
            operation = OperationKind.APPLY,
            slotIndex = 1,
            layers = "NETWORK",
            targetCountry = "gb",
            targetAppCount = 3,
            result = ResultTone.ERROR,
            ims = DiagnosticIms.UNKNOWN,
            shizuku = DiagnosticShizuku.CONNECTED_GRANTED,
            stage = OverrideRepository.Stage.BINDING,
            failure = DiagnosticFailure.OPERATION,
            runtime = DiagnosticRuntime.AVAILABLE,
            exception = "SecurityException",
            durationMs = 42,
        ).toSafeText()

        assertTrue(text.startsWith("SRO-DIAGNOSTIC/1"))
        assertTrue(text.contains("operation=APPLY"))
        assertTrue(text.contains("target_country=gb"))
        assertTrue(text.contains("stage=BINDING"))
        assertTrue(text.contains("exception=SecurityException"))
        assertTrue(text.contains("voice_calls=NOT_TESTED"))
        assertFalse(text.contains("subId"))
        assertFalse(text.contains("123456789012345"))
        assertFalse(text.contains("uid=2000"))
    }

    @Test
    fun safeTextNormalizesInvalidCountryAndDeviceCharacters() {
        val text = DiagnosticReport(
            appVersion = "3.8.0 beta/1",
            manufacturer = "Samsung Mobile",
            model = "SM/S938B",
            apiLevel = 37,
            operation = null,
            slotIndex = null,
            layers = "NONE",
            targetCountry = "not-a-country",
            targetAppCount = 0,
            result = ResultTone.IDLE,
            ims = DiagnosticIms.UNKNOWN,
            shizuku = DiagnosticShizuku.NOT_RUNNING,
            stage = null,
            failure = DiagnosticFailure.VALIDATION,
            runtime = DiagnosticRuntime.NOT_REQUESTED,
        ).toSafeText()

        assertTrue(text.contains("app=3.8.0beta1"))
        assertTrue(text.contains("device=SamsungMobile_SMS938B"))
        assertTrue(text.contains("target_country=UNKNOWN"))
        assertTrue(text.contains("slot=UNKNOWN"))
    }
}
