package dev.friendai.features.inventory.minecraft.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.ArgValidator;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolRegistry;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.server.execution.tools.QueueToolAccess;
import dev.friendai.server.execution.tools.TaskToolRuntime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class InventoryToolsTest {
    private static final QueueToolAccess NO_ACCESS = new QueueToolAccess() {
        @Override
        public Caller currentCaller(CompanionEntity companion, UUID principal) {
            return new Caller(null, "", AccessLevel.OWNER);
        }
    };

    @Test
    void giveItemsAddsOptionalRetainAndStrictArgumentsWithoutBreakingLegacyCalls() {
        JsonObject schema = giveItems().schema();
        JsonObject properties = schema.getAsJsonObject("properties");

        assertTrue(properties.has("retain"));
        assertEquals("integer", properties.getAsJsonObject("retain").get("type").getAsString());
        assertEquals(0, properties.getAsJsonObject("retain").get("minimum").getAsInt());
        assertEquals(64, properties.getAsJsonObject("retain").get("maximum").getAsInt());
        assertTrue(properties.has("strict"));
        assertEquals("boolean", properties.getAsJsonObject("strict").get("type").getAsString());
        assertEquals(
                0,
                ArgValidator.validate(schema, json("{\"item\":\"minecraft:stone_axe\",\"count\":1}"))
                        .size());
        assertTrue(ArgValidator.validate(
                                schema,
                                json("{\"item\":\"minecraft:stone_axe\",\"count\":1,\"retain\":65,\"strict\":true}"))
                        .size()
                > 0);
    }

    @Test
    void bringLikeHeldAndRequestOwnerItemExposeBoundedSchemas() {
        Map<String, Tool<CompanionEntity>> tools = inventoryTools();
        JsonObject bringSchema = tools.get("bring_like_held").schema();
        JsonObject bringProperties = bringSchema.getAsJsonObject("properties");
        assertTrue(bringProperties.has("count"));
        assertEquals(1, bringProperties.getAsJsonObject("count").get("minimum").getAsInt());
        assertEquals(64, bringProperties.getAsJsonObject("count").get("maximum").getAsInt());
        assertEquals(
                "boolean",
                bringProperties.getAsJsonObject("confirmed").get("type").getAsString());
        assertTrue(ArgValidator.validate(bringSchema, json("{}")).isEmpty());
        assertTrue(!ArgValidator.validate(bringSchema, json("{\"count\":65}")).isEmpty());

        JsonObject requestSchema = tools.get("request_owner_item").schema();
        JsonObject requestProperties = requestSchema.getAsJsonObject("properties");
        assertEquals(
                1, requestProperties.getAsJsonObject("count").get("minimum").getAsInt());
        assertEquals(
                64, requestProperties.getAsJsonObject("count").get("maximum").getAsInt());
        assertEquals(
                5,
                requestProperties
                        .getAsJsonObject("timeout_seconds")
                        .get("minimum")
                        .getAsInt());
        assertEquals(
                120,
                requestProperties
                        .getAsJsonObject("timeout_seconds")
                        .get("maximum")
                        .getAsInt());
        assertTrue(ArgValidator.validate(requestSchema, json("{\"item\":\"minecraft:bone\",\"count\":3}"))
                .isEmpty());
        assertTrue(!ArgValidator.validate(requestSchema, json("{\"item\":\"minecraft:bone\"}"))
                .isEmpty());
        assertTrue(!ArgValidator.validate(
                        requestSchema, json("{\"item\":\"minecraft:bone\",\"count\":3,\"timeout_seconds\":4}"))
                .isEmpty());
    }

    private static Tool<CompanionEntity> giveItems() {
        return inventoryTools().get("give_items");
    }

    private static Map<String, Tool<CompanionEntity>> inventoryTools() {
        Map<String, Tool<CompanionEntity>> tools = new LinkedHashMap<>();
        FeatureToolRegistry registry = new FeatureToolRegistry(new ToolRegistry<>(), definition -> {
            tools.put(definition.name(), TaskToolRuntime.tool(definition, NO_ACCESS));
            return tools.get(definition.name());
        });
        new InventoryTools().register(registry);
        return tools;
    }

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }
}
