package dev.friendai.execution.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanNode;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class QueueParserTest {
    private static final Map<String, JsonObject> SCHEMAS =
            Map.of("go_to", SchemaBuilder.object().build());

    @Test
    void parsesStepsAndRejectsForwardDependenciesAtomically() {
        JsonArray good =
                JsonParser.parseString("[{\"tool\":\"go_to\",\"args\":\"{}\"}]").getAsJsonArray();
        assertEquals(
                1,
                QueueParser.parseFlatActions(good, SCHEMAS, Set.of("go_to"), 32, 8192, 49152)
                        .steps()
                        .size());
        JsonArray bad =
                JsonParser.parseString("[{\"tool\":\"go_to\",\"after\":[1]}]").getAsJsonArray();
        var result = QueueParser.parseFlatActions(bad, SCHEMAS, Set.of("go_to"), 32, 8192, 49152);
        assertTrue(result.steps().isEmpty());
        assertTrue(result.errors().getFirst().contains("earlier step"));
    }

    @Test
    void aNormalizerThatThrowsOrReturnsNothingIsAParseError() {
        JsonArray input =
                JsonParser.parseString("[{\"tool\":\"go_to\",\"args\":\"{}\"}]").getAsJsonArray();

        var thrown = QueueParser.parsePlan(
                input,
                SCHEMAS,
                Map.of("go_to", args -> {
                    throw new IllegalStateException("broken normalizer");
                }),
                Set.of("go_to"),
                32,
                8192,
                49152);
        assertFalse(thrown.ok());
        assertTrue(
                thrown.errors().stream().anyMatch(error -> error.contains("arguments cannot be normalized")),
                thrown.errors().toString());

        var empty =
                QueueParser.parsePlan(input, SCHEMAS, Map.of("go_to", args -> null), Set.of("go_to"), 32, 8192, 49152);
        assertFalse(empty.ok());
        assertTrue(
                empty.errors().stream().anyMatch(error -> error.contains("arguments cannot be normalized")),
                empty.errors().toString());
    }

    @Test
    void rejectsTooManyDependenciesAndBadAttemptCount() {
        String afters = "[1,1,1,1,1,1,1,1,1]";
        JsonArray many = JsonParser.parseString("[{\"tool\":\"go_to\"},{\"tool\":\"go_to\",\"after\":" + afters + "}]")
                .getAsJsonArray();
        var result = QueueParser.parseFlatActions(many, SCHEMAS, Set.of("go_to"), 32, 8192, 49152);
        assertTrue(result.errors().getFirst().contains("at most"));
        JsonArray attempts = JsonParser.parseString("[{\"tool\":\"go_to\",\"max_attempts\":9}]")
                .getAsJsonArray();
        assertTrue(!QueueParser.parseFlatActions(attempts, SCHEMAS, Set.of("go_to"), 32, 8192, 49152)
                .ok());
    }

    @Test
    void aConditionMayBindItsPositionToAWorld() {
        JsonArray input = JsonParser.parseString("""
                [
                  {"when":{"type":"block_at","block":"minecraft:stone","x":1,"y":2,"z":3,
                           "dimension":"minecraft:the_nether"},
                   "then":[{"tool":"go_to","args":"{}"}]}
                ]
                """).getAsJsonArray();

        var parsed = QueueParser.parsePlan(input, SCHEMAS, Set.of("go_to"), 8, 8192, 49152);
        assertTrue(parsed.ok(), parsed.errors().toString());
        var branch = (PlanNode.Conditional) parsed.plan().nodes().getFirst();
        var guard = (Guard.BlockAt) branch.condition();
        assertEquals("minecraft:the_nether", guard.dimension(), "the plan's own world is kept");

        JsonArray wrongWorld = JsonParser.parseString("""
                [
                  {"when":{"type":"block_at","block":"minecraft:stone","x":1,"y":2,"z":3,"dimension":7},
                   "then":[{"tool":"go_to","args":"{}"}]}
                ]
                """).getAsJsonArray();
        assertFalse(
                QueueParser.parsePlan(wrongWorld, SCHEMAS, Set.of("go_to"), 8, 8192, 49152)
                        .ok(),
                "a world that is not a string is refused");
    }

    @Test
    void parsesConditionalAndCappedRepeatNodesWithinWorstCaseBudget() {
        JsonArray input = JsonParser.parseString("""
                [
                  {"when":{"type":"any_of","conditions":[
                    {"type":"biome","biome":"minecraft:plains"},
                    {"type":"fluid_ahead"}
                  ]},"then":[{"tool":"go_to","args":"{}"}],"else":[]},
                  {"repeat":{"steps":[{"tool":"go_to","args":"{}"}],
                    "until":{"type":"time_elapsed","ticks":100},"max_iterations":4}}
                ]
                """).getAsJsonArray();

        var parsed = QueueParser.parsePlan(input, SCHEMAS, Set.of("go_to"), 5, 8192, 49152);

        assertTrue(parsed.ok(), parsed.errors().toString());
        assertTrue(parsed.plan().nodes().get(0) instanceof PlanNode.Conditional);
        assertTrue(parsed.plan().nodes().get(1) instanceof PlanNode.Repeat);
        assertEquals(5, parsed.plan().worstCaseActions());
    }

    @Test
    void actionArgumentsMayBeAJsonObjectOrItsStringForm() {
        JsonArray object =
                JsonParser.parseString("[{\"tool\":\"go_to\",\"args\":{}}]").getAsJsonArray();
        JsonArray string =
                JsonParser.parseString("[{\"tool\":\"go_to\",\"args\":\"{}\"}]").getAsJsonArray();

        var fromObject = QueueParser.parsePlan(object, SCHEMAS, Set.of("go_to"), 8, 8192, 49152);
        var fromString = QueueParser.parsePlan(string, SCHEMAS, Set.of("go_to"), 8, 8192, 49152);

        assertTrue(fromObject.ok(), fromObject.errors().toString());
        assertTrue(fromString.ok(), fromString.errors().toString());
        assertEquals(fromString.plan(), fromObject.plan(), "an object argument behaves like its JSON string");
        for (String bad : new String[] {"[]", "4", "true", "null"}) {
            JsonArray shape = JsonParser.parseString("[{\"tool\":\"go_to\",\"args\":" + bad + "}]")
                    .getAsJsonArray();
            assertFalse(
                    QueueParser.parsePlan(shape, SCHEMAS, Set.of("go_to"), 8, 8192, 49152)
                            .ok(),
                    bad + " is not an argument object");
        }
    }

    @Test
    void reportsEveryNestedErrorWithItsPathAndRejectsExcessExpansionAndCharacters() {
        JsonArray invalid = JsonParser.parseString("""
                [
                  {"when":{"type":"any_of","conditions":[
                    {"type":"unknown"}, {"type":"dimension"}
                  ]},"then":[{"tool":"missing_tool"}]},
                  {"repeat":{"steps":[{"tool":"go_to"}],
                    "until":{"type":"time_elapsed","ticks":1},"max_iterations":65}}
                ]
                """).getAsJsonArray();

        var rejected = QueueParser.parsePlan(invalid, SCHEMAS, Set.of("go_to"), 32, 8192, 49152);

        assertFalse(rejected.ok());
        assertTrue(rejected.plan() == null);
        assertTrue(rejected.errors().stream().anyMatch(e -> e.contains("step 1 → if → condition → any_of #1")));
        assertTrue(rejected.errors().stream().anyMatch(e -> e.contains("step 1 → if → condition → any_of #2")));
        assertTrue(rejected.errors().stream().anyMatch(e -> e.contains("step 1 → then #1")));
        assertTrue(rejected.errors().stream().anyMatch(e -> e.contains("step 2 → repeat")));

        JsonObject nested = new JsonObject();
        nested.addProperty("tool", "go_to");
        for (int i = 0; i < 7; i++) {
            JsonObject repeat = new JsonObject();
            JsonArray body = new JsonArray();
            body.add(nested);
            repeat.add("steps", body);
            repeat.add("until", JsonParser.parseString("{\"type\":\"time_elapsed\",\"ticks\":1}"));
            repeat.addProperty("max_iterations", 64);
            JsonObject wrapper = new JsonObject();
            wrapper.add("repeat", repeat);
            nested = wrapper;
        }
        JsonArray huge = new JsonArray();
        huge.add(nested);
        assertFalse(QueueParser.parsePlan(huge, SCHEMAS, Set.of("go_to"), 32, 8192, 49152)
                .ok());

        JsonArray tooLong =
                JsonParser.parseString("[{\"tool\":\"go_to\",\"args\":\"{}\"}]").getAsJsonArray();
        assertFalse(QueueParser.parsePlan(tooLong, SCHEMAS, Set.of("go_to"), 32, 8192, 10)
                .ok());
    }

    @Test
    void reportsTypedLimitsWithTheirObservedAndAllowedValues() {
        JsonArray thirteen = new JsonArray();
        for (int i = 0; i < 13; i++) {
            thirteen.add(JsonParser.parseString("{\"tool\":\"go_to\"}"));
        }
        var steps = QueueParser.parsePlan(thirteen, SCHEMAS, Set.of("go_to"), 4, 8192, 49152);
        assertFalse(steps.ok());
        assertEquals(List.of(new QueueParser.LimitViolation("steps", 13, 4)), steps.limits());
        assertTrue(
                steps.errors().getFirst().contains("needs 13"), steps.errors().toString());

        JsonArray longArgs = JsonParser.parseString("[{\"tool\":\"go_to\",\"args\":\"{\\\"note\\\":\\\"abcdef\\\"}\"}]")
                .getAsJsonArray();
        long argumentChars =
                JsonParser.parseString("{\"note\":\"abcdef\"}").toString().length();
        var arguments = QueueParser.parsePlan(longArgs, SCHEMAS, Set.of("go_to"), 4, 5, 49152);
        assertFalse(arguments.ok());
        assertEquals(List.of(new QueueParser.LimitViolation("arguments", argumentChars, 5)), arguments.limits());

        JsonArray two = JsonParser.parseString("[{\"tool\":\"go_to\",\"args\":\"{\\\"note\\\":\\\"a\\\"}\"},"
                        + "{\"tool\":\"go_to\",\"args\":\"{\\\"note\\\":\\\"b\\\"}\"}]")
                .getAsJsonArray();
        var sizes = QueueParser.parsePlan(two, SCHEMAS, Set.of("go_to"), 4, 8192, 5);
        assertFalse(sizes.ok());
        assertEquals(
                List.of("plan-size", "total-arguments"),
                sizes.limits().stream().map(QueueParser.LimitViolation::name).toList());
        assertTrue(sizes.limits().stream()
                .allMatch(violation -> violation.observed() > violation.limit() && violation.limit() == 5L));
    }

    @Test
    void rejectsAmbiguousShapesUnexpectedFieldsAndEmptyRequiredArrays() {
        for (String json : new String[] {
            "[{\"tool\":\"go_to\",\"repeat\":{}}]",
            "[{\"when\":{\"type\":\"fluid_ahead\"},\"then\":[]}]",
            "[{\"tool\":\"go_to\",\"extra\":true}]",
            "[{\"when\":{\"type\":\"fluid_ahead\"},\"then\":[],\"else\":[],\"priority\":1}]",
            "[{\"repeat\":{\"steps\":[],\"until\":{\"type\":\"fluid_ahead\"},\"max_iterations\":1}}]",
            "[{\"when\":{\"type\":\"all_of\",\"conditions\":[]},\"then\":[]}]",
            "[{\"when\":{\"type\":\"fluid_ahead\",\"unexpected\":1},\"then\":[]}]"
        }) {
            assertFalse(
                    QueueParser.parsePlan(
                                    JsonParser.parseString(json).getAsJsonArray(),
                                    SCHEMAS,
                                    Set.of("go_to"),
                                    32,
                                    8192,
                                    49152)
                            .ok(),
                    json);
        }
    }

    @Test
    void worstCaseUsesLargestBranchAndMultipliesRepeatBody() {
        JsonArray input = JsonParser.parseString("""
                [
                  {"when":{"type":"fluid_ahead"},"then":[{"tool":"go_to"}],
                   "else":[{"tool":"go_to"},{"tool":"go_to"},{"tool":"go_to"}]},
                  {"repeat":{"steps":[{"tool":"go_to"},{"tool":"go_to"}],
                   "until":{"type":"fluid_ahead"},"max_iterations":4}}
                ]
                """).getAsJsonArray();
        var parsed = QueueParser.parsePlan(input, SCHEMAS, Set.of("go_to"), 11, 8192, 49152);
        assertTrue(parsed.ok(), parsed.errors().toString());
        assertEquals(11, parsed.plan().worstCaseActions());
        assertFalse(QueueParser.parsePlan(input, SCHEMAS, Set.of("go_to"), 10, 8192, 49152)
                .ok());
    }

    @Test
    void flatActionParserSupportsGuardsAndRejectsConditionalNodes() {
        JsonArray flat = JsonParser.parseString("[{\"tool\":\"go_to\",\"when\":[{\"type\":\"fluid_ahead\"}]}]")
                .getAsJsonArray();
        var parsed = QueueParser.parseFlatActions(flat, SCHEMAS, Set.of("go_to"), 32, 8192, 49152);
        assertTrue(parsed.ok(), parsed.errors().toString());
        assertEquals(1, parsed.steps().getFirst().guards().size());
        JsonArray tree = JsonParser.parseString("[{\"when\":{\"type\":\"fluid_ahead\"},\"then\":[]}]")
                .getAsJsonArray();
        assertFalse(QueueParser.parseFlatActions(tree, SCHEMAS, Set.of("go_to"), 32, 8192, 49152)
                .ok());
    }

    @Test
    void worstCaseActionCountSaturatesInsteadOfOverflowing() {
        var child = new PlanNode.Action(new dev.friendai.execution.queue.QueuedStep(
                "go_to",
                new JsonObject(),
                null,
                java.util.List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                null,
                1,
                java.util.List.of()));
        PlanNode nested = child;
        for (int i = 0; i < 20; i++) {
            nested = new PlanNode.Repeat(java.util.List.of(nested), new Guard.FluidAhead(), 64);
        }
        assertEquals(Long.MAX_VALUE, new PlanDefinition(java.util.List.of(nested)).worstCaseActions());
    }

    /** A one-step plan whose conditional carries the given guard, so parsePlan must validate it. */
    private static QueueParser.PlanResult withGuard(JsonObject guard) {
        JsonArray steps = new JsonArray();
        steps.add(action("go_to", guard));
        return QueueParser.parsePlan(steps, SCHEMAS, Map.of(), Set.of("go_to"), 32, 8192, 49152);
    }

    @Test
    void everyGuardTypeRoundTripsThroughThePlanParser() {
        for (GuardFieldSample sample : guardSamples()) {
            JsonObject json = sample.guard().toJson();
            var result = withGuard(json);
            assertTrue(
                    result.ok(),
                    "guard type '" + json.get("type").getAsString() + "' is implemented but was refused: "
                            + result.errors());
        }
    }

    @Test
    void anUnknownGuardFieldIsStillRejected() {
        JsonObject json = new Guard.OwnerOnline().toJson();
        json.addProperty("item", "minecraft:oak_log");
        assertFalse(withGuard(json).ok(), "a field a guard does not read is refused");
    }

    @Test
    void aPlanWithThePreviouslyRefusedGuardsValidates() {
        JsonArray steps = new JsonArray();
        steps.add(action("go_to", weather("rain")));
        steps.add(action("go_to", new Guard.Daytime().toJson()));
        steps.add(action("go_to", new Guard.StationWithin("minecraft:crafting_table", 4).toJson()));
        steps.add(action("go_to", new Guard.PlanDone(3).toJson()));
        steps.add(action("go_to", new Guard.GoalMet(2).toJson()));
        steps.add(action("go_to", new Guard.HandedOver("minecraft:iron_ingot", 4, 0).toJson()));
        var result = QueueParser.parsePlan(steps, SCHEMAS, Map.of(), Set.of("go_to"), 32, 8192, 49152);
        assertTrue(result.ok(), result.errors().toString());
    }

    private static JsonObject weather(String kind) {
        JsonObject json = new JsonObject();
        json.addProperty("type", "weather");
        json.addProperty("weather", kind);
        return json;
    }

    private static JsonObject action(String tool, JsonObject guard) {
        JsonObject step = new JsonObject();
        step.add("when", guard);
        JsonArray then = new JsonArray();
        JsonObject inner = new JsonObject();
        inner.addProperty("tool", tool);
        inner.addProperty("args", "{}");
        then.add(inner);
        step.add("then", then);
        return step;
    }

    private record GuardFieldSample(Guard guard) {}

    private static List<GuardFieldSample> guardSamples() {
        JsonObject blockAt = new JsonObject();
        blockAt.addProperty("type", "block_at");
        blockAt.addProperty("block", "minecraft:stone");
        blockAt.addProperty("x", 1);
        blockAt.addProperty("y", 2);
        blockAt.addProperty("z", 3);
        return List.of(
                new GuardFieldSample(new Guard.HasItem("minecraft:oak_log", 2)),
                new GuardFieldSample(new Guard.InventorySpace(4)),
                new GuardFieldSample(new Guard.HealthAtLeast(60)),
                new GuardFieldSample(new Guard.OwnerWithin(8)),
                new GuardFieldSample(new Guard.BlockWithin("minecraft:stone", 4, 1)),
                new GuardFieldSample(new Guard.InDimension("minecraft:overworld")),
                new GuardFieldSample(new Guard.BlockInFront("minecraft:stone", 2)),
                new GuardFieldSample(new Guard.InBiome("minecraft:plains")),
                new GuardFieldSample(new Guard.FluidAhead()),
                new GuardFieldSample(new Guard.DistanceTravelled(20)),
                new GuardFieldSample(new Guard.TimeElapsed(100)),
                new GuardFieldSample(new Guard.OwnerHasAtLeast("minecraft:iron_ingot", 3)),
                new GuardFieldSample(new Guard.HandedOver("minecraft:iron_ingot", 4, 0)),
                new GuardFieldSample(new Guard.PickedUp("minecraft:iron_ingot", 4, 0)),
                new GuardFieldSample(new Guard.Possesses("minecraft:iron_ingot", 4)),
                new GuardFieldSample(Guard.parse(blockAt).orElseThrow()),
                new GuardFieldSample(new Guard.OwnerOnline()),
                new GuardFieldSample(new Guard.OwnerOffline()),
                new GuardFieldSample(new Guard.Daytime()),
                new GuardFieldSample(new Guard.Nighttime()),
                new GuardFieldSample(Guard.parse(weather("rain")).orElseThrow()),
                new GuardFieldSample(new Guard.FoodAtLeast(10)),
                new GuardFieldSample(new Guard.XpAtLeast(5)),
                new GuardFieldSample(new Guard.StationWithin("minecraft:crafting_table", 4)),
                new GuardFieldSample(new Guard.ToolAtLeast("minecraft:iron_ore")),
                new GuardFieldSample(new Guard.PlanDone(3)),
                new GuardFieldSample(new Guard.GoalMet(2)),
                new GuardFieldSample(new Guard.AllOf(List.of(new Guard.Daytime(), new Guard.OwnerOnline()))),
                new GuardFieldSample(new Guard.AnyOf(List.of(new Guard.Nighttime(), new Guard.OwnerOffline()))),
                new GuardFieldSample(new Guard.Not(new Guard.OwnerOnline())));
    }
}
