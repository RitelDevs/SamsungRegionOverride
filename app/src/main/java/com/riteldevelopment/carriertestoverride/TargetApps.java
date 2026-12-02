package com.riteldevelopment.carriertestoverride;

import android.os.Build;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * Makes the apps whose region this tool exists to change actually re-read it.
 *
 * <p>Changing what telephony reports is only half the job: Galaxy Store, Samsung Members and TikTok
 * all latch the region they saw at startup, so an override that has landed at the framework level is
 * invisible to them until their process is gone. Everything here runs as the shell UID inside the
 * Shizuku UserService, which is the only identity that may stop or wipe another package.</p>
 *
 * <p>Every step is a bounded subprocess and every outcome is reported verbatim. That is not defensive
 * padding — see {@link #WIPE_CACHE}, which is a documented no-op on the primary target device.</p>
 */
public final class TargetApps {

    /** Leave storage alone; only stop (and optionally relaunch) the app. */
    public static final int WIPE_NONE = 0;

    /**
     * {@code pm clear --cache-only}.
     *
     * <p>On SM-S938B / Android 16 / One UI 8.5 this call never returns and never deletes anything:
     * the platform accepts it, then never invokes the {@code IPackageDataObserver} the shell command
     * blocks on. Verified by seeding a file in a debuggable package's cache directory, issuing the
     * command, and finding the file still present after the call was killed. Skip the command on that
     * firmware: killing the local client cannot release the package manager's observer wait.</p>
     */
    public static final int WIPE_CACHE = 1;

    /**
     * {@code pm clear}. Destructive — it signs the user out — but it is the only wipe that works on the
     * primary target device, and the region an app caches usually lives in its data rather than its
     * cache, so it is also the one that reliably forces a re-detect.
     */
    public static final int WIPE_DATA = 2;

    /**
     * The apps this tool exists to influence. Kotlin reads this list for the picker through
     * {@link #defaultPackages()}, so the set has exactly one definition.
     */
    private static final String[] DEFAULT_PACKAGES = {
            "com.sec.android.app.samsungapps",
            "com.samsung.android.voc",
            "com.zhiliaoapp.musically"
    };

    /** A copy, so a caller cannot rewrite the list every other caller depends on. */
    public static String[] defaultPackages() {
        return DEFAULT_PACKAGES.clone();
    }

    private static final long STOP_TIMEOUT_SECONDS = 5;
    private static final long WIPE_TIMEOUT_SECONDS = 12;
    private static final long QUERY_TIMEOUT_SECONDS = 5;
    private static final long LAUNCH_TIMEOUT_SECONDS = 8;

    private TargetApps() {
    }

    interface CommandRunner {
        Result run(long timeoutSeconds, String... command);
    }

    static String refresh(String[] packages, int wipeMode, boolean relaunch, int userId) {
        return refresh(packages, wipeMode, relaunch, userId, TargetApps::run, () -> {
            if (!isAffectedCacheModel(Build.MANUFACTURER, Build.MODEL, Build.VERSION.SDK_INT)) return false;
            Result version = run(QUERY_TIMEOUT_SECONDS, "/system/bin/getprop", "ro.build.version.oneui");
            return cacheClearUnsupported(succeeded(version) ? version.output : "");
        });
    }

    static String refresh(String[] packages, int wipeMode, boolean relaunch, int userId,
            CommandRunner runner, BooleanSupplier cacheClearUnsupported) {
        // Supplied from the app's Binder calling UID before clearing identity. Foreground user and
        // shell user are both wrong for an app installed inside a secondary user or work profile.
        if (userId < 0) throw new IllegalArgumentException("Invalid target Android user: " + userId);
        if (wipeMode != WIPE_NONE && wipeMode != WIPE_CACHE && wipeMode != WIPE_DATA) {
            throw new IllegalArgumentException("Unknown target app wipe mode: " + wipeMode);
        }
        // Only a null list means "you decide"; an empty one means the caller resolved the set to nothing
        // and must not be answered by stopping every default target instead.
        String[] requested = packages == null ? DEFAULT_PACKAGES : packages.clone();
        LinkedHashSet<String> targets = new LinkedHashSet<>();
        // Validate the entire batch before starting any subprocess, including package-manager
        // options disguised as package names. Never clear our own recovery state.
        for (String packageName : requested) {
            if (packageName == null || !packageName.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
                    || isRecoveryApp(packageName)) {
                throw new IllegalArgumentException("Invalid target app package: " + packageName);
            }
            targets.add(packageName);
        }
        if (targets.isEmpty()) return "ERROR: Target apps: no apps selected";
        if (wipeMode == WIPE_CACHE && cacheClearUnsupported.getAsBoolean()) {
            return "ERROR: Cache clear is unavailable on this Galaxy S25 Ultra Android 16 build."
                    + " No apps were stopped. Use Android Settings to clear the cache.";
        }

        StringBuilder report = new StringBuilder("Target apps · user ").append(userId)
                .append(" · wipe=").append(wipeName(wipeMode))
                .append(relaunch ? " · relaunch" : "");

        // Stopping and wiping happen for every target first, then launching runs in reverse order, so
        // the app listed first ends up on top of the stack rather than buried under the ones after it.
        List<String> launchable = new ArrayList<>();
        boolean failed = false;
        int refreshed = 0;
        for (String packageName : targets) {
            report.append('\n').append(packageName).append(": ");
            Result installed = runner.run(QUERY_TIMEOUT_SECONDS,
                    "/system/bin/pm", "path", "--user", String.valueOf(userId), packageName);
            // pm path returns an empty result (normally exit 1) for an absent package. Treat this
            // as a skip, but preserve real query failures/timeouts instead of disguising them as absence.
            if (!installed.timedOut && (installed.exitCode == 0 || installed.exitCode == 1)
                    && installed.output.trim().isEmpty()) {
                report.append("not installed; skipped");
                continue;
            }
            if (!succeeded(installed) || !installed.output.contains("package:")) {
                report.append("package query failed: ").append(succeeded(installed)
                        ? "unrecognized output" : describe(installed));
                failed = true;
                continue;
            }
            Result stopped = forceStop(packageName, userId, runner);
            report.append(describe(stopped));
            if (!succeeded(stopped)) {
                failed = true;
                continue;
            }
            if (wipeMode != WIPE_NONE) {
                Result wiped = wipe(packageName, userId, wipeMode, runner);
                report.append(", ").append(wipeName(wipeMode)).append(' ')
                        .append(describe(wiped));
                // Killing a timed-out observer does not cancel the system's async clear. Do not
                // restart an app while its data might still be getting cleared.
                if (!succeeded(wiped)) {
                    failed = true;
                    continue;
                }
            }
            refreshed++;
            if (relaunch) {
                launchable.add(packageName);
            }
        }

        for (int index = launchable.size() - 1; index >= 0; index--) {
            String packageName = launchable.get(index);
            Result launched = launch(packageName, userId, runner);
            report.append('\n').append(packageName).append(": launch ")
                    .append(describe(launched));
            if (!succeeded(launched)) failed = true;
        }
        if (refreshed == 0) {
            failed = true;
            report.append("\nNo installed target apps were refreshed");
        }
        // This is the same wire marker OverrideRepository uses for OperationOutcome.isError.
        if (failed) report.insert(0, "ERROR: ");
        return report.toString();
    }

    static boolean isAffectedCacheModel(String manufacturer, String model, int sdk) {
        return sdk == 36 && "samsung".equalsIgnoreCase(manufacturer) && "SM-S938B".equalsIgnoreCase(model);
    }

    static boolean cacheClearUnsupported(String oneUiVersion) {
        // Samsung encodes major.minor.patch as 80500 for 8.5.0. On the affected model only,
        // also skip when this read-only property is unavailable and the build cannot be identified.
        String raw = oneUiVersion.trim();
        if (!raw.matches("[0-9]{5,6}")) return true;
        return Integer.parseInt(raw) / 100 == 805;
    }

    public static boolean isRecoveryApp(String packageName) {
        return packageName.equals(BuildConfig.APPLICATION_ID)
                || packageName.equals("com.ritelt.regionoverride")
                || packageName.equals("com.ritelt.regionoverride.debug")
                || packageName.equals("com.riteldevelopment.carriertestoverride")
                || packageName.equals("com.riteldevelopment.carriertestoverride.debug");
    }

    private static Result forceStop(String packageName, int userId, CommandRunner runner) {
        return runner.run(STOP_TIMEOUT_SECONDS,
                "/system/bin/am", "force-stop", "--user", String.valueOf(userId), packageName);
    }

    private static Result wipe(String packageName, int userId, int wipeMode, CommandRunner runner) {
        Result result;
        if (wipeMode == WIPE_CACHE) {
            result = runner.run(WIPE_TIMEOUT_SECONDS, "/system/bin/pm", "clear", "--cache-only",
                    "--user", String.valueOf(userId), packageName);
        } else {
            result = runner.run(WIPE_TIMEOUT_SECONDS, "/system/bin/pm", "clear",
                    "--user", String.valueOf(userId), packageName);
        }
        if (succeeded(result) && !"Success".equals(result.output.trim())) {
            return new Result(-1, "data clear was not confirmed: " + result.output.trim(), false);
        }
        return result;
    }

    /**
     * Resolving the launcher activity explicitly, rather than letting {@code am start} match on the
     * intent, keeps the failure legible: an app with no launcher entry says so instead of producing an
     * {@code am} usage error that reads like a bug in this tool.
     */
    private static Result launch(String packageName, int userId, CommandRunner runner) {
        Result resolved = runner.run(QUERY_TIMEOUT_SECONDS, "/system/bin/cmd", "package",
                "resolve-activity", "--brief", "--user", String.valueOf(userId),
                "-c", "android.intent.category.LAUNCHER", packageName);
        String component = lastLine(resolved.output);
        if (resolved.timedOut) {
            return resolved;
        }
        if (!succeeded(resolved)) return resolved;
        if (component == null || !component.startsWith(packageName + "/")) {
            return new Result(-1, "no launcher activity", false);
        }
        Result started = runner.run(LAUNCH_TIMEOUT_SECONDS, "/system/bin/am", "start",
                "--user", String.valueOf(userId),
                "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.LAUNCHER",
                "-n", component);
        // START_SWITCHES_CANCELED and START_RETURN_INTENT_TO_CALLER exit zero on AOSP. Accept
        // delivered-to-top and task-to-front, where the user did reach the existing activity.
        for (String line : started.output.split("\n")) {
            String warning = line.trim();
            if (warning.startsWith("Warning: Activity not started")
                    && !warning.contains("delivered to currently running")
                    && !warning.contains("task has been brought to the front")) {
                return new Result(-1, warning, started.timedOut);
            }
        }
        return started;
    }

    /** The {@code Error:} line {@code am} prints while still exiting 0, or null if there is none. */
    private static String errorLine(String output) {
        for (String line : output.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("Error:")) {
                return trimmed.length() <= 120 ? trimmed : trimmed.substring(0, 120);
            }
        }
        return null;
    }

    private static String lastLine(String output) {
        String candidate = null;
        for (String line : output.split("\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                candidate = trimmed;
            }
        }
        return candidate;
    }

    private static String wipeName(int wipeMode) {
        switch (wipeMode) {
            case WIPE_CACHE:
                return "cache";
            case WIPE_DATA:
                return "data";
            default:
                return "none";
        }
    }

    private static String describe(Result result) {
        if (result.timedOut) {
            return "timeout";
        }
        String error = errorLine(result.output);
        if (error != null) return error;
        if (result.exitCode == 0) {
            return "ok";
        }
        String detail = firstLine(result.output);
        return "exit" + result.exitCode + (detail == null ? "" : " (" + detail + ")");
    }

    private static boolean succeeded(Result result) {
        return !result.timedOut && result.exitCode == 0 && errorLine(result.output) == null;
    }

    private static String firstLine(String output) {
        for (String line : output.split("\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                return trimmed.length() <= 120 ? trimmed : trimmed.substring(0, 120);
            }
        }
        return null;
    }

    private static Result run(long timeoutSeconds, String... command) {
        java.lang.Process process = null;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
            // Drained on a separate thread: a command that hangs would otherwise hang this thread too,
            // and a command that talks more than the pipe buffer holds would deadlock against waitFor.
            StreamDrain drain = new StreamDrain(process.getInputStream());
            Thread reader = new Thread(drain, "target-app-output");
            reader.setDaemon(true);
            reader.start();

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return new Result(Integer.MIN_VALUE, drain.text(), true);
            }
            reader.join(TimeUnit.SECONDS.toMillis(1));
            return new Result(process.exitValue(), drain.text(), false);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Result(Integer.MIN_VALUE, "interrupted", true);
        } catch (Throwable throwable) {
            return new Result(-1, throwable.getClass().getSimpleName(), false);
        } finally {
            if (process != null) {
                process.destroyForcibly();
                try {
                    process.getInputStream().close();
                } catch (java.io.IOException ignored) {
                    // Termination can race closing the reader's stream.
                }
            }
        }
    }

    static final class Result {
        final int exitCode;
        final String output;
        final boolean timedOut;

        Result(int exitCode, String output, boolean timedOut) {
            this.exitCode = exitCode;
            this.output = output == null ? "" : output;
            this.timedOut = timedOut;
        }
    }

    private static final class StreamDrain implements Runnable {
        private final InputStream source;
        private final StringBuilder sink = new StringBuilder();

        StreamDrain(InputStream source) {
            this.source = source;
        }

        @Override
        public void run() {
            char[] buffer = new char[512];
            try (Reader reader = new InputStreamReader(source, StandardCharsets.UTF_8)) {
                int read;
                while ((read = reader.read(buffer)) != -1) {
                    synchronized (sink) {
                        // Bounded: a runaway command must not grow this without limit, and nothing
                        // useful lives past the first few lines of a shell command's output.
                        int remaining = 4096 - sink.length();
                        if (remaining > 0) {
                            sink.append(buffer, 0, Math.min(read, remaining));
                        }
                    }
                }
            } catch (Throwable ignored) {
                // The stream dies with the process; whatever arrived before that is still reported.
            }
        }

        String text() {
            synchronized (sink) {
                return sink.toString();
            }
        }
    }
}
