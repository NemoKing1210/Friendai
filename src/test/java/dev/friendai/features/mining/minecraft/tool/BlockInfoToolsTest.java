package dev.friendai.features.mining.minecraft.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.tools.ToolCatalog;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.ToolRegistry;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class BlockInfoToolsTest {
    @Test
    void contributesOnlyBlockInformationToolsWithTheirSchemasAndDefaultMetadata() {
        ToolRegistry<CompanionEntity> tools = new ToolRegistry<>();
        FeatureToolRegistry contributions = new FeatureToolRegistry(tools, definition -> {
            throw new AssertionError("block information tools are not task tools");
        });

        new BlockInfoTools(() -> 24, () -> 20, companion -> null).register(contributions);

        assertEquals(List.of("find_trees", "find_blocks", "describe_block"), names(tools, AccessLevel.TRUSTED));
        assertEquals(List.of(), names(tools, AccessLevel.GUEST));
        Map<String, JsonObject> schemas = tools.specs(AccessLevel.TRUSTED).stream()
                .collect(Collectors.toMap(spec -> spec.name(), spec -> spec.parametersSchema()));
        JsonObject trees = schemas.get("find_trees").getAsJsonObject("properties");
        assertTrue(trees.has("target") && trees.has("radius") && trees.has("offset"), trees.toString());
        JsonObject blocks = schemas.get("find_blocks").getAsJsonObject("properties");
        assertTrue(
                blocks.has("target") && blocks.has("box") && blocks.has("blocks") && blocks.has("offset"),
                blocks.toString());
        assertEquals(64, blocks.getAsJsonObject("limit").get("maximum").getAsInt());
        assertEquals(schema("""
                                {
                                  "type":"object",
                                  "properties":{
                                    "x":{"type":"integer","description":"Block x coordinate","minimum":-30000000,"maximum":30000000},
                                    "y":{"type":"integer","description":"Block y coordinate","minimum":-64,"maximum":320},
                                    "z":{"type":"integer","description":"Block z coordinate","minimum":-30000000,"maximum":30000000}
                                  }
                                }
                                """), schemas.get("describe_block"));
        assertEquals(
                List.of("find_trees", "find_blocks", "describe_block"),
                contributions.catalogMetadata().stream()
                        .map(meta -> meta.name())
                        .toList());
        assertEquals(
                contributions.catalogMetadata(),
                List.of("find_trees", "find_blocks", "describe_block").stream()
                        .map(name -> ToolCatalog.defaults().meta(name).orElseThrow())
                        .toList());
        assertEquals(Map.of(), contributions.taskDefinitions());
    }

    private static List<String> names(ToolRegistry<CompanionEntity> tools, AccessLevel access) {
        return tools.specs(access).stream().map(spec -> spec.name()).toList();
    }

    private static JsonObject schema(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }
}
