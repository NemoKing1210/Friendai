package dev.friendai.infrastructure.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.animals.HorseBond;
import dev.friendai.features.animals.HorseBondBook;
import dev.friendai.foundation.persistence.StoreReadOnlyReason;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HorseBondStoreTest {
    @TempDir
    Path temp;

    private static HorseBond.Bond bond(UUID horse, UUID owner, boolean saddled) {
        return new HorseBond.Bond(horse, owner, "minecraft:overworld", 3, 64, 5, saddled, 10L);
    }

    @Test
    void missingFileWritesNothing() {
        Path dir = temp.resolve("horses");
        try (HorseBondStore store = new HorseBondStore(dir)) {
            assertTrue(store.book(UUID.randomUUID()).isEmpty());
        }
        assertFalse(Files.exists(dir));
    }

    @Test
    void oneBondSurvivesARestartWithSaddleAndPlace() {
        Path dir = temp.resolve("horses");
        UUID owner = UUID.randomUUID();
        UUID horse = UUID.randomUUID();
        try (HorseBondStore store = new HorseBondStore(dir)) {
            HorseBondBook book = store.book(owner);
            book.adopt(bond(horse, owner, false), 20L);
            book.see(horse, "minecraft:overworld", 9, 65, 2, true, 30L);
            store.flushAll();
        }
        try (HorseBondStore store = new HorseBondStore(dir)) {
            HorseBond.Bond restored = store.book(owner).bond().orElseThrow();
            assertEquals(horse, restored.entityUuid());
            assertEquals(9, restored.x());
            assertTrue(restored.saddled());
        }
    }

    @Test
    void corruptFileIsBackedUpAndFutureVersionStaysReadOnly() throws IOException {
        Path dir = temp.resolve("horses");
        Files.createDirectories(dir);
        UUID corrupt = UUID.randomUUID();
        Files.writeString(dir.resolve(corrupt + ".json"), "{\"version\":1,\"bonds\":[{}]}");
        try (HorseBondStore store = new HorseBondStore(dir)) {
            assertTrue(store.book(corrupt).isEmpty());
        }
        assertTrue(Files.exists(dir.resolve(corrupt + ".json.bak")));

        UUID future = UUID.randomUUID();
        Path file = dir.resolve(future + ".json");
        Files.writeString(file, "{\"version\":99,\"bonds\":[]}");
        String old = Files.readString(file);
        try (HorseBondStore store = new HorseBondStore(dir)) {
            assertTrue(store.book(future).isEmpty());
            assertEquals(
                    StoreReadOnlyReason.UNSUPPORTED,
                    store.statuses().get(future).readOnlyReason());
            store.book(future).adopt(bond(UUID.randomUUID(), future, true), 20L);
            store.flushAll();
        }
        assertEquals(old, Files.readString(file));
    }
}
