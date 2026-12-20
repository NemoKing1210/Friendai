package dev.friendai.features.inventory.minecraft.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.ArgValidator;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolRegistry;
import dev.friendai.features.inventory.minecraft.storage.StorageAccess;
import dev.friendai.features.storage.ContainerRecord;
import dev.friendai.features.storage.StorageKey;
import dev.friendai.features.storage.StoredCandidate;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.server.execution.tools.QueueToolAccess;
import dev.friendai.server.execution.tools.TaskToolRuntime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import org.junit.jupiter.api.Test;

class StorageToolsTest {
    @Test
    void findStoredItemRejectsAnUnknownItem() {
        var access = new FakeAccess();
        var tool = StorageTools.findStoredItem(access);
        var result = tool.execute(null, args("{\"item\":\"bogus\"}"));
        assertTrue(result.error());
        assertEquals("I don't know the item bogus", result.content());
    }

    @Test
    void findStoredItemReportsRecordsWithCoordinates() {
        var access = new FakeAccess();
        access.ids = Set.of("minecraft:iron_ingot");
        access.matches = List.of(new StoredCandidate(
                new ContainerRecord(
                        new StorageKey("minecraft:overworld", 4, 64, 0),
                        "chest",
                        90,
                        1,
                        27,
                        Map.of("minecraft:iron_ingot", 5)),
                5,
                10,
                false));
        var tool = StorageTools.findStoredItem(access);
        var result = tool.execute(null, args("{\"item\":\"minecraft:iron_ingot\"}"));
        assertFalse(result.error());
        assertTrue(result.content().contains("5 in a chest at 4 64 0"), result.content());
    }

    @Test
    void findStoredItemMarksRecheckedStockAsVerified() {
        var access = new FakeAccess();
        access.ids = Set.of("minecraft:iron_ingot");
        access.matches = List.of(new StoredCandidate(
                new ContainerRecord(
                        new StorageKey("minecraft:overworld", 4, 64, 0),
                        "barrel",
                        90,
                        1,
                        27,
                        Map.of("minecraft:iron_ingot", 12)),
                12,
                10,
                false,
                true));
        var tool = StorageTools.findStoredItem(access);
        var result = tool.execute(null, args("{\"item\":\"minecraft:iron_ingot\"}"));
        assertFalse(result.error());
        assertTrue(result.content().startsWith("12 minecraft:iron_ingot verified: "), result.content());
    }

    @Test
    void sortChestsAcceptsOnlyABoundedOptionalRadius() {
        Map<String, Tool<CompanionEntity>> tools = new LinkedHashMap<>();
        QueueToolAccess noAccess = new QueueToolAccess() {
            @Override
            public Caller currentCaller(CompanionEntity companion, UUID principal) {
                return new Caller(null, "", AccessLevel.OWNER);
            }
        };
        FeatureToolRegistry registry = new FeatureToolRegistry(new ToolRegistry<>(), definition -> {
            tools.put(definition.name(), TaskToolRuntime.tool(definition, noAccess));
            return tools.get(definition.name());
        });
        new StorageTools(new FakeAccess()).register(registry);
        Tool<CompanionEntity> sort = tools.get("sort_chests");
        JsonObject schema = sort.schema();
        JsonObject radius = schema.getAsJsonObject("properties").getAsJsonObject("radius");
        assertEquals(4, radius.get("minimum").getAsInt());
        assertEquals(16, radius.get("maximum").getAsInt());
        assertTrue(ArgValidator.validate(schema, args("{}")).isEmpty());
        assertTrue(ArgValidator.validate(schema, args("{\"radius\":12}")).isEmpty());
        assertTrue(!ArgValidator.validate(schema, args("{\"radius\":3}")).isEmpty());
        assertTrue(!ArgValidator.validate(schema, args("{\"radius\":17}")).isEmpty());
    }

    private static JsonObject args(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static final class FakeAccess implements StorageAccess {
        private Set<String> ids = Set.of();
        private List<StoredCandidate> matches = List.of();

        @Override
        public void forget(CompanionEntity companion, ServerLevel level, BlockPos position) {}

        @Override
        public List<ContainerRecord> records(CompanionEntity companion) {
            return List.of();
        }

        @Override
        public List<StoredCandidate> find(CompanionEntity companion, Set<String> itemIds, int minCount, long nowTick) {
            return matches;
        }

        @Override
        public Optional<BlockPos> takeTarget(CompanionEntity companion, Set<String> itemIds, int minCount) {
            return Optional.empty();
        }

        @Override
        public List<BlockPos> storeTargets(CompanionEntity companion, int radius, Set<String> itemIds) {
            return List.of();
        }

        @Override
        public Set<String> itemIds(String idOrTag) {
            return idOrTag == null || idOrTag.isBlank() ? Set.of() : ids;
        }

        @Override
        public long nowTick(CompanionEntity companion) {
            return 100;
        }
    }
}
