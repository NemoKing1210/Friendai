package dev.friendai.infrastructure.persistence.transcript;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.memory.transcript.Speaker;
import dev.friendai.features.memory.transcript.TranscriptBook;
import dev.friendai.features.memory.transcript.TranscriptEntry;
import dev.friendai.features.memory.transcript.TranscriptLimits;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.foundation.persistence.StoreFailureKind;
import dev.friendai.foundation.persistence.StoreReadOnlyReason;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TranscriptStoreTest {
    @TempDir
    Path temp;

    private static void say(TranscriptStore store, UUID owner, String text) {
        store.book(owner).add(UUID.randomUUID(), "Alex", Speaker.PLAYER, text, 1_000);
    }

    @Test
    void missingFileWritesNothing() {
        Path dir = temp.resolve("transcript");
        try (TranscriptStore store = new TranscriptStore(dir, TranscriptLimits.DEFAULTS)) {
            assertTrue(store.book(UUID.randomUUID()).snapshot().isEmpty());
        }
        assertFalse(Files.exists(dir));
    }

    @Test
    void transcriptSurvivesARestart() {
        Path dir = temp.resolve("transcript");
        UUID owner = UUID.randomUUID();
        // Fixture lines are stamped at 1_000; the clock keeps them inside the default seven-day window.
        try (TranscriptStore store = new TranscriptStore(dir, () -> TranscriptLimits.DEFAULTS, () -> 2_000)) {
            say(store, owner, "hello");
            store.flushAll();
        }
        try (TranscriptStore store = new TranscriptStore(dir, () -> TranscriptLimits.DEFAULTS, () -> 2_000)) {
            assertEquals(
                    List.of("hello"),
                    store.book(owner).snapshot().stream()
                            .map(TranscriptEntry::text)
                            .toList());
        }
    }

    @Test
    void futureVersionStaysUntouchedAndReadOnly() throws IOException {
        Path dir = temp.resolve("transcript");
        Files.createDirectories(dir);
        UUID owner = UUID.randomUUID();
        String future = "{\"version\":99,\"nextId\":1,\"entries\":[]}";
        Files.writeString(dir.resolve(owner + ".json"), future);
        try (TranscriptStore store = new TranscriptStore(dir, TranscriptLimits.DEFAULTS)) {
            say(store, owner, "hello");
            assertEquals(StoreReadOnlyReason.UNSUPPORTED, store.status(owner).readOnlyReason());
            store.applyLimits(2_000);
            store.flushAll();
        }
        assertEquals(future, Files.readString(dir.resolve(owner + ".json")));
    }

    @Test
    void corruptFileIsBackedUpBeforeTheBookStartsEmpty() throws IOException {
        Path dir = temp.resolve("transcript");
        Files.createDirectories(dir);
        UUID owner = UUID.randomUUID();
        Files.writeString(dir.resolve(owner + ".json"), "{\"version\":0,\"entries\":[]}");
        try (TranscriptStore store = new TranscriptStore(dir, TranscriptLimits.DEFAULTS)) {
            assertTrue(store.book(owner).snapshot().isEmpty());
            assertEquals(StoreReadOnlyReason.CORRUPT, store.status(owner).readOnlyReason());
        }
        assertTrue(Files.exists(dir.resolve(owner + ".json.bak")));
    }

    @Test
    void oversizedFileIsNeverOverwritten() throws IOException {
        Path dir = temp.resolve("transcript");
        Files.createDirectories(dir);
        UUID owner = UUID.randomUUID();
        TranscriptLimits tiny = new TranscriptLimits(8, 40, 10_000, 64);
        String huge = "x".repeat(65);
        Files.writeString(dir.resolve(owner + ".json"), huge);
        try (TranscriptStore store = new TranscriptStore(dir, tiny)) {
            say(store, owner, "hello");
            assertEquals(StoreReadOnlyReason.OVERSIZED, store.status(owner).readOnlyReason());
            store.flushAll();
        }
        assertEquals(huge, Files.readString(dir.resolve(owner + ".json")));
    }

    @Test
    void aLoweredCapAppliesToAnExistingFile() {
        Path dir = temp.resolve("transcript");
        UUID owner = UUID.randomUUID();
        try (TranscriptStore store = new TranscriptStore(dir, TranscriptLimits.DEFAULTS)) {
            for (int i = 0; i < 6; i++) say(store, owner, "line " + i);
            store.flushAll();
        }
        TranscriptLimits lowered = new TranscriptLimits(3, 400, 0, 2L * 1024 * 1024);
        try (TranscriptStore store = new TranscriptStore(dir, lowered)) {
            assertEquals(3, store.book(owner).snapshot().size());
            assertEquals("line 5", store.book(owner).snapshot().getLast().text());
        }
    }

    @Test
    void aLoweredCapReachesABookThatIsAlreadyLoaded() {
        Path dir = temp.resolve("transcript");
        UUID owner = UUID.randomUUID();
        AtomicReference<TranscriptLimits> limits =
                new AtomicReference<>(new TranscriptLimits(10, 40, 10_000, 2L * 1024 * 1024));
        try (TranscriptStore store = new TranscriptStore(dir, limits::get)) {
            for (int i = 0; i < 6; i++) {
                say(store, owner, "line " + i);
            }
            TranscriptBook live = store.book(owner);
            long nextId = live.nextId();

            limits.set(new TranscriptLimits(3, 5, 10_000, 2L * 1024 * 1024));
            store.applyLimits(2_000);

            assertSame(live, store.book(owner), "the loaded book keeps its identity");
            assertEquals(
                    List.of(4L, 5L, 6L),
                    live.snapshot().stream().map(TranscriptEntry::id).toList());
            assertEquals("line…", live.snapshot().getLast().text());
            assertEquals(
                    nextId,
                    live.add(owner, "Alex", Speaker.PLAYER, "next", 2_500).id());
            store.flushAll();
        }
        TranscriptLimits reloaded = new TranscriptLimits(3, 5, 10_000, 2L * 1024 * 1024);
        try (TranscriptStore store = new TranscriptStore(dir, () -> reloaded, () -> 3_000)) {
            assertEquals(
                    List.of(5L, 6L, 7L),
                    store.book(owner).snapshot().stream()
                            .map(TranscriptEntry::id)
                            .toList());
        }
    }

    @Test
    void aFileCapTooSmallForTheSnapshotFailsTypedAndKeepsTheData() throws Exception {
        Path dir = temp.resolve("transcript");
        UUID owner = UUID.randomUUID();
        AtomicReference<TranscriptLimits> limits =
                new AtomicReference<>(new TranscriptLimits(10, 40, 0, 2L * 1024 * 1024));
        try (TranscriptStore store = new TranscriptStore(dir, limits::get)) {
            say(store, owner, "hello");
            limits.set(new TranscriptLimits(10, 40, 0, 8));
            store.applyLimits(2_000);
            store.flushAll();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (store.status(owner).failure() == null && System.nanoTime() < deadline) Thread.sleep(5);

            assertEquals(StoreFailureKind.WRITE_FAILED, store.status(owner).failure());
            assertTrue(store.dirty(owner), "the unwritten revision stays dirty");
            assertEquals("hello", store.book(owner).snapshot().getFirst().text());
        }
    }

    @Test
    void aSiblingsPrivateLineReloadsWithoutBecomingSharedHistory() {
        Path dir = temp.resolve("transcript");
        UUID owner = UUID.randomUUID();
        CompanionId first = CompanionId.create();
        CompanionId second = CompanionId.create();
        // Fixture lines are stamped at 1_000; the clock keeps them inside the default seven-day window.
        try (TranscriptStore store = new TranscriptStore(dir, () -> TranscriptLimits.DEFAULTS, () -> 2_000)) {
            store.book(owner).add(owner, "Alex", Speaker.PLAYER, "shared order", 1_000);
            store.book(owner).add(owner, "Alex", Speaker.PLAYER, "first's private line", 1_000, Audience.NEARBY, first);
            store.book(owner)
                    .add(owner, "Alex", Speaker.PLAYER, "second's private line", 1_000, Audience.NEARBY, second);
            store.flushAll();
        }
        try (TranscriptStore store = new TranscriptStore(dir, () -> TranscriptLimits.DEFAULTS, () -> 2_000)) {
            TranscriptBook reloaded = store.book(owner);
            assertEquals(
                    // A companion reads its own lines plus the owner-wide history; it never reads a sibling's.
                    List.of("shared order", "first's private line"),
                    reloaded.query(owner, Long.MIN_VALUE, 0, 10, false, first).stream()
                            .map(TranscriptEntry::text)
                            .toList(),
                    "the first companion reads its own line and never its sibling's");
            assertEquals(
                    List.of("shared order", "first's private line", "second's private line"),
                    reloaded.query(owner, Long.MIN_VALUE, 0, 10, false, null).stream()
                            .map(TranscriptEntry::text)
                            .toList(),
                    "the owner's overview still reads every line, tagged or not");
            assertEquals(
                    List.of("shared order", "second's private line"),
                    reloaded.query(owner, Long.MIN_VALUE, 0, 10, false, second).stream()
                            .map(TranscriptEntry::text)
                            .toList());
        }
    }

    @Test
    void anIdleBookExpiresLinesWithoutAWriteAndTheFlushRewritesTheFile() throws IOException {
        Path dir = temp.resolve("transcript");
        UUID owner = UUID.randomUUID();
        AtomicLong clock = new AtomicLong(1_000);
        TranscriptLimits limits = new TranscriptLimits(10, 40, 5_000, 2L * 1024 * 1024);
        try (TranscriptStore store = new TranscriptStore(dir, () -> limits, clock::get)) {
            store.book(owner).add(owner, "Alex", Speaker.PLAYER, "hello", clock.get());
            store.flushAll();
            long revision = store.book(owner).revision();

            clock.set(7_000);
            store.maintain(clock.get());

            assertTrue(store.book(owner).snapshot().isEmpty(), "the aged line is gone without a new message");
            assertTrue(store.book(owner).revision() > revision, "an open panel sees a new revision");
            assertTrue(store.dirty(owner), "the removal waits for the next flush");
            store.flushAll();
            assertEquals(0, store.book(owner).snapshot().size());
        }
        try (TranscriptStore store = new TranscriptStore(dir, () -> limits, clock::get)) {
            assertTrue(store.book(owner).snapshot().isEmpty(), "the flushed file no longer holds the line");
        }
    }

    @Test
    void aPinnedBookIsNotDetachedByOwnerStoreEviction() {
        Path dir = temp.resolve("transcript");
        UUID pinnedOwner = UUID.randomUUID();
        try (TranscriptStore store = new TranscriptStore(dir, TranscriptLimits.DEFAULTS)) {
            TranscriptBook pinned = store.book(pinnedOwner);
            store.pinOwner(pinnedOwner);
            // Push the cache past its resident bound with other owners' books.
            for (int i = 0; i < 70; i++) {
                store.book(UUID.randomUUID());
            }

            pinned.add(pinnedOwner, "Alex", Speaker.PLAYER, "a line after the cache filled", 1_000L);

            assertSame(pinned, store.book(pinnedOwner), "the live book stays the resident one");
            assertEquals(
                    List.of("a line after the cache filled"),
                    store.book(pinnedOwner).query(pinnedOwner, Long.MIN_VALUE, 0, 10, false, null).stream()
                            .map(TranscriptEntry::text)
                            .toList(),
                    "a write through the pinned observer is visible through the store");
            store.unpinOwner(pinnedOwner);
        }
    }

    @Test
    void maintenanceRunsAtMostOnceASecond() {
        Path dir = temp.resolve("transcript");
        UUID owner = UUID.randomUUID();
        AtomicLong clock = new AtomicLong(7_000);
        TranscriptLimits limits = new TranscriptLimits(10, 40, 5_000, 2L * 1024 * 1024);
        try (TranscriptStore store = new TranscriptStore(dir, () -> limits, clock::get)) {
            store.book(owner);
            store.maintain(clock.get());
            // A line already past the window, added after the sweep: the same second must not sweep again.
            store.book(owner).add(owner, "Alex", Speaker.PLAYER, "stale", 1_000);
            store.maintain(clock.get());
            assertEquals(1, store.book(owner).snapshot().size(), "no second sweep inside the same second");
            store.maintain(8_000);
            assertTrue(store.book(owner).snapshot().isEmpty(), "the next second sweeps the expired line");
        }
    }

    @Test
    void aFileWithOnlyExpiredEntriesIsRewrittenAfterLoad() throws IOException {
        Path dir = temp.resolve("transcript");
        UUID owner = UUID.randomUUID();
        TranscriptLimits limits = new TranscriptLimits(10, 40, 5_000, 2L * 1024 * 1024);
        AtomicLong clock = new AtomicLong(1_000);
        try (TranscriptStore store = new TranscriptStore(dir, () -> limits, clock::get)) {
            store.book(owner).add(owner, "Alex", Speaker.PLAYER, "expired", 1_000);
            store.flushAll();
        }
        clock.set(9_000);
        try (TranscriptStore store = new TranscriptStore(dir, () -> limits, clock::get)) {
            assertTrue(store.book(owner).snapshot().isEmpty(), "the expired line is pruned at load");
            assertTrue(store.dirty(owner), "the pruned book is scheduled for one rewrite");
            store.flushAll();
        }
        String persisted = Files.readString(dir.resolve(owner + ".json"));
        assertTrue(
                persisted.replace(" ", "").contains("\"entries\":[]"),
                "the next flush rewrote the pruned file without a new message: " + persisted);
        try (TranscriptStore store = new TranscriptStore(dir, () -> limits, clock::get)) {
            assertTrue(store.book(owner).snapshot().isEmpty());
            assertFalse(store.dirty(owner), "the rewritten file needs no further write");
        }
    }

    @Test
    void aFileLoadedAfterOfflineTimeDropsTheExpiredPartBeforeTheFirstRead() {
        Path dir = temp.resolve("transcript");
        UUID owner = UUID.randomUUID();
        TranscriptLimits limits = new TranscriptLimits(10, 40, 5_000, 2L * 1024 * 1024);
        AtomicLong clock = new AtomicLong(1_000);
        try (TranscriptStore store = new TranscriptStore(dir, () -> limits, clock::get)) {
            store.book(owner).add(owner, "Alex", Speaker.PLAYER, "old", 1_000);
            store.book(owner).add(owner, "Alex", Speaker.PLAYER, "new", 4_500);
            store.flushAll();
        }
        clock.set(9_000);
        try (TranscriptStore store = new TranscriptStore(dir, () -> limits, clock::get)) {
            assertEquals(
                    List.of("new"),
                    store.book(owner).snapshot().stream()
                            .map(TranscriptEntry::text)
                            .toList());
            assertEquals(2L, store.book(owner).snapshot().getFirst().id(), "ids of kept entries never move");
        }
    }

    @Test
    void aLoweredRetentionAppliesToALoadedBook() {
        Path dir = temp.resolve("transcript");
        UUID owner = UUID.randomUUID();
        AtomicLong clock = new AtomicLong(1_000);
        AtomicReference<TranscriptLimits> limits =
                new AtomicReference<>(new TranscriptLimits(10, 40, 0, 2L * 1024 * 1024));
        try (TranscriptStore store = new TranscriptStore(dir, limits::get, clock::get)) {
            store.book(owner).add(owner, "Alex", Speaker.PLAYER, "early", 1_000);
            store.book(owner).add(owner, "Alex", Speaker.PLAYER, "late", 9_000);

            limits.set(new TranscriptLimits(10, 40, 5_000, 2L * 1024 * 1024));
            store.applyLimits(10_000);

            assertEquals(
                    List.of("late"),
                    store.book(owner).snapshot().stream()
                            .map(TranscriptEntry::text)
                            .toList());
        }
    }

    @Test
    void ownerFilesAreIsolated() {
        Path dir = temp.resolve("transcript");
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        try (TranscriptStore store = new TranscriptStore(dir, TranscriptLimits.DEFAULTS)) {
            say(store, first, "hello");
            assertTrue(store.book(second).snapshot().isEmpty());
        }
    }
}
