package dev.friendai.infrastructure.persistence.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.friendai.agent.coordination.ObjectiveSave;
import dev.friendai.agent.coordination.TeamObjective;
import dev.friendai.foundation.persistence.StoreReadOnlyReason;
import dev.friendai.infrastructure.persistence.OwnerStoreWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ObjectiveStoreTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    @TempDir
    Path dir;

    private static ObjectiveSave.Objective objective() {
        JsonObject args = new JsonObject();
        args.addProperty("item", "minecraft:oak_log");
        args.addProperty("count", 2);
        return new ObjectiveSave.Objective(
                "gather logs",
                "team-token",
                false,
                List.of(new ObjectiveSave.Branch(
                        UUID.randomUUID(),
                        TeamObjective.Role.GATHER,
                        "gather logs",
                        "",
                        "obtain_item",
                        args,
                        List.of(),
                        2,
                        0,
                        TeamObjective.State.PENDING,
                        "",
                        null,
                        0L)),
                Map.of());
    }

    @Test
    void missingRecordIsLazyAndSaveRoundTripsWithRevision() throws Exception {
        try (var writer = new OwnerStoreWriter();
                var store = new ObjectiveStore(dir, writer)) {
            assertTrue(store.load(OWNER).isEmpty());
            assertFalse(Files.exists(dir.resolve(OWNER + ".json")));
            store.save(OWNER, objective());
            assertEquals(1, store.status(OWNER).currentRevision());
            store.clear(OWNER);
            store.flushAll();
            assertTrue(store.load(OWNER).isEmpty());
        }
        try (var writer = new OwnerStoreWriter();
                var store = new ObjectiveStore(dir, writer)) {
            store.save(OWNER, objective());
            store.flushAll();
        }
        try (var writer = new OwnerStoreWriter();
                var reopened = new ObjectiveStore(dir, writer)) {
            assertEquals("gather logs", reopened.load(OWNER).orElseThrow().objective());
        }
    }

    @Test
    void aFutureVersionFileStaysUntouchedAndReadsEmpty() throws Exception {
        Files.createDirectories(dir);
        Path original = dir.resolve(OWNER + ".json");
        String future = "{\"formatVersion\":2,\"revision\":7,\"payload\":null}";
        Files.writeString(original, future);
        try (var writer = new OwnerStoreWriter();
                var store = new ObjectiveStore(dir, writer)) {
            assertTrue(store.load(OWNER).isEmpty());
            assertEquals(StoreReadOnlyReason.UNSUPPORTED, store.status(OWNER).readOnlyReason());
            store.save(OWNER, objective());
            store.flushAll();
            assertEquals(future, Files.readString(original));
        }
    }

    @Test
    void structurallyInvalidPayloadIsBackedUpAndCannotOverwriteOriginal() throws Exception {
        Files.createDirectories(dir);
        Path original = dir.resolve(OWNER + ".json");
        String invalid = "{\"formatVersion\":1,\"revision\":7,\"payload\":\"{}\"}";
        Files.writeString(original, invalid);
        try (var writer = new OwnerStoreWriter();
                var store = new ObjectiveStore(dir, writer)) {
            assertTrue(store.load(OWNER).isEmpty());
            assertEquals(StoreReadOnlyReason.CORRUPT, store.status(OWNER).readOnlyReason());
            assertEquals(invalid, Files.readString(original));
            assertEquals(invalid, Files.readString(original.resolveSibling(original.getFileName() + ".bak")));
            store.save(OWNER, objective());
            store.flushAll();
            assertEquals(invalid, Files.readString(original));
        }
    }
}
