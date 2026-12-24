package dev.friendai.agent.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.tool.QueueParser;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

class PlannerParserTest {
    private static final JsonObject JUMP_SCHEMA = JsonParser.parseString(
                    "{\"type\":\"object\",\"properties\":{\"count\":{\"type\":\"integer\"}}}")
            .getAsJsonObject();
    private static final Map<String, JsonObject> SCHEMAS = Map.of("jump", JUMP_SCHEMA, "go_to", JUMP_SCHEMA);
    private static final Set<String> ALL = Set.of("jump", "go_to", "trust_player");

    private static PlannerParser.Parsed parse(String text) {
        return PlannerParser.parse(text, SCHEMAS, ALL, 12, 8192, 49152);
    }

    private static List<QueuedStep> actionSteps(PlanProposal proposal) {
        return proposal.plan().nodes().stream()
                .map(node -> assertInstanceOf(PlanNode.Action.class, node).step())
                .toList();
    }

    @Test
    void parsesAValidProposalWithRationale() {
        PlannerParser.Parsed p = parse("{\"rationale\":\"jump twice\",\"expected_outcome\":\"hopped\","
                + "\"steps\":[{\"tool\":\"jump\",\"args\":\"{\\\"count\\\":2}\"},{\"tool\":\"go_to\",\"after\":[1]}]}");
        assertTrue(p.ok(), p.errors().toString());
        PlanProposal proposal = p.proposal().orElseThrow();
        assertEquals(2, actionSteps(proposal).size());
        assertEquals("jump twice", proposal.rationale());
        assertEquals("hopped", proposal.expectedOutcome());
        assertEquals(2, proposal.stepsJson().size());
    }

    @Test
    void objectArgsAreAcceptedAndNormalizedToAString() {
        PlannerParser.Parsed p = parse("{\"steps\":[{\"tool\":\"jump\",\"args\":{\"count\":3}}]}");
        assertTrue(p.ok(), p.errors().toString());
        assertTrue(p.proposal()
                .orElseThrow()
                .stepsJson()
                .get(0)
                .getAsJsonObject()
                .get("args")
                .getAsJsonPrimitive()
                .isString());
        assertEquals(
                3,
                actionSteps(p.proposal().orElseThrow())
                        .getFirst()
                        .args()
                        .get("count")
                        .getAsInt());
    }

    @Test
    void theProposalStepsCarryTheDocumentedAliasTheParserApplied() {
        Map<String, UnaryOperator<JsonObject>> normalizers = Map.of("jump", args -> {
            JsonObject normalized = args.deepCopy();
            if (normalized.has("n")) {
                normalized.add("count", normalized.remove("n"));
            }
            return normalized;
        });

        PlannerParser.Parsed parsed = PlannerParser.parse(
                "{\"steps\":[{\"tool\":\"jump\",\"args\":{\"n\":2}}]}", SCHEMAS, normalizers, ALL, 12, 8192, 49152);

        assertTrue(parsed.ok(), parsed.errors().toString());
        JsonObject step = parsed.proposal().orElseThrow().stepsJson().get(0).getAsJsonObject();
        JsonObject args = JsonParser.parseString(step.get("args").getAsString()).getAsJsonObject();
        assertFalse(args.has("n"));
        assertEquals(2, args.get("count").getAsInt());
    }

    @Test
    void theProposalStepsCanBeParsedAgainByTheQueueParser() {
        PlannerParser.Parsed parsed = parse("""
                {"steps":[
                  {"when":{"type":"fluid_ahead"},"then":[{"tool":"jump","args":{"count":2}}],
                   "else":[{"repeat":{"steps":[{"tool":"go_to"}],
                     "until":{"type":"time_elapsed","ticks":20},"max_iterations":2}}]}
                ]}
                """);
        assertTrue(parsed.ok(), parsed.errors().toString());

        QueueParser.PlanResult reparsed =
                QueueParser.parsePlan(parsed.proposal().orElseThrow().stepsJson(), SCHEMAS, ALL, 12, 8192, 49152);

        assertTrue(reparsed.ok(), reparsed.errors().toString());
    }

    @Test
    void parsesTheBoundedStageAndLeavesAbsentStagesNull() {
        PlannerParser.Parsed staged = parse("{\"rationale\":\"one stage\",\"stage\":{\"objective\":\"carry 3 ingots\","
                + "\"done_when\":{\"type\":\"has_item\",\"item\":\"minecraft:iron_ingot\",\"count\":3}},"
                + "\"steps\":[{\"tool\":\"jump\"}]}");
        assertTrue(staged.ok(), staged.errors().toString());
        var stage = staged.proposal().orElseThrow().stage();
        assertEquals("carry 3 ingots", stage.objective());
        assertEquals(new dev.friendai.execution.queue.Guard.HasItem("minecraft:iron_ingot", 3), stage.doneWhen());

        PlannerParser.Parsed plain = parse("{\"steps\":[{\"tool\":\"jump\"}]}");
        assertTrue(plain.ok(), plain.errors().toString());
        assertEquals(null, plain.proposal().orElseThrow().stage());
    }

    @Test
    void aBuildGeneratorPayloadIsCheckedBeforeThePlanIsAccepted() {
        JsonObject buildSchema = JsonParser.parseString(
                        "{\"type\":\"object\",\"properties\":{\"generator\":{\"type\":\"string\"}}}")
                .getAsJsonObject();
        Map<String, JsonObject> schemas = Map.of("build_structure", buildSchema);
        Map<String, UnaryOperator<JsonObject>> normalizers =
                Map.of("build_structure", dev.friendai.features.construction.GeneratorArg::normalize);
        Set<String> allowed = Set.of("build_structure");

        PlannerParser.Parsed malformed = PlannerParser.parse(
                "{\"steps\":[{\"tool\":\"build_structure\",\"args\":{\"generator\":\"{bad?\"}}]}",
                schemas,
                normalizers,
                allowed,
                4,
                8192,
                49152);
        assertFalse(malformed.ok(), "malformed generator JSON must not enter a plan");
        assertTrue(
                malformed.errors().toString().contains("generator must be a JSON object"),
                malformed.errors().toString());

        PlannerParser.Parsed scalar = PlannerParser.parse(
                "{\"steps\":[{\"tool\":\"build_structure\",\"args\":{\"generator\":\"5\"}}]}",
                schemas,
                normalizers,
                allowed,
                4,
                8192,
                49152);
        assertFalse(scalar.ok(), "a JSON scalar is not a generator object");
        assertTrue(
                scalar.errors().toString().contains("generator must be a JSON object"),
                scalar.errors().toString());

        PlannerParser.Parsed valid = PlannerParser.parse(
                "{\"steps\":[{\"tool\":\"build_structure\",\"args\":{\"generator\":\"{\\\"type\\\":\\\"platform\\\",\\\"width\\\":3}\"}}]}",
                schemas,
                normalizers,
                allowed,
                4,
                8192,
                49152);
        assertTrue(valid.ok(), valid.errors().toString());
        String stored = valid.proposal()
                .orElseThrow()
                .stepsJson()
                .get(0)
                .getAsJsonObject()
                .get("args")
                .getAsString();
        JsonObject storedArgs = JsonParser.parseString(stored).getAsJsonObject();
        assertTrue(
                storedArgs.get("generator").getAsJsonPrimitive().isString(),
                "the supported JSON string form is preserved in the proposal");
        JsonObject generator = dev.friendai.features.construction.GeneratorArg.parseObject(
                storedArgs.get("generator").getAsString());
        assertTrue(generator != null && "platform".equals(generator.get("type").getAsString()), stored);
    }

    @Test
    void aGeneratorObjectPassedAsAJsonObjectIsNormalizedToTheStringForm() {
        JsonObject args = new JsonObject();
        args.add("generator", JsonParser.parseString("{\"type\":\"platform\"}"));
        JsonObject normalized = dev.friendai.features.construction.GeneratorArg.normalize(args);
        assertTrue(normalized.get("generator").getAsJsonPrimitive().isString());
        assertTrue(normalized.get("generator").getAsString().contains("platform"));
        assertTrue(args.get("generator").isJsonObject(), "the input object is not mutated");
    }

    @Test
    void aStageWithoutALiveFactIsRefused() {
        PlannerParser.Parsed nonFact = parse("{\"stage\":{\"objective\":\"queued\",\"done_when\":"
                + "{\"type\":\"plan_done\",\"plan\":4}},\"steps\":[{\"tool\":\"jump\"}]}");
        assertFalse(nonFact.ok());
        assertEquals(PlanFailure.Code.STEPS_INVALID, nonFact.failure().code());
        assertTrue(
                nonFact.failure().detail().contains("done_when"),
                nonFact.failure().detail());

        PlannerParser.Parsed notObject = parse("{\"stage\":\"carry iron\",\"steps\":[{\"tool\":\"jump\"}]}");
        assertFalse(notObject.ok());
        assertEquals(PlanFailure.Code.STEPS_INVALID, notObject.failure().code());
    }

    @Test
    void aBlockerReplyQueuesNothingAndIsTyped() {
        PlannerParser.Parsed blocked = parse("{\"rationale\":\"cannot\",\"blocker\":\"no reachable iron source\"}");
        assertFalse(blocked.ok());
        assertEquals(PlanFailure.Code.BLOCKED, blocked.failure().code());
        assertEquals("no reachable iron source", blocked.failure().detail());

        PlannerParser.Parsed blockingWithSteps =
                parse("{\"blocker\":\"needs the owner's decision\",\"steps\":[{\"tool\":\"jump\"}]}");
        assertFalse(blockingWithSteps.ok(), "a blocker never lets its steps run");
        assertEquals(PlanFailure.Code.BLOCKED, blockingWithSteps.failure().code());
    }

    @Test
    void stripsCodeFencesAndChat() {
        PlannerParser.Parsed p = parse("Sure!\n```json\n{\"steps\":[{\"tool\":\"jump\"}]}\n```\nHope it helps.");
        assertTrue(p.ok(), p.errors().toString());
    }

    @Test
    void aBareArrayOfStepsIsAccepted() {
        PlannerParser.Parsed p = parse("[{\"tool\":\"jump\"},{\"tool\":\"go_to\"}]");
        assertTrue(p.ok(), p.errors().toString());
        assertEquals(2, actionSteps(p.proposal().orElseThrow()).size());
    }

    @Test
    void anExampleBeforeThePlanDoesNotHideIt() {
        PlannerParser.Parsed p = parse("Args look like {\"count\": 2}; the plan is {\"steps\":[{\"tool\":\"jump\"}]}");
        assertTrue(p.ok(), p.errors().toString());
        assertEquals(1, actionSteps(p.proposal().orElseThrow()).size());
    }

    @Test
    void bracesInProseAfterTheObjectDoNotBreakIt() {
        PlannerParser.Parsed p = parse("{\"steps\":[{\"tool\":\"jump\"}]}\nArgs look like {\"count\": 2}");
        assertTrue(p.ok(), p.errors().toString());
        assertEquals(1, actionSteps(p.proposal().orElseThrow()).size());
    }

    @Test
    void invalidJsonReturnsErrors() {
        assertFalse(parse("I think you should jump").ok());
        assertFalse(parse("{\"steps\": 5}").ok());
        assertFalse(parse("").ok());
        assertFalse(parse(null).ok());
    }

    @Test
    void unknownToolIsAnError() {
        PlannerParser.Parsed p = parse("{\"steps\":[{\"tool\":\"teleport\"}]}");
        assertFalse(p.ok());
        assertTrue(
                p.errors().get(0).contains("unknown tool 'teleport'"),
                p.errors().toString());
    }

    @Test
    void toolOutsideTheRequestersAllowedSetIsAnError() {
        PlannerParser.Parsed p = parse("{\"steps\":[{\"tool\":\"trust_player\"}]}");
        assertFalse(p.ok());
        assertTrue(
                p.errors().get(0).contains("cannot be used in a plan"),
                p.errors().toString());
    }

    @Test
    void stepLimitApplies() {
        StringBuilder steps = new StringBuilder("{\"steps\":[");
        for (int i = 0; i < 13; i++) {
            steps.append(i > 0 ? "," : "").append("{\"tool\":\"jump\"}");
        }
        PlannerParser.Parsed p = parse(steps.append("]}").toString());
        assertFalse(p.ok());
        assertTrue(
                p.errors().get(0).contains("worst-case action count exceeds 12"),
                p.errors().toString());
    }

    @Test
    void aStepCapOverrunCarriesItsOwnCodeAndValues() {
        StringBuilder steps = new StringBuilder("{\"steps\":[");
        for (int i = 0; i < 13; i++) {
            steps.append(i > 0 ? "," : "").append("{\"tool\":\"jump\"}");
        }
        PlannerParser.Parsed p = parse(steps.append("]}").toString());
        assertFalse(p.ok());
        assertEquals(PlanFailure.Code.LIMIT_EXCEEDED, p.failure().code());
        assertEquals(
                Map.of("limitKind", "steps", "observed", "13", "limit", "12"),
                p.failure().facts());
        assertEquals(
                PlanFailure.Code.STEPS_INVALID,
                parse("{\"steps\":[{\"tool\":\"teleport\"}]}").failure().code(),
                "an unknown tool is a rejected step, not a queue limit");
    }

    @Test
    void anArgumentCapOverrunNamesTheArgumentsAndTheirValues() {
        long argumentChars = JsonParser.parseString("{\"count\":1}").toString().length();
        PlannerParser.Parsed p = PlannerParser.parse(
                "{\"steps\":[{\"tool\":\"jump\",\"args\":{\"count\":1}}]}", SCHEMAS, ALL, 12, 5, 49152);
        assertFalse(p.ok());
        assertEquals(PlanFailure.Code.LIMIT_EXCEEDED, p.failure().code());
        assertEquals(
                Map.of("limitKind", "arguments", "observed", Long.toString(argumentChars), "limit", "5"),
                p.failure().facts());
    }

    @Test
    void aPlanThatAlsoHasARejectedStepKeepsTheStepCode() {
        PlannerParser.Parsed p = PlannerParser.parse(
                "{\"steps\":[{\"tool\":\"teleport\"},{\"tool\":\"jump\",\"args\":{\"count\":1}}]}",
                SCHEMAS,
                ALL,
                12,
                5,
                49152);
        assertFalse(p.ok());
        assertEquals(PlanFailure.Code.STEPS_INVALID, p.failure().code());
        assertTrue(p.errors().stream().anyMatch(error -> error.contains("unknown tool 'teleport'")));
    }

    @Test
    void anOversizedReplyKeepsItsOwnCodeAndNoValues() {
        PlannerParser.Parsed p = PlannerParser.parse(
                "{\"steps\":[{\"tool\":\"jump\"}]}" + " ".repeat(PlannerParser.MAX_REPLY_CHARS),
                SCHEMAS,
                ALL,
                12,
                8192,
                49152);
        assertEquals(PlanFailure.Code.TOO_LARGE, p.failure().code());
        assertTrue(p.failure().facts().isEmpty());
    }

    @Test
    void emptyStepListIsAnError() {
        assertFalse(parse("{\"steps\":[]}").ok());
    }

    @Test
    void longRationaleIsCut() {
        PlannerParser.Parsed p = parse("{\"rationale\":\"" + "x".repeat(1000) + "\",\"steps\":[{\"tool\":\"jump\"}]}");
        assertEquals(
                PlannerParser.MAX_NOTE, p.proposal().orElseThrow().rationale().length());
    }

    @Test
    void parsedStepsCarryTheListOrder() {
        PlannerParser.Parsed p = parse("{\"steps\":[{\"tool\":\"go_to\"},{\"tool\":\"jump\"}]}");
        assertEquals(
                List.of("go_to", "jump"),
                actionSteps(p.proposal().orElseThrow()).stream()
                        .map(s -> s.tool())
                        .toList());
    }

    @Test
    void nestedActionObjectArgumentsNormalizeAndPreserveThePlanTree() {
        PlannerParser.Parsed parsed = parse("""
                {"steps":[
                  {"when":{"type":"fluid_ahead"},"then":[{"tool":"jump","args":{"count":2}}],
                   "else":[{"repeat":{"steps":[{"tool":"go_to","args":{"count":3}}],
                     "until":{"type":"time_elapsed","ticks":20},"max_iterations":2}}]}
                ]}
                """);
        assertTrue(parsed.ok(), parsed.errors().toString());
        var proposal = parsed.proposal().orElseThrow();
        assertEquals(1, proposal.plan().nodes().size());
        assertTrue(proposal.stepsJson()
                .get(0)
                .getAsJsonObject()
                .getAsJsonArray("then")
                .get(0)
                .getAsJsonObject()
                .get("args")
                .getAsJsonPrimitive()
                .isString());
        PlanNode.Conditional conditional = assertInstanceOf(
                PlanNode.Conditional.class, proposal.plan().nodes().getFirst());
        assertInstanceOf(PlanNode.Action.class, conditional.thenNodes().getFirst());
        assertInstanceOf(PlanNode.Repeat.class, conditional.elseNodes().getFirst());
    }

    @Test
    void nestedDisallowedToolHasAPathQualifiedError() {
        PlannerParser.Parsed parsed = parse("""
                {"steps":[{"when":{"type":"fluid_ahead"},"then":[{"tool":"trust_player"}]}]}
                """);
        assertFalse(parsed.ok());
        assertTrue(
                parsed.errors().stream()
                        .anyMatch(error ->
                                error.contains("step 1 → then #1") && error.contains("cannot be used in a plan")),
                parsed.errors().toString());
    }

    private static final String NESTED = "{\"steps\":[{\"when\":{\"type\":\"has_item\","
            + "\"item\":\"minecraft:oak_log\",\"count\":2},\"then\":[{\"tool\":\"jump\"}]}]}";

    @Test
    void aNarrowShapeRejectsATreeBeforeTheCommitWould() {
        PlannerParser.Parsed flatOnly =
                PlannerParser.parse(NESTED, SCHEMAS, Map.of(), ALL, 12, 8192, 49152, PlanShape.ACTIONS);
        assertFalse(flatOnly.ok());
        assertTrue(
                flatOnly.failure().detail().contains("flat actions only"),
                flatOnly.failure().detail());
        assertTrue(
                PlannerParser.parse(NESTED, SCHEMAS, Map.of(), ALL, 12, 8192, 49152, PlanShape.TREE)
                        .ok(),
                "the same reply is a valid plan for a whole-tree occasion");
    }
}
