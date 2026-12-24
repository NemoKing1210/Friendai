package dev.friendai.infrastructure.persistence;

import dev.friendai.foundation.persistence.*;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.CharacterCodingException;
import java.nio.file.CopyOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Lazy owner files with caller-thread snapshot capture and bounded asynchronous atomic replacement.
 * Domain values and revisions are accessed only on the owning thread; writer completions update metadata only.
 */
public final class OwnerFileStore<T> implements AutoCloseable {
    public static final long FLUSH_INTERVAL_MS = 5_000;
    /** At most this many records are serialized by one flush; the rest stay dirty for the next one. */
    private static final int MAX_CAPTURES_PER_FLUSH = 64;
    /** The same bound in payload bytes, so one oversized population cannot fill a server tick. */
    private static final long MAX_CAPTURE_BYTES_PER_FLUSH = 2L * 1024 * 1024;
    /** Bound on owners inspected (including clean, skipped and failed encodes) by one flush. */
    private static final int MAX_INSPECTED_PER_FLUSH = 64;
    /** One shared allowance bounds all automatic snapshots captured on the server thread during one tick. */
    public static final int SHARED_CAPTURES_PER_TICK = 64;

    public static final long SHARED_CAPTURE_BYTES_PER_TICK = 2L * 1024 * 1024;
    private static final int SHARED_CALL_CAPTURES = 16;
    private static final long SHARED_CALL_BYTES = 512L * 1024;

    private static final class CaptureAllowance {
        int captures = SHARED_CAPTURES_PER_TICK;
        long bytes = SHARED_CAPTURE_BYTES_PER_TICK;
    }

    private static final ThreadLocal<CaptureAllowance> CAPTURE_ALLOWANCE = new ThreadLocal<>();

    /** Starts a fresh shared capture allowance for the server tick on the calling thread. */
    public static void beginCaptureTick() {
        CAPTURE_ALLOWANCE.set(new CaptureAllowance());
    }
    /** Most decoded owner books kept resident in one store; least recently accessed clean books are evicted. */
    static final int MAX_LOADED_BOOKS = 64;

    private static final Logger LOGGER = LoggerFactory.getLogger("friendai/store");

    public enum WriterOwnership {
        OWNED,
        BORROWED
    }

    @FunctionalInterface
    public interface FileMover {
        void move(Path source, Path target, CopyOption... options) throws IOException;
    }

    @FunctionalInterface
    public interface FileCopier {
        void copy(Path source, Path target, CopyOption... options) throws IOException;
    }

    /** Shared construction boundary for domain adapters; file-operation details stay in infrastructure. */
    public interface Factory {
        <V> OwnerFileStore<V> create(Path dir, StoreCodec<V> codec);

        /** Creates a store with a domain policy; test factories may keep the default policy. */
        default <V> OwnerFileStore<V> create(Path dir, StoreCodec<V> codec, OwnerFilePolicy<V> policy) {
            return create(dir, codec);
        }

        static Factory borrowing(OwnerStoreWriter writer) {
            java.util.Objects.requireNonNull(writer);
            return new Factory() {
                @Override
                public <V> OwnerFileStore<V> create(Path dir, StoreCodec<V> codec) {
                    return new OwnerFileStore<>(dir, codec, writer, WriterOwnership.BORROWED);
                }

                @Override
                public <V> OwnerFileStore<V> create(Path dir, StoreCodec<V> codec, OwnerFilePolicy<V> policy) {
                    return new OwnerFileStore<>(dir, codec, writer, WriterOwnership.BORROWED, policy);
                }
            };
        }
    }

    private final Path dir;
    private final StoreCodec<T> codec;
    private final OwnerFilePolicy<T> policy;
    private final OwnerStoreWriter writer;
    private final WriterOwnership ownership;
    private final LongSupplier clock;
    private final OwnerFileOperations files;
    private final Duration closeTimeout;
    private final boolean waitOnClose;
    private final Map<UUID, T> values = new HashMap<>();
    /** Load order of owners, kept bounded by removing evicted clean books. */
    private final java.util.List<UUID> ownerOrder = new java.util.ArrayList<>();
    /** Access sequence for idle (LRU) eviction; updated on every book access. */
    private final Map<UUID, Long> lastAccess = new HashMap<>();

    private long accessCounter;

    private int scanCursor;
    private final Map<UUID, Long> savedRevision = new HashMap<>();
    private final Map<UUID, Long> failedRevision = new HashMap<>();
    private final Map<UUID, StoreFailureKind> failures = new HashMap<>();
    private final Map<UUID, StoreReadOnlyReason> readOnly = new HashMap<>();
    private final Set<UUID> pending = new HashSet<>();
    /** Owners whose live handles (for example companion sessions) still hold the cached book. */
    private final Set<UUID> pinned = new HashSet<>();

    private Function<UUID, String> fileNames = id -> id + ".json";
    private long lastFlush;
    private int lastCaptureCount;
    private long lastCaptureBytes;
    private int lastCaptureAttempts;
    private int lastInspected;
    private boolean closing;
    private boolean closed;

    /** Allows deterministic tests to step the writer manually; the store owns its writer. */
    public OwnerFileStore(Path dir, StoreCodec<T> codec, Executor executor, LongSupplier clock, boolean waitForWrites) {
        this(dir, codec, executor, clock, waitForWrites, new OwnerFilePolicy<>() {});
    }

    /** Same as above with a domain policy for unsupported file versions. */
    public OwnerFileStore(
            Path dir,
            StoreCodec<T> codec,
            Executor executor,
            LongSupplier clock,
            boolean waitForWrites,
            OwnerFilePolicy<T> policy) {
        this(
                dir,
                codec,
                new OwnerStoreWriter(executor),
                WriterOwnership.OWNED,
                clock,
                new OwnerFileOperations(),
                Duration.ofSeconds(30),
                waitForWrites,
                policy);
    }

    public OwnerFileStore(Path dir, StoreCodec<T> codec, OwnerStoreWriter writer, WriterOwnership ownership) {
        this(
                dir,
                codec,
                writer,
                ownership,
                System::currentTimeMillis,
                new OwnerFileOperations(),
                Duration.ofSeconds(30));
    }

    public OwnerFileStore(
            Path dir,
            StoreCodec<T> codec,
            OwnerStoreWriter writer,
            WriterOwnership ownership,
            OwnerFilePolicy<T> policy) {
        this(
                dir,
                codec,
                writer,
                ownership,
                System::currentTimeMillis,
                new OwnerFileOperations(),
                Duration.ofSeconds(30),
                true,
                policy);
    }

    /** Narrow file-operation seam for testing replacement and backup failures. */
    public static <T> OwnerFileStore<T> withTestFileOperations(
            Path dir,
            StoreCodec<T> codec,
            OwnerFilePolicy<T> policy,
            Executor executor,
            LongSupplier clock,
            boolean waitForWrites,
            FileMover mover,
            FileCopier copier) {
        return withTestFileOperations(
                dir,
                codec,
                policy,
                new OwnerStoreWriter(executor),
                WriterOwnership.OWNED,
                clock,
                waitForWrites,
                mover,
                copier);
    }

    public static <T> OwnerFileStore<T> withTestFileOperations(
            Path dir,
            StoreCodec<T> codec,
            OwnerFilePolicy<T> policy,
            OwnerStoreWriter writer,
            WriterOwnership ownership,
            LongSupplier clock,
            boolean waitForWrites,
            FileMover mover,
            FileCopier copier) {
        OwnerFileOperations files = new OwnerFileOperations() {
            @Override
            void move(Path source, Path target, boolean atomic) throws IOException {
                if (atomic)
                    mover.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                else mover.move(source, target, StandardCopyOption.REPLACE_EXISTING);
            }

            @Override
            void backup(Path source, Path backup) throws IOException {
                copier.copy(source, backup, StandardCopyOption.REPLACE_EXISTING);
            }
        };
        return new OwnerFileStore<>(
                dir, codec, writer, ownership, clock, files, Duration.ofSeconds(30), waitForWrites, policy);
    }

    OwnerFileStore(
            Path dir,
            StoreCodec<T> codec,
            OwnerStoreWriter writer,
            WriterOwnership ownership,
            LongSupplier clock,
            OwnerFileOperations files,
            Duration closeTimeout) {
        this(dir, codec, writer, ownership, clock, files, closeTimeout, true, new OwnerFilePolicy<>() {});
    }

    private OwnerFileStore(
            Path dir,
            StoreCodec<T> codec,
            OwnerStoreWriter writer,
            WriterOwnership ownership,
            LongSupplier clock,
            OwnerFileOperations files,
            Duration closeTimeout,
            boolean waitOnClose,
            OwnerFilePolicy<T> policy) {
        this.dir = java.util.Objects.requireNonNull(dir);
        this.codec = java.util.Objects.requireNonNull(codec);
        this.policy = java.util.Objects.requireNonNull(policy);
        this.writer = java.util.Objects.requireNonNull(writer);
        this.ownership = java.util.Objects.requireNonNull(ownership);
        this.clock = java.util.Objects.requireNonNull(clock);
        this.files = java.util.Objects.requireNonNull(files);
        this.closeTimeout = java.util.Objects.requireNonNull(closeTimeout);
        if (closeTimeout.isNegative()) throw new IllegalArgumentException("Negative close timeout.");
        this.waitOnClose = waitOnClose;
    }

    /** Standalone store that owns its writer. Runtime stores must use an explicitly borrowed writer. */
    public static <T> OwnerFileStore<T> withWriterThread(Path dir, StoreCodec<T> codec) {
        return new OwnerFileStore<>(dir, codec, new OwnerStoreWriter(), WriterOwnership.OWNED);
    }

    public static <T> OwnerFileStore<T> withWriterThread(Path dir, StoreCodec<T> codec, OwnerFilePolicy<T> policy) {
        return new OwnerFileStore<>(dir, codec, new OwnerStoreWriter(), WriterOwnership.OWNED, policy);
    }

    public static <T> OwnerFileStore<T> withWriterThread(
            Path dir, StoreCodec<T> codec, Function<UUID, String> fileNames) {
        return withWriterThread(dir, codec).withFileNames(fileNames);
    }

    /** Chooses a fixed safe scope filename before the store is used. */
    public synchronized OwnerFileStore<T> withFileNames(Function<UUID, String> fileNames) {
        if (!values.isEmpty() || !readOnly.isEmpty()) throw new IllegalStateException("Store already loaded.");
        this.fileNames = java.util.Objects.requireNonNull(fileNames);
        return this;
    }

    /** Keeps a cached book resident while a live handle (such as a companion session) holds its reference. */
    public synchronized void pin(UUID owner) {
        if (owner != null) pinned.add(owner);
    }

    /** Releases a pin once no live handle refers to the cached book. */
    public synchronized void unpin(UUID owner) {
        pinned.remove(owner);
    }

    /** A missing file is clean and absent. Unreadable originals remain read-only; corruption needs a backup. */
    public synchronized T book(UUID owner) {
        if (readOnly.get(owner) == StoreReadOnlyReason.UNSUPPORTED && !policy.emptyOnUnsupportedVersion())
            throw new UnsupportedStoreVersionException();
        T value = values.get(owner);
        if (value != null) {
            touch(owner);
            return value;
        }
        if (closing || closed) throw new IllegalStateException("Store is closed.");
        Path target = file(owner);
        try {
            if (files.size(target) > codec.maxBytes()) {
                readOnly.put(owner, StoreReadOnlyReason.OVERSIZED);
                if (policy.backupOversizedOnLoad()) backup(owner, target);
                return adopt(owner, fresh());
            }
        } catch (NoSuchFileException absent) {
            return adopt(owner, fresh());
        } catch (IOException | RuntimeException failure) {
            return unreadable(owner);
        }
        OwnerFileOperations.ReadAttempt attempt = new OwnerFileOperations.ReadAttempt();
        boolean opened = false;
        try (Reader reader = files.reader(target, codec.maxBytes())) {
            opened = true;
            value = codec.load(attempt.observe(reader));
            if (attempt.failure != null) throw attempt.failure;
            if (value == null) throw new IllegalArgumentException("Empty owner file.");
            return adopt(owner, value);
        } catch (UnsupportedStoreVersionException unsupported) {
            readOnly.put(owner, StoreReadOnlyReason.UNSUPPORTED);
            if (policy.emptyOnUnsupportedVersion()) return adopt(owner, fresh());
            throw unsupported;
        } catch (OwnerFileOperations.OversizedInputException oversized) {
            readOnly.put(owner, StoreReadOnlyReason.OVERSIZED);
            if (policy.backupOversizedOnLoad()) backup(owner, target);
            return adopt(owner, fresh());
        } catch (IOException failure) {
            if (!opened || (attempt.failure != null && !(attempt.failure instanceof CharacterCodingException)))
                return unreadable(owner);
            readOnly.put(owner, StoreReadOnlyReason.CORRUPT);
            backup(owner, target);
            return adopt(owner, fresh());
        } catch (RuntimeException | StackOverflowError corrupt) {
            // A streaming codec may wrap or swallow the reader's exception. Parser failures alone are corruption.
            if (attempt.failure instanceof OwnerFileOperations.OversizedInputException) {
                readOnly.put(owner, StoreReadOnlyReason.OVERSIZED);
                if (policy.backupOversizedOnLoad()) backup(owner, target);
                return adopt(owner, fresh());
            }
            if (attempt.failure != null && !(attempt.failure instanceof CharacterCodingException))
                return unreadable(owner);
            readOnly.put(owner, StoreReadOnlyReason.CORRUPT);
            backup(owner, target);
            return adopt(owner, fresh());
        }
    }

    private T unreadable(UUID owner) {
        readOnly.put(owner, StoreReadOnlyReason.READ_FAILED);
        failures.put(owner, StoreFailureKind.READ_FAILED);
        return adopt(owner, fresh());
    }

    public synchronized StoreWriteStatus status(UUID owner) {
        T value = values.get(owner);
        long saved = savedRevision.getOrDefault(owner, 0L);
        return new StoreWriteStatus(
                value == null ? saved : codec.revision(value),
                saved,
                pending.contains(owner),
                failures.get(owner),
                readOnly.get(owner));
    }

    /**
     * Visits every value this store has already loaded, on the owning thread. The callback runs under the store lock:
     * it must not add or load a record, call back into the store, or touch disk. The seam exists so a live-config
     * change can reach loaded values without exposing the map or creating a second owner cache.
     */
    public synchronized void forEachLoaded(java.util.function.BiConsumer<UUID, T> action) {
        java.util.Objects.requireNonNull(action, "action");
        for (Map.Entry<UUID, T> entry : values.entrySet()) {
            action.accept(entry.getKey(), entry.getValue());
        }
    }

    /** One status per loaded owner, for a runtime health view that must not read the records themselves. */
    public synchronized java.util.Map<UUID, StoreWriteStatus> statuses() {
        java.util.Map<UUID, StoreWriteStatus> out = new java.util.LinkedHashMap<>();
        for (UUID owner : values.keySet()) {
            out.put(owner, status(owner));
        }
        return out;
    }

    /** Ordinary flushes capture snapshots without waiting for disk. */
    public synchronized void flushIfDue(long nowMillis) {
        if (closing || closed) return;
        long now = Math.max(lastFlush, nowMillis);
        if (now - lastFlush < FLUSH_INTERVAL_MS) return;
        lastFlush = now;
        failedRevision.clear();
        queueDirty(true);
    }

    public void flushIfDue() {
        flushIfDue(clock.getAsLong());
    }

    public synchronized void flushAll() {
        if (closing || closed) return;
        failedRevision.clear();
        queueDirty(false);
    }

    public synchronized boolean dirty(UUID owner) {
        return status(owner).dirty();
    }

    /** Explicit domain-authorized repair first protects the original, then makes the loaded value writable. */
    public synchronized boolean repairOwner(UUID owner) {
        T value = book(owner);
        StoreReadOnlyReason reason = readOnly.get(owner);
        if (reason == null || !policy.canRepair(reason)) return false;
        Path target = file(owner);
        if (!backup(owner, target)) return false;
        readOnly.remove(owner);
        failures.remove(owner);
        failedRevision.remove(owner);
        savedRevision.put(owner, -1L);
        return true;
    }

    /** Final caller-thread snapshot/wait loop, bounded even if a borrowed executor never completes. */
    @Override
    public void close() {
        synchronized (this) {
            if (closing || closed) return;
            closing = true;
            failedRevision.clear();
        }
        try {
            if (waitOnClose) awaitFinalWrites();
            else
                synchronized (this) {
                    queueDirty(false);
                }
        } finally {
            synchronized (this) {
                closed = true;
                closing = false;
            }
            if (ownership == WriterOwnership.OWNED) writer.close();
        }
    }

    private T fresh() {
        return codec.load((String) null);
    }

    private T adopt(UUID owner, T value) {
        if (!values.containsKey(owner)) ownerOrder.add(owner);
        values.put(owner, value);
        long revision = codec.revision(value);
        // A load-time prune is already a difference from the file; marking revision-1 schedules one rewrite.
        savedRevision.put(owner, codec.rewriteAfterLoad(value) ? revision - 1 : revision);
        touch(owner);
        evictIdle(owner);
        return value;
    }

    private void touch(UUID owner) {
        lastAccess.put(owner, ++accessCounter);
    }

    /**
     * Bounds resident books by dropping the least recently accessed clean book. Dirty, pending, read-only and
     * failed entries are never dropped, so eviction cannot lose unsaved data or a recovery status.
     */
    private void evictIdle(UUID keep) {
        while (values.size() > MAX_LOADED_BOOKS) {
            UUID victim = null;
            long oldest = Long.MAX_VALUE;
            for (UUID owner : values.keySet()) {
                if (owner.equals(keep) || !evictable(owner)) continue;
                long accessed = lastAccess.getOrDefault(owner, 0L);
                if (victim == null || accessed < oldest) {
                    victim = owner;
                    oldest = accessed;
                }
            }
            if (victim == null) return;
            values.remove(victim);
            ownerOrder.remove(victim);
            lastAccess.remove(victim);
            savedRevision.remove(victim);
            failedRevision.remove(victim);
            failures.remove(victim);
        }
    }

    private boolean evictable(UUID owner) {
        if (pinned.contains(owner)
                || pending.contains(owner)
                || readOnly.containsKey(owner)
                || failures.containsKey(owner)) {
            return false;
        }
        T value = values.get(owner);
        if (value == null) return false;
        return codec.revision(value) == savedRevision.getOrDefault(owner, 0L);
    }

    private void queueDirty() {
        queueDirty(false);
    }

    private void queueDirty(boolean sharedBounded) {
        int captured = 0;
        int attempts = 0;
        int inspected = 0;
        long capturedBytes = 0;
        CaptureAllowance allowance = sharedBounded ? CAPTURE_ALLOWANCE.get() : null;
        int captureLimit = MAX_CAPTURES_PER_FLUSH;
        long byteLimit = MAX_CAPTURE_BYTES_PER_FLUSH;
        if (allowance != null) {
            captureLimit = Math.max(0, Math.min(SHARED_CALL_CAPTURES, allowance.captures));
            byteLimit = Math.max(0L, Math.min(SHARED_CALL_BYTES, allowance.bytes));
            if (captureLimit == 0 || (allowance.bytes <= 0 && capturedBytes >= byteLimit)) {
                lastCaptureCount = 0;
                lastCaptureBytes = 0;
                lastCaptureAttempts = 0;
                lastInspected = 0;
                return;
            }
        }
        int total = ownerOrder.size();
        if (total > 0) {
            int start = Math.floorMod(scanCursor, total);
            int index = start;
            int visited = 0;
            while (visited < total
                    && inspected < MAX_INSPECTED_PER_FLUSH
                    && attempts < captureLimit
                    && (captured == 0 || capturedBytes < byteLimit)) {
                UUID owner = ownerOrder.get(index);
                index = (index + 1) % total;
                visited++;
                T value = values.get(owner);
                if (value == null) continue;
                inspected++;
                long revision = codec.revision(value);
                if (revision == savedRevision.getOrDefault(owner, 0L)
                        || pending.contains(owner)
                        || readOnly.containsKey(owner)
                        || (failedRevision.getOrDefault(owner, Long.MIN_VALUE) == revision
                                && !retryable(failures.get(owner)))) continue;
                if (attempts >= captureLimit || (captured > 0 && capturedBytes >= byteLimit)) break;
                attempts++;
                final StoreCodec.Encoder deferred;
                final byte[] snapshot;
                final Path target;
                final long snapshotRevision;
                try {
                    deferred = codec.capture(value);
                    target = file(owner);
                    if (deferred == null) {
                        snapshot = policy.encode(value, codec);
                        if (snapshot.length > codec.maxBytes())
                            throw new IllegalArgumentException("Store snapshot exceeds limit.");
                    } else {
                        snapshot = null;
                    }
                    // A policy may evict records while encoding, so its revision is read after the encode.
                    snapshotRevision = codec.revision(value);
                } catch (RuntimeException | StackOverflowError failure) {
                    fail(owner, revision, StoreFailureKind.WRITE_FAILED);
                    continue;
                }
                captured++;
                long size = deferred == null ? snapshot.length : deferred.estimatedBytes();
                capturedBytes += size;
                if (allowance != null) {
                    allowance.captures--;
                    allowance.bytes -= size;
                }
                pending.add(owner);
                boolean accepted;
                try {
                    accepted = writer.trySubmit(
                            deferred == null
                                    ? () -> save(owner, target, snapshotRevision, snapshot)
                                    : () -> encodeAndSave(owner, target, snapshotRevision, deferred));
                } catch (RuntimeException failure) {
                    accepted = false;
                }
                if (!accepted) {
                    pending.remove(owner);
                    fail(owner, snapshotRevision, StoreFailureKind.QUEUE_FULL);
                }
            }
            scanCursor = index;
        }
        lastCaptureCount = captured;
        lastCaptureBytes = capturedBytes;
        lastCaptureAttempts = attempts;
        lastInspected = inspected;
    }

    /** Owners inspected last flush, including clean and failed ones; bounded by the flush scan limit. */
    synchronized int lastInspectedCount() {
        return lastInspected;
    }

    /** Encode attempts last flush, including failed serialization; bounded together with successful bytes. */
    synchronized int lastCaptureAttempts() {
        return lastCaptureAttempts;
    }

    /** How many records the last flush serialized, for the benchmark and tests; the real bound is the constants. */
    synchronized int lastCaptureCount() {
        return lastCaptureCount;
    }

    /** The payload bytes (or capture size hints) the last flush recorded. */
    synchronized long lastCaptureBytes() {
        return lastCaptureBytes;
    }

    /** Encodes one detached snapshot on the writer thread, then writes it through the atomic save path. */
    private void encodeAndSave(UUID owner, Path target, long revision, StoreCodec.Encoder encoder) {
        byte[] snapshot;
        try {
            snapshot = encoder.encode().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            if (snapshot.length > codec.maxBytes()) throw new IllegalArgumentException("Store snapshot exceeds limit.");
        } catch (RuntimeException | StackOverflowError failure) {
            synchronized (this) {
                pending.remove(owner);
                fail(owner, revision, StoreFailureKind.WRITE_FAILED);
                notifyAll();
            }
            return;
        }
        save(owner, target, revision, snapshot);
    }

    private void save(UUID owner, Path target, long revision, byte[] snapshot) {
        boolean saved = false;
        Path temporary = null;
        try {
            temporary = files.temporary(target);
            files.write(temporary, snapshot);
            files.replace(temporary, target);
            saved = true;
        } catch (IOException | RuntimeException failure) {
            // Only typed diagnostics escape the I/O layer.
        } finally {
            if (temporary != null) {
                try {
                    files.cleanup(temporary);
                } catch (IOException | RuntimeException ignored) {
                    LOGGER.warn("Could not remove owner store temporary file");
                }
            }
            synchronized (this) {
                pending.remove(owner);
                if (saved) {
                    savedRevision.put(owner, revision);
                    failures.remove(owner);
                    failedRevision.remove(owner);
                } else fail(owner, revision, StoreFailureKind.WRITE_FAILED);
                notifyAll();
            }
        }
    }

    private void fail(UUID owner, long revision, StoreFailureKind failure) {
        failedRevision.put(owner, revision);
        failures.put(owner, failure);
    }

    private void awaitFinalWrites() {
        long deadline = System.nanoTime() + closeTimeout.toNanos();
        synchronized (this) {
            while (true) {
                queueDirty();
                if (!hasRetryableWork()) return;
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    markTimeout();
                    return;
                }
                try {
                    wait(Math.max(1, Math.min(50, remaining / 1_000_000)));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    markTimeout();
                    return;
                }
            }
        }
    }

    /** True while an owner still has a revision that may yet be written or retried. */
    private synchronized boolean hasRetryableWork() {
        for (Map.Entry<UUID, T> entry : values.entrySet()) {
            UUID owner = entry.getKey();
            long revision = codec.revision(entry.getValue());
            if (revision == savedRevision.getOrDefault(owner, 0L) || readOnly.containsKey(owner)) continue;
            if (pending.contains(owner)) return true;
            StoreFailureKind failure = failures.get(owner);
            if (failedRevision.getOrDefault(owner, Long.MIN_VALUE) == revision && !retryable(failure)) continue;
            return true;
        }
        return false;
    }

    /** Only queue saturation is transient; every other failure stays reported until an explicit repair. */
    private static boolean retryable(StoreFailureKind failure) {
        return failure == StoreFailureKind.QUEUE_FULL;
    }

    private void markTimeout() {
        for (Map.Entry<UUID, T> entry : values.entrySet()) {
            UUID owner = entry.getKey();
            long revision = codec.revision(entry.getValue());
            if (revision == savedRevision.getOrDefault(owner, 0L) || readOnly.containsKey(owner)) continue;
            StoreFailureKind failure = failures.get(owner);
            if (failure != null && !retryable(failure)) continue;
            failures.put(owner, StoreFailureKind.SHUTDOWN_TIMEOUT);
            failedRevision.put(owner, revision);
        }
    }

    private Path file(UUID owner) {
        String name = fileNames.apply(owner);
        if (name == null || !name.matches("[a-zA-Z0-9-]+\\.json"))
            throw new IllegalArgumentException("Invalid store filename.");
        return dir.resolve(name);
    }

    private boolean backup(UUID owner, Path target) {
        try {
            files.backup(target, target.resolveSibling(target.getFileName() + ".bak"));
            return true;
        } catch (IOException | RuntimeException failure) {
            readOnly.put(owner, StoreReadOnlyReason.BACKUP_FAILED);
            failures.put(owner, StoreFailureKind.BACKUP_FAILED);
            return false;
        }
    }
}
