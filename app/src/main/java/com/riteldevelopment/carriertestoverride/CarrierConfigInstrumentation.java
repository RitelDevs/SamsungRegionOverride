package com.riteldevelopment.carriertestoverride;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Instrumentation;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.SystemClock;
import android.content.pm.PackageManager;
import android.os.PersistableBundle;
import android.telephony.CarrierConfigManager;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.util.Log;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Short-lived instrumentation started by the shell-UID Shizuku UserService.
 *
 * <p>Samsung rejects CarrierConfig overrides made directly by the shell UID on recent firmware.
 * Instrumentation lets the app process temporarily adopt the shell phone-state permissions while
 * preserving the app's package identity expected by Samsung's service implementation.</p>
 */
public final class CarrierConfigInstrumentation extends Instrumentation {
    private static final String TAG = "CarrierConfigInstrumentation";
    static final String ARG_ACTION = "action";
    static final String ARG_SUB_ID = "sub_id";
    static final String ARG_COUNTRY_ISO = "country_iso";
    static final String ARG_CARRIER_NAME = "carrier_name";
    static final String ARG_OVERRIDE_NAME = "override_name";

    static final String ACTION_APPLY_TRANSIENT = "apply_transient";
    static final String ACTION_CLEAR_TRANSIENT = "clear_transient";
    static final String ACTION_CLEAR_ALL = "clear_all";

    static final String RESULT_TOKEN = "sro_result_token";
    static final String RESULT_ACTION = "sro_result_action";
    static final String RESULT_ATTEMPTED = "sro_write_attempted";
    static final String RESULT_MESSAGE_BASE64 = "sro_message_b64";
    static final String RESULT_ERROR_BASE64 = "sro_error_b64";

    /** Bounds the reload wait so a device that never broadcasts still finishes the operation. */
    private static final long SETTLE_CEILING_MILLIS = 6000L;

    private static final String KEY_COUNTRY_ISO = "sim_country_iso_override_string";
    private static final String KEY_OVERRIDE_NAME = "carrier_name_override_bool";
    private static final String KEY_CARRIER_NAME = "carrier_name_string";

    // A fresh receipt lets readback distinguish two writes of the same country. CarrierConfig
    // merges transient bundles, so clearing the bundle must also remove this receipt.
    private static final String KEY_RECEIPT = BuildConfig.APPLICATION_ID + ".country_receipt_string";
    private Bundle arguments;
    private String token;
    private boolean writeAttempted;

    @Override
    public void onCreate(Bundle arguments) {
        this.arguments = arguments == null ? Bundle.EMPTY : new Bundle(arguments);
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        int resultCode = Activity.RESULT_CANCELED;
        String action = arguments.getString(ARG_ACTION, "");
        token = arguments.getString(PermissionHandshake.ARG_TOKEN, "");
        result.putString(RESULT_TOKEN, token);
        result.putString(RESULT_ACTION, action);
        String stage = "reserve host";
        boolean entered = false;
        try {
            InstrumentationHostService.enter(token);
            entered = true;
            stage = "delegate permissions";
            requestShellPermissions();
            stage = action;
            int subId = intArgument(arguments.get(ARG_SUB_ID), -1);
            if (subId < 0) throw new IllegalArgumentException("Invalid subscription");
            CarrierConfigManager manager = getTargetContext().getSystemService(CarrierConfigManager.class);
            if (manager == null) throw new IllegalStateException("CarrierConfigManager is unavailable");
            boolean persistent = ACTION_CLEAR_ALL.equals(action);
            if (!supportsOverride(persistent)) throw new UnsupportedOperationException("CarrierConfig method unavailable");
            if (ACTION_APPLY_TRANSIENT.equals(action)) {
                PersistableBundle values = buildOverrideBundle(arguments);
                writeAndAwaitReload(manager, subId, values, false, values.getString(KEY_COUNTRY_ISO));
                result.putString("message", "App country: verified the transient CarrierConfig override"
                        + "\nsubId=" + subId + ", ISO=" + values.getString(KEY_COUNTRY_ISO)
                        + (values.getBoolean(KEY_OVERRIDE_NAME)
                        ? ", displayName=" + values.getString(KEY_CARRIER_NAME) : ""));
            } else if (ACTION_CLEAR_TRANSIENT.equals(action) || persistent) {
                String iso = arguments.getString(ARG_COUNTRY_ISO, "").trim().toLowerCase(Locale.ROOT);
                if (!iso.matches("[a-z]{2}")) iso = null;
                PersistableBundle before = readConfig(manager, subId);
                if (iso != null || before.getString(KEY_RECEIPT) == null) {
                    // Old sessions have no receipt. Verify a transient receipt first so its later
                    // disappearance proves a clear occurred even when the original ISO is unknown.
                    PersistableBundle warm = new PersistableBundle();
                    if (iso != null) {
                        warm.putString(KEY_COUNTRY_ISO, iso);
                        warm.putBoolean(KEY_OVERRIDE_NAME, false);
                    }
                    writeAndAwaitReload(manager, subId, warm, false, iso);
                }
                writeAndAwaitReload(manager, subId, null, persistent, iso);
                result.putString("message", persistent
                        ? "Persistent and transient clear submitted; effective transient removal verified"
                        : "App country: verified removal of the transient CarrierConfig override"
                          + (iso == null ? "\nOriginal SIM country was unavailable"
                            : "\nVerified restored SIM country: " + iso));
            } else {
                throw new IllegalArgumentException("Unknown Country action");
            }
            resultCode = Activity.RESULT_OK;
        } catch (Throwable throwable) {
            if (throwable instanceof InterruptedException) Thread.currentThread().interrupt();
            result.putString("error", describeFailure(stage, throwable));
            Log.e(TAG, "CarrierConfig failed at " + stage, throwable);
        } finally {
            result.putString(RESULT_ATTEMPTED, Boolean.toString(writeAttempted));
            encodeResultForCommandHost(result);
            // Never create a UiAutomation client: permission delegation does not need accessibility.
            // Android 15+ AMS removes this instrumentation's delegated identity during normal
            // finish. The shell host checks for existing delegates before starting on older OSes.
            Log.i(TAG, "Finishing CarrierConfig instrumentation with code=" + resultCode);
            finish(resultCode, result);
            if (entered) InstrumentationHostService.finished(token);
        }
    }

    private void requestShellPermissions() throws InterruptedException {
        String token = arguments.getString(PermissionHandshake.ARG_TOKEN, "");
        if (!token.matches("[a-zA-Z0-9-]{32,64}")) {
            throw new IllegalArgumentException("Missing or invalid shell permission handshake token");
        }
        Bundle request = new Bundle();
        request.putString(PermissionHandshake.STATUS_KEY, token + ":" + android.os.Process.myUid());
        Log.i(TAG, "Requesting delegated phone permissions from the shell host");
        sendStatus(0, request);
        Context context = getTargetContext();
        PermissionHandshake.awaitPermissions(
                () -> InstrumentationHostService.permissionsReady(token)
                        && context.checkSelfPermission(Manifest.permission.MODIFY_PHONE_STATE)
                        == PackageManager.PERMISSION_GRANTED
                        && context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                        == PackageManager.PERMISSION_GRANTED,
                SystemClock::uptimeMillis, Thread::sleep);
        Log.i(TAG, "Delegated phone permissions confirmed");
    }

    static String describeFailure(String stage, Throwable failure) {
        return stage + ": " + failure.getClass().getName()
                + (failure.getMessage() == null ? "" : ": " + failure.getMessage());
    }

    static void requireReloadConfirmed(boolean observed, String operation) {
        if (!observed) {
            throw new IllegalStateException(operation + " was submitted, but its carrier config reload"
                    + " was not confirmed; keep the saved recovery state and retry Restore");
        }
    }

    static boolean isReloadConfirmation(boolean initialSticky, boolean unlockReplay, int changedSubId, int targetSubId) {
        return !initialSticky && !unlockReplay && changedSubId == targetSubId;
    }

    private static void encodeResultForCommandHost(Bundle result) {
        encodeResultValue(result, "message", RESULT_MESSAGE_BASE64);
        encodeResultValue(result, "error", RESULT_ERROR_BASE64);
    }

    private static void encodeResultValue(Bundle result, String sourceKey, String encodedKey) {
        String value = result.getString(sourceKey);
        if (value == null) {
            return;
        }
        result.putString(encodedKey, Base64.getEncoder().encodeToString(
                value.getBytes(StandardCharsets.UTF_8)));
        // am prints Bundle strings verbatim. Keeping the raw copy lets an embedded newline in a
        // carrier name or exception forge protocol lines, and needlessly doubles bounded output.
        result.remove(sourceKey);
    }

    private static PersistableBundle buildOverrideBundle(Bundle arguments) {
        String iso = arguments.getString(ARG_COUNTRY_ISO, "")
                .trim().toLowerCase(Locale.ROOT);
        if (!iso.matches("[a-z]{2}")) {
            throw new IllegalArgumentException("Country ISO must be two letters");
        }
        PersistableBundle values = new PersistableBundle();
        values.putString(KEY_COUNTRY_ISO, iso);
        if (booleanArgument(arguments.get(ARG_OVERRIDE_NAME), true)) {
            String carrierName = arguments.getString(ARG_CARRIER_NAME, "").trim();
            if (carrierName.isEmpty()) {
                throw new IllegalArgumentException(
                        "Carrier name must not be empty when overriding the display name");
            }
            values.putBoolean(KEY_OVERRIDE_NAME, true);
            values.putString(KEY_CARRIER_NAME, carrierName);
        } else {
            // Written explicitly rather than left out. CarrierConfigLoader *merges* a non-null override
            // bundle into whatever is already in place — only a null bundle resets it — so omitting the
            // key does not switch a previous apply's name override off. It silently keeps it, while this
            // run's success message, built from the local bundle, reports no display name at all.
            values.putBoolean(KEY_OVERRIDE_NAME, false);
        }
        return values;
    }

    static int intArgument(Object value, int fallback) {
        if (value instanceof Integer) {
            return (Integer) value;
        }
        if (value instanceof String) {
            try {
                return Integer.parseInt((String) value);
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    static boolean booleanArgument(Object value, boolean fallback) {
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof String) {
            String normalized = ((String) value).trim();
            if ("true".equalsIgnoreCase(normalized)) {
                return true;
            }
            if ("false".equalsIgnoreCase(normalized)) {
                return false;
            }
        }
        return fallback;
    }

    // READ_PHONE_STATE is delegated for this instrumentation run only. The runtime check below
    // verifies it before each read. Manifest-based lint cannot model this temporary grant.
    @SuppressLint("MissingPermission")
    @SuppressWarnings("deprecation")
    private PersistableBundle readConfig(CarrierConfigManager manager, int subId) {
        if (getTargetContext().checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("Delegated phone-state access ended before Country readback");
        }
        PersistableBundle config = manager.getConfigForSubId(subId);
        if (config == null || !config.containsKey(KEY_OVERRIDE_NAME)
                || !CarrierConfigManager.isConfigForIdentifiedCarrier(config)) {
            throw new IllegalStateException("Active carrier configuration could not be read");
        }
        return config;
    }

    static boolean matchesReadback(String expectedReceipt, String actualReceipt,
            String expectedIso, String effectiveIso, String reportedIso,
            Boolean expectedNameOverride, boolean actualNameOverride,
            String expectedName, String actualName) {
        boolean clearedIsoOverride = expectedReceipt == null && (effectiveIso == null || effectiveIso.isEmpty());
        return java.util.Objects.equals(expectedReceipt, actualReceipt)
                && (expectedIso == null || expectedIso.equalsIgnoreCase(reportedIso))
                && (expectedIso == null || clearedIsoOverride || expectedIso.equalsIgnoreCase(effectiveIso))
                && (expectedNameOverride == null || expectedNameOverride == actualNameOverride)
                && (expectedName == null || expectedName.equals(actualName));
    }

    private void writeAndAwaitReload(CarrierConfigManager manager, int subId,
            PersistableBundle values, boolean persistent, String expectedIso) throws Exception {
        CountDownLatch changed = new CountDownLatch(1);
        AtomicBoolean armed = new AtomicBoolean();
        String receipt = values == null ? null : UUID.randomUUID().toString();
        if (values != null) values.putString(KEY_RECEIPT, receipt);
        Context context = getTargetContext();
        TelephonyManager tm = context.getSystemService(TelephonyManager.class);
        if (tm == null) throw new IllegalStateException("TelephonyManager is unavailable");
        TelephonyManager subscription = tm.createForSubscriptionId(subId);
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                int id = intent.getIntExtra(CarrierConfigManager.EXTRA_SUBSCRIPTION_INDEX,
                        SubscriptionManager.INVALID_SUBSCRIPTION_ID);
                if (armed.get() && isReloadConfirmation(isInitialStickyBroadcast(),
                        intent.getBooleanExtra(CarrierConfigManager.EXTRA_REBROADCAST_ON_UNLOCK, false), id, subId)) {
                    changed.countDown();
                }
            }
        };
        context.registerReceiver(receiver, new IntentFilter(CarrierConfigManager.ACTION_CARRIER_CONFIG_CHANGED));
        try {
            readConfig(manager, subId);
            InstrumentationHostService.checkWrite(token, subId);
            armed.set(true);
            writeAttempted = true;
            invokeOverride(manager, subId, values, persistent);
            long deadline = SystemClock.elapsedRealtime() + SETTLE_CEILING_MILLIS;
            requireReloadConfirmed(changed.await(SETTLE_CEILING_MILLIS, TimeUnit.MILLISECONDS), "App country");
            do {
                PersistableBundle config = readConfig(manager, subId);
                Boolean checkSwitch = values != null && values.containsKey(KEY_OVERRIDE_NAME)
                        ? values.getBoolean(KEY_OVERRIDE_NAME) : null;
                if (matchesReadback(receipt, config.getString(KEY_RECEIPT), expectedIso,
                        config.getString(KEY_COUNTRY_ISO), subscription.getSimCountryIso(), checkSwitch,
                        config.getBoolean(KEY_OVERRIDE_NAME), values == null ? null : values.getString(KEY_CARRIER_NAME),
                        config.getString(KEY_CARRIER_NAME))) {
                    InstrumentationHostService.checkWrite(token, subId);
                    return;
                }
                if (SystemClock.elapsedRealtime() >= deadline) break;
                Thread.sleep(100L);
            } while (true);
            throw new IllegalStateException("Country write could not be verified for the selected SIM");
        } finally {
            context.unregisterReceiver(receiver);
        }
    }

    static boolean supportsOverride(boolean persistent) {
        try {
            Method method = findOverrideMethod();
            return !persistent || method.getParameterCount() == 3;
        } catch (ReflectiveOperationException | SecurityException failure) {
            return false;
        }
    }

    private static void invokeOverride(CarrierConfigManager manager, int subId,
            PersistableBundle values, boolean persistent) throws Exception {
        Method method = findOverrideMethod();
        try {
            if (method.getParameterCount() == 3) {
                method.invoke(manager, subId, values, persistent);
            } else {
                if (persistent) {
                    throw new UnsupportedOperationException(
                            "This Android version has no persistent override API");
                }
                method.invoke(manager, subId, values);
            }
        } catch (InvocationTargetException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            throw new RuntimeException(cause);
        }
    }

    // Resolve only what the current host can access under its normal platform API policy.
    @SuppressLint("BlockedPrivateApi")
    private static Method findOverrideMethod() throws NoSuchMethodException {
        try {
            return CarrierConfigManager.class.getDeclaredMethod(
                    "overrideConfig", int.class, PersistableBundle.class, boolean.class);
        } catch (NoSuchMethodException ignored) {
            return CarrierConfigManager.class.getDeclaredMethod(
                    "overrideConfig", int.class, PersistableBundle.class);
        }
    }

}
