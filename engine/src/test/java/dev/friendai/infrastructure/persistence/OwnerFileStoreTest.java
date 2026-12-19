package dev.friendai.infrastructure.persistence;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.persistence.StoreCodec;
import dev.friendai.foundation.persistence.StoreFailureKind;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OwnerFileStoreTest {
    @TempDir
    Path temp;

    /** Mutable test value; the revision advances with every increment and is not persisted. */
    private static final class Counter {
        private int value;
        private long revision;

        int value() {
            return value;
        }

        long revision() {
            return revision;
        }

        void increment() {
            value++;
            revision++;
        }
    }

    private static final StoreCodec<Counter> COUNTER_CODEC = new StoreCodec<>() {
        @Override
        public Counter load(String json) {
            Counter counter = new Counter();
            if (json != null) counter.value = Integer.parseInt(json.trim());
            return counter;
        }

        @Override
        public String save(Counter counter) {
            return Integer.toString(counter.value);
        }

        @Override
        public long revision(Counter counter) {
            return counter.revision();
        }

        @Override
        public long maxBytes() {
            return 64;
        }
    };

    private static class DeferredCounterCodec implements StoreCodec<Counter> {
        final AtomicInteger encodes = new AtomicInteger();
        final AtomicReference<Thread> encoderThread = new AtomicReference<>();

        @Override
        public Counter load(String json) {
            Counter counter = new Counter();
            if (json != null) counter.value = Integer.parseInt(json.trim());
            return counter;
        }

        @Override
        public String save(Counter counter) {
            throw new AssertionError("a capture-aware codec must not encode inline");
        }

        @Override
        public StoreCodec.Encoder capture(Counter counter) {
            int value = counter.value();
            return new StoreCodec.Encoder(16L, () -> {
                encodes.incrementAndGet();
                encoderThread.set(Thread.currentThread());
                return Integer.toString(value);
            });
        }

        @Override
        public long revision(Counter counter) {
            return counter.revision();
        }

        @Override
        public long maxBytes() {
            return 64;
        }
    }

    @Test
    void theLeastRecentlyUsedCleanBookIsEvictedAndReloadedWithoutLoss() {
        Path dir = temp.resolve("evict-clean");
        UUID firstId = new UUID(100, 0);
        try (OwnerFileStore<Counter> store = new OwnerFileStore<>(dir, COUNTER_CODEC, Runnable::run, () -> 0L, true)) {
            Counter first = store.book(firstId);
            first.increment();
            store.flushAll();
            for (int i = 1; i <= OwnerFileStore.MAX_LOADED_BOOKS; i++) {
                Counter counter = store.book(new UUID(100, i));
                counter.increment();
                store.flushAll();
            }

            Counter reloaded = store.book(firstId);
            assertNotSame(first, reloaded, "the clean least-recently-used book was dropped from memory");
            assertEquals(1, reloaded.value(), "the reloaded book keeps its saved data");
        }
    }

    @Test
    void aPinnedBookSurvivesIdleEvictionWhileItsSessionHoldsIt() {
        Path dir = temp.resolve("evict-pinned");
        UUID pinnedId = new UUID(150, 0);
        try (OwnerFileStore<Counter> store = new OwnerFileStore<>(dir, COUNTER_CODEC, Runnable::run, () -> 0L, true)) {
            Counter pinned = store.book(pinnedId);
            pinned.increment();
            store.flushAll();
            store.pin(pinnedId);
            for (int i = 1; i <= OwnerFileStore.MAX_LOADED_BOOKS + 4; i++) {
                Counter counter = store.book(new UUID(150, i));
                counter.increment();
                store.flushAll();
            }

            assertSame(pinned, store.book(pinnedId), "a pinned book is never evicted under a live session");
            pinned.increment();
            store.flushAll();
            assertEquals(2, store.book(pinnedId).value(), "writes through the live reference are persisted");
            store.unpin(pinnedId);
        }
    }

    @Test
    void aDirtyBookIsNeverEvicted() {
        Path dir = temp.resolve("evict-dirty");
        UUID dirtyId = new UUID(200, 0);
        try (OwnerFileStore<Counter> store = new OwnerFileStore<>(dir, COUNTER_CODEC, Runnable::run, () -> 0L, true)) {
            Counter dirty = store.book(dirtyId);
            dirty.increment();
            for (int i = 1; i <= OwnerFileStore.MAX_LOADED_BOOKS + 4; i++) {
                store.book(new UUID(200, i));
            }
            assertSame(dirty, store.book(dirtyId), "a dirty book is untouched by idle eviction");
        }
    }

    @Test
    void writeAndBackupForceData() throws IOException {
        Path dir = temp.resolve("force");
        Files.createDirectories(dir);
        class CountingOperations extends OwnerFileOperations {
            int forces;

            @Override
            void force(java.nio.channels.FileChannel channel) throws IOException {
                forces++;
                super.force(channel);
            }
        }
        CountingOperations operations = new CountingOperations();
        Path temporary = dir.resolve("value.tmp");
        Files.writeString(temporary, "");
        operations.write(temporary, "hello".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(1, operations.forces, "the temporary file was forced before replacement");
        assertEquals("hello", Files.readString(temporary));
        Path source = dir.resolve("source.json");
        Files.writeString(source, "original");
        Path backup = dir.resolve("source.json.bak");
        operations.backup(source, backup);
        assertEquals(2, operations.forces, "the backup copy was forced before use");
        assertEquals("original", Files.readString(backup));
    }

    @Test
    void deferredCaptureWaitsForTheWriterStepAndKeepsItsSnapshot() throws IOException {
        Path dir = temp.resolve("deferred");
        ManualExecutor executor = new ManualExecutor();
        DeferredCounterCodec codec = new DeferredCounterCodec();
        UUID owner = UUID.randomUUID();
        try (OwnerFileStore<Counter> store = new OwnerFileStore<>(dir, codec, executor, () -> 0L, false)) {
            store.book(owner).increment();
            store.flushAll();
            assertEquals(0, codec.encodes.get(), "the flush captures without encoding");
            assertTrue(store.status(owner).pending());
            store.book(owner).increment();
            executor.runNext();
            assertEquals(1, codec.encodes.get());
            assertEquals("1", Files.readString(dir.resolve(owner + ".json")), "the captured snapshot is written");
            assertTrue(store.dirty(owner), "a newer revision stays dirty");
            store.flushAll();
            executor.runNext();
            assertEquals("2", Files.readString(dir.resolve(owner + ".json")));
            assertFalse(store.dirty(owner));
        }
    }

    @Test
    void deferredCaptureEncodesOnTheWriterThread() throws Exception {
        Path dir = temp.resolve("deferred-thread");
        DeferredCounterCodec codec = new DeferredCounterCodec();
        UUID owner = UUID.randomUUID();
        try (OwnerFileStore<Counter> store = OwnerFileStore.withWriterThread(dir, codec)) {
            store.book(owner).increment();
            store.flushAll();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (store.dirty(owner) && System.nanoTime() < deadline) Thread.sleep(5);
            assertFalse(store.dirty(owner));
            assertEquals(1, codec.encodes.get());
            assertTrue(codec.encoderThread.get() != null, "the encoder ran");
            assertTrue(
                    codec.encoderThread.get() != Thread.currentThread(),
                    "encoding runs on the writer thread, not the server thread");
        }
        assertEquals("1", Files.readString(dir.resolve(owner + ".json")));
    }

    @Test
    void deferredEncodeFailureAndOversizeBecomeWriteFailures() {
        Path dir = temp.resolve("deferred-fail");
        UUID failingOwner = new UUID(0, 1);
        UUID oversizedOwner = new UUID(0, 2);
        StoreCodec<Counter> codec = new DeferredCounterCodec() {
            @Override
            public StoreCodec.Encoder capture(Counter counter) {
                if (counter.value() == 2) return new StoreCodec.Encoder(16L, () -> "x".repeat(65));
                return new StoreCodec.Encoder(16L, () -> {
                    throw new IllegalStateException("boom");
                });
            }
        };
        try (OwnerFileStore<Counter> store = new OwnerFileStore<>(dir, codec, Runnable::run, () -> 0L, true)) {
            store.book(failingOwner).increment();
            store.book(oversizedOwner).increment();
            store.book(oversizedOwner).increment();
            store.flushAll();

            var failed = store.status(failingOwner);
            assertEquals(StoreFailureKind.WRITE_FAILED, failed.failure());
            assertFalse(failed.pending());
            assertTrue(store.dirty(failingOwner));
            var oversized = store.status(oversizedOwner);
            assertEquals(StoreFailureKind.WRITE_FAILED, oversized.failure());
            assertFalse(oversized.pending());
            assertFalse(Files.exists(dir.resolve(failingOwner + ".json")));
            assertFalse(Files.exists(dir.resolve(oversizedOwner + ".json")));
        }
    }

    @Test
    void closeWaitsForAPendingDeferredEncode() throws Exception {
        Path dir = temp.resolve("deferred-close");
        UUID owner = UUID.randomUUID();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        StoreCodec<Counter> codec = new DeferredCounterCodec() {
            @Override
            public StoreCodec.Encoder capture(Counter counter) {
                int value = counter.value();
                return new StoreCodec.Encoder(16L, () -> {
                    started.countDown();
                    try {
                        if (!release.await(5, TimeUnit.SECONDS))
                            throw new IllegalStateException("test encode timed out");
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(interrupted);
                    }
                    return Integer.toString(value);
                });
            }
        };
        OwnerFileStore<Counter> store = OwnerFileStore.withWriterThread(dir, codec);
        try {
            store.book(owner).increment();
            assertTimeout(Duration.ofSeconds(1), store::flushAll);
            assertTrue(started.await(5, TimeUnit.SECONDS));
            Thread closer = new Thread(store::close, "owner-store-close-test");
            closer.start();
            Thread.sleep(50);
            assertTrue(closer.isAlive(), "close waits for the pending deferred encode");
            release.countDown();
            closer.join(5_000);
            assertFalse(closer.isAlive());
        } finally {
            release.countDown();
            store.close();
        }
        assertEquals("1", Files.readString(dir.resolve(owner + ".json")));
    }

    @Test
    void forEachLoadedVisitsOnlyTheValuesThatWereLoaded() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        java.util.Map<UUID, Integer> visited = new java.util.HashMap<>();
        try (OwnerFileStore<Counter> store = OwnerFileStore.withWriterThread(temp, COUNTER_CODEC)) {
            store.forEachLoaded((owner, counter) -> visited.put(owner, counter.value()));
            assertTrue(visited.isEmpty(), "an unopened store has no loaded values");

            store.book(first).increment();
            store.book(first).increment();
            store.forEachLoaded((owner, counter) -> visited.put(owner, counter.value()));
            assertEquals(java.util.Map.of(first, 2), visited, "only the loaded owner is visited");

            store.book(second);
            visited.clear();
            store.forEachLoaded((owner, counter) -> visited.put(owner, counter.value()));
            assertEquals(java.util.Map.of(first, 2, second, 0), visited);
        }
    }

    @Test
    void oversizedOriginalCannotBeOverwrittenAfterMutation() throws IOException {
        UUID owner = UUID.randomUUID();
        Path file = temp.resolve(owner + ".json");
        String original = "9".repeat(65);
        Files.writeString(file, original);
        try (OwnerFileStore<Counter> store = OwnerFileStore.withWriterThread(temp, COUNTER_CODEC)) {
            store.book(owner).increment();
            store.flushAll();
        }
        assertEquals(original, Files.readString(file));
    }

    @Test
    void missingFileDoesNotWrite() {
        Path dir = temp.resolve("store");
        try (OwnerFileStore<Counter> store = OwnerFileStore.withWriterThread(dir, COUNTER_CODEC)) {
            Counter counter = store.book(UUID.randomUUID());
            assertEquals(0, counter.value());
            assertFalse(store.dirty(UUID.randomUUID()));
        }
        assertFalse(Files.exists(dir));
    }

    @Test
    void roundTripRetainsValue() throws IOException {
        Path dir = temp.resolve("roundtrip");
        UUID owner = UUID.randomUUID();
        ManualExecutor executor = new ManualExecutor();
        try (OwnerFileStore<Counter> store = new OwnerFileStore<>(dir, COUNTER_CODEC, executor, () -> 0L, false)) {
            store.book(owner).increment();
            store.book(owner).increment();
            store.flushIfDue(OwnerFileStore.FLUSH_INTERVAL_MS);
            executor.runNext();
            assertFalse(store.dirty(owner));
        }
        assertTrue(Files.exists(dir.resolve(owner + ".json")));
        try (OwnerFileStore<Counter> store = new OwnerFileStore<>(dir, COUNTER_CODEC, executor, () -> 0L, false)) {
            assertEquals(2, store.book(owner).value());
            assertFalse(store.dirty(owner));
        }
    }

    @Test
    void corruptionIsBackedUpAndTheBookStartsEmpty() throws IOException {
        Path dir = temp.resolve("store");
        Files.createDirectories(dir);
        UUID owner = UUID.randomUUID();
        Files.writeString(dir.resolve(owner + ".json"), "{not json");
        try (OwnerFileStore<Counter> store = OwnerFileStore.withWriterThread(dir, COUNTER_CODEC)) {
            assertEquals(0, store.book(owner).value());
        }
        assertTrue(Files.exists(dir.resolve(owner + ".json.bak")));
    }

    @Test
    void oversizedInputRejectedBeforeParsing() throws IOException {
        Path dir = temp.resolve("oversized");
        Files.createDirectories(dir);
        UUID owner = UUID.randomUUID();
        Files.write(dir.resolve(owner + ".json"), new byte[65]);
        AtomicBoolean parsed = new AtomicBoolean();
        StoreCodec<Counter> counting = new StoreCodec<>() {
            @Override
            public Counter load(String json) {
                parsed.set(json != null);
                return COUNTER_CODEC.load(json);
            }

            @Override
            public String save(Counter counter) {
                return COUNTER_CODEC.save(counter);
            }

            @Override
            public long revision(Counter counter) {
                return COUNTER_CODEC.revision(counter);
            }

            @Override
            public long maxBytes() {
                return COUNTER_CODEC.maxBytes();
            }
        };
        try (OwnerFileStore<Counter> store = OwnerFileStore.withWriterThread(dir, counting)) {
            assertEquals(0, store.book(owner).value());
        }
        assertFalse(parsed.get());
        assertTrue(Files.exists(dir.resolve(owner + ".json.bak")));
    }

    @Test
    void newRevisionDuringSaveStaysDirty() {
        Path dir = temp.resolve("dirty");
        ManualExecutor executor = new ManualExecutor();
        UUID owner = UUID.randomUUID();
        try (OwnerFileStore<Counter> store = new OwnerFileStore<>(dir, COUNTER_CODEC, executor, () -> 0L, false)) {
            store.book(owner).increment();
            store.flushIfDue(OwnerFileStore.FLUSH_INTERVAL_MS);
            store.book(owner).increment();

            executor.runNext();

            assertTrue(store.dirty(owner));
            store.flushIfDue(OwnerFileStore.FLUSH_INTERVAL_MS * 2);
            executor.runNext();
            assertFalse(store.dirty(owner));
        }
    }

    @Test
    void rejectedSaveDoesNotEscapeOrClearDirtyRevision() {
        Executor rejecting = command -> {
            throw new RejectedExecutionException("closed writer");
        };
        UUID owner = UUID.randomUUID();
        try (OwnerFileStore<Counter> store =
                new OwnerFileStore<>(temp.resolve("rejected"), COUNTER_CODEC, rejecting, () -> 5_000L, false)) {
            store.book(owner).increment();
            assertDoesNotThrow(() -> store.flushIfDue(5_000));
            assertTrue(store.dirty(owner));
        }
    }

    @Test
    void ownersAreIsolated() {
        try (OwnerFileStore<Counter> store = OwnerFileStore.withWriterThread(temp.resolve("owners"), COUNTER_CODEC)) {
            UUID first = UUID.randomUUID();
            UUID second = UUID.randomUUID();
            store.book(first).increment();
            assertEquals(1, store.book(first).value());
            assertEquals(0, store.book(second).value());
        }
    }

    @Test
    void flushIfDueRespectsTheDebounceInterval() {
        Path dir = temp.resolve("debounce");
        ManualExecutor executor = new ManualExecutor();
        UUID owner = UUID.randomUUID();
        try (OwnerFileStore<Counter> store = new OwnerFileStore<>(dir, COUNTER_CODEC, executor, () -> 0L, false)) {
            store.book(owner).increment();
            store.flushIfDue(1L);
            assertEquals(0, executor.size());

            store.flushIfDue(OwnerFileStore.FLUSH_INTERVAL_MS);
            assertEquals(1, executor.size());
            executor.runNext();

            store.book(owner).increment();
            store.flushIfDue(OwnerFileStore.FLUSH_INTERVAL_MS + 1L);
            assertEquals(0, executor.size());

            store.flushIfDue(OwnerFileStore.FLUSH_INTERVAL_MS * 2);
            assertEquals(1, executor.size());
        }
    }

    @Test
    void flushIfDueReadsTheClock() {
        long[] now = {0L};
        Path dir = temp.resolve("clock");
        ManualExecutor executor = new ManualExecutor();
        UUID owner = UUID.randomUUID();
        try (OwnerFileStore<Counter> store = new OwnerFileStore<>(dir, COUNTER_CODEC, executor, () -> now[0], false)) {
            store.book(owner).increment();
            store.flushIfDue();
            assertEquals(0, executor.size());

            now[0] = OwnerFileStore.FLUSH_INTERVAL_MS;
            store.flushIfDue();
            assertEquals(1, executor.size());
        }
    }

    private static final class ManualExecutor implements Executor {
        private final Queue<Runnable> tasks = new ArrayDeque<>();

        @Override
        public void execute(Runnable command) {
            tasks.add(command);
        }

        void runNext() {
            tasks.remove().run();
        }

        int size() {
            return tasks.size();
        }
    }
}
