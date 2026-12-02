package com.riteldevelopment.carriertestoverride;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class DeviceSessionLeaseTest {
    private static final int PRIMARY = 10123;
    private static final int WORK = 1010123;
    private static final String SIM = "830a330b0c929cede5d14f147f3628bd";
    private static final String OTHER = "4fc08f06301344eaa2682c7c792847fa";
    private final String primarySession = UUID.randomUUID().toString();
    private final String workSession = UUID.randomUUID().toString();
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    private static final DeviceSessionLease.StoragePolicy HOST = new DeviceSessionLease.StoragePolicy() {
        @Override public void prepareFile(Path path) {}
        @Override public void syncDirectory(Path directory) {}
    };

    private DeviceSessionLease.Registry registry() {
        return new DeviceSessionLease.Registry(temp.getRoot().toPath(), HOST);
    }

    @Test public void ownerSurvivesRestartAndSubIdChangeWhileAnotherCardCanRun() throws Exception {
        registry().acquire(PRIMARY, SIM, 1, primarySession);
        DeviceSessionLease.Registry restarted = registry();
        restarted.acquire(PRIMARY, SIM, 42, primarySession);
        assertThrows(IllegalStateException.class, () -> restarted.acquire(WORK, SIM, 42, workSession));
        assertThrows(IllegalStateException.class, () -> restarted.acquire(PRIMARY, SIM, 42, workSession));
        assertThrows(IllegalStateException.class, () -> restarted.withOwner(WORK, SIM, 42, primarySession, () -> true));
        restarted.acquire(WORK, OTHER, 7, workSession);
        assertTrue(restarted.withOwner(PRIMARY, SIM, 42, primarySession, () -> true));
    }

    @Test public void mutationFailureRetainsOwnershipAndStaleReleaseLeavesLaterOwnerAlone() throws Exception {
        DeviceSessionLease.Registry primary = registry();
        DeviceSessionLease.Registry other = registry();
        primary.acquire(PRIMARY, SIM, 1, primarySession);
        assertThrows(IOException.class, () -> primary.withOwner(PRIMARY, SIM, 1, primarySession, () -> {
            throw new IOException("Binder disconnected");
        }));
        assertThrows(IllegalStateException.class, () -> other.acquire(WORK, SIM, 1, workSession));
        primary.release(PRIMARY, SIM, 1, primarySession);
        other.acquire(WORK, SIM, 1, workSession);
        primary.release(PRIMARY, SIM, 1, primarySession);
        assertTrue(other.withOwner(WORK, SIM, 1, workSession, () -> true));
    }

    @Test public void unreadableLegacyCardConflictsWithEveryIdentifiedSession() throws Exception {
        DeviceSessionLease.Registry leases = registry();
        leases.acquire(PRIMARY, SIM, 3, primarySession);
        assertThrows(IllegalStateException.class, () -> leases.acquire(WORK, null, 4, workSession));
        leases.release(PRIMARY, SIM, 3, primarySession);
        leases.acquire(WORK, null, 4, workSession);
        assertThrows(IllegalStateException.class, () -> leases.acquire(PRIMARY, OTHER, 7, primarySession));
        assertThrows(IllegalStateException.class, () -> leases.acquire(PRIMARY, null, 7, primarySession));
        leases.acquire(WORK, null, 4, workSession);
        leases.release(WORK, null, 4, workSession);
        leases.acquire(PRIMARY, OTHER, 7, primarySession);
    }

    @Test public void failedDirectorySyncIsRetriedBeforeAllowingSnapshot() throws Exception {
        AtomicBoolean fail = new AtomicBoolean(true);
        DeviceSessionLease.Registry leases = new DeviceSessionLease.Registry(temp.getRoot().toPath(),
                new DeviceSessionLease.StoragePolicy() {
                    @Override public void prepareFile(Path path) {}
                    @Override public void syncDirectory(Path directory) throws IOException {
                        if (fail.get() && directory.equals(temp.getRoot().toPath())) throw new IOException("sync failed");
                    }
                });
        assertThrows(IOException.class, () -> leases.acquire(PRIMARY, SIM, 1, primarySession));
        assertThrows(IOException.class, () -> leases.acquire(PRIMARY, SIM, 1, primarySession));
        assertThrows(IllegalStateException.class, () -> leases.acquire(WORK, SIM, 1, workSession));
        fail.set(false);
        leases.acquire(PRIMARY, SIM, 1, primarySession);
    }

    @Test(timeout = 5000) public void competingSnapshotsHaveExactlyOneOwner() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> primary = workers.submit(() -> tryClaim(start, PRIMARY, primarySession));
            Future<Boolean> work = workers.submit(() -> tryClaim(start, WORK, workSession));
            start.countDown();
            assertEquals(1, (primary.get() ? 1 : 0) + (work.get() ? 1 : 0));
        } finally { workers.shutdownNow(); }
    }

    private boolean tryClaim(CountDownLatch start, int uid, String token) throws Exception {
        start.await();
        try { registry().acquire(uid, SIM, 1, token); return true; }
        catch (IllegalStateException conflict) { return false; }
    }

    @Test(timeout = 5000) public void releaseCannotOvertakeAnInFlightMutation() throws Exception {
        DeviceSessionLease.Registry leases = registry();
        leases.acquire(PRIMARY, SIM, 3, primarySession);
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        CountDownLatch releaseStarted = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> written = workers.submit(() -> leases.withOwner(PRIMARY, SIM, 3, primarySession, () -> {
                writing.countDown();
                return finish.await(2, TimeUnit.SECONDS);
            }));
            assertTrue(writing.await(2, TimeUnit.SECONDS));
            Future<Void> released = workers.submit(() -> {
                releaseStarted.countDown();
                leases.release(PRIMARY, SIM, 3, primarySession);
                return null;
            });
            assertTrue(releaseStarted.await(2, TimeUnit.SECONDS));
            assertFalse(released.isDone());
            finish.countDown();
            assertTrue(written.get());
            released.get();
            leases.acquire(WORK, SIM, 3, workSession);
        } finally {
            finish.countDown();
            workers.shutdownNow();
        }
    }

    @Test(timeout = 15000) public void killedWriterReleasesKernelLockAndKeepsDurableOwner() throws Exception {
        // Gradle loads tests in a worker classloader, so java.class.path need not include either
        // the app classes or the test fixtures. Pass both class directories explicitly to the child.
        String childClasspath = codePath(DeviceSessionLease.Registry.class) + File.pathSeparator + codePath(Writer.class);
        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        Process child = new ProcessBuilder(java, "-cp", childClasspath, Writer.class.getName(),
                temp.getRoot().toString(), SIM, primarySession)
                .redirectErrorStream(true).start();
        try (BufferedReader output = new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8))) {
            assertEquals("writing", output.readLine());
            child.destroyForcibly();
            assertTrue(child.waitFor(5, TimeUnit.SECONDS));
            assertThrows(IllegalStateException.class, () -> registry().acquire(WORK, SIM, 1, workSession));
            assertTrue(registry().withOwner(PRIMARY, SIM, 1, primarySession, () -> true));
        } finally {
            child.destroyForcibly();
        }
    }

    private static String codePath(Class<?> type) throws Exception {
        return Paths.get(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    }

    public static class Writer {
        public static void main(String[] args) throws Exception {
            DeviceSessionLease.Registry leases = new DeviceSessionLease.Registry(Paths.get(args[0]),
                    new DeviceSessionLease.StoragePolicy() {
                        @Override public void prepareFile(Path path) {}
                        @Override public void syncDirectory(Path directory) {}
                    });
            leases.acquire(PRIMARY, args[1], 1, args[2]);
            leases.withOwner(PRIMARY, args[1], 1, args[2], () -> {
                System.out.println("writing");
                System.out.flush();
                return System.in.read();
            });
        }
    }
}
