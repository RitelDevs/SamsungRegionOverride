package com.riteldevelopment.carriertestoverride;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class CountryRunReservationTest {
    private static final String FIRST = "b7dac1fc-9c58-4245-a0a5-feb248013bab";
    private static final String SECOND = "00f1bf00-0ed4-448c-8f29-61ffb99d08ad";
    private final CountryRunReservation runs = new CountryRunReservation();
    private final AtomicReference<String> fingerprint = new AtomicReference<>("card-A");

    private void reserve(String token, long time) {
        runs.reserve(token, 3, "card-A", subId -> fingerprint.get(), time);
    }

    @Test public void timeoutAndLateClientReleaseDoNotAdmitAnotherRunUntilFinish() throws Exception {
        reserve(FIRST, 0L);
        runs.enter(FIRST, 1L);
        runs.release(FIRST);
        long retry = CountryRunReservation.START_WINDOW_MILLIS * 2;
        assertThrows(IllegalStateException.class, () -> reserve(SECOND, retry));
        runs.finished(SECOND);
        runs.checkWrite(FIRST, 3);
        runs.finished(FIRST);
        reserve(SECOND, retry);
        runs.enter(SECOND, retry);
        runs.release(FIRST);
        runs.finished(FIRST);
        runs.checkWrite(SECOND, 3);
    }

    @Test public void abandonedStartExpiresAndItsDelayedCommandCannotEnter() {
        reserve(FIRST, 0L);
        long expiry = CountryRunReservation.START_WINDOW_MILLIS;
        assertThrows(IllegalStateException.class, () -> reserve(SECOND, expiry - 1));
        assertThrows(IllegalStateException.class, () -> runs.enter(FIRST, expiry));
        reserve(SECOND, expiry);
        assertThrows(IllegalStateException.class, () -> runs.enter(FIRST, expiry));
        runs.enter(SECOND, expiry);
    }

    @Test public void failureBeforeLaunchAllowsImmediateRetryAndRejectsOldCommand() {
        reserve(FIRST, 0L);
        runs.release(FIRST);
        reserve(SECOND, 1L);
        assertThrows(IllegalStateException.class, () -> runs.enter(FIRST, 2L));
        runs.enter(SECOND, 2L);
    }

    @Test public void eachWriteChecksSubscriptionAndCurrentCard() throws Exception {
        reserve(FIRST, 0L);
        assertThrows(IllegalStateException.class, () -> runs.checkWrite(FIRST, 3));
        runs.enter(FIRST, 1L);
        runs.checkWrite(FIRST, 3);
        assertThrows(IllegalStateException.class, () -> runs.checkWrite(FIRST, 2));
        assertThrows(IllegalStateException.class, () -> runs.checkWrite(SECOND, 3));
        fingerprint.set("card-B");
        assertThrows(IllegalStateException.class, () -> runs.checkWrite(FIRST, 3));
        fingerprint.set(null);
        assertThrows(IllegalStateException.class, () -> runs.checkWrite(FIRST, 3));
    }

    @Test public void permissionAcknowledgementMustBelongToTheEnteredRun() {
        reserve(FIRST, 0L);
        assertFalse(runs.isEntered(FIRST));
        runs.enter(FIRST, 1L);
        assertTrue(runs.isEntered(FIRST));
        assertFalse(runs.permissionsReady(FIRST));
        assertThrows(IllegalStateException.class, () -> runs.confirmDelegation(SECOND));
        runs.confirmDelegation(FIRST);
        assertTrue(runs.permissionsReady(FIRST));
        runs.finished(FIRST);
        assertFalse(runs.isEntered(FIRST));
        reserve(SECOND, 2L);
        runs.enter(SECOND, 3L);
        assertFalse(runs.permissionsReady(SECOND));
    }

    @Test public void newHostRejectsCommandReservedBeforeItsProcessDied() {
        reserve(FIRST, 0L);
        CountryRunReservation replacement = new CountryRunReservation();
        assertThrows(IllegalStateException.class, () -> replacement.enter(FIRST, 1L));
    }
}
