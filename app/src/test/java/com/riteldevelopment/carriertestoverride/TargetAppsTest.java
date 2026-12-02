package com.riteldevelopment.carriertestoverride;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class TargetAppsTest {
    private static final String PACKAGE = "com.example.target";

    @Test public void unknownWipeModeCannotBecomeADataWipe() {
        for (int invalid : new int[] {-1, 3, Integer.MAX_VALUE}) {
            FakeRunner runner = new FakeRunner();
            assertThrows(IllegalArgumentException.class, () -> TargetApps.refresh(
                    new String[] {PACKAGE}, invalid, true, 10, runner, () -> false));
            assertTrue(runner.commands.isEmpty());
        }
    }

    @Test public void validatesWholeBatchBeforeChangingAnyApp() {
        for (String invalid : new String[] {null, "", "--user", "com.example;id",
                "com.example\nINSTRUMENTATION_CODE: -1", BuildConfig.APPLICATION_ID,
                "com.ritelt.regionoverride", "com.ritelt.regionoverride.debug",
                "com.riteldevelopment.carriertestoverride",
                "com.riteldevelopment.carriertestoverride.debug"}) {
            FakeRunner runner = new FakeRunner();
            assertThrows(IllegalArgumentException.class, () -> TargetApps.refresh(
                    new String[] {PACKAGE, invalid}, TargetApps.WIPE_DATA, false, 10, runner, () -> false));
            assertTrue(runner.commands.isEmpty());
        }
    }

    @Test public void emptySelectionDoesNotFallBackToDefaultApps() {
        FakeRunner runner = new FakeRunner();
        TargetApps.refresh(new String[0], TargetApps.WIPE_DATA, true, 10, runner, () -> false);
        assertTrue(runner.commands.isEmpty());
    }

    @Test public void unknownUserCannotWipeOwnerDataAsFallback() {
        for (int invalidUser : new int[] {-1, -2, Integer.MIN_VALUE}) {
            FakeRunner runner = new FakeRunner();
            assertThrows(IllegalArgumentException.class, () -> TargetApps.refresh(
                    new String[] {PACKAGE}, TargetApps.WIPE_DATA, true, invalidUser, runner, () -> false));
            assertTrue(runner.commands.isEmpty());
        }
    }

    @Test public void everyOperationUsesSameResolvedUserAndDuplicateTargetsRunOnce() {
        FakeRunner runner = new FakeRunner();
        String report = TargetApps.refresh(new String[] {PACKAGE, PACKAGE},
                TargetApps.WIPE_DATA, true, 10, runner, () -> false);
        assertEquals(5, runner.commands.size());
        for (List<String> command : runner.commands) {
            assertEquals("10", command.get(command.indexOf("--user") + 1));
        }
        assertTrue(report.contains("data ok"));
        assertTrue(report.contains("launch ok"));
        assertFalse(report.startsWith("ERROR:"));
    }

    @Test public void stopFailureDoesNotWipeOrRelaunch() {
        FakeRunner runner = new FakeRunner();
        runner.stop = new TargetApps.Result(0, "Error: operation denied", false);
        String report = TargetApps.refresh(new String[] {PACKAGE},
                TargetApps.WIPE_DATA, true, 10, runner, () -> false);
        assertEquals(2, runner.commands.size());
        assertTrue(report.contains("Error: operation denied"));
        assertTrue(report.startsWith("ERROR:"));
        assertFalse(report.contains("launch ok"));
    }

    @Test public void timedOutClearDoesNotRelaunchDuringPossibleAsyncDeletion() {
        FakeRunner runner = new FakeRunner();
        runner.clear = new TargetApps.Result(Integer.MIN_VALUE, "", true);
        String report = TargetApps.refresh(new String[] {PACKAGE},
                TargetApps.WIPE_CACHE, true, 10, runner, () -> false);
        assertEquals(3, runner.commands.size());
        assertTrue(report.contains("cache timeout"));
        assertTrue(report.startsWith("ERROR:"));
        assertFalse(report.contains("launch ok"));
    }

    @Test public void queryTimeoutIsAnErrorRatherThanAnUninstalledApp() {
        FakeRunner runner = new FakeRunner();
        runner.path = new TargetApps.Result(Integer.MIN_VALUE, "", true);
        String report = TargetApps.refresh(new String[] {PACKAGE}, TargetApps.WIPE_NONE, false, 10, runner, () -> false);
        assertTrue(report.startsWith("ERROR:"));
        assertTrue(report.contains("package query failed: timeout"));
        assertFalse(report.contains("not installed"));
        assertEquals(1, runner.commands.size());
    }

    @Test public void allMissingAppsCannotReportACompletedRefresh() {
        FakeRunner runner = new FakeRunner();
        runner.path = new TargetApps.Result(1, "", false);
        String report = TargetApps.refresh(new String[] {PACKAGE}, TargetApps.WIPE_DATA, true, 10, runner, () -> false);
        assertTrue(report.startsWith("ERROR:"));
        assertTrue(report.contains("not installed; skipped"));
        assertEquals(1, runner.commands.size());
    }

    @Test public void emptySuccessfulWipeOutputDoesNotConfirmDeletion() {
        FakeRunner runner = new FakeRunner();
        runner.clear = new TargetApps.Result(0, "", false);
        String report = TargetApps.refresh(new String[] {PACKAGE}, TargetApps.WIPE_DATA, true, 10, runner, () -> false);
        assertTrue(report.startsWith("ERROR:"));
        assertTrue(report.contains("data clear was not confirmed"));
        assertEquals(3, runner.commands.size());
    }

    @Test public void everyLaunchFailureUsesTheRepositoryErrorPrefix() {
        for (TargetApps.Result failure : Arrays.asList(
                new TargetApps.Result(0, "Error: Activity not started", false),
                new TargetApps.Result(1, "denied", false),
                new TargetApps.Result(Integer.MIN_VALUE, "", true))) {
            FakeRunner runner = new FakeRunner();
            runner.start = failure;
            String report = TargetApps.refresh(new String[] {PACKAGE}, TargetApps.WIPE_NONE, true, 10, runner, () -> false);
            assertTrue(report.startsWith("ERROR:"));
        }
    }

    @Test public void unresolvedLauncherCannotReportRefreshSuccess() {
        FakeRunner runner = new FakeRunner();
        runner.resolve = new TargetApps.Result(0, "No activity found", false);
        String report = TargetApps.refresh(new String[] {PACKAGE}, TargetApps.WIPE_NONE, true, 10, runner, () -> false);
        assertTrue(report.startsWith("ERROR:"));
        assertTrue(report.contains("no launcher activity"));
        assertEquals(3, runner.commands.size());
    }

    @Test public void refusesKnownBrokenCacheClearBeforeForceStopping() {
        assertTrue(TargetApps.isAffectedCacheModel("samsung", "SM-S938B", 36));
        assertFalse(TargetApps.isAffectedCacheModel("samsung", "SM-S938B", 37));
        assertFalse(TargetApps.isAffectedCacheModel("samsung", "SM-S937B", 36));
        assertTrue(TargetApps.cacheClearUnsupported("80500\n"));
        assertTrue(TargetApps.cacheClearUnsupported(""));
        assertFalse(TargetApps.cacheClearUnsupported("80000"));
        FakeRunner runner = new FakeRunner();
        String report = TargetApps.refresh(new String[]{PACKAGE}, TargetApps.WIPE_CACHE, true, 10, runner, () -> true);
        assertTrue(report.startsWith("ERROR:"));
        assertTrue(runner.commands.isEmpty());
    }

    @Test public void launchWarningsDistinguishSuppressedAndDeliveredIntents() {
        FakeRunner runner = new FakeRunner();
        for (String warning : Arrays.asList(
                "Warning: Activity not started because the  current activity is being kept for the user.",
                "Warning: Activity not started because intent should be handled by the caller")) {
            runner.start = new TargetApps.Result(0, warning, false);
            String report = TargetApps.refresh(new String[]{PACKAGE}, TargetApps.WIPE_NONE, true, 0, runner, () -> false);
            assertTrue(report.startsWith("ERROR:"));
            assertTrue(report.contains(warning));
        }
        for (String warning : Arrays.asList(
                "Warning: Activity not started, intent has been delivered to currently running top-most instance.",
                "Warning: Activity not started, its current task has been brought to the front")) {
            runner.start = new TargetApps.Result(0, warning, false);
            assertTrue(TargetApps.refresh(new String[]{PACKAGE}, TargetApps.WIPE_NONE, true, 0, runner, () -> false)
                    .contains("launch ok"));
        }
    }

    private static final class FakeRunner implements TargetApps.CommandRunner {
        final List<List<String>> commands = new ArrayList<>();
        TargetApps.Result path = new TargetApps.Result(0, "package:/data/app/base.apk", false);
        TargetApps.Result stop = new TargetApps.Result(0, "", false);
        TargetApps.Result clear = new TargetApps.Result(0, "Success", false);
        TargetApps.Result resolve = new TargetApps.Result(0, PACKAGE + "/.MainActivity", false);
        TargetApps.Result start = new TargetApps.Result(0, "", false);

        @Override public TargetApps.Result run(long timeoutSeconds, String... command) {
            List<String> args = Arrays.asList(command);
            commands.add(args);
            if (args.contains("path")) return path;
            if (args.contains("force-stop")) return stop;
            if (args.contains("clear")) return clear;
            if (args.contains("resolve-activity")) {
                return resolve;
            }
            return start;
        }
    }
}
