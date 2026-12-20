package dev.friendai.server.agent.tools;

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

class OwnerDeathToolsTest {
    private static final Set<String> TOOLS = Set.of("owner_deaths", "guide_to_death_place", "forget_death_place");

    @Test
    void contributesOwnerOnlyDeathToolsWithMatchingCatalogMetadata() {
        ToolRegistry<CompanionEntity> tools = new ToolRegistry<>();
        FeatureToolRegistry contributions = new FeatureToolRegistry(tools, OwnerDeathToolsTest::taskTool);
        new OwnerDeathTools().register(contributions);

        assertEquals(TOOLS, toolNames(tools.specs()));
        assertEquals(TOOLS, toolNames(tools.specs(AccessLevel.OWNER)));
        assertEquals(Set.of(), toolNames(tools.specs(AccessLevel.TRUSTED)));
        assertEquals(Set.of(), toolNames(tools.specs(AccessLevel.GUEST)));
        assertEquals(
                TOOLS,
                contributions.catalogMetadata().stream()
                        .map(meta -> meta.name())
                        .collect(Collectors.toSet()));
        ToolCatalog defaults = ToolCatalog.defaults();
        contributions.catalogMetadata().forEach(metadata -> {
            assertEquals(defaults.meta(metadata.name()).orElseThrow(), metadata);
            assertEquals(ToolGroup.SURVIVAL, metadata.group());
        });
    }

    @Test
    void guideToDeathPlaceIsAnOwnerOnlyNonReplayableTask() {
        ToolRegistry<CompanionEntity> tools = new ToolRegistry<>();
        FeatureToolRegistry contributions = new FeatureToolRegistry(tools, OwnerDeathToolsTest::taskTool);
        new OwnerDeathTools().register(contributions);

        TaskToolDefinition guide = contributions.taskDefinitions().get("guide_to_death_place");
        assertEquals(
                Set.of("guide_to_death_place"), contributions.taskDefinitions().keySet());
        assertEquals(AccessLevel.OWNER, guide.minAccess());
        assertTrue(guide.plannable());
        assertFalse(guide.restorable(), "a guide index can shift after another death; never replay it from stale args");
        assertEquals(ToolGroup.SURVIVAL, guide.catalogMeta().group());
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
