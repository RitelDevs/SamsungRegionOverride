package com.riteldevelopment.carriertestoverride;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;


import org.junit.Test;

public final class CarrierConfigInstrumentationTest {
    @Test
    public void missingReloadConfirmationPreservesUncertainRecovery() {
        for (String operation : new String[] {"App country apply", "App country final clear",
                "CarrierConfig clear all"}) {
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> CarrierConfigInstrumentation.requireReloadConfirmed(false, operation));
            assertTrue(failure.getMessage().contains(operation));
            assertTrue(failure.getMessage().contains("keep the saved recovery state"));
        }
        CarrierConfigInstrumentation.requireReloadConfirmed(true, "App country final clear");
    }

    @Test
    public void staleStickyAndOtherSubscriptionBroadcastsCannotConfirmWrite() {
        assertFalse(CarrierConfigInstrumentation.isReloadConfirmation(true, false, 2, 2));
        assertFalse(CarrierConfigInstrumentation.isReloadConfirmation(false, false, 3, 2));
        assertFalse(CarrierConfigInstrumentation.isReloadConfirmation(false, true, 2, 2));
        assertTrue(CarrierConfigInstrumentation.isReloadConfirmation(false, false, 2, 2));
    }

    @Test public void currentReceiptAndPublicValuesMustAgree() {
        assertFalse(CarrierConfigInstrumentation.matchesReadback("current", "older", "gb", "gb", "gb",
                true, true, "EE", "EE"));
        assertFalse(CarrierConfigInstrumentation.matchesReadback("current", "current", "gb", "gb", "us",
                true, true, "EE", "EE"));
        assertFalse(CarrierConfigInstrumentation.matchesReadback("current", "current", "gb", "gb", "gb",
                true, true, "EE", "other"));
        assertTrue(CarrierConfigInstrumentation.matchesReadback("current", "current", "gb", "gb", "GB",
                false, false, null, "carrier default"));
        assertFalse(CarrierConfigInstrumentation.matchesReadback(null, "warm", "cn", "cn", "cn",
                null, false, null, null));
        assertTrue(CarrierConfigInstrumentation.matchesReadback(null, null, "cn", "", "cn",
                null, false, null, null));
    }

    @Test
    public void warmedPublicIsoCannotHideAConflictingOverrideAfterClear() {
        assertFalse(CarrierConfigInstrumentation.matchesReadback(null, null, "cn", "kr", "cn",
                null, false, null, null));
        assertFalse(CarrierConfigInstrumentation.matchesReadback(null, null, "cn", "cn", "kr",
                null, false, null, null));
        assertTrue(CarrierConfigInstrumentation.matchesReadback(null, null, "cn", "CN", "cn",
                null, false, null, null));
        assertTrue(CarrierConfigInstrumentation.matchesReadback(null, null, "cn", null, "cn",
                null, false, null, null));
        assertFalse(CarrierConfigInstrumentation.matchesReadback("warm", "warm", "cn", "", "cn",
                false, false, null, null));
    }

    @Test
    public void failureIncludesItsStageAndOriginalCause() {
        assertEquals("delegate permissions: java.lang.SecurityException: denied",
                CarrierConfigInstrumentation.describeFailure("delegate permissions",
                        new SecurityException("denied")));
    }

    @Test
    public void acceptsTypedAndCommandLineArguments() {
        assertEquals(2, CarrierConfigInstrumentation.intArgument(2, -1));
        assertEquals(2, CarrierConfigInstrumentation.intArgument("2", -1));
        assertEquals(-1, CarrierConfigInstrumentation.intArgument("not-an-int", -1));

        assertTrue(CarrierConfigInstrumentation.booleanArgument(true, false));
        assertTrue(CarrierConfigInstrumentation.booleanArgument("true", false));
        assertFalse(CarrierConfigInstrumentation.booleanArgument("false", true));
        assertTrue(CarrierConfigInstrumentation.booleanArgument("not-a-bool", true));
    }
}
