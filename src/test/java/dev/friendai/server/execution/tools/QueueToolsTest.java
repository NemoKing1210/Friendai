package dev.friendai.server.execution.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.goal.Criterion;
import dev.friendai.agent.goal.GoalStage;
import dev.friendai.agent.goal.OrderIntent;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.tools.ToolCatalog;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.JobState;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.PlanOptions;
import dev.friendai.execution.queue.PlanPatch;
import dev.friendai.execution.queue.QueueLimits;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.QueueParser;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolRegistry;
import dev.friendai.execution.tool.ToolResult;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class QueueToolsTest {
    private static final Set<String> NAMES =
            Set.of("queue_add", "queue_show", "queue_edit", "plan_validate", "plan_help");

    @Test
    void registersTrustedQueueToolsUsingOnlyAlreadyRegisteredPlannableTaskDefinitions() {
        ToolRegistry<CompanionEntity> tools = new ToolRegistry<>();
        FeatureToolRegistry registry = new FeatureToolRegistry(tools, QueueToolsTest::taskTool);
        registry.registerTask(taskDefinition("look_around", true));
        registry.registerTask(taskDefinition("player_view", false));

        new QueueTools(new QueueToolAccessStub()).register(registry);

        assertTrue(names(tools.specs(AccessLevel.TRUSTED)).containsAll(NAMES));
        assertTrue(names(tools.specs(AccessLevel.OWNER)).containsAll(NAMES));
        assertTrue(tools.specs(AccessLevel.GUEST).isEmpty());
        assertEquals(
                NAMES,
                registry.catalogMetadata().stream()
                        .map(ToolMeta::name)
                        .filter(NAMES::contains)
                        .collect(Collectors.toSet()));
        registry.catalogMetadata().stream()
                .filter(meta -> NAMES.contains(meta.name()))
                .forEach(meta ->
                        assertEquals(ToolCatalog.defaults().meta(meta.name()).orElseThrow(), meta));

        JsonObject queueAdd = schema(tools, "queue_add");
        JsonObject steps = queueAdd.getAsJsonObject("properties").getAsJsonObject("steps");
        assertEquals(64, steps.get("maxItems").getAsInt());
        assertEquals(
                Set.of("look_around"),
                strings(steps.getAsJsonObject("items")
                        .getAsJsonObject("properties")
                        .getAsJsonObject("tool")
                        .getAsJsonArray("enum")));
        assertEquals(
                64,
                schema(tools, "plan_validate")
                        .getAsJsonObject("properties")
                        .getAsJsonObject("steps")
                        .get("maxItems")
                        .getAsInt());
    }

    @Test
    void planHelpRemainsAvailableAndDocumentsConditionalPlanGrammar() {
        ToolRegistry<CompanionEntity> tools = new ToolRegistry<>();
        FeatureToolRegistry registry = new FeatureToolRegistry(tools, QueueToolsTest::taskTool);
        registry.registerTask(taskDefinition("look_around", true));
        new QueueTools(new QueueToolAccessStub()).register(registry);

        ToolResult result = tools.bind(null)
                .execute(
                        new ToolCall("help", "plan_help", new JsonObject(), "{}", null),
                        new Caller(UUID.randomUUID(), "Tester", AccessLevel.TRUSTED));

        assertTrue(result.content().contains("max_iterations"));
        assertTrue(result.content().contains("all_of/any_of"));
    }

    @Test
    void schemaExposesTheParserClosedGuardVocabularyAndRepeatRequirements() {
        ToolRegistry<CompanionEntity> tools = new ToolRegistry<>();
        FeatureToolRegistry registry = new FeatureToolRegistry(tools, QueueToolsTest::taskTool);
        registry.registerTask(taskDefinition("look_around", true));
        new QueueTools(new QueueToolAccessStub()).register(registry);

        JsonObject step = schema(tools, "queue_add")
                .getAsJsonObject("properties")
                .getAsJsonObject("steps")
                .getAsJsonObject("items");
        JsonObject repeat = step.getAsJsonObject("properties").getAsJsonObject("repeat");
        assertEquals(
                Set.of("steps", "until", "max_iterations"),
                strings(repeat.getAsJsonArray("required")),
                "a repeat requires all three fields");
        assertFalse(repeat.get("additionalProperties").getAsBoolean(), "a repeat accepts no extra shape keys");
        assertEquals(3, step.getAsJsonArray("oneOf").size(), "action, conditional and repeat are exclusive shapes");

        JsonObject condition = repeat.getAsJsonObject("properties").getAsJsonObject("until");
        JsonObject conditionProps = condition.getAsJsonObject("properties");
        Set<String> vocabularyTypes = Guard.fieldVocabulary().stream()
                .map(Guard.GuardField::type)
                .collect(java.util.stream.Collectors.toSet());
        assertEquals(
                vocabularyTypes,
                strings(conditionProps.getAsJsonObject("type").getAsJsonArray("enum")),
                "condition type comes from the parser's closed vocabulary");
        for (Guard.GuardField field : Guard.fieldVocabulary()) {
            for (String key : field.keys()) {
                assertTrue(conditionProps.has(key), "the schema exposes condition field " + key);
            }
        }
        assertEquals(
                "integer", conditionProps.getAsJsonObject("ticks").get("type").getAsString());
        assertFalse(conditionProps.has("seconds"), "an invented condition field is not advertised");

        java.util.Map<String, JsonObject> schemas = java.util.Map.of("look_around", new JsonObject());
        var valid = QueueParser.parsePlan(
                JsonParser.parseString("[{\"repeat\":{\"steps\":[{\"tool\":\"look_around\"}],\"until\":"
                                + "{\"type\":\"time_elapsed\",\"ticks\":20},\"max_iterations\":2}}]")
                        .getAsJsonArray(),
                schemas,
                Set.of("look_around"),
                8,
                8192,
                49152);
        assertTrue(valid.ok(), valid.errors().toString());
        var missing = QueueParser.parsePlan(
                JsonParser.parseString(
                                "[{\"repeat\":{\"steps\":[{\"tool\":\"look_around\"}]," + "\"max_iterations\":2}}]")
                        .getAsJsonArray(),
                schemas,
                Set.of("look_around"),
                8,
                8192,
                49152);
        assertTrue(
                missing.errors().stream()
                        .anyMatch(error -> error.contains("missing required until")
                                && error.contains("repeat accepts exactly steps, until, and max_iterations")),
                missing.errors().toString());
        JsonArray wrongField = JsonParser.parseString("[{\"repeat\":{\"steps\":[{\"tool\":\"look_around\"}],"
                        + "\"until\":{\"type\":\"time_elapsed\",\"seconds\":20},\"max_iterations\":2}}]")
                .getAsJsonArray();
        var refused = QueueParser.parsePlan(wrongField, schemas, Set.of("look_around"), 8, 8192, 49152);
        assertFalse(refused.ok(), "time_elapsed.seconds is refused");
    }

    @Test
    void aRunningJobRefusalKeepsThePlanInsteadOfRestartingIt() {
        String running = QueueTools.updateRefusal(job(7, 3, JobState.RUNNING));
        assertTrue(running.contains("running"), running);
        assertTrue(running.contains("retry") && running.contains("replace"), running);
        assertTrue(running.contains("plan #3"), running);
        assertFalse(running.contains("cancel plan"), "a running job must not be answered with a whole-plan restart");

        String failed = QueueTools.updateRefusal(job(8, 3, JobState.FAILED));
        assertTrue(failed.contains("failed"), failed);
        assertTrue(failed.contains("retry it first, then update"), failed);
        assertTrue(failed.contains("action=replace") && failed.contains("plan #3"), failed);
        assertFalse(failed.contains("cancel plan"), failed);

        // A cancelled step cannot be retried (JobQueue.retry accepts only FAILED), so the refusal must not say it can.
        String cancelled = QueueTools.updateRefusal(job(9, 3, JobState.CANCELLED));
        assertTrue(cancelled.contains("cancelled"), cancelled);
        assertFalse(cancelled.contains("retry it first"), cancelled);
        assertTrue(cancelled.contains("action=replace"), cancelled);
    }

    @Test
    void aOneJobActionWithoutAJobNamesPlanPatchAndCancel() {
        JsonObject planOnly = new JsonObject();
        planOnly.addProperty("plan", 7);
        JsonObject jobNamed = new JsonObject();
        jobNamed.addProperty("job", 7);

        assertNull(QueueTools.missingJobRefusal("replace", jobNamed), "a named job is not refused");
        assertNull(QueueTools.missingJobRefusal("priority", planOnly), "priority changes a whole plan by itself");
        assertNull(
                QueueTools.missingJobRefusal("retry", planOnly),
                "retry with a plan id names the unique failed step itself");
        String refusal = QueueTools.missingJobRefusal("replace", planOnly);

        assertTrue(refusal.contains("action=replace"), refusal);
        assertTrue(refusal.contains("job=<id>"), refusal);
        assertTrue(refusal.contains("plan_patch"), refusal);
        assertTrue(refusal.contains("action=cancel plan=<id>"), refusal);
        assertTrue(refusal.contains("unstarted"), refusal);
        assertTrue(refusal.contains("cannot be replaced as a whole"), refusal);

        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long plan = queue.addStructuredPlan(
                "p", new PlanDefinition(List.of(new PlanNode.Action(step()))), PlanOptions.DEFAULT);
        var applied = PlanPatch.apply(queue, plan, "", List.of(), 0, 0, List.of(new PlanNode.Action(step())));
        assertTrue(applied.ok(), "the named plan_patch path accepts an unstarted structured plan: " + applied.text());
    }

    /**
     * The rule a preview applies before the owner approves and the queue applies when they do: an incomplete proposal
     * is refused by name, and a complete one passes. Neither verdict depends on the queue.
     */
    /**
     * A repaired tree comes from the parser with every action unbound; the admission must give each step the
     * consulting principal, or a guest's repair would later run as the owner.
     */
    @Test
    void aRepairedTreeCarriesTheConsultingPrincipalOnEveryAction() {
        Caller truster = new Caller(UUID.randomUUID(), "Truster", AccessLevel.TRUSTED);
        PlanDefinition unbound = new PlanDefinition(List.of(
                new PlanNode.Action(step()),
                new PlanNode.Conditional(
                        new Guard.HasItem("minecraft:stone", 1),
                        List.of(new PlanNode.Action(step("wait", "{}"))),
                        List.of())));

        PlanDefinition bound =
                QueueTools.bindPlan(unbound, java.util.Map.of("wait", taskDefinition("wait", true)), truster);

        assertTrue(
                bound.executableActions().stream()
                        .allMatch(action -> truster.uuid().equals(action.principal())),
                "every repaired action must carry the consulting principal: " + bound.executableActions());
        assertTrue(
                unbound.executableActions().stream().allMatch(action -> action.principal() == null),
                "the parser's unbound tree really has no principal, so this test proves the binding happened");
    }

    @Test
    void theOrderAdmissionRefusesAnIncompleteProposalAndAcceptsACompleteOne() {
        OrderIntent order = OrderIntent.parse("give me 2 bread and 4 oak logs");
        PlanDefinition breadOnly = new PlanDefinition(
                List.of(new PlanNode.Action(step("give_items", "{\"item\":\"minecraft:bread\",\"count\":2}"))));
        PlanDefinition both = new PlanDefinition(List.of(
                new PlanNode.Action(step("give_items", "{\"item\":\"minecraft:bread\",\"count\":2}")),
                new PlanNode.Action(step("give_items", "{\"item\":\"minecraft:oak_log\",\"count\":4}"))));

        ToolResult refused = QueueTools.admitOrder(order, List.of(), breadOnly);
        assertTrue(refused.error(), "a preview of the bread alone must not be offered as ready");
        assertTrue(refused.content().contains("minecraft:oak_log"), refused.content());
        assertFalse(QueueTools.admitOrder(order, List.of(), both).error(), "both deliveries answer the order");
    }

    /** A proven delivery shrinks the order the same way at preview time, so a recovery proposal is not refused. */
    @Test
    void aProvenDeliveryIsNotDemandedAgainAtPreview() {
        OrderIntent order = OrderIntent.parse("give me 2 bread and 4 oak logs");
        PlanDefinition logsOnly = new PlanDefinition(
                List.of(new PlanNode.Action(step("give_items", "{\"item\":\"minecraft:oak_log\",\"count\":4}"))));
        List<Criterion> proved = List.of(new Criterion(
                "two loaves handed over", java.util.Optional.of(new Guard.HandedOver("minecraft:bread", 2, 10))));

        assertTrue(QueueTools.admitOrder(order, List.of(), logsOnly).error(), "the whole order still owes its bread");
        assertFalse(
                QueueTools.admitOrder(order, proved, logsOnly).error(),
                "the bread is already proved, so the logs alone answer the rest");
    }

    /**
     * The unnamed build a block_at-only goal yields names itself in the error, asks for the build step, and a staged
     * plan answers the stage's own done_when instead of the whole build order.
     */
    @Test
    void theOrderAdmissionNamesTheBuildStepForAnUnnamedBuildAndAdmitsAStage() {
        OrderIntent order = OrderIntent.fromCriteria(
                "Построить простой деревянный домик",
                List.of(new Criterion(
                        "a plank at the home",
                        java.util.Optional.of(new Guard.BlockAt("minecraft:oak_planks", -20, 86, -8)))));
        PlanDefinition craft = new PlanDefinition(
                List.of(new PlanNode.Action(step("craft_item", "{\"item\":\"minecraft:chest\",\"count\":1}"))));

        ToolResult refused = QueueTools.admitOrder(order, List.of(), craft);
        assertTrue(refused.error(), "a build order without a build step is refused");
        assertTrue(refused.content().contains("does not cover the order"), refused.content());
        assertTrue(refused.content().contains("the building"), refused.content());
        assertTrue(refused.content().contains("build_structure"), refused.content());
        assertFalse(refused.content().contains("—  ("), "no blank item gap: " + refused.content());
        assertFalse(
                refused.content().contains("delivers each requested item"),
                "a build gap gets the build hint: " + refused.content());

        GoalStage craftStage = new GoalStage("craft a chest", new Guard.HasItem("minecraft:chest", 1));
        assertFalse(
                QueueTools.admitOrder(order, List.of(), craft, craftStage).error(),
                "the craft stage is admitted against the stage's own done_when");

        GoalStage buildStage = new GoalStage("build the house", new Guard.BlockAt("minecraft:oak_planks", -20, 86, -8));
        ToolResult stageRefused = QueueTools.admitOrder(order, List.of(), craft, buildStage);
        assertTrue(stageRefused.error(), "a build stage without build_structure is refused");
        assertTrue(stageRefused.content().contains("the building"), stageRefused.content());
        assertTrue(stageRefused.content().contains("build_structure"), stageRefused.content());
    }

    private static QueuedStep step() {
        return new QueuedStep("wait", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of());
    }

    private static QueuedStep step(String tool, String json) {
        return new QueuedStep(
                tool,
                com.google.gson.JsonParser.parseString(json).getAsJsonObject(),
                null,
                List.of(),
                GuardAction.WAIT,
                null,
                1,
                List.of());
    }

    private static Job job(long id, long planId, JobState state) {
        return new Job(
                id,
                planId,
                "obtain_item",
                new JsonObject(),
                0,
                false,
                0,
                state,
                List.of(),
                GuardAction.WAIT,
                FailurePolicy.ASK,
                1,
                0,
                List.of(),
                "",
                0);
    }

    private static TaskToolDefinition taskDefinition(String name, boolean plannable) {
        return new TaskToolDefinition(
                name,
                "Task " + name,
                new JsonObject(),
                (companion, args) -> null,
                plannable,
                ToolCatalog.defaults().meta(name).orElseThrow());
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
                return ToolResult.ok("task");
            }
        };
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

    private static final class QueueToolAccessStub implements QueueToolAccess {
        @Override
        public Caller currentCaller(CompanionEntity companion, UUID principal) {
            throw new AssertionError("Registration must not resolve a current caller");
        }
    }
}
