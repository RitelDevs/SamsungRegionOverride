package com.riteldevelopment.carriertestoverride;

import android.os.Process;
import android.system.Os;
import android.system.OsConstants;

import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

/** Device-wide ownership of the original values saved by one installation for one physical SIM. */
final class DeviceSessionLease {
    interface Operation<T> { T run() throws Exception; }

    // System user 0's device-encrypted Shell package data belongs to uid 2000, including when the
    // requesting app runs in another user. Ordinary apps cannot write this journal. Shell's DE data
    // survives service restarts and reboot. If an OEM disables access, fail before a telephony write.
    private static final Registry DEVICE = new Registry(Paths.get("/data/user_de/0/com.android.shell"),
            new StoragePolicy() {
                @Override public void prepareFile(Path path) throws Exception {
                    // A later Shizuku session may be running as shell after an earlier root session.
                    Os.chmod(path.toString(), Files.isDirectory(path) ? 0700 : 0600);
                    if (Process.myUid() == 0) Os.chown(path.toString(), 2000, 2000);
                }

                @Override public void syncDirectory(Path path) throws Exception {
                    FileDescriptor fd = Os.open(path.toString(), OsConstants.O_RDONLY, 0);
                    try { Os.fsync(fd); } finally { Os.close(fd); }
                }
            });

    private DeviceSessionLease() {}

    static void acquire(int callerUid, String fingerprint, int subId, String token) throws Exception {
        DEVICE.acquire(callerUid, fingerprint, subId, token);
    }

    static <T> T withOwner(int callerUid, String fingerprint, int subId, String token,
            Operation<T> operation) throws Exception {
        return DEVICE.withOwner(callerUid, fingerprint, subId, token, operation);
    }

    static void release(int callerUid, String fingerprint, int subId, String token) throws Exception {
        DEVICE.release(callerUid, fingerprint, subId, token);
    }

    interface StoragePolicy {
        void prepareFile(Path path) throws Exception;
        void syncDirectory(Path directory) throws Exception;
    }

    static final class Registry {
        // FileChannel.lock() serializes different processes. In one JVM overlapping locks throw, so
        // all local holders also use this monitor, including short acquire/release calls during writes.
        private static final Object LOCAL_LOCK = new Object();
        private static final String PREFIX = "sro-session-v1-";
        private static final String UNKNOWN_CARD = "unknown-";
        private final Path directory;
        private final StoragePolicy policy;

        Registry(Path directory, StoragePolicy policy) {
            this.directory = directory;
            this.policy = policy;
        }

        void acquire(int uid, String fingerprint, int subId, String token) throws Exception {
            Path card = cardFile(fingerprint, subId);
            String owner = owner(uid, token);
            locked(() -> {
                // A pre-fingerprint legacy restore cannot establish which physical card a subId now
                // names. Its temporary ownership conflicts with every other card on the device.
                String prefix = fingerprint == null ? PREFIX : PREFIX + UNKNOWN_CARD;
                try (DirectoryStream<Path> others = Files.newDirectoryStream(directory, prefix + "*")) {
                    for (Path other : others) {
                        if (!other.equals(card)) throw ownershipConflict();
                    }
                }
                String heldBy = readOwner(card);
                if (heldBy == null) publishFile(card, owner);
                else if (!owner.equals(heldBy)) throw ownershipConflict();
                // Also flush a previous acquisition whose directory sync failed before its caller
                // received confirmation. Never start snapshotting on an uncommitted acquisition.
                policy.syncDirectory(directory);
                return null;
            });
        }

        <T> T withOwner(int uid, String fingerprint, int subId, String token,
                Operation<T> operation) throws Exception {
            Path card = cardFile(fingerprint, subId);
            String owner = owner(uid, token);
            return locked(() -> {
                if (!owner.equals(readOwner(card))) throw ownershipConflict();
                return operation.run();
            });
        }

        void release(int uid, String fingerprint, int subId, String token) throws Exception {
            Path card = cardFile(fingerprint, subId);
            String owner = owner(uid, token);
            locked(() -> {
                // Retrying a release after a lost Binder reply must leave a later session untouched.
                if (owner.equals(readOwner(card))) Files.delete(card);
                policy.syncDirectory(directory);
                return null;
            });
        }

        private <T> T locked(Operation<T> operation) throws Exception {
            synchronized (LOCAL_LOCK) {
                // Never replace or unlink this inode: doing so would split concurrent processes
                // between two distinct locks even if they both used the same pathname.
                try (FileChannel channel = FileChannel.open(permanentMutex(), StandardOpenOption.WRITE);
                        FileLock ignored = channel.lock()) {
                    return operation.run();
                }
            }
        }

        private Path permanentMutex() throws Exception {
            Path lockDirectory = directory.resolve("sro-mutex-v1");
            Path mutex = lockDirectory.resolve("lock");
            if (Files.isRegularFile(mutex)) return mutex;
            // A root creator can die before chown. Only publish a complete, shell-owned directory
            // containing the lock: POSIX rename cannot replace another creator's nonempty directory.
            Path staged = Files.createTempDirectory(directory, "sro-mutex-init-");
            Path stagedMutex = staged.resolve("lock");
            try {
                policy.prepareFile(staged);
                Files.createFile(stagedMutex);
                policy.prepareFile(stagedMutex);
                policy.syncDirectory(staged);
                try {
                    Files.move(staged, lockDirectory, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException raceOrFailure) {
                    if (!Files.isRegularFile(mutex)) throw raceOrFailure;
                }
            } finally {
                Files.deleteIfExists(stagedMutex);
                Files.deleteIfExists(staged);
            }
            return mutex;
        }

        private void publishFile(Path target, String contents) throws Exception {
            Path staged = Files.createTempFile(directory, "sro-staging-", ".tmp");
            try {
                policy.prepareFile(staged);
                try (FileChannel channel = FileChannel.open(staged, StandardOpenOption.WRITE)) {
                    ByteBuffer buffer = StandardCharsets.US_ASCII.encode(contents);
                    while (buffer.hasRemaining()) channel.write(buffer);
                    channel.force(true);
                }
                // Acquire already holds the permanent lock and verified the marker is absent.
                // Same-directory rename publishes the complete owner on Android's shell data volume.
                Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(staged);
            }
        }

        private Path cardFile(String fingerprint, int subId) {
            if (subId < 0) throw new IllegalArgumentException("Invalid subscription");
            if (fingerprint == null) return directory.resolve(PREFIX + UNKNOWN_CARD + subId);
            if (!fingerprint.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("Invalid SIM fingerprint");
            return directory.resolve(PREFIX + fingerprint);
        }

        private static String owner(int uid, String token) {
            if (uid < 0 || token == null || !UUID.fromString(token).toString().equals(token)) {
                throw new IllegalArgumentException("Invalid session owner");
            }
            return uid + " " + token;
        }

        private static String readOwner(Path card) throws IOException {
            try { return new String(Files.readAllBytes(card), StandardCharsets.US_ASCII); }
            catch (NoSuchFileException absent) { return null; }
        }

        private static IllegalStateException ownershipConflict() {
            return new IllegalStateException("SIM recovery belongs to another session. Restore it from the original app and Android user first.");
        }
    }
}
