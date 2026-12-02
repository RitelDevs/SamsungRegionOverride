package com.riteldevelopment.carriertestoverride;

import android.os.RemoteException;

/** Lives in the instrumentation process, independently of the UI, UserService and am waiter. */
final class CountryRunReservation {
    // A shell client can die between reserving the host and starting am. An expired token can
    // never enter this host, even if its old command starts after a replacement reservation.
    static final long START_WINDOW_MILLIS = 30_000L;

    interface FingerprintReader {
        String read(int subId) throws RemoteException;
    }

    private String token;
    private long reservedAt;
    private boolean entered;
    private boolean delegated;
    private FingerprintReader reader;
    private int subId;
    private String expectedFingerprint;

    synchronized void reserve(String newToken, int targetSubId, String fingerprint,
            FingerprintReader newReader, long now) {
        if (newToken == null || !newToken.matches("[a-zA-Z0-9-]{32,64}") || newReader == null
                || targetSubId < 0 || fingerprint == null || fingerprint.trim().isEmpty()) {
            throw new IllegalArgumentException("Invalid Country instrumentation reservation");
        }
        if (token != null && (entered || now - reservedAt < START_WINDOW_MILLIS)) {
            throw new IllegalStateException("A previous Country operation has not finished");
        }
        token = newToken;
        reservedAt = now;
        entered = false;
        delegated = false;
        reader = newReader;
        subId = targetSubId;
        expectedFingerprint = fingerprint;
    }

    synchronized void enter(String candidate, long now) {
        if (token == null || !token.equals(candidate) || entered || now - reservedAt >= START_WINDOW_MILLIS) {
            throw new IllegalStateException("The Country instrumentation reservation is no longer valid");
        }
        entered = true;
    }

    void checkWrite(String candidate, int targetSubId) throws RemoteException {
        FingerprintReader activeReader;
        String expected;
        synchronized (this) {
            if (!entered || !token.equals(candidate) || targetSubId != subId) {
                throw new IllegalStateException("Country write has no active reservation");
            }
            activeReader = reader;
            expected = expectedFingerprint;
        }
        if (!expected.equals(activeReader.read(targetSubId))) {
            throw new IllegalStateException("Physical SIM identity changed or could not be verified");
        }
    }

    // The am process timing out or dying does not end the remote work. Its caller can only
    // relinquish a reservation that instrumentation has not entered yet.
    synchronized boolean isEntered(String candidate) {
        return entered && token.equals(candidate);
    }

    synchronized void confirmDelegation(String candidate) {
        if (!isEntered(candidate)) throw new IllegalStateException("Country operation has ended");
        delegated = true;
    }

    synchronized boolean permissionsReady(String candidate) {
        return isEntered(candidate) && delegated;
    }

    synchronized void release(String candidate) {
        if (!entered && token != null && token.equals(candidate)) clear();
    }

    synchronized void finished(String candidate) {
        if (entered && token.equals(candidate)) clear();
    }

    private void clear() {
        entered = false;
        delegated = false;
        token = null;
        reader = null;
        expectedFingerprint = null;
    }
}
