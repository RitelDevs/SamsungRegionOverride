package com.riteldevelopment.carriertestoverride;

import org.junit.Test;
import static org.junit.Assert.*;

public final class TelephonyBridgeTest {
    @Test
    public void matchingOperatorNumericAloneCannotConfirmRequestedSpn() throws Exception {
        long[] elapsed = {0};
        assertThrows(IllegalStateException.class, () -> TelephonyBridge.verifyOperator("46001", "Real",
                () -> "46001", () -> "Foreign", millis -> elapsed[0] += millis));
        assertEquals(2000, elapsed[0]);
        TelephonyBridge.verifyOperator("46001", "Real", () -> "46001", () -> "Real", millis -> fail());
    }

    @Test
    public void zeroRowDisplayUpdateIsConfirmedOnlyWhenNameAndSourceAlreadyMatch() throws Exception {
        TelephonyBridge.verifyDisplayName("User label", 3, 0, () -> new String[]{"User label", "3"}, millis -> fail());
        assertThrows(IllegalStateException.class, () -> TelephonyBridge.verifyDisplayName("Original", 1, 0,
                () -> new String[]{"Original", "3"}, millis -> {}));
        assertThrows(IllegalStateException.class, () -> TelephonyBridge.verifyDisplayName("Original", 1, 1,
                () -> new String[]{"Other", "1"}, millis -> {}));
    }

    @Test
    public void displayNameReadbackMayLagTheSetter() throws Exception {
        int[] reads = {0};
        TelephonyBridge.verifyDisplayName("New", 3, 1,
                () -> ++reads[0] < 2 ? null : new String[]{"New", "3"}, millis -> {});
        assertEquals(2, reads[0]);
    }

    @Test
    public void waitsForActualOperatorReadback() throws Exception {
        int[] reads = {0};
        long[] elapsed = {0};
        TelephonyBridge.verifyRestoredOperator("46001",
                () -> ++reads[0] < 3 ? "23430" : "46001", millis -> elapsed[0] += millis);
        assertEquals(3, reads[0]);
        assertEquals(400, elapsed[0]);
    }

    @Test
    public void staleOperatorCannotCountAsRestoreSuccess() throws Exception {
        long[] elapsed = {0};
        assertThrows(IllegalStateException.class, () ->
                TelephonyBridge.verifyRestoredOperator("46001", () -> "23430",
                        millis -> elapsed[0] += millis));
        assertEquals(2000, elapsed[0]);
    }

    @Test
    public void missingSnapshotCannotBeVerifiedAgainstMissingReadback() {
        assertThrows(IllegalArgumentException.class, () ->
                TelephonyBridge.verifyRestoredOperator(null, () -> null, millis -> {}));
    }

    @Test
    public void unreadableIdentityPreservesFailure() {
        assertThrows(SecurityException.class, () ->
                TelephonyBridge.verifyRestoredOperator("46001", () -> {
                    throw new SecurityException("denied");
                }, millis -> {}));
    }
}
