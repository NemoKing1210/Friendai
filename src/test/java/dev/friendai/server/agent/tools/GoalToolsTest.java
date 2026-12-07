package dev.friendai.server.agent.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.goal.GoalDeadline;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.tools.ToolCatalog;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.ToolRegistry;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class GoalToolsTest {
    private static final Set<String> NAMES = Set.of("set_goal", "update_goal", "finish_goal");

    @Test
    void registersOwnerOnlyGoalToolsWithDefaultCatalogMetadataAndSchemas() {
        ToolRegistry<CompanionEntity> tools = new ToolRegistry<>();
        FeatureToolRegistry registry = new FeatureToolRegistry(tools, definition -> {
            throw new AssertionError("Goal tools are not task-backed");
        });

        new GoalTools(new GoalToolAccessStub()).register(registry);

        assertEquals(NAMES, names(tools.specs(AccessLevel.OWNER)));
        assertTrue(tools.specs(AccessLevel.TRUSTED).isEmpty());
        assertTrue(tools.specs(AccessLevel.GUEST).isEmpty());
        assertEquals(
                NAMES, registry.catalogMetadata().stream().map(ToolMeta::name).collect(Collectors.toSet()));
        registry.catalogMetadata()
                .forEach(meta ->
                        assertEquals(ToolCatalog.defaults().meta(meta.name()).orElseThrow(), meta));

        JsonObject setGoal = schema(tools, "set_goal");
        assertEquals(
                Set.of("text", "criteria", "order", "background", "deadline_minutes", "plan"),
                setGoal.getAsJsonObject("properties").keySet());
        assertEquals(Set.of("text"), strings(setGoal.getAsJsonArray("required")));
        assertEquals(
                6,
                setGoal.getAsJsonObject("properties")
                        .getAsJsonObject("criteria")
                        .get("maxItems")
                        .getAsInt());
        assertEquals(
                1,
                setGoal.getAsJsonObject("properties")
                        .getAsJsonObject("deadline_minutes")
                        .get("minimum")
                        .getAsInt());

        JsonObject updateGoal = schema(tools, "update_goal");
        assertEquals(
                Set.of("id", "text", "criteria", "status", "deadline_minutes"),
                updateGoal.getAsJsonObject("properties").keySet());
        assertEquals(
                Set.of("active", "blocked"),
                strings(updateGoal
                        .getAsJsonObject("properties")
                        .getAsJsonObject("status")
                        .getAsJsonArray("enum")));
        assertEquals(Set.of("id", "done"), strings(schema(tools, "finish_goal").getAsJsonArray("required")));
    }

    @Test
    void criteriaKeepValidGuardsAndUseGuardDescriptionWhenTextIsMissing() {
        var parsed = GoalTools.parseCriterion(
                JsonParser.parseString("{\"type\":\"has_item\",\"item\":\"minecraft:oak_log\",\"count\":12}")
                        .getAsJsonObject());

        assertEquals("12 minecraft:oak_log", parsed.text());
        assertTrue(parsed.check().isPresent());

        var textOnly =
                GoalTools.parseCriterion(JsonParser.parseString("{\"text\":\"tell the owner\",\"type\":\"unknown\"}")
                        .getAsJsonObject());
        assertEquals("tell the owner", textOnly.text());
        assertTrue(textOnly.check().isEmpty());
    }

    @Test
    void aDeliveryCriterionKeepsItsCheckAndGetsTheGoalTickAsItsBaseline() {
        var parsed = GoalTools.parseCriterion(
                JsonParser.parseString("{\"text\":\"one axe\",\"type\":\"handed_over\","
                                + "\"item\":\"minecraft:stone_axe\",\"count\":1}")
                        .getAsJsonObject(),
                500L);

        assertEquals("one axe", parsed.text());
        assertEquals(
                new dev.friendai.execution.queue.Guard.HandedOver("minecraft:stone_axe", 1, 500),
                parsed.check().orElseThrow());
    }

    @Test
    void aBlockCriterionTakesTheCompanionsWorldAndRefusesAnother() {
        JsonObject object = JsonParser.parseString("{\"text\":\"a plank\",\"type\":\"block_at\","
                        + "\"block\":\"minecraft:oak_planks\",\"x\":10,\"y\":64,\"z\":-3}")
                .getAsJsonObject();

        var bound = GoalTools.parseCriterion(object, 0L, "minecraft:overworld");
        assertEquals(
                new dev.friendai.execution.queue.Guard.BlockAt(
                        "minecraft:oak_planks", 10, 64, -3, "minecraft:overworld"),
                bound.check().orElseThrow(),
                "a criterion without a world is proved in the companion's own");

        var named = GoalTools.parseCriterion(
                JsonParser.parseString("{\"text\":\"a plank\",\"type\":\"block_at\","
                                + "\"block\":\"minecraft:oak_planks\",\"x\":10,\"y\":64,\"z\":-3,"
                                + "\"dimension\":\"minecraft:overworld\"}")
                        .getAsJsonObject(),
                0L,
                "minecraft:overworld");
        assertEquals(bound.check(), named.check(), "naming the companion's world is admitted");

        var refused = assertThrows(
                IllegalArgumentException.class,
                () -> GoalTools.parseCriterion(
                        JsonParser.parseString("{\"text\":\"a plank\",\"type\":\"block_at\","
                                        + "\"block\":\"minecraft:oak_planks\",\"x\":10,\"y\":64,\"z\":-3,"
                                        + "\"dimension\":\"minecraft:the_nether\"}")
                                .getAsJsonObject(),
                        0L,
                        "minecraft:overworld"));
        assertTrue(refused.getMessage().contains("minecraft:overworld"), refused.getMessage());
    }

    @Test
    void aPossessionCriterionParsesBesideItsText() {
        var parsed =
                GoalTools.parseCriterion(JsonParser.parseString("{\"text\":\"owner holds it\",\"type\":\"possesses\","
                                + "\"item\":\"minecraft:diamond\",\"count\":3}")
                        .getAsJsonObject());

        assertEquals(
                new dev.friendai.execution.queue.Guard.Possesses("minecraft:diamond", 3),
                parsed.check().orElseThrow());
    }

    @Test
    void deadlineMinutesBecomeAnAbsoluteTickAndBadMinutesAreRejected() {
        long now = 500;

        assertTrue(GoalTools.deadline(new JsonObject(), now, 1).ok(), "omitting the deadline is allowed");
        assertEquals(0L, GoalTools.deadline(new JsonObject(), now, 1).value());

        var due = GoalTools.deadline(minutes(1_440), now, 1);
        assertTrue(due.ok(), due.error());
        assertEquals(now + 1_440L * GoalDeadline.TICKS_PER_MINUTE, due.value());

        assertFalse(GoalTools.deadline(minutes(-1), now, 1).ok(), "a negative deadline is refused");
        assertFalse(GoalTools.deadline(minutes(10_081), now, 0).ok(), "a week is the longest deadline");
        assertFalse(GoalTools.deadline(minutes(0), now, 1).ok(), "set_goal cannot take zero as a deadline");
        assertEquals(
                0L, GoalTools.deadline(minutes(0), now, 0).value(), "update_goal takes zero to clear the deadline");
    }

    private static JsonObject minutes(int value) {
        JsonObject args = new JsonObject();
        args.addProperty("deadline_minutes", value);
        return args;
    }

    private static Set<String> names(java.util.List<ToolSpec> specs) {
        return specs.stream().map(ToolSpec::name).collect(Collectors.toSet());
    }

    private static Set<String> strings(com.google.gson.JsonArray array) {
        return array.asList().stream().map(element -> element.getAsString()).collect(Collectors.toSet());
    }

    private static JsonObject schema(ToolRegistry<CompanionEntity> tools, String name) {
        return tools.specs().stream()
                .filter(spec -> spec.name().equals(name))
                .findFirst()
                .orElseThrow()
                .parametersSchema();
    }

    private static final class GoalToolAccessStub implements GoalToolAccess {
        @Override
        public dev.friendai.agent.goal.GoalService goals(net.minecraft.server.level.ServerLevel level) {
            throw new AssertionError("Registration must not access a world service");
        }

        @Override
        public void goalOutcome(
                net.minecraft.server.level.ServerLevel level,
                java.util.UUID owner,
                dev.friendai.agent.goal.GoalBoard.Finished outcome) {
            throw new AssertionError("Registration must not post an outcome");
        }
    }
}
