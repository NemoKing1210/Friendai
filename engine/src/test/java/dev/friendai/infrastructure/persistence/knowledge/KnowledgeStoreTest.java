package dev.friendai.infrastructure.persistence.knowledge;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.knowledge.*;
import dev.friendai.foundation.persistence.StoreCodec;
import dev.friendai.foundation.persistence.StoreReadOnlyReason;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.infrastructure.persistence.OwnerFileStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KnowledgeStoreTest {
    @TempDir
    Path temp;

    private static ResourceObservation observation(String block, Pos pos, long tick) {
        return new ResourceObservation(block, new ResourceObservation.Location("minecraft:overworld", pos), pos, tick);
    }

    @Test
    void roundTripRetainsSitesAndAliases() {
        ResourceKnowledge original = new ResourceKnowledge(KnowledgeLimits.DEFAULTS);
        long first = original.observe(observation("minecraft:coal_ore", new Pos(0, 10, 0), 1), "coal");
        long second = original.observe(observation("minecraft:coal_ore", new Pos(2, 10, 0), 2), "coal");
        original.observe(observation("minecraft:coal_ore", new Pos(1, 10, 0), 3), "coal");

        ResourceKnowledge restored = ResourceKnowledge.restore(original.snapshot(), KnowledgeLimits.DEFAULTS);

        assertEquals(first, restored.site(first, 3).orElseThrow().id());
        assertEquals(first, restored.site(second, 3).orElseThrow().id());
        assertEquals(3, restored.historicalBlockCount(second));
    }

    @Test
    void depletedSiteSurvivesRoundTrip() {
        ResourceKnowledge original = new ResourceKnowledge(KnowledgeLimits.DEFAULTS);
        long site = original.observe(observation("minecraft:coal_ore", new Pos(0, 10, 0), 1), "coal");
        original.extracted(new ResourceObservation.Location("minecraft:overworld", new Pos(0, 10, 0)), 2);
        ResourceKnowledge restored = ResourceKnowledge.restore(original.snapshot(), KnowledgeLimits.DEFAULTS);
        assertEquals(
                ResourceSite.Availability.DEPLETED,
                restored.site(site, 2).orElseThrow().availability());
    }

    @Test
    void pruningMergedSummaryRemovesItsAliases() {
        ResourceKnowledge book = new ResourceKnowledge(new KnowledgeLimits(4, 2, 4, 2, 4));
        book.observe(observation("minecraft:coal_ore", new Pos(0, 10, 0), 1), "coal");
        long retained = book.observe(observation("minecraft:iron_ore", new Pos(10, 10, 0), 2), "iron");
        long merged = book.observe(observation("minecraft:deepslate_iron_ore", new Pos(12, 10, 0), 3), "iron");
        book.observe(observation("minecraft:iron_ore", new Pos(11, 10, 0), 4), "iron");
        book.observe(observation("minecraft:coal_ore", new Pos(0, 10, 0), 5), "coal");
        book.observe(observation("minecraft:gold_ore", new Pos(30, 10, 0), 6), "gold");

        KnowledgeFile snapshot = book.snapshot();

        assertTrue(retained < merged);
        assertTrue(snapshot.aliases().isEmpty());
        ResourceKnowledge.restore(snapshot, new KnowledgeLimits(4, 2, 4, 2, 4));
    }

    @Test
    void missingFileDoesNotWrite() {
        Path dir = temp.resolve("knowledge");
        UUID owner = UUID.randomUUID();
        try (KnowledgeStore store = new KnowledgeStore(dir, KnowledgeLimits.DEFAULTS)) {
            store.book(owner);
            assertFalse(Files.exists(dir.resolve(owner + ".json")));
        }
    }

    @Test
    void oversizedInputRejectedBeforeParsing() throws IOException {
        Path dir = temp.resolve("oversized");
        Files.createDirectories(dir);
        UUID owner = UUID.randomUUID();
        Path file = dir.resolve(owner + ".json");
        Files.write(file, new byte[8 * 1024 * 1024 + 1]);
        try (KnowledgeStore store = new KnowledgeStore(dir, KnowledgeLimits.DEFAULTS)) {
            assertTrue(store.book(owner).site(1, 0).isEmpty());
        }
    }

    @Test
    void corruptionBackedUp() throws IOException {
        Path dir = temp.resolve("corrupt");
        Files.createDirectories(dir);
        UUID owner = UUID.randomUUID();
        Path file = dir.resolve(owner + ".json");
        Files.writeString(file, "{not json}");
        try (KnowledgeStore store = new KnowledgeStore(dir, KnowledgeLimits.DEFAULTS)) {
            assertTrue(store.book(owner).site(1, 0).isEmpty());
            assertTrue(Files.exists(dir.resolve(owner + ".json.bak")));
        }
    }

    @Test
    void futureFileVersionStaysUntouchedAndReadOnly() throws IOException {
        Path dir = temp.resolve("future-version");
        Files.createDirectories(dir);
        UUID owner = UUID.randomUUID();
        Path file = dir.resolve(owner + ".json");
        Files.writeString(file, "{\"version\":99,\"logicalTick\":0,\"nextSiteId\":1}");
        String old = Files.readString(file);
        try (KnowledgeStore store = new KnowledgeStore(dir, KnowledgeLimits.DEFAULTS)) {
            assertTrue(store.book(owner).site(1, 0).isEmpty());
            assertEquals(StoreReadOnlyReason.UNSUPPORTED, store.status(owner).readOnlyReason());
            store.book(owner).observe(observation("minecraft:coal_ore", new Pos(1, 10, 1), 2), "coal");
            store.flushAll();
        }
        assertEquals(old, Files.readString(file));
        assertFalse(Files.exists(dir.resolve(owner + ".json.bak")));
    }

    @Test
    void olderFileVersionAlsoStartsEmptyAndReadOnly() throws IOException {
        Path dir = temp.resolve("old-version");
        Files.createDirectories(dir);
        UUID owner = UUID.randomUUID();
        Path file = dir.resolve(owner + ".json");
        Files.writeString(file, "{\"version\":1,\"logicalTick\":0,\"nextSiteId\":1}");
        String old = Files.readString(file);
        try (KnowledgeStore store = new KnowledgeStore(dir, KnowledgeLimits.DEFAULTS)) {
            assertTrue(store.book(owner).site(1, 0).isEmpty());
            assertEquals(StoreReadOnlyReason.UNSUPPORTED, store.status(owner).readOnlyReason());
        }
        assertEquals(old, Files.readString(file));
    }

    @Test
    void unknownRegistryIdRetainedAsOpaqueData() {
        ResourceKnowledge book = new ResourceKnowledge(KnowledgeLimits.DEFAULTS);
        book.observe(observation("some_mod:unregistered_ore", new Pos(4, 20, -3), 7), "some_mod:ore");
        assertEquals(
                "some_mod:unregistered_ore",
                book.snapshot().records().getFirst().blockId());
    }

    @Test
    void newRevisionDuringSaveStaysDirty() throws IOException {
        Path dir = temp.resolve("dirty");
        ManualExecutor executor = new ManualExecutor();
        UUID owner = UUID.randomUUID();
        try (KnowledgeStore store = new KnowledgeStore(dir, KnowledgeLimits.DEFAULTS, executor, () -> 0L)) {
            ResourceKnowledge book = store.book(owner);
            book.observe(observation("minecraft:coal_ore", new Pos(0, 10, 0), 1), "coal");
            store.flushIfDue(5_000);
            book.observe(observation("minecraft:coal_ore", new Pos(1, 10, 0), 2), "coal");

            executor.runNext();

            assertTrue(store.dirty(owner));
            store.flushIfDue(10_000);
            executor.runNext();
            assertFalse(store.dirty(owner));
        }
    }

    @Test
    void flushDefersKnowledgeEncodingUntilTheWriterStep() throws IOException {
        Path dir = temp.resolve("deferred");
        UUID owner = UUID.randomUUID();
        ManualExecutor executor = new ManualExecutor();
        AtomicInteger captures = new AtomicInteger();
        OwnerFileStore.Factory factory = new OwnerFileStore.Factory() {
            @Override
            public <V> OwnerFileStore<V> create(Path ignored, StoreCodec<V> codec) {
                StoreCodec<V> wrapped = new StoreCodec<>() {
                    @Override
                    public V load(String json) {
                        return codec.load(json);
                    }

                    @Override
                    public String save(V value) {
                        throw new AssertionError("knowledge flush must defer its JSON encoding");
                    }

                    @Override
                    public StoreCodec.Encoder capture(V value) {
                        captures.incrementAndGet();
                        StoreCodec.Encoder encoder = codec.capture(value);
                        if (encoder == null) throw new AssertionError("knowledge codec must capture a snapshot");
                        return encoder;
                    }

                    @Override
                    public long revision(V value) {
                        return codec.revision(value);
                    }

                    @Override
                    public long maxBytes() {
                        return codec.maxBytes();
                    }
                };
                return new OwnerFileStore<>(ignored, wrapped, executor, () -> 0L, false);
            }
        };
        try (KnowledgeStore store = new KnowledgeStore(dir, KnowledgeLimits.DEFAULTS, factory)) {
            ResourceKnowledge book = store.book(owner);
            for (int x = 0; x < 40; x++) {
                for (int z = 0; z < 40; z++) {
                    book.observe(observation("minecraft:coal_ore", new Pos(x, 10, z), 1L + x), "coal");
                }
            }
            store.flushIfDue(5_000);
            assertEquals(1, captures.get());
            assertTrue(store.dirty(owner));
            assertFalse(Files.exists(dir.resolve(owner + ".json")), "the writer step has not run yet");
            book.observe(observation("minecraft:iron_ore", new Pos(500, 10, 500), 2_000L), "iron");
            executor.runNext();
            assertTrue(Files.exists(dir.resolve(owner + ".json")));
            assertTrue(store.dirty(owner), "the newer revision stays dirty after the captured write");
        }
        try (KnowledgeStore reopened = new KnowledgeStore(dir, KnowledgeLimits.DEFAULTS)) {
            assertEquals(1_600, reopened.book(owner).snapshot().records().size(), "the detached snapshot was written");
        }
    }

    @Test
    void rejectedSaveDoesNotEscapeOrClearDirtyRevision() {
        Executor rejecting = command -> {
            throw new RejectedExecutionException("closed writer");
        };
        UUID owner = UUID.randomUUID();
        try (KnowledgeStore store =
                new KnowledgeStore(temp.resolve("rejected"), KnowledgeLimits.DEFAULTS, rejecting, () -> 5_000L)) {
            store.book(owner).observe(observation("minecraft:coal_ore", new Pos(0, 10, 0), 1), "coal");
            assertDoesNotThrow(() -> store.flushIfDue(5_000));
            assertTrue(store.dirty(owner));
        }
    }

    @Test
    void ownerBooksIsolated() {
        try (KnowledgeStore store = new KnowledgeStore(temp.resolve("owners"), KnowledgeLimits.DEFAULTS)) {
            UUID first = UUID.randomUUID();
            UUID second = UUID.randomUUID();
            store.book(first).observe(observation("minecraft:coal_ore", new Pos(0, 10, 0), 1), "coal");
            assertTrue(store.book(second).site(1, 1).isEmpty());
        }
    }

    @Test
    void authorizedContainerSnapshotSurvivesKnowledgeRoundTrip() {
        ResourceKnowledge book = new ResourceKnowledge(KnowledgeLimits.DEFAULTS);
        var location = new ResourceObservation.Location("minecraft:overworld", new Pos(4, 20, -3));
        assertTrue(book.recordContainer(
                new ResourceKnowledge.ContainerObservation(location, Map.of("minecraft:iron_ingot", 12), 7)));
        ResourceKnowledge restored = ResourceKnowledge.restore(book.snapshot(), KnowledgeLimits.DEFAULTS);
        assertEquals(
                Map.of("minecraft:iron_ingot", 12),
                restored.snapshot().containers().getFirst().items());
        assertEquals(7, restored.snapshot().containers().getFirst().observedTick());
    }

    @Test
    void containerSnapshotPersistsThroughKnowledgeStore() throws IOException {
        Path dir = temp.resolve("containers");
        UUID owner = UUID.randomUUID();
        ManualExecutor executor = new ManualExecutor();
        try (KnowledgeStore store = new KnowledgeStore(dir, KnowledgeLimits.DEFAULTS, executor, () -> 0L)) {
            var location = new ResourceObservation.Location("minecraft:overworld", new Pos(4, 20, -3));
            store.book(owner)
                    .recordContainer(new ResourceKnowledge.ContainerObservation(
                            location, Map.of("minecraft:iron_ingot", 12), 7));
            store.flushIfDue(5_000);
            executor.runNext();
        }
        try (KnowledgeStore store = new KnowledgeStore(dir, KnowledgeLimits.DEFAULTS)) {
            assertEquals(
                    Map.of("minecraft:iron_ingot", 12),
                    store.book(owner).snapshot().containers().getFirst().items());
        }
    }

    @Test
    void containerSnapshotsRespectPerOwnerAndExactRecordCaps() {
        ResourceKnowledge book = new ResourceKnowledge(KnowledgeLimits.DEFAULTS);
        for (int i = 0; i < 256; i++) {
            var location = new ResourceObservation.Location("minecraft:overworld", new Pos(i, 20, 0));
            assertTrue(book.recordContainer(new ResourceKnowledge.ContainerObservation(location, Map.of(), 1)));
        }
        // Both caps hold by making room, never by dropping the container that was just opened; the snapshot must
        // still pass the file's own bounds, which restore validates.
        assertTrue(book.recordContainer(new ResourceKnowledge.ContainerObservation(
                new ResourceObservation.Location("minecraft:overworld", new Pos(300, 20, 0)), Map.of(), 2)));
        assertEquals(256, book.snapshot().containers().size());
        ResourceKnowledge.restore(book.snapshot(), KnowledgeLimits.DEFAULTS);
        ResourceKnowledge capped = new ResourceKnowledge(KnowledgeLimits.DEFAULTS);
        for (int i = 0; i < 16_384; i++) {
            capped.observe(observation("minecraft:coal_ore", new Pos(i, 20, 0), i + 1), "coal");
        }
        assertTrue(capped.recordContainer(new ResourceKnowledge.ContainerObservation(
                new ResourceObservation.Location("minecraft:overworld", new Pos(0, 30, 0)),
                Map.of("minecraft:coal", 1),
                16_385)));
        assertEquals(1, capped.snapshot().containers().size());
        ResourceKnowledge.restore(capped.snapshot(), KnowledgeLimits.DEFAULTS);
    }

    @Test
    void oldClockDoesNotMakeNegativeAge() {
        ResourceKnowledge book = new ResourceKnowledge(KnowledgeLimits.DEFAULTS);
        long id = book.observe(observation("minecraft:coal_ore", new Pos(0, 10, 0), 100), "coal");
        book.observe(observation("minecraft:iron_ore", new Pos(20, 10, 0), 50), "iron");
        assertEquals(100, book.site(id, 50).orElseThrow().lastSeen());
        ResourceQuery.Request request = new ResourceQuery.Request(
                Set.of("minecraft:coal_ore"), "minecraft:overworld", new Pos(0, 10, 0), 20, 5, true);
        assertEquals(0, ResourceQuery.find(book, request).getFirst().ageTicks());
    }

    @Test
    void trailOnlyMutationPersistsThroughFlushAndReopen() {
        Path dir = temp.resolve("trails");
        UUID owner = UUID.randomUUID();
        ManualExecutor executor = new ManualExecutor();
        try (KnowledgeStore store = new KnowledgeStore(dir, KnowledgeLimits.DEFAULTS, executor, () -> 0L)) {
            ResourceKnowledge book = store.book(owner);
            long before = book.revision();
            book.trails()
                    .recordSegment("minecraft:overworld", List.of(new Pos(0, 64, 0), new Pos(8, 64, 0)), 20, false);
            assertTrue(book.revision() > before, "a trail-only mutation changes the book revision");
            assertTrue(store.dirty(owner));
            store.flushIfDue(5_000);
            executor.runNext();
            assertFalse(store.dirty(owner));
        }
        try (KnowledgeStore store = new KnowledgeStore(dir, KnowledgeLimits.DEFAULTS)) {
            ResourceKnowledge book = store.book(owner);
            assertFalse(store.dirty(owner), "a restored unchanged book starts clean");
            assertEquals(
                    List.of(new Pos(0, 64, 0), new Pos(8, 64, 0)),
                    book.trails().route("minecraft:overworld", new Pos(0, 64, 0), new Pos(8, 64, 0)));
            book.trails().invalidate(1);
            assertTrue(store.dirty(owner), "trail mutations after a reopen keep the book dirty");
        }
    }

    @Test
    void trailInvalidationPersistsThroughFlushAndReopen() {
        Path dir = temp.resolve("trail-invalid");
        UUID owner = UUID.randomUUID();
        ManualExecutor executor = new ManualExecutor();
        try (KnowledgeStore store = new KnowledgeStore(dir, KnowledgeLimits.DEFAULTS, executor, () -> 0L)) {
            ResourceKnowledge book = store.book(owner);
            var ids = book.trails()
                    .recordSegment("minecraft:overworld", List.of(new Pos(0, 64, 0), new Pos(8, 64, 0)), 20, false);
            store.flushIfDue(5_000);
            executor.runNext();
            long before = book.revision();
            book.trails().invalidate(ids.getFirst());
            assertTrue(book.revision() > before, "an invalidation changes the book revision");
            assertTrue(store.dirty(owner));
            store.flushIfDue(10_000);
            executor.runNext();
            assertFalse(store.dirty(owner));
        }
        try (KnowledgeStore store = new KnowledgeStore(dir, KnowledgeLimits.DEFAULTS)) {
            assertTrue(
                    store.book(owner)
                            .trails()
                            .route("minecraft:overworld", new Pos(0, 64, 0), new Pos(8, 64, 0))
                            .isEmpty(),
                    "the invalidated edge survives the reopen");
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
    }
}
