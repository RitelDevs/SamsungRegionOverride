package com.riteldevelopment.carriertestoverride;

import android.app.Activity;
import android.Manifest;
import android.os.Binder;
import android.os.IBinder;
import android.os.Bundle;
import android.os.Build;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.UUID;
import java.util.Arrays;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;

/** Starts the registered CarrierConfig instrumentation from the shell UserService. */
public final class CarrierConfigBridge {
    private static final String AM_PATH = "/system/bin/am";
    private static final String INSTRUMENTATION_CLASS =
            "com.riteldevelopment.carriertestoverride.CarrierConfigInstrumentation";
    private static final String RESULT_PREFIX = "INSTRUMENTATION_RESULT: ";
    private static final String CODE_PREFIX = "INSTRUMENTATION_CODE: ";
    private static final long TIMEOUT_SECONDS = 25;
    private static final int MAX_OUTPUT_CHARS = 16_384;

    private CarrierConfigBridge() {
    }

    private static IInstrumentationHost host;
    private static ICarrierOverrideService service;

    static synchronized void setHost(IInstrumentationHost hostBinder, ICarrierOverrideService relay) {
        host = hostBinder;
        service = relay;
    }

    public static boolean isCountrySupported(int sdk) {
        return sdk >= Build.VERSION_CODES.S;
    }

    static synchronized void requireCountryAvailable(boolean persistent) throws Exception {
        if (!isCountrySupported(Build.VERSION.SDK_INT)) {
            throw new UnsupportedOperationException("App country requires Android 12 or later");
        }
        if (host == null || service == null || !host.supports(persistent)) {
            throw new UnsupportedOperationException(persistent
                    ? "This host cannot clear persistent CarrierConfig overrides"
                    : "This host cannot apply a transient CarrierConfig override");
        }
        PermissionHandshake.ensureLegacyDelegationAvailable(Build.VERSION.SDK_INT,
                CarrierConfigBridge::readDelegatedPermissions);
    }

    static String applyTransient(int subId, String countryIso, String carrierName,
            boolean overrideCarrierName, String expectedFingerprint) throws Exception {
        requireValidSubId(subId);
        Bundle arguments = new Bundle();
        arguments.putString(CarrierConfigInstrumentation.ARG_ACTION,
                CarrierConfigInstrumentation.ACTION_APPLY_TRANSIENT);
        arguments.putInt(CarrierConfigInstrumentation.ARG_SUB_ID, subId);
        arguments.putString(CarrierConfigInstrumentation.ARG_COUNTRY_ISO, countryIso);
        arguments.putString(CarrierConfigInstrumentation.ARG_CARRIER_NAME, carrierName);
        arguments.putBoolean(CarrierConfigInstrumentation.ARG_OVERRIDE_NAME,
                overrideCarrierName);
        return runInstrumentation(arguments, expectedFingerprint);
    }

    static String clearTransient(int subId, String restoreCountryIso, String expectedFingerprint) throws Exception {
        requireValidSubId(subId);
        Bundle arguments = new Bundle();
        arguments.putString(CarrierConfigInstrumentation.ARG_ACTION,
                CarrierConfigInstrumentation.ACTION_CLEAR_TRANSIENT);
        arguments.putInt(CarrierConfigInstrumentation.ARG_SUB_ID, subId);
        if (restoreCountryIso != null) {
            arguments.putString(CarrierConfigInstrumentation.ARG_COUNTRY_ISO,
                    restoreCountryIso);
        }
        return runInstrumentation(arguments, expectedFingerprint);
    }

    static String clearAll(int subId, String expectedFingerprint) throws Exception {
        requireValidSubId(subId);
        Bundle arguments = new Bundle();
        arguments.putString(CarrierConfigInstrumentation.ARG_ACTION,
                CarrierConfigInstrumentation.ACTION_CLEAR_ALL);
        arguments.putInt(CarrierConfigInstrumentation.ARG_SUB_ID, subId);
        return runInstrumentation(arguments, expectedFingerprint);
    }

    /**
     * Uses Android's command host for instrumentation lifecycle and delegates phone permissions
     * directly from the shell. Its automation Binder remains unconnected, so other automation
     * services retain their accessibility connection.
     *
     * <p>The shell permission delegate requires an active instrumentation with the command host's
     * non-null automation Binder, but does not require that Binder to register an accessibility
     * service. {@code --no-restart} also prevents ActivityManager from force-stopping the separate
     * UI process while starting or finishing this operation.</p>
     */
    private static synchronized String runInstrumentation(Bundle arguments, String expectedFingerprint) throws Exception {
        // Capture on the incoming Binder thread. The output reader has shell identity and the
        // foreground user can change while this operation waits for instrumentation to start.
        final int userId = Binder.getCallingUid() / 100000;
        java.lang.Process process = null;
        PermissionHandshake handshake = null;
        String action = arguments.getString(CarrierConfigInstrumentation.ARG_ACTION);
        String token = UUID.randomUUID().toString();
        boolean reserved = false;
        try {
            requireCountryAvailable(CarrierConfigInstrumentation.ACTION_CLEAR_ALL.equals(action));
            host.reserve(token, arguments.getInt(CarrierConfigInstrumentation.ARG_SUB_ID),
                    expectedFingerprint, service);
            reserved = true;
            Bundle runArguments = new Bundle(arguments);
            runArguments.putString(PermissionHandshake.ARG_TOKEN, token);
            final IInstrumentationHost reservedHost = host;
            handshake = new PermissionHandshake(token,
                    uid -> delegatePermissions(uid, userId, reservedHost, token));
            Map<String, Object> commandArguments = new HashMap<>();
            for (String key : runArguments.keySet()) {
                commandArguments.put(key, runArguments.get(key));
            }
            process = new ProcessBuilder(buildCommand(commandArguments, userId))
                    .redirectErrorStream(true)
                    .start();
            StreamDrain drain = new StreamDrain(process.getInputStream(), handshake);
            Thread reader = new Thread(drain, "carrier-config-instrumentation-output");
            reader.setDaemon(true);
            reader.start();

            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                handshake.close();
                process.destroyForcibly();
                reader.join(TimeUnit.SECONDS.toMillis(1));
                handshake.throwIfFailed();
                throw new IllegalStateException("CarrierConfig instrumentation timed out after "
                        + TIMEOUT_SECONDS + " seconds");
            }
            reader.join(TimeUnit.SECONDS.toMillis(1));
            // Only the matching host result establishes whether a write began. A failure in
            // the output reader alone cannot settle a mutation that might already be in flight.
            String output = drain.text();
            if (resultValue(output, CarrierConfigInstrumentation.RESULT_TOKEN) == null) {
                handshake.throwIfFailed();
            }
            return parseInstrumentationOutput(output, process.exitValue(), token, action);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("CarrierConfig instrumentation was interrupted",
                    interrupted);
        } catch (Exception failure) {
            if (process == null) {
                throw new OperationReport.BeforeWriteException("Country did not start: "
                        + failure.getMessage(), failure);
            }
            throw failure;
        } finally {
            if (reserved) {
                try {
                    host.release(token); // An entered run owns its reservation until finish().
                } catch (Exception ignored) {
                    // A dead host cannot run the instrumentation that held its reservation.
                }
            }
            if (handshake != null) handshake.close();
            if (process != null) {
                process.destroyForcibly();
                try {
                    process.getInputStream().close();
                } catch (java.io.IOException ignored) {
                    // Closing the bounded reader is best effort after process termination.
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> readDelegatedPermissions() throws Exception {
        Object activity = service("activity", "android.app.IActivityManager");
        Method getter = Class.forName("android.app.IActivityManager")
                .getMethod("getDelegatedShellPermissions");
        return (List<String>) invoke(getter, activity);
    }

    private static void delegatePermissions(int uid, int expectedUserId, IInstrumentationHost reservedHost,
            String token) throws Exception {
        Object packages = service("package", "android.content.pm.IPackageManager");
        Method getPackages = Class.forName("android.content.pm.IPackageManager")
                .getMethod("getPackagesForUid", int.class);
        String[] names = (String[]) invoke(getPackages, packages, uid);
        validatePermissionTarget(uid, expectedUserId, names);
        Object activity = service("activity", "android.app.IActivityManager");
        Method delegate = Class.forName("android.app.IActivityManager").getMethod(
                "startDelegateShellPermissionIdentity", int.class, String[].class);
        if (!reservedHost.isEntered(token)) {
            throw new IllegalStateException("Country operation ended before permission delegation");
        }
        invoke(delegate, activity, uid, new String[] {
                Manifest.permission.MODIFY_PHONE_STATE, Manifest.permission.READ_PHONE_STATE});
        reservedHost.permissionsDelegated(token);
        // Android 15+ normal finish revokes only its own delegation; older versions require the
        // pre-start guard above. Never call the global stop API and revoke another tool's identity.
    }

    static void validatePermissionTarget(int uid, int expectedUserId, String[] packages) {
        if (uid < 0 || expectedUserId < 0 || uid / 100000 != expectedUserId
                || packages == null || !Arrays.asList(packages).contains(BuildConfig.APPLICATION_ID)) {
            throw new SecurityException("Permission request UID does not belong to this app in the calling user's profile");
        }
    }

    private static Object service(String name, String interfaceName) throws Exception {
        IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, name);
        if (binder == null) throw new IllegalStateException(name + " service is unavailable");
        return Class.forName(interfaceName + "$Stub").getMethod("asInterface", IBinder.class)
                .invoke(null, binder);
    }

    private static Object invoke(Method method, Object target, Object... arguments) throws Exception {
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw new RuntimeException(cause);
        }
    }

    static List<String> buildCommand(Map<String, ?> arguments, int userId) {
        if (userId < 0) throw new IllegalArgumentException("Invalid instrumentation user: " + userId);
        List<String> command = new ArrayList<>();
        Collections.addAll(command,
                AM_PATH,
                "instrument",
                "-w",
                "-r",
                "--no-restart",
                "--user",
                Integer.toString(userId));

        List<String> keys = new ArrayList<>(arguments.keySet());
        Collections.sort(keys);
        for (String key : keys) {
            Object value = arguments.get(key);
            if (value == null) {
                continue;
            }
            command.add("-e");
            command.add(key);
            command.add(String.valueOf(value));
        }
        command.add(BuildConfig.APPLICATION_ID + "/" + INSTRUMENTATION_CLASS);
        return command;
    }

    static String parseInstrumentationOutput(String output, int exitCode, String token, String action)
            throws OperationReport.BeforeWriteException {
        if (!token.equals(resultValue(output, CarrierConfigInstrumentation.RESULT_TOKEN))
                || !action.equals(resultValue(output, CarrierConfigInstrumentation.RESULT_ACTION))) {
            throw new IllegalStateException("CarrierConfig returned no matching operation result");
        }
        String encodedError = resultValue(output, CarrierConfigInstrumentation.RESULT_ERROR_BASE64);
        if (encodedError != null) {
            String reason = decode(encodedError);
            if ("false".equals(resultValue(output, CarrierConfigInstrumentation.RESULT_ATTEMPTED))) {
                throw new OperationReport.BeforeWriteException(reason);
            }
            throw new IllegalStateException(reason);
        }

        String encodedMessage = resultValue(
                output, CarrierConfigInstrumentation.RESULT_MESSAGE_BASE64);
        Integer resultCode = instrumentationCode(output);
        if (exitCode != 0 || resultCode == null || resultCode != Activity.RESULT_OK
                || encodedMessage == null
                || !"true".equals(resultValue(output, CarrierConfigInstrumentation.RESULT_ATTEMPTED))) {
            throw new IllegalStateException("CarrierConfig instrumentation failed: exit="
                    + exitCode + ", code=" + resultCode + ", output=" + compact(output));
        }
        return decode(encodedMessage);
    }

    private static String resultValue(String output, String key) {
        String prefix = RESULT_PREFIX + key + "=";
        for (String line : lines(output)) {
            if (line.startsWith(prefix)) {
                return line.substring(prefix.length()).trim();
            }
        }
        return null;
    }

    private static Integer instrumentationCode(String output) {
        for (String line : lines(output)) {
            if (!line.startsWith(CODE_PREFIX)) {
                continue;
            }
            try {
                return Integer.valueOf(line.substring(CODE_PREFIX.length()).trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String decode(String encoded) {
        try {
            return new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalStateException("CarrierConfig instrumentation returned invalid data",
                    invalid);
        }
    }

    private static String compact(String output) {
        String normalized = output == null ? "" : output.replaceAll("\\s+", " ").trim();
        return normalized.length() <= 500 ? normalized : normalized.substring(0, 500);
    }

    private static String[] lines(String output) {
        return output == null ? new String[0] : output.split("\\R");
    }

    private static void requireValidSubId(int subId) {
        if (subId < 0) {
            throw new IllegalArgumentException("Invalid subId: " + subId);
        }
    }

    private static final class StreamDrain implements Runnable {
        private final InputStream source;
        private final StringBuilder sink = new StringBuilder();
        private final PermissionHandshake handshake;
        private final StringBuilder line = new StringBuilder();

        StreamDrain(InputStream source, PermissionHandshake handshake) {
            this.source = source;
            this.handshake = handshake;
        }

        @Override
        public void run() {
            char[] buffer = new char[512];
            try (Reader reader = new InputStreamReader(source, StandardCharsets.UTF_8)) {
                int read;
                while ((read = reader.read(buffer)) != -1) {
                    for (int i = 0; i < read; i++) {
                        char character = buffer[i];
                        if (character == '\n') {
                            handshake.acceptLine(line.toString());
                            line.setLength(0);
                        } else if (character != '\r' && line.length() < MAX_OUTPUT_CHARS) {
                            line.append(character);
                        }
                    }
                    synchronized (sink) {
                        int remaining = MAX_OUTPUT_CHARS - sink.length();
                        if (remaining > 0) {
                            sink.append(buffer, 0, Math.min(read, remaining));
                        }
                    }
                }
            } catch (Throwable ignored) {
                // The process owns the stream; output received before it closed is still useful.
            }
        }

        String text() {
            synchronized (sink) {
                return sink.toString();
            }
        }
    }
}
