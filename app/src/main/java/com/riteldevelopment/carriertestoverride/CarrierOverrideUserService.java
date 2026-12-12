package com.riteldevelopment.carriertestoverride;

import android.content.Context;
import android.os.Binder;
import android.util.Log;

import com.riteldevelopment.carriertestoverride.OperationReport.Ims;
import com.riteldevelopment.carriertestoverride.OperationReport.Layer;

public final class CarrierOverrideUserService extends ICarrierOverrideService.Stub {
    private static final String TAG = "CarrierOverrideService";

    /*
     * Per-layer failure labels.
     *
     * These labels occur only in human-readable details. OperationReport carries the independent
     * machine status, including a requested layer skipped before any mutation.
     */
    public static final String SIM_LAYER_APPLY_FAILED = "SIM identity layer failed";
    public static final String SIM_LAYER_RESTORE_FAILED = "SIM identity layer restore failed";
    public static final String COUNTRY_LAYER_APPLY_FAILED = "App country layer failed";
    public static final String COUNTRY_LAYER_RESTORE_FAILED = "App country layer restore failed";

    public CarrierOverrideUserService() {
        Log.i(TAG, "created without Context");
    }

    public CarrierOverrideUserService(Context context) {
        Log.i(TAG, "created with Context for " + context.getPackageName());
    }

    @Override
    public void destroy() {
        Log.i(TAG, "destroy");
        System.exit(0);
    }

    @Override
    public String inspectRuntime() {
        StringBuilder result = new StringBuilder();
        try {
            result.append(TelephonyBridge.inspectRuntime());
        } catch (Throwable throwable) {
            result.append("SIM identity probe unavailable: ")
                    .append(throwable.getClass().getSimpleName())
                    .append(throwable.getMessage() == null ? "" : ": " + throwable.getMessage());
        }
        // Do not probe CarrierConfig here. Its probe is itself an instrumentation run, and the real
        // Country operation starts another one immediately afterwards. Android 17 Beta can receive
        // that second start before AMS has detached the first run, crashing system_server's
        // startInstrumentation path and leaving UiAutomation half-connected. The actual Country call
        // remains the authoritative capability check and reports its own failure in the operation.
        return result.toString();
    }

    /**
     * Reads the subscription display name and its source, for the caller to keep until restore.
     *
     * <p>Returns null rather than throwing when the platform will not give it up: a name that cannot be
     * read is a name that will not be restored, and that is a documented cosmetic shortfall — not a
     * reason to fail an apply that is otherwise fine.</p>
     */
    @Override
    public String[] readDisplayName(int subId) {
        try {
            return TelephonyBridge.readDisplayName(subId);
        } catch (Throwable throwable) {
            Log.w(TAG, "Reading the subscription display name failed", throwable);
            return null;
        }
    }

    @Override
    public String readSimFingerprint(int subId) {
        try {
            return TelephonyBridge.readSimFingerprint(subId);
        } catch (Throwable throwable) {
            Log.w(TAG, "Reading the SIM fingerprint failed", throwable);
            return null;
        }
    }

    // Older clients have neither a session token nor a physical-card binding. Keep their transaction
    // numbers stable and fail before mutation so their saved recovery records remain usable on upgrade.
    private static final String UPGRADE_REQUIRED =
            "ERROR: Update the app and reconnect the service before changing SIM state";

    @Override
    public String applyRegionOverride(int subId, String mccMnc, String imsi,
            String carrierName, String countryIso, boolean sim, boolean country, boolean name) {
        return UPGRADE_REQUIRED;
    }

    @Override
    public String restoreTransient(int subId, String mccMnc, String spn, String iso,
            String name, int source, boolean networkWasLive, boolean sim, boolean country) {
        return UPGRADE_REQUIRED;
    }

    @Override
    public String clearAllCarrierConfigOverrides(int subId) { return UPGRADE_REQUIRED; }

    @Override
    public synchronized void setInstrumentationHost(IInstrumentationHost host) {
        CarrierConfigBridge.setHost(host, this);
    }

    @Override
    public synchronized String checkCountryAvailable(boolean persistent) {
        try {
            CarrierConfigBridge.requireCountryAvailable(persistent);
            return "";
        } catch (Exception unavailable) {
            return describe(unavailable);
        }
    }

    @Override
    public synchronized String acquireSession(int subId, String fingerprint, String token) {
        try {
            TelephonyBridge.requireFingerprint(subId, fingerprint);
            DeviceSessionLease.acquire(Binder.getCallingUid(), fingerprint, subId, token);
            return "";
        } catch (Exception failure) {
            return describe(failure);
        }
    }

    @Override
    public synchronized String releaseSession(int subId, String fingerprint, String token) {
        try {
            // The verified owner can release its exact lease after a card was physically removed.
            DeviceSessionLease.release(Binder.getCallingUid(), fingerprint, subId, token);
            return "";
        } catch (Exception failure) {
            return describe(failure);
        }
    }

    @Override
    public synchronized String[] applyVerified(int subId, String fingerprint, String token,
            String mccMnc, String imsi, String carrierName, String countryIso, boolean sim,
            boolean country, boolean overrideName) {
        return owned("APPLY", subId, fingerprint, token, sim, country, false, result -> {
            Boolean before = readImsState(subId);
            applyLayers(result,
                    () -> TelephonyBridge.applySimOverride(subId, mccMnc, imsi, carrierName, fingerprint),
                    () -> CarrierConfigBridge.applyTransient(subId, countryIso, carrierName, overrideName, fingerprint));
            if (result.anySuccess()) {
                result.observe(observeApply(new PlatformImsProbe(subId, fingerprint), before));
            }
        });
    }

    @Override
    public synchronized String[] restoreVerified(int subId, String fingerprint, String token,
            String mccMnc, String spn, String iso, String name, int source,
            boolean networkWasLive, boolean sim, boolean country, boolean restoreName) {
        return owned("RESTORE", subId, fingerprint, token, sim, country, restoreName, result -> {
            restoreLayers(result, networkWasLive,
                    () -> TelephonyBridge.restoreOriginal(subId, mccMnc, spn, fingerprint),
                    () -> CarrierConfigBridge.clearTransient(subId, iso, fingerprint));
            restoreDisplayName(result, restoreName, name, source,
                    () -> TelephonyBridge.restoreDisplayName(subId, name, source, fingerprint));
            if (result.anySuccess() && canRecoverIms(networkWasLive, sim, result.sim == Layer.SUCCESS)) {
                finishRecovery(result, new PlatformImsProbe(subId, fingerprint), restoreName, name, source,
                        () -> TelephonyBridge.readVerifiedDisplayName(subId, fingerprint));
            }
        });
    }

    @Override
    public synchronized String[] clearAllVerified(int subId, String fingerprint, String token) {
        return owned("CLEAR_ALL", subId, fingerprint, token, false, true, false, result ->
                result.country = result.runLayer("Clearing CarrierConfig overrides failed",
                        () -> CarrierConfigBridge.clearAll(subId, fingerprint)));
    }

    private interface Mutation { void run(Result result) throws Exception; }
    interface LayerCall { String run() throws Exception; }

    private String[] owned(String kind, int subId, String fingerprint, String token,
            boolean sim, boolean country, boolean needsName, Mutation mutation) {
        Result result = new Result(kind, subId, sim, country);
        result.nameConfirmed = !needsName;
        try {
            DeviceSessionLease.withOwner(Binder.getCallingUid(), fingerprint, subId, token, () -> {
                TelephonyBridge.requireFingerprint(subId, fingerprint);
                mutation.run(result);
                return null;
            });
        } catch (Exception failure) {
            result.append("ERROR: " + describe(failure));
        }
        return result.report().encode();
    }

    static void applyLayers(Result result, LayerCall simCall, LayerCall countryCall) {
        if (result.country != Layer.NOT_REQUESTED) {
            result.country = result.runLayer(COUNTRY_LAYER_APPLY_FAILED, countryCall);
        }
        if (result.sim == Layer.NOT_REQUESTED) return;
        if (result.country == Layer.SUCCESS || result.country == Layer.NOT_REQUESTED) {
            result.sim = result.runLayer(SIM_LAYER_APPLY_FAILED, simCall);
        } else {
            result.append("SIM operator skipped because the Country reload did not complete.");
        }
    }

    static void restoreLayers(Result result, boolean networkWasLive, LayerCall simCall, LayerCall countryCall) {
        if (result.sim != Layer.NOT_REQUESTED) {
            result.sim = result.runLayer(SIM_LAYER_RESTORE_FAILED, simCall);
        }
        if (result.country == Layer.NOT_REQUESTED) return;
        if (canRecoverIms(networkWasLive, result.sim != Layer.NOT_REQUESTED, result.sim == Layer.SUCCESS)) {
            result.country = result.runLayer(COUNTRY_LAYER_RESTORE_FAILED, countryCall);
        } else {
            result.append("Country reload skipped because the real Network identity is unconfirmed.");
        }
    }

    static void restoreDisplayName(Result result, boolean required, String name, int source,
            LayerCall writeName) {
        if (!required) return;
        result.nameConfirmed = false;
        if (result.sim != Layer.SUCCESS && result.sim != Layer.NOT_REQUESTED) return;
        if (result.country != Layer.SUCCESS && result.country != Layer.NOT_REQUESTED) return;
        if (name == null || name.trim().isEmpty() || source < 0) {
            result.append("Display name: the original name/source was unavailable. Check this SIM’s label in Settings.");
            return;
        }
        result.nameConfirmed = result.runLayer("Display name restore failed", writeName) == Layer.SUCCESS;
    }

    static void finishRecovery(Result result, ImsRecoveryProbe probe, boolean restoreName,
            String name, int source, TelephonyBridge.DisplayNameReader readName) {
        result.observe(observeRecovery(probe));
        if (!restoreName || !result.nameConfirmed) return;
        try {
            result.nameConfirmed = TelephonyBridge.matchesDisplayName(name, source, readName.read());
            if (!result.nameConfirmed) {
                result.append("Display name: the saved name and source no longer match after the observation. Retry Restore.");
            }
        } catch (Exception unavailable) {
            result.nameConfirmed = false;
            result.append("Display name: final verification failed. " + describe(unavailable));
        }
    }

    static boolean canRecoverIms(boolean networkWasLive, boolean restoreWasRequested, boolean restoreSucceeded) {
        return restoreWasRequested ? restoreSucceeded : !networkWasLive;
    }

    static final class Result {
        final String kind;
        final int subId;
        final StringBuilder detail = new StringBuilder();
        Layer sim;
        Layer country;
        Ims ims = Ims.NOT_CHECKED;
        boolean nameConfirmed = true;

        Result(String kind, int subId, boolean sim, boolean country) {
            this.kind = kind;
            this.subId = subId;
            this.sim = sim ? Layer.SKIPPED : Layer.NOT_REQUESTED;
            this.country = country ? Layer.SKIPPED : Layer.NOT_REQUESTED;
        }

        boolean anySuccess() { return sim == Layer.SUCCESS || country == Layer.SUCCESS; }
        void append(String message) { appendSection(detail, message); }
        void observe(Observation observation) {
            ims = observation.ims;
            append(observation.message);
        }

        Layer runLayer(String label, LayerCall call) {
            try {
                append(call.run());
                return Layer.SUCCESS;
            } catch (Exception failure) {
                append("ERROR: " + label + "\n" + describe(failure));
                return failure instanceof OperationReport.BeforeWriteException ? Layer.SKIPPED : Layer.UNCERTAIN;
            }
        }

        OperationReport report() {
            return new OperationReport(kind, subId, sim, country, ims, nameConfirmed, detail.toString());
        }
    }

    private static String describe(Throwable error) {
        return error.getClass().getSimpleName() + (error.getMessage() == null ? "" : ": " + error.getMessage());
    }

    public static final String VOICE_STOPPED = "IMS state: UNREGISTERED";
    public static final String IMS_RECOVERY_UNCONFIRMED = "IMS recovery: UNCONFIRMED";
    public static final String VOICE_CALLS_UNVERIFIED = "Voice calls: NOT_TESTED";

    private static Boolean readImsState(int subId) {
        try {
            return TelephonyBridge.isImsRegistered(subId);
        } catch (Exception unavailable) {
            return null;
        }
    }

    @Override
    public synchronized String refreshTargetApps(String[] packages, int wipeMode, boolean relaunch) {
        try {
            // Binder caller is the app's Android profile; foreground user may be a different profile.
            int userId = android.os.Binder.getCallingUid() / 100000;
            return TargetApps.refresh(packages, wipeMode, relaunch, userId);
        } catch (Throwable throwable) {
            return failure("Refreshing target apps failed", throwable);
        }
    }

    interface ImsRecoveryProbe {
        boolean isRegistered() throws Exception;
        boolean isVoiceAvailable() throws Exception;
        boolean isSelectedCard() throws Exception;
        void pause(long millis) throws InterruptedException;
    }

    private static final class PlatformImsProbe implements ImsRecoveryProbe {
        private final int subId;
        private final String fingerprint;
        PlatformImsProbe(int subId, String fingerprint) {
            this.subId = subId;
            this.fingerprint = fingerprint;
        }
        public boolean isRegistered() throws Exception { return TelephonyBridge.isImsRegistered(subId); }
        public boolean isVoiceAvailable() throws Exception { return TelephonyBridge.isImsVoiceAvailable(subId); }
        public boolean isSelectedCard() throws Exception {
            String observed = TelephonyBridge.readSimFingerprint(subId);
            if (observed == null) throw new IllegalStateException("SIM identity unavailable");
            return fingerprint.equals(observed);
        }
        public void pause(long millis) throws InterruptedException { Thread.sleep(millis); }
    }

    static final class Observation {
        final Ims ims;
        final String message;
        Observation(Ims ims, String message) {
            this.ims = ims;
            this.message = message;
        }
    }

    private static final int APPLY_WATCH_SECONDS = 8;
    private static final int RECOVERY_WATCH_SECONDS = 15;
    private static final int STABLE_RECOVERY_SAMPLES = 3;

    static Observation observeApply(ImsRecoveryProbe probe, Boolean before) {
        boolean readable = false;
        try {
            for (int sample = 0; sample <= APPLY_WATCH_SECONDS; sample++) {
                try {
                    boolean registered = probe.isRegistered();
                    if (!probe.isSelectedCard()) {
                        return new Observation(Ims.UNCONFIRMED, "IMS: the selected SIM changed during the apply observation.");
                    }
                    if (!registered) {
                        String baseline = before == null ? " Its previous state was unavailable."
                                : before ? " It was registered before apply." : " It was already unregistered before apply.";
                        return new Observation(Ims.UNREGISTERED, VOICE_STOPPED + "." + baseline
                                + " End the disguise before attempting recovery.");
                    }
                    readable = true;
                } catch (InterruptedException interrupted) {
                    throw interrupted;
                } catch (Exception unavailable) {
                    readable = false;
                }
                if (sample < APPLY_WATCH_SECONDS) probe.pause(1000);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            readable = false;
        }
        return readable ? new Observation(Ims.REGISTERED, "IMS: registered 8s after apply. A later reconnect can still fail.")
                : new Observation(Ims.UNCONFIRMED, "IMS: state at the end of the apply observation could not be verified.");
    }

    static String observeImsRecovery(ImsRecoveryProbe probe) { return observeRecovery(probe).message; }

    static Observation observeRecovery(ImsRecoveryProbe probe) {
        int stable = 0;
        String failure = "";
        try {
            for (int sample = 0; sample <= RECOVERY_WATCH_SECONDS; sample++) {
                try {
                    boolean healthy = probe.isRegistered() && probe.isVoiceAvailable();
                    if (!probe.isSelectedCard()) {
                        return new Observation(Ims.UNCONFIRMED, IMS_RECOVERY_UNCONFIRMED
                                + ": the selected SIM changed during observation.");
                    }
                    stable = healthy ? stable + 1 : 0;
                } catch (InterruptedException interrupted) {
                    throw interrupted;
                } catch (Exception unreadable) {
                    stable = 0;
                    failure = " A sample was unreadable (" + unreadable.getClass().getSimpleName() + ").";
                }
                if (sample < RECOVERY_WATCH_SECONDS) probe.pause(1000);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Observation(Ims.UNCONFIRMED, IMS_RECOVERY_UNCONFIRMED + ": observation was interrupted." + IMS_MANUAL_RECOVERY);
        }
        if (stable >= STABLE_RECOVERY_SAMPLES) {
            return new Observation(Ims.REGISTERED, "IMS: registration and voice capability stable at the end of observation."
                    + "\n" + VOICE_CALLS_UNVERIFIED + ". Verify an incoming and outgoing call, including two-way audio." + IMS_MANUAL_RECOVERY);
        }
        return new Observation(Ims.UNCONFIRMED, IMS_RECOVERY_UNCONFIRMED
                + ": registration and voice capability were not stable at the end of the observation window."
                + failure + IMS_MANUAL_RECOVERY);
    }

    private static final String IMS_MANUAL_RECOVERY =
            "\nIf this SIM is disabled, enable it in Settings; reboot alone does not re-enable it."
                    + " If it is already enabled but calls or SMS do not work, toggle it off and on"
                    + " in Settings or reboot.";

    private static void appendSection(StringBuilder builder, String value) {
        if (builder.length() > 0) {
            builder.append("\n\n");
        }
        builder.append(value);
    }

    private static String failure(String prefix, Throwable throwable) {
        Log.e(TAG, prefix, throwable);
        String message = throwable.getMessage();
        return "ERROR: " + prefix + "\n" + throwable.getClass().getName()
                + (message == null ? "" : ": " + message);
    }
}
