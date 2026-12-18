package dev.friendai.server.agent.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.tools.ToolCatalog;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolRegistry;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class RoutingToolsTest {
    private static ToolRegistry<CompanionEntity> registry() {
        ToolRegistry<CompanionEntity> tools = new ToolRegistry<>();
        FeatureToolRegistry contributions = new FeatureToolRegistry(tools, definition -> {
            throw new AssertionError("routing tools do not register a task");
        });
        new RoutingTools().register(contributions);
        return tools;
    }

    @Test
    void exposesAllNonCoreGroupsAndKeepsBothRoutingToolsCoreVisible() {
        ToolRegistry<CompanionEntity> tools = registry();

        assertEquals(
                Set.of("request_tools", "request_plan"),
                tools.specs().stream().map(spec -> spec.name()).collect(Collectors.toSet()));
        assertFalse(tools.specs(AccessLevel.GUEST).stream()
                .anyMatch(spec -> spec.name().equals("request_plan")));
        assertEquals(
                Arrays.stream(ToolGroup.values())
                        .filter(group -> group != ToolGroup.CORE)
                        .map(group -> group.name().toLowerCase(Locale.ROOT))
                        .collect(Collectors.toSet()),
                tools.specs().stream()
                        .filter(spec -> spec.name().equals("request_tools"))
                        .findFirst()
                        .orElseThrow()
                        .parametersSchema()
                        .getAsJsonObject("properties")
                        .getAsJsonObject("group")
                        .getAsJsonArray("enum")
                        .asList()
                        .stream()
                        .map(value -> value.getAsString())
                        .collect(Collectors.toSet()));
    }

    @Test
    void requestPlanAcceptsAnObjectiveAndShowOnlyAndIsHandledByTheBrain() {
        ToolRegistry<CompanionEntity> tools = registry();
        ToolCatalog catalog = ToolCatalog.defaults();
        Set<String> properties = tools.specs().stream()
                .filter(spec -> spec.name().equals("request_plan"))
                .findFirst()
                .orElseThrow()
                .parametersSchema()
                .getAsJsonObject("properties")
                .keySet();
        assertEquals(Set.of("objective", "show_only"), properties);
        assertEquals(ToolGroup.CORE, catalog.meta("request_plan").orElseThrow().group());
        assertTrue(catalog.meta("request_plan").orElseThrow().core());

        JsonObject args = new JsonObject();
        args.addProperty("objective", "build a house");
        args.addProperty("show_only", true);
        var result = tools.bind(null)
                .execute(
                        new ToolCall("call-1", "request_plan", args, args.toString(), null),
                        new Caller(UUID.randomUUID(), "Owner", AccessLevel.OWNER));
        assertFalse(result.error());
        assertEquals("plan requests are handled by the brain during a turn", result.content());
    }

    @Test
    void requestToolsStillUnlocksAGroupThroughTheBrain() {
        ToolRegistry<CompanionEntity> tools = registry();
        JsonObject args = new JsonObject();
        args.addProperty("group", "crafting");
        var result = tools.bind(null)
                .execute(
                        new ToolCall("call-1", "request_tools", args, args.toString(), null),
                        new Caller(UUID.randomUUID(), "Owner", AccessLevel.OWNER));
        assertEquals("tools are unlocked by the brain during a turn", result.content());
        assertFalse(result.error());
        assertEquals(
                Map.of("request_tools", ToolGroup.CORE, "request_plan", ToolGroup.CORE),
                Map.of(
                        "request_tools",
                        ToolCatalog.defaults()
                                .meta("request_tools")
                                .orElseThrow()
                                .group(),
                        "request_plan",
                        ToolCatalog.defaults()
                                .meta("request_plan")
                                .orElseThrow()
                                .group()));
    }
}
