package dev.friendai.features.acquisition.minecraft.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.friendai.agent.tools.ToolCatalog;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolRegistry;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class TerrainToolsTest {
    private static final Set<String> TOOLS =
            Set.of("read_terrain", "remember_sighting", "terrain_sightings", "guide_to_sighting");

    @Test
    void contributesTerrainAndSightingToolsWithMatchingCatalogMetadata() {
        ToolRegistry<CompanionEntity> tools = new ToolRegistry<>();
        FeatureToolRegistry contributions = new FeatureToolRegistry(tools, TerrainToolsTest::taskTool);
        new TerrainTools().register(contributions);

        assertEquals(TOOLS, toolNames(tools.specs()));
        assertEquals(TOOLS, toolNames(tools.specs(AccessLevel.TRUSTED)));
        assertEquals(TOOLS, toolNames(tools.specs(AccessLevel.OWNER)));
        assertEquals(Set.of(), toolNames(tools.specs(AccessLevel.GUEST)));
        contributions.catalogMetadata().forEach(metadata -> {
            assertEquals(ToolCatalog.defaults().meta(metadata.name()).orElseThrow(), metadata);
            assertEquals(ToolGroup.SURVIVAL, metadata.group());
        });
    }

    @Test
    void guideToSightingIsATrustedNonReplayableEscort() {
        ToolRegistry<CompanionEntity> tools = new ToolRegistry<>();
        FeatureToolRegistry contributions = new FeatureToolRegistry(tools, TerrainToolsTest::taskTool);
        new TerrainTools().register(contributions);

        TaskToolDefinition guide = contributions.taskDefinitions().get("guide_to_sighting");
        assertEquals(
                Set.of("guide_to_sighting"), contributions.taskDefinitions().keySet());
        assertEquals(AccessLevel.TRUSTED, guide.minAccess());
        assertTrue(guide.plannable());
        assertFalse(guide.restorable(), "an arrival re-observation must run live, not replay a stale result");
    }

    private static Set<String> toolNames(java.util.List<dev.friendai.agent.llm.model.ToolSpec> specs) {
        return specs.stream().map(spec -> spec.name()).collect(Collectors.toSet());
    }

    private static Tool<CompanionEntity> taskTool(TaskToolDefinition definition) {
        return new Tool<>() {
            @Override
            public String name() {
                return definition.name();
            }

            @Override
            public String description() {
                return definition.description();
            }

            @Override
            public JsonObject schema() {
                return definition.schema();
            }

            @Override
            public AccessLevel minAccess() {
                return definition.minAccess();
            }

            @Override
            public ToolResult execute(CompanionEntity companion, JsonObject args) {
                return ToolResult.ok(definition.name());
            }
        };
    }
}
