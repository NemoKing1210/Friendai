package dev.friendai.features.acquisition.minecraft.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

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

class CaveToolsTest {
    @Test
    void contributesFindCaveExitWithMatchingMetadataAndNoReplay() {
        ToolRegistry<CompanionEntity> tools = new ToolRegistry<>();
        FeatureToolRegistry contributions = new FeatureToolRegistry(tools, CaveToolsTest::taskTool);
        new CaveTools().register(contributions);

        assertEquals(Set.of("find_cave_exit"), toolNames(tools.specs()));
        assertEquals(Set.of("find_cave_exit"), toolNames(tools.specs(AccessLevel.TRUSTED)));
        assertEquals(Set.of(), toolNames(tools.specs(AccessLevel.GUEST)));
        TaskToolDefinition definition = contributions.taskDefinitions().get("find_cave_exit");
        assertEquals(AccessLevel.TRUSTED, definition.minAccess());
        assertFalse(definition.restorable(), "stair cuts are irreversible and must not be replayed after a reload");
        assertEquals(ToolCatalog.defaults().meta("find_cave_exit").orElseThrow(), definition.catalogMeta());
        assertEquals(ToolGroup.SURVIVAL, definition.catalogMeta().group());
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
