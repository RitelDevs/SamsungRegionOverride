package com.riteldevelopment.carriertestoverride;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;

/** Keeps the app's default process alive while Samsung AMS attaches instrumentation to it. */
public final class InstrumentationHostService extends Service {
    private static final CountryRunReservation runs = new CountryRunReservation();

    private final IBinder binder = new IInstrumentationHost.Stub() {
        @Override
        public boolean supports(boolean persistent) {
            if (Binder.getCallingUid() != Process.myUid()) requireShellCaller();
            return CarrierConfigBridge.isCountrySupported(Build.VERSION.SDK_INT)
                    && CarrierConfigInstrumentation.supportsOverride(persistent);
        }

        @Override
        public void reserve(String token, int subId, String expectedFingerprint,
                ICarrierOverrideService service) {
            requireShellCaller();
            if (service == null) throw new IllegalArgumentException("Missing SIM identity reader");
            runs.reserve(token, subId, expectedFingerprint, service::readSimFingerprint,
                    SystemClock.elapsedRealtime());
        }

        @Override
        public boolean isEntered(String token) {
            requireShellCaller();
            return runs.isEntered(token);
        }

        @Override
        public void permissionsDelegated(String token) {
            requireShellCaller();
            runs.confirmDelegation(token);
        }

        @Override
        public void release(String token) {
            requireShellCaller();
            runs.release(token);
        }
    };

    private static void requireShellCaller() {
        int uid = Binder.getCallingUid();
        if (uid != 2000 && uid != 0) throw new SecurityException("Expected the privileged UserService");
    }

    static void enter(String token) {
        runs.enter(token, SystemClock.elapsedRealtime());
    }

    static boolean permissionsReady(String token) {
        return runs.permissionsReady(token);
    }

    static void checkWrite(String token, int subId) throws RemoteException {
        runs.checkWrite(token, subId);
    }

    static void finished(String token) {
        runs.finished(token);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }
}
