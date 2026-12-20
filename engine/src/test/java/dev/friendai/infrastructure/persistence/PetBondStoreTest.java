package dev.friendai.infrastructure.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.animals.PetBondBook;
import dev.friendai.features.animals.PetBonds;
import dev.friendai.foundation.persistence.StoreReadOnlyReason;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PetBondStoreTest {
    @TempDir
    Path temp;

    private static PetBonds.Bond bond(PetBonds.Kind kind, UUID entity, UUID owner, int x) {
        return new PetBonds.Bond(kind, entity, owner, "minecraft:overworld", x, 64, 0, PetBonds.State.FOLLOW, 10L);
    }

    @Test
    void missingFileWritesNothing() {
        Path dir = temp.resolve("pets");
        try (PetBondStore store = new PetBondStore(dir)) {
            assertTrue(store.book(UUID.randomUUID()).isEmpty());
        }
        assertFalse(Files.exists(dir));
    }

    @Test
    void bondsSurviveARestartAndKeepAtMostOnePerKind() {
        Path dir = temp.resolve("pets");
        UUID owner = UUID.randomUUID();
        UUID cat = UUID.randomUUID();
        UUID dog = UUID.randomUUID();
        try (PetBondStore store = new PetBondStore(dir)) {
            PetBondBook book = store.book(owner);
            book.adopt(bond(PetBonds.Kind.CAT, cat, owner, 1), 20L);
            book.adopt(bond(PetBonds.Kind.DOG, dog, owner, 2), 20L);
            book.adopt(bond(PetBonds.Kind.CAT, UUID.randomUUID(), owner, 7), 30L);
            book.command(PetBonds.Kind.DOG, PetBonds.State.SIT, 40L);
            assertEquals(2, book.bonds().size());
            store.flushAll();
        }
        try (PetBondStore store = new PetBondStore(dir)) {
            PetBondBook restored = store.book(owner);
            assertEquals(2, restored.bonds().size());
            assertEquals(7, restored.byKind(PetBonds.Kind.CAT).orElseThrow().x());
            assertEquals(
                    PetBonds.State.SIT,
                    restored.byKind(PetBonds.Kind.DOG).orElseThrow().state());
        }
    }

    @Test
    void ownersAreIsolated() {
        Path dir = temp.resolve("pets");
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        try (PetBondStore store = new PetBondStore(dir)) {
            store.book(first).adopt(bond(PetBonds.Kind.CAT, UUID.randomUUID(), first, 1), 20L);
            assertTrue(store.book(second).isEmpty());
        }
    }

    @Test
    void corruptFileIsBackedUpAndStartsEmpty() throws IOException {
        Path dir = temp.resolve("pets");
        Files.createDirectories(dir);
        UUID owner = UUID.randomUUID();
        Files.writeString(dir.resolve(owner + ".json"), "{\"version\":1,\"bonds\":[{}]}");
        try (PetBondStore store = new PetBondStore(dir)) {
            assertTrue(store.book(owner).isEmpty());
        }
        assertTrue(Files.exists(dir.resolve(owner + ".json.bak")));
    }

    @Test
    void futureVersionStaysUntouchedAndReadOnly() throws IOException {
        Path dir = temp.resolve("pets");
        Files.createDirectories(dir);
        UUID owner = UUID.randomUUID();
        Path file = dir.resolve(owner + ".json");
        Files.writeString(file, "{\"version\":99,\"bonds\":[]}");
        String old = Files.readString(file);
        try (PetBondStore store = new PetBondStore(dir)) {
            assertTrue(store.book(owner).isEmpty());
            assertEquals(
                    StoreReadOnlyReason.UNSUPPORTED, store.statuses().get(owner).readOnlyReason());
            store.book(owner).adopt(bond(PetBonds.Kind.CAT, UUID.randomUUID(), owner, 1), 20L);
            store.flushAll();
        }
        assertEquals(old, Files.readString(file));
        assertFalse(Files.exists(dir.resolve(owner + ".json.bak")));
    }
}
