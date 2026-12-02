package com.riteldevelopment.carriertestoverride;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.app.Activity;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;

public final class CarrierConfigBridgeTest {
    @Test public void instrumentationTargetsTheCapturedProfileAndKeepsValuesAsSingleArguments() {
        String value = "Carrier; echo bad\n--user 0";
        List<String> command = CarrierConfigBridge.buildCommand(Map.of("carrier_name", value), 10);
        assertEquals("10", command.get(command.indexOf("--user") + 1));
        assertEquals(value, command.get(command.indexOf("carrier_name") + 1));
        assertEquals(11, command.size());
        assertTrue(!command.contains("--no-hidden-api-checks"));
    }

    @Test public void instrumentationRejectsSpecialUserSelectors() {
        assertThrows(IllegalArgumentException.class,
                () -> CarrierConfigBridge.buildCommand(Map.of(), -1));
        assertThrows(IllegalArgumentException.class,
                () -> CarrierConfigBridge.buildCommand(Map.of(), -2));
    }

    @Test public void delegationRequiresBothTheAppAndItsExpectedProfile() {
        String[] ownPackage = {BuildConfig.APPLICATION_ID};
        CarrierConfigBridge.validatePermissionTarget(1010123, 10, ownPackage);
        assertThrows(SecurityException.class,
                () -> CarrierConfigBridge.validatePermissionTarget(10123, 10, ownPackage));
        assertThrows(SecurityException.class,
                () -> CarrierConfigBridge.validatePermissionTarget(1010123, 0, ownPackage));
        assertThrows(SecurityException.class,
                () -> CarrierConfigBridge.validatePermissionTarget(1010123, 10, new String[] {"other.app"}));
        assertThrows(SecurityException.class,
                () -> CarrierConfigBridge.validatePermissionTarget(1010123, 10, null));
    }

    @Test
    public void parsesEncodedMultilineResult() throws Exception {
        String message = "App country: cleared\nsubId=2, ISO=cn";
        String output = envelope("run", "apply", true) + "INSTRUMENTATION_RESULT: sro_message_b64=" + encode(message)
                + "\nINSTRUMENTATION_CODE: " + Activity.RESULT_OK + "\n";

        assertEquals(message, CarrierConfigBridge.parseInstrumentationOutput(output, 0, "run", "apply"));
    }

    @Test
    public void surfacesEncodedInstrumentationError() {
        String output = envelope("run", "apply", true) + "INSTRUMENTATION_RESULT: sro_error_b64="
                + encode("java.lang.SecurityException: denied")
                + "\nINSTRUMENTATION_CODE: 0\n";

        IllegalStateException failure = assertThrows(
                IllegalStateException.class,
                () -> CarrierConfigBridge.parseInstrumentationOutput(output, 0, "run", "apply"));

        assertEquals("java.lang.SecurityException: denied", failure.getMessage());
    }

    @Test
    public void rejectsProcessCrashWithoutPayload() {
        String output = "INSTRUMENTATION_RESULT: shortMsg=Process crashed.\n"
                + "INSTRUMENTATION_CODE: 0\n";

        IllegalStateException failure = assertThrows(
                IllegalStateException.class,
                () -> CarrierConfigBridge.parseInstrumentationOutput(output, 0, "run", "apply"));

        assertTrue(failure.getMessage().contains("no matching operation"));
    }

    @Test public void rejectsOldResultAndPreWriteFailureIsDistinct() {
        String previous = envelope("old", "apply", true)
                + "INSTRUMENTATION_RESULT: sro_message_b64=" + encode("done")
                + "\nINSTRUMENTATION_CODE: -1\n";
        assertThrows(IllegalStateException.class, () ->
                CarrierConfigBridge.parseInstrumentationOutput(previous, 0, "new", "clear"));
        assertThrows(IllegalStateException.class, () ->
                CarrierConfigBridge.parseInstrumentationOutput(previous, 0, "old", "clear"));
        String before = envelope("run", "apply", false)
                + "INSTRUMENTATION_RESULT: sro_error_b64=" + encode("SIM changed")
                + "\nINSTRUMENTATION_CODE: 0\n";
        assertThrows(OperationReport.BeforeWriteException.class, () ->
                CarrierConfigBridge.parseInstrumentationOutput(before, 0, "run", "apply"));
    }

    @Test public void countryNeedsTheNoRestartAndDelegationInspectionApis() {
        assertTrue(!CarrierConfigBridge.isCountrySupported(29));
        assertTrue(!CarrierConfigBridge.isCountrySupported(30));
        assertTrue(CarrierConfigBridge.isCountrySupported(31));
    }

    private static String envelope(String token, String action, boolean attempted) {
        return "INSTRUMENTATION_RESULT: sro_result_token=" + token + "\n"
                + "INSTRUMENTATION_RESULT: sro_result_action=" + action + "\n"
                + "INSTRUMENTATION_RESULT: sro_write_attempted=" + attempted + "\n";
    }

    private static String encode(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
}
