package dev.friendai.server.execution.tools;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.goal.GoalStage;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.HoldKey;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.JobState;
import dev.friendai.execution.queue.MergePolicy;
import dev.friendai.execution.queue.PlanCodec;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanFingerprint;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.PlanOptions;
import dev.friendai.execution.queue.PlanPatch;
import dev.friendai.execution.queue.PlanPath;
import dev.friendai.execution.queue.QueueHold;
import dev.friendai.execution.queue.QueueOptimizer;
import dev.friendai.execution.queue.QueueText;
import dev.friendai.execution.queue.QueueTradeScope;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.ArgCoercion;
import dev.friendai.execution.tool.ArgValidator;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.QueueParser;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.server.creative.CreativeModeService;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.task.plan.PlanStepFactory;
import dev.friendai.task.plan.StepFactory;
import dev.friendai.task.queue.CompanionGuardFacts;
import dev.friendai.world.block.BlockMatcher;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;

/** LLM-facing queue operations. */
public final class QueueTools implements FeatureToolContributor {
    public static final String TRADING_SCOPE_ARG = dev.friendai.execution.queue.QueueTradeScope.ARG;
    private static final dev.friendai.execution.queue.QueueLimits LIMITS =
            dev.friendai.execution.queue.QueueLimits.DEFAULTS;
    /** The queue_edit actions that change exactly one job; a whole plan has its own paths. */
    private static final Set<String> JOB_ONLY_ACTIONS = Set.of("move", "update", "replace", "retry", "skip");

    private final QueueToolAccess access;

    public QueueTools(QueueToolAccess access) {
        this.access = Objects.requireNonNull(access);
    }

    @Override
    public void register(FeatureToolRegistry registry) {
        Map<String, TaskToolDefinition> all = new LinkedHashMap<>();
        registry.taskDefinitions().values().stream()
                .filter(TaskToolDefinition::plannable)
                .forEach(definition -> all.put(definition.name(), definition));
        JsonObject stepSchema = stepSchema(all);
        registry.registerTool(
                callerTool(
                        "queue_add",
                        "Add a durable multi-step plan. When an ordinary owner order needs new queued work and the available context is sufficient, include the whole plan and a short reply in the same response. If the planner already queued the work, use that plan instead of adding a duplicate. To link to a goal set in this owner turn, use the same objective text in set_goal and queue_add. To link an older goal, pass goal_id and its exact objective text. A later set_goal must pass the known plan id explicitly. Read queue_show when the queue context is insufficient for a safe decision; otherwise skip that round trip. queue_add validates the plan and returns errors; correct the arguments and retry instead of preflighting ordinary work with plan_validate. Use guards for world conditions and after only when priority changes must not bypass a dependency. Example: {\"goal\":\"One stone pickaxe\",\"steps\":[{\"tool\":\"obtain_item\",\"args\":\"{\\\"item\\\":\\\"minecraft:stone_pickaxe\\\",\\\"count\\\":1}\"}]}.",
                        SchemaBuilder.object()
                                .string("goal", "Short goal")
                                .integer("goal_id", "Owner goal this plan serves")
                                .array("steps", "Steps to run", stepSchema, 1, 64)
                                .integer("priority", "Default priority", -10, 10)
                                .enumeration("on_failure", "Default failure policy", "ask", "skip", "stop_plan")
                                .integer("time_limit_min", "Optional plan time limit; zero means none", 0, 1440)
                                .bool("optimize", "Merge adjacent compatible count steps")
                                .bool("auto_repair", "Allow bounded prerequisite insertion; false guarantees none")
                                .required("steps")
                                .build(),
                        AccessLevel.TRUSTED,
                        (c, caller, args) -> add(c, caller, args, all)),
                metadata("queue_add"));
        registry.registerTool(
                instantTool(
                        "plan_help",
                        "Explain the accepted conditional plan grammar and its limits.",
                        SchemaBuilder.object().build(),
                        AccessLevel.TRUSTED,
                        (c, args) -> ToolResult.ok(planHelp(c))),
                metadata("plan_help"));
        registry.registerTool(
                callerTool(
                        "plan_validate",
                        "Dry-run a structured plan with conditions or repeats without adding it to the queue. Use this for an explicit validation-only request or to inspect a complex tree without committing it. queue_add validates ordinary and structured plans itself; a plan about to be queued does not need a separate dry run.",
                        SchemaBuilder.object()
                                .array("steps", "Plan nodes to validate", stepSchema, 1, 64)
                                .bool("auto_repair", "Report repair consent the queue_add would carry")
                                .required("steps")
                                .build(),
                        AccessLevel.TRUSTED,
                        (c, caller, args) -> validateTool(
                                c,
                                args.getAsJsonArray("steps"),
                                caller,
                                all,
                                !args.has("auto_repair")
                                        || args.get("auto_repair").isJsonNull()
                                        || args.get("auto_repair").getAsBoolean())),
                metadata("plan_validate"));
        registry.registerTool(
                instantTool(
                        "queue_show",
                        "Show queued jobs, plan status, waiting reasons and archives.",
                        SchemaBuilder.object()
                                .integer("plan", "Optional plan id")
                                .integer("limit", "Maximum jobs", 1, 50)
                                .bool("include_done", "Include terminal jobs")
                                .build(),
                        AccessLevel.TRUSTED,
                        (c, args) -> {
                            Long plan = args.has("plan") ? args.get("plan").getAsLong() : null;
                            String text = QueueText.show(
                                    c.executionCoordinator().queue(),
                                    new CompanionGuardFacts(c),
                                    plan,
                                    args.has("limit") ? args.get("limit").getAsInt() : 20,
                                    args.has("include_done")
                                            && args.get("include_done").getAsBoolean());
                            return ToolResult.ok(
                                    plan == null
                                            ? text
                                            : text + "\nfingerprint "
                                                    + PlanFingerprint.of(
                                                            c.executionCoordinator()
                                                                    .queue(),
                                                            plan));
                        }),
                metadata("queue_show"));
        registry.registerTool(
                callerTool(
                        "queue_edit",
                        "Move, reprioritize, update, replace, retry, skip or cancel queued work. Update changes arguments only on a pending job; a failed job can be retried or replaced in place, keeping the rest of the plan. An update reaches the step that is already admitted: a later repeat iteration runs the plan as it was written. retry, skip, update, move and replace need job=<id>; retry also accepts plan=<id> when the structured plan has exactly one failed step. Cancelling a job that is a step of a structured plan cancels that whole plan, not only the step. Check queue_show before adding work; do not queue a duplicate while a plan is active or waiting for a decision.",
                        SchemaBuilder.object()
                                .enumeration(
                                        "action",
                                        "Queue edit",
                                        "move",
                                        "priority",
                                        "update",
                                        "cancel",
                                        "retry",
                                        "skip",
                                        "replace",
                                        "optimize",
                                        "clear",
                                        "pause",
                                        "resume",
                                        "defer")
                                .integer("job", "Job id")
                                .integer("plan", "Plan id")
                                .integer("before", "Move before this job id")
                                .integer("priority", "Priority", -10, 10)
                                .string("args", "Replacement JSON arguments")
                                .string("reason", "Optional reason for pause or defer")
                                .integer("delay", "Deferral in queue ticks", 1, (int) QueueHold.MAX_DELAY_TICKS)
                                .array("steps", "Replacement steps", stepSchema, 1, 64)
                                .string("expected", "Fingerprint from queue_show; rejects a stale patch")
                                .required("action")
                                .build(),
                        AccessLevel.TRUSTED,
                        (c, caller, args) -> edit(c, caller, args, all)),
                metadata("queue_edit"));
        registry.registerTool(
                callerTool(
                        "plan_patch",
                        "Patch an unstarted structured plan at a node range, keeping its id and cursor. "
                                + "A started plan or an active frame is refused; the fingerprint must match.",
                        SchemaBuilder.object()
                                .integer("plan", "Queued plan id")
                                .string("expected", "Fingerprint from queue_show")
                                .string(
                                        "path",
                                        "Pending action path from queue_show, e.g. step 1 → then #1 or step 1 → repeat → step 2")
                                .string("route", "Parent route as comma-separated indices, empty for the root")
                                .integer("index", "First node index in the sequence", 0, 64)
                                .integer("remove", "How many nodes to remove", 0, 64)
                                .array("steps", "Replacement flat actions", stepSchema, 1, 64)
                                .required("plan", "expected", "steps")
                                .build(),
                        AccessLevel.TRUSTED,
                        (c, caller, args) -> patch(c, caller, args, all)),
                metadata("plan_patch"));
    }

    private static JsonObject stepSchema(Map<String, TaskToolDefinition> tools) {
        JsonObject condition = conditionSchema();
        JsonObject summary = nodeSummarySchema();
        JsonObject schema = SchemaBuilder.object()
                .enumeration(
                        "tool",
                        "Action node only: task tool name",
                        tools.keySet().toArray(String[]::new))
                .integer("priority", "Priority", -10, 10)
                .enumeration("on_unmet", "Guard behavior", "wait", "skip")
                .enumeration("on_failure", "Failure policy", "ask", "skip", "stop_plan")
                .integer("max_attempts", "Attempts", 1, 3)
                .build();
        JsonObject props = schema.getAsJsonObject("properties");
        props.add("args", argsPropertySchema());
        JsonObject when = new JsonObject();
        when.addProperty(
                "description", "Action node: array of guard conditions. Conditional node: one guard condition object.");
        JsonArray whenShapes = new JsonArray();
        JsonObject guards = new JsonObject();
        guards.addProperty("type", "array");
        guards.addProperty("description", "Action guards: every listed condition must hold");
        guards.add("items", condition.deepCopy());
        guards.addProperty("maxItems", 8);
        whenShapes.add(guards);
        whenShapes.add(condition.deepCopy());
        when.add("oneOf", whenShapes);
        props.add("when", when);
        JsonObject after = new JsonObject();
        after.addProperty("type", "array");
        JsonObject ai = new JsonObject();
        ai.addProperty("type", "integer");
        after.add("items", ai);
        props.add("after", after);
        props.add(
                "then",
                nodeArraySchema(summary, 1, "Conditional then branch: plan nodes to run when the condition holds"));
        props.add("else", nodeArraySchema(summary, 0, "Optional conditional else branch: plan nodes when it does not"));
        props.add("repeat", repeatPropertySchema(condition, summary));
        schema.addProperty(
                "description",
                "One plan node: exactly one shape — action {tool,args?,...}, conditional {when,then,else?}, "
                        + "or repeat {repeat:{steps,until,max_iterations}}. Never mix action, conditional or repeat keys.");
        schema.addProperty("additionalProperties", false);
        schema.add("oneOf", nodeShapeBranches());
        return schema;
    }

    private static JsonArray nodeShapeBranches() {
        JsonArray branches = new JsonArray();
        JsonObject action = new JsonObject();
        action.addProperty("type", "object");
        action.addProperty("title", "action");
        action.addProperty(
                "description",
                "Action node: {tool, args?, priority?, when?, after?, on_unmet?, on_failure?, max_attempts?}");
        JsonArray actionRequired = new JsonArray();
        actionRequired.add("tool");
        action.add("required", actionRequired);
        branches.add(action);
        JsonObject conditional = new JsonObject();
        conditional.addProperty("type", "object");
        conditional.addProperty("title", "conditional");
        conditional.addProperty("description", "Conditional node: {when: condition, then: [nodes], else?: [nodes]}");
        JsonArray conditionalRequired = new JsonArray();
        conditionalRequired.add("when");
        conditionalRequired.add("then");
        conditional.add("required", conditionalRequired);
        branches.add(conditional);
        JsonObject repeat = new JsonObject();
        repeat.addProperty("type", "object");
        repeat.addProperty("title", "repeat");
        repeat.addProperty("description", "Repeat node: only {repeat: {steps, until, max_iterations}}");
        JsonArray repeatRequired = new JsonArray();
        repeatRequired.add("repeat");
        repeat.add("required", repeatRequired);
        branches.add(repeat);
        return branches;
    }

    private static JsonObject argsPropertySchema() {
        JsonObject argsSchema = new JsonObject();
        argsSchema.addProperty("description", "JSON object arguments (object or JSON string)");
        JsonArray argsShapes = new JsonArray();
        JsonObject argsObject = new JsonObject();
        argsObject.addProperty("type", "object");
        JsonObject argsString = new JsonObject();
        argsString.addProperty("type", "string");
        argsShapes.add(argsObject);
        argsShapes.add(argsString);
        argsSchema.add("oneOf", argsShapes);
        return argsSchema;
    }

    /** The parser's closed guard vocabulary: one type enum and every field with its exact JSON type. */
    private static JsonObject conditionSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.addProperty(
                "description",
                "Guard condition: type is the closed enum; only that type's fields are accepted. See plan_help for each type's required fields.");
        JsonObject props = new JsonObject();
        JsonArray types = new JsonArray();
        Set<String> keys = new java.util.LinkedHashSet<>();
        Set<String> integerKeys = new java.util.HashSet<>();
        for (Guard.GuardField field : Guard.fieldVocabulary()) {
            types.add(field.type());
            keys.addAll(field.keys());
            integerKeys.addAll(field.integerKeys());
        }
        JsonObject type = new JsonObject();
        type.addProperty("type", "string");
        type.add("enum", types);
        props.add("type", type);
        for (String key : keys) {
            if ("type".equals(key)) continue;
            JsonObject property = new JsonObject();
            if ("conditions".equals(key)) {
                property.addProperty("type", "array");
                JsonObject child = new JsonObject();
                child.addProperty("type", "object");
                child.addProperty("description", "Nested condition");
                property.add("items", child);
                property.addProperty("minItems", 1);
                property.addProperty("maxItems", 8);
            } else if ("condition".equals(key)) {
                property.addProperty("type", "object");
                property.addProperty("description", "Nested condition");
            } else if (integerKeys.contains(key)) {
                property.addProperty("type", "integer");
            } else {
                property.addProperty("type", "string");
            }
            props.add(key, property);
        }
        schema.add("properties", props);
        JsonArray required = new JsonArray();
        required.add("type");
        schema.add("required", required);
        schema.addProperty("additionalProperties", false);
        return schema;
    }

    private static JsonObject nodeSummarySchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.addProperty(
                "description",
                "Nested plan node: exactly one of an action, conditional or repeat (same fields as a top-level step).");
        JsonObject props = new JsonObject();
        JsonObject tool = new JsonObject();
        tool.addProperty("type", "string");
        tool.addProperty("description", "Action node only: task tool name from the closed tool enum");
        props.add("tool", tool);
        props.add("args", argsPropertySchema());
        JsonObject priority = new JsonObject();
        priority.addProperty("type", "integer");
        props.add("priority", priority);
        JsonObject onUnmet = new JsonObject();
        onUnmet.addProperty("type", "string");
        onUnmet.add("enum", strings("wait", "skip"));
        props.add("on_unmet", onUnmet);
        JsonObject onFailure = new JsonObject();
        onFailure.addProperty("type", "string");
        onFailure.add("enum", strings("ask", "skip", "stop_plan"));
        props.add("on_failure", onFailure);
        JsonObject attempts = new JsonObject();
        attempts.addProperty("type", "integer");
        props.add("max_attempts", attempts);
        JsonObject when = new JsonObject();
        when.addProperty("description", "Action: array of guard conditions. Conditional: one guard condition object.");
        JsonArray whenShapes = new JsonArray();
        JsonObject array = new JsonObject();
        array.addProperty("type", "array");
        JsonObject arrayItem = new JsonObject();
        arrayItem.addProperty("type", "object");
        arrayItem.addProperty("description", "Guard condition (same closed shape as in top-level steps)");
        array.add("items", arrayItem);
        whenShapes.add(array);
        JsonObject object = new JsonObject();
        object.addProperty("type", "object");
        object.addProperty("description", "Guard condition (same closed shape as in top-level steps)");
        whenShapes.add(object);
        when.add("oneOf", whenShapes);
        props.add("when", when);
        JsonObject after = new JsonObject();
        after.addProperty("type", "array");
        JsonObject integer = new JsonObject();
        integer.addProperty("type", "integer");
        after.add("items", integer);
        props.add("after", after);
        props.add("then", nodeArraySchema(null, 1, "Conditional then branch"));
        props.add("else", nodeArraySchema(null, 0, "Optional conditional else branch"));
        JsonObject repeat = new JsonObject();
        repeat.addProperty("type", "object");
        repeat.addProperty(
                "description",
                "Repeat node only: {steps, until, max_iterations}; all three fields are required and no other fields are accepted.");
        JsonObject repeatProps = new JsonObject();
        repeatProps.add("steps", nodeArraySchema(null, 1, "Plan nodes to run each iteration"));
        JsonObject until = new JsonObject();
        until.addProperty("type", "object");
        until.addProperty("description", "Guard condition (same closed shape as in top-level steps)");
        repeatProps.add("until", until);
        JsonObject iterations = new JsonObject();
        iterations.addProperty("type", "integer");
        iterations.addProperty("minimum", 1);
        iterations.addProperty("maximum", 64);
        repeatProps.add("max_iterations", iterations);
        repeat.add("properties", repeatProps);
        JsonArray repeatRequired = new JsonArray();
        repeatRequired.add("steps");
        repeatRequired.add("until");
        repeatRequired.add("max_iterations");
        repeat.add("required", repeatRequired);
        repeat.addProperty("additionalProperties", false);
        props.add("repeat", repeat);
        schema.add("properties", props);
        schema.addProperty("additionalProperties", false);
        schema.add("oneOf", nodeShapeBranches());
        return schema;
    }

    private static JsonObject repeatPropertySchema(JsonObject condition, JsonObject childNode) {
        JsonObject repeat = new JsonObject();
        repeat.addProperty("type", "object");
        repeat.addProperty(
                "description",
                "Repeat node only: {\"repeat\":{\"steps\":[nodes],\"until\":condition,\"max_iterations\":1..64}}; all three inner fields are required and no other fields are accepted.");
        JsonObject props = new JsonObject();
        props.add("steps", nodeArraySchema(childNode, 1, "Plan nodes to run each iteration"));
        props.add("until", condition.deepCopy());
        JsonObject iterations = new JsonObject();
        iterations.addProperty("type", "integer");
        iterations.addProperty("minimum", 1);
        iterations.addProperty("maximum", 64);
        props.add("max_iterations", iterations);
        repeat.add("properties", props);
        JsonArray required = new JsonArray();
        required.add("steps");
        required.add("until");
        required.add("max_iterations");
        repeat.add("required", required);
        repeat.addProperty("additionalProperties", false);
        return repeat;
    }

    private static JsonObject nodeArraySchema(JsonObject childNode, int minItems, String description) {
        JsonObject array = new JsonObject();
        array.addProperty("type", "array");
        array.addProperty("description", description);
        if (minItems > 0) array.addProperty("minItems", minItems);
        if (childNode != null) {
            array.add("items", childNode.deepCopy());
        } else {
            JsonObject item = new JsonObject();
            item.addProperty("type", "object");
            item.addProperty(
                    "description", "Plan node: action, conditional or repeat (same shapes as top-level steps)");
            array.add("items", item);
        }
        return array;
    }

    private static JsonArray strings(String... values) {
        JsonArray array = new JsonArray();
        for (String value : values) array.add(value);
        return array;
    }

    private ToolResult add(CompanionEntity c, Caller caller, JsonObject args, Map<String, TaskToolDefinition> all) {
        return addPlan(access, c, caller, args, all, true, Set.of());
    }
    /**
     * Queues a plan like {@code queue_add}. {@code linkGoal} false keeps the plan off the owner's goal board, and a
     * step whose tool is in {@code denied} refuses the whole plan.
     */
    public static ToolResult addPlan(
            QueueToolAccess access,
            CompanionEntity c,
            Caller caller,
            JsonObject args,
            Map<String, TaskToolDefinition> all,
            boolean linkGoal,
            java.util.Set<String> denied) {
        return addPlan(access, c, caller, args, all, linkGoal, denied, null);
    }

    /**
     * The same enqueue, running {@code recordStart} once the plan passed validation and just before it can start its
     * first job. A caller that owns a durable shift record writes it there, so the plan never starts before the shift.
     */
    public static ToolResult addPlan(
            QueueToolAccess access,
            CompanionEntity c,
            Caller caller,
            JsonObject args,
            Map<String, TaskToolDefinition> all,
            boolean linkGoal,
            java.util.Set<String> denied,
            Runnable recordStart) {
        return addPlan(access, c, caller, args, all, linkGoal, denied, recordStart, null);
    }

    /**
     * The one admission rule for an owner's measurable order: a plan must do every part of it. The criteria the world
     * already proves shrink the order first, so a recovery plan answers the remaining work instead of repeating a
     * delivery; an order with nothing measurable left is accounted for and needs no plan step. Shown to the owner as a
     * preview and queued at approval, the same rule applies, so a proposal is never presented as ready and then refused.
     *
     * @param order the measurable order the plan answers
     * @param proved criteria the world already satisfies; empty when nothing has been delivered yet
     * @param plan the tree about to be admitted, possibly only as a proposal
     */
    public static ToolResult admitOrder(
            dev.friendai.agent.goal.OrderIntent order,
            java.util.List<dev.friendai.agent.goal.Criterion> proved,
            PlanDefinition plan) {
        return admitOrder(order, proved, plan, null);
    }

    /** The same admission for a declared goal stage, which answers only the stage's own done_when. */
    public static ToolResult admitOrder(
            dev.friendai.agent.goal.OrderIntent order,
            java.util.List<dev.friendai.agent.goal.Criterion> proved,
            PlanDefinition plan,
            GoalStage stage) {
        return admitOrder(order, proved, null, plan, stage);
    }

    /** The same admission with live delivery facts, so an accepted partial hand-over shrinks the outstanding count. */
    public static ToolResult admitOrder(
            dev.friendai.agent.goal.OrderIntent order,
            java.util.List<dev.friendai.agent.goal.Criterion> criteria,
            dev.friendai.execution.queue.GuardFacts facts,
            PlanDefinition plan) {
        return admitOrder(order, criteria, facts, plan, null);
    }

    /** The same admission with a declared goal stage, bypassing the residual because the stage states its own claim. */
    public static ToolResult admitOrder(
            dev.friendai.agent.goal.OrderIntent order,
            java.util.List<dev.friendai.agent.goal.Criterion> criteria,
            dev.friendai.execution.queue.GuardFacts facts,
            PlanDefinition plan,
            GoalStage stage) {
        if (stage != null) {
            var stageCoverage = dev.friendai.agent.goal.GoalCoverage.checkPlan(order, plan, stage);
            if (stageCoverage.covered()) return ToolResult.ok("");
            return ToolResult.error("Invalid plan: it does not cover the order — "
                    + stageCoverage.describeMissing()
                    + ". "
                    + admissionHint(stageCoverage.missing()));
        }
        if (order == null || !order.recognised()) return ToolResult.ok("");
        dev.friendai.agent.goal.OrderIntent owed =
                dev.friendai.agent.goal.GoalCoverage.residual(order, criteria, facts);
        if (!owed.recognised()) return ToolResult.ok("");
        var coverage = dev.friendai.agent.goal.GoalCoverage.checkPlan(owed, plan);
        if (coverage.covered()) return ToolResult.ok("");
        return ToolResult.error("Invalid plan: it does not cover the order — "
                + coverage.describeMissing()
                + ". "
                + admissionHint(coverage.missing()));
    }

    /** Names the kind of missing work: a build step is not repaired by an item-delivery step. */
    private static String admissionHint(java.util.List<dev.friendai.agent.goal.GoalCoverage.Missing> missing) {
        boolean build = false;
        boolean item = false;
        for (var gap : missing) {
            String reason = gap.reason() == null ? "" : gap.reason();
            if (reason.contains("build")) build = true;
            else item = true;
        }
        if (build && !item) {
            return "Add the build_structure step that builds the requested structure with the requested parts.";
        }
        if (build) {
            return "Add the missing build_structure step and the step that delivers each requested item and keeps"
                    + " the requested share.";
        }
        return "Add the step that delivers each requested item and keeps the requested share.";
    }

    /**
     * The linked goal's criteria the world has already met: only those shrink the order a new plan is admitted
     * against. A fresh owner line has no goal record, so nothing is proved yet, and a goal whose own order differs
     * from the resolved one does not lend its criteria to a different request.
     */
    private static java.util.List<dev.friendai.agent.goal.Criterion> provedCriteria(
            java.util.Optional<dev.friendai.agent.goal.Goal> selected,
            dev.friendai.agent.goal.OrderIntent order,
            CompanionEntity companion) {
        if (selected.isEmpty() || companion == null) return java.util.List.of();
        if (!selected.get().order().strip().equalsIgnoreCase(order.text().strip())) {
            return java.util.List.of();
        }
        CompanionGuardFacts facts = new CompanionGuardFacts(companion);
        facts.refresh();
        return dev.friendai.agent.goal.GoalCoverage.proven(selected.get().criteria(), facts);
    }

    /**
     * The same enqueue under an order the caller already resolved. A non-empty {@code order} is the one measurable
     * order this plan is admitted against, so a path that does not resolve it from a goal (the planner answering a
     * spoken order) applies exactly the rule {@code queue_add} applies.
     */
    public static ToolResult addPlan(
            QueueToolAccess access,
            CompanionEntity c,
            Caller caller,
            JsonObject args,
            Map<String, TaskToolDefinition> all,
            boolean linkGoal,
            java.util.Set<String> denied,
            Runnable recordStart,
            dev.friendai.agent.goal.OrderIntent order) {
        return addPlan(access, c, caller, args, all, linkGoal, denied, recordStart, order, null);
    }

    /** Queues one teammate slice as a flat plan: every step is a real job immediately, ready for team tracking. */
    public static ToolResult addCrewSlicePlan(
            QueueToolAccess access,
            CompanionEntity c,
            Caller caller,
            JsonObject args,
            Map<String, TaskToolDefinition> all) {
        return addPlan(access, c, caller, args, all, false, java.util.Set.of(), null, null, null, true, true, null);
    }

    /**
     * The same enqueue, running {@code onQueued} with the new plan id inside the enqueue's own prepare step, after the
     * goal link and before the plan's first job can start. A caller that owns durable state about the plan (the shift
     * of a free-time activity, which must own a failure of its own first activation) records it there, so the queue's
     * synchronous start can never settle a plan its owner has not yet heard of.
     */
    public static ToolResult addPlan(
            QueueToolAccess access,
            CompanionEntity c,
            Caller caller,
            JsonObject args,
            Map<String, TaskToolDefinition> all,
            boolean linkGoal,
            java.util.Set<String> denied,
            Runnable recordStart,
            dev.friendai.agent.goal.OrderIntent order,
            java.util.function.LongConsumer onQueued) {
        return addPlan(access, c, caller, args, all, linkGoal, denied, recordStart, order, onQueued, true);
    }

    /**
     * The same enqueue, with whether this plan is the owner's new work. Automatic work — free time, a routine, a
     * planner answer for an existing goal — queues with {@code releaseStop} false so it neither runs past nor clears
     * the owner's stop.
     */
    public static ToolResult addPlan(
            QueueToolAccess access,
            CompanionEntity c,
            Caller caller,
            JsonObject args,
            Map<String, TaskToolDefinition> all,
            boolean linkGoal,
            java.util.Set<String> denied,
            Runnable recordStart,
            dev.friendai.agent.goal.OrderIntent order,
            java.util.function.LongConsumer onQueued,
            boolean releaseStop) {
        return addPlan(access, c, caller, args, all, linkGoal, denied, recordStart, order, onQueued, releaseStop, null);
    }

    /** The same enqueue under a declared goal stage, admitted against the stage's own done_when. */
    public static ToolResult addPlan(
            QueueToolAccess access,
            CompanionEntity c,
            Caller caller,
            JsonObject args,
            Map<String, TaskToolDefinition> all,
            boolean linkGoal,
            java.util.Set<String> denied,
            Runnable recordStart,
            dev.friendai.agent.goal.OrderIntent order,
            java.util.function.LongConsumer onQueued,
            boolean releaseStop,
            GoalStage stage) {
        return addPlan(
                access,
                c,
                caller,
                args,
                all,
                linkGoal,
                denied,
                recordStart,
                order,
                onQueued,
                releaseStop,
                false,
                stage);
    }

    private static ToolResult addPlan(
            QueueToolAccess access,
            CompanionEntity c,
            Caller caller,
            JsonObject args,
            Map<String, TaskToolDefinition> all,
            boolean linkGoal,
            java.util.Set<String> denied,
            Runnable recordStart,
            dev.friendai.agent.goal.OrderIntent order,
            java.util.function.LongConsumer onQueued,
            boolean releaseStop,
            boolean forceFlat,
            GoalStage stage) {
        JsonArray input = args.getAsJsonArray("steps");
        String forbidden = findDeniedTool(input, denied);
        if (forbidden != null)
            return ToolResult.error("Invalid plan: tool " + forbidden + " is not allowed in free time");
        Map<String, TaskToolDefinition> allowed = allowed(caller, all);
        var parsed = parsePlan(
                input, allowed, all.keySet(), c.serverSettings().tasks().queueMaxStepsPerAdd());
        if (!parsed.ok()) return ToolResult.error("Invalid plan: " + String.join("; ", parsed.errors()));
        String invalidGuard = validatePlanGuards(parsed.plan().nodes(), "");
        if (invalidGuard != null) return ToolResult.error("Invalid plan: " + invalidGuard);
        String goal = args.has("goal") ? args.get("goal").getAsString() : "";
        int priority = args.has("priority") ? args.get("priority").getAsInt() : 0;
        FailurePolicy policy = args.has("on_failure")
                ? QueueParser.policy(args.get("on_failure").getAsString()).orElse(null)
                : FailurePolicy.ASK;
        if (policy == null) return ToolResult.error("Invalid plan: on_failure must be ask, skip or stop_plan");
        long time = args.has("time_limit_min") ? args.get("time_limit_min").getAsLong() * 1200L : 0;
        PlanDefinition bound;
        try {
            bound = bindPlan(parsed.plan(), allowed, caller);
        } catch (IllegalArgumentException e) {
            return ToolResult.error("Invalid plan: " + e.getMessage());
        }
        if (c != null && dev.friendai.features.crafting.CraftPreflight.craftStepCount(input) >= 2) {
            String craftProblem = carriedCraftPreflight(c, input);
            if (!craftProblem.isEmpty()) {
                return ToolResult.error("Invalid plan: " + craftProblem
                        + ". Add an obtain_item step before the craft for the missing materials, with count set to"
                        + " the total the companion must hold after it (the recipe need, not the shortfall).");
            }
        }
        if (containsCreativeSensitive(bound.nodes())
                && !CreativeModeService.mayStartWorldChangingTask(c, caller.uuid())) {
            return ToolResult.error(
                    "Creative mode is active; only its online operator owner can request world-changing tasks.");
        }
        // A tree whose conditions skip every step right now would finish at once and report success with nothing
        // done, while the model (or the planner's caller) believes the work is under way.
        if (!allActions(bound.nodes()) && finishesIdle(c, bound)) {
            return ToolResult.error("Invalid plan: with the companion's current state every condition skips its"
                    + " steps, so the plan would finish at once without doing anything. If the request is already"
                    + " done, say so; otherwise add the branch that runs now (an else) or queue the steps without a"
                    + " condition.");
        }
        boolean autoRepair = !args.has("auto_repair")
                || args.get("auto_repair").isJsonNull()
                || args.get("auto_repair").getAsBoolean();
        boolean optimize = args.has("optimize") && args.get("optimize").getAsBoolean();
        java.util.Optional<dev.friendai.agent.goal.Goal> selected;
        boolean freshOrder;
        try {
            Long goalId = args.has("goal_id") && !args.get("goal_id").isJsonNull()
                    ? args.get("goal_id").getAsLong()
                    : null;
            selected = linkGoal ? access.goalForPlan(c, caller, goalId) : java.util.Optional.empty();
            freshOrder = goalId == null;
        } catch (IllegalArgumentException invalidGoal) {
            return ToolResult.error("Invalid plan: " + invalidGoal.getMessage());
        }
        if (selected.isPresent() && !selected.get().text().strip().equalsIgnoreCase(goal.strip())) {
            if (args.has("goal_id"))
                return ToolResult.error("Invalid plan: goal #" + selected.get().id() + " has stored objective \""
                        + selected.get().text() + "\"; pass that exact objective (queue_show shows the current queue)");
        }
        var goalToAttach = selected.filter(chosen -> chosen.text().strip().equalsIgnoreCase(goal.strip()));
        if (goalToAttach.isPresent()
                && c != null
                && !goalToAttach.get().criteria().isEmpty()) {
            CompanionGuardFacts facts = new CompanionGuardFacts(c);
            facts.refresh();
            var criteria = goalToAttach.get().criteria();
            if (dev.friendai.agent.goal.GoalCoverage.proven(criteria, facts).size() == criteria.size()) {
                return ToolResult.error("Invalid plan: goal #"
                        + goalToAttach.get().id() + " is already complete; nothing is left to queue for it.");
            }
        }
        // One admission rule for every path that queues an owner's order: the order is the goal's own stored order
        // when the plan links one, and the line the order answers otherwise. A repair, a shift or a repeat plan is not
        // a new order and is never re-judged as one; a path that is not the owner's tool (free time, a routine) says
        // so by not linking.
        java.util.Optional<dev.friendai.agent.goal.OrderIntent> orderIntent;
        if (order != null) {
            orderIntent = java.util.Optional.of(order);
        } else if (!freshOrder || !linkGoal) {
            orderIntent = java.util.Optional.empty();
        } else {
            orderIntent = access.orderForNewPlan(c, caller, selected, goal, bound);
        }
        // Whatever order this plan was resolved against is the only one it is admitted against; a path that resolves
        // none queues work already accounted for, such as a repair or an existing goal's residual steps. The linked
        // goal's already-met criteria shrink that order once, here: a recovery plan answers the remaining work, and
        // demanding a delivery the world already proved would refuse it or force a second hand-over. An order with
        // nothing measurable left is accounted for the same way as no order at all.
        if ((orderIntent.isPresent() && orderIntent.get().recognised()) || stage != null) {
            java.util.List<dev.friendai.agent.goal.Criterion> orderCriteria = orderIntent
                    .flatMap(intent -> selected.filter(goalValue -> goalValue
                                    .order()
                                    .strip()
                                    .equalsIgnoreCase(intent.text().strip()))
                            .map(dev.friendai.agent.goal.Goal::criteria))
                    .orElse(java.util.List.of());
            dev.friendai.task.queue.CompanionGuardFacts orderFacts = c == null ? null : new CompanionGuardFacts(c);
            if (orderFacts != null) orderFacts.refresh();
            ToolResult refused = admitOrder(orderIntent.orElse(null), orderCriteria, orderFacts, bound, stage);
            if (refused.error()) return refused;
        }
        if (!optimize
                && allActions(bound.nodes())
                && linkGoal
                && freshOrder
                && c != null
                && caller != null
                && caller.access() == AccessLevel.OWNER) {
            PlanDefinition split = access.splitLeaderPlan(c, caller, bound);
            if (split != null) bound = split;
        }
        long sourceRequestId = linkGoal ? access.sourceRequestId(c) : 0L;
        java.util.function.LongConsumer attach = planId -> {
            if (sourceRequestId > 0L) {
                c.executionCoordinator().queue().stampPlanSource(planId, sourceRequestId);
            }
            goalToAttach.ifPresent(chosen -> access.linkPlan(c, planId, chosen));
            if (onQueued != null) onQueued.accept(planId);
            // The plan's guards may name a finished goal as evidence; the record must be kept before they can run.
            access.onPlanQueued(c);
        };
        if (recordStart != null) {
            recordStart.run();
        }
        long id;
        try {
            if ((optimize || forceFlat) && allActions(bound.nodes())) {
                List<QueuedStep> steps = flatActions(bound.nodes());
                List<StepFactory> factories = steps.stream()
                        .map(step -> (StepFactory) ctx -> createTask(
                                allowed.get(step.tool()),
                                ctx.companion(),
                                access.currentCaller(ctx.companion(), step.principal())
                                        .withTradingScope(QueueTradeScope.read(step.args())),
                                step.args()))
                        .toList();
                id = c.executionCoordinator()
                        .enqueuePlan(
                                goal,
                                steps,
                                factories,
                                new PlanOptions(priority, policy, time, autoRepair),
                                planId -> {
                                    if (optimize) {
                                        QueueOptimizer.apply(
                                                c.executionCoordinator().queue(), planId, mergePolicy(all));
                                    }
                                    registerFactories(
                                            access,
                                            c,
                                            c.executionCoordinator().queue().jobsOfPlan(planId).stream()
                                                    .map(dev.friendai.execution.queue.Job::id)
                                                    .toList(),
                                            allowed);
                                    attach.accept(planId);
                                },
                                releaseStop);
            } else {
                id = c.executionCoordinator()
                        .enqueuePlan(
                                goal,
                                bound,
                                new PlanOptions(priority, policy, time, autoRepair),
                                // Every registered task tool is available to the plan's steps, so an edit an owner
                                // admits later cannot leave the tree with an action it cannot build; each emission
                                // still re-checks the step's own principal and access before it runs.
                                planFactories(access, all),
                                attach,
                                releaseStop);
            }
        } catch (IllegalArgumentException e) {
            return ToolResult.error("Invalid plan: " + e.getMessage());
        }
        return ToolResult.ok("plan #" + id + (goal.isBlank() ? "" : " \"" + goal + "\"") + " added: "
                + bound.worstCaseActions() + " worst-case actions");
    }

    /** Bounded craft simulation over the carried bag and reachable stations; empty when the chain fits. */
    private static String carriedCraftPreflight(CompanionEntity c, JsonArray steps) {
        if (!(c.level() instanceof net.minecraft.server.level.ServerLevel level)) return "";
        Map<String, Integer> inventory = new LinkedHashMap<>();
        for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
            net.minecraft.world.item.ItemStack stack = c.inventory().getItem(slot);
            if (!stack.isEmpty()) {
                inventory.merge(
                        net.minecraft.core.registries.BuiltInRegistries.ITEM
                                .getKey(stack.getItem())
                                .toString(),
                        stack.getCount(),
                        Integer::sum);
            }
        }
        net.minecraft.world.item.ItemStack hand = c.getMainHandItem();
        if (!hand.isEmpty()) {
            inventory.merge(
                    net.minecraft.core.registries.BuiltInRegistries.ITEM
                            .getKey(hand.getItem())
                            .toString(),
                    hand.getCount(),
                    Integer::sum);
        }
        return dev.friendai.features.crafting.CraftPreflight.check(
                steps,
                inventory,
                dev.friendai.features.crafting.minecraft.RecipeIndex.of(level),
                dev.friendai.features.crafting.minecraft.Stations.available(level, c));
    }

    /**
     * Dry-runs the plan's first step against the companion as it is now, as if the plan started this tick. The clock
     * and odometer are the queue's own — the same baseline {@code PlanCursor.start} records — so a {@code
     * time_elapsed} or {@code distance_travelled} condition is judged against the frame the real plan will use.
     */
    private static boolean finishesIdle(CompanionEntity companion, PlanDefinition plan) {
        if (companion == null) return false;
        CompanionGuardFacts facts = new CompanionGuardFacts(companion);
        var queue = companion.executionCoordinator().queue();
        long startTick = queue.clock();
        long startDistance = queue.travelledDistance();
        facts.refresh(startTick, startDistance);
        return dev.friendai.execution.queue.PlanInterpreter.finishesIdle(plan, facts, startTick, startDistance);
    }

    /**
     * The same dry run against one supplied frame, so a test can pin that a fresh plan starts at the queue clock and
     * odometer — not at zero — when judging a {@code time_elapsed}/{@code distance_travelled} condition.
     */
    static boolean finishesIdleAt(
            dev.friendai.execution.queue.GuardFacts facts, PlanDefinition plan, long startTick, long startDistance) {
        return dev.friendai.execution.queue.PlanInterpreter.finishesIdle(plan, facts, startTick, startDistance);
    }

    private static ToolResult patch(
            CompanionEntity companion, Caller caller, JsonObject args, Map<String, TaskToolDefinition> all) {
        long planId = required(args, "plan");
        // The fingerprint is required: a blank one would let a caller rewrite a plan that changed since it was read.
        // Only the legacy internal overload keeps accepting a blank value.
        String expected = args.has("expected") && !args.get("expected").isJsonNull()
                ? args.get("expected").getAsString().strip()
                : "";
        if (expected.isEmpty()) return error("plan_patch requires the fingerprint from queue_show");
        java.util.List<Integer> route = new java.util.ArrayList<>();
        int index = args.has("index") ? args.get("index").getAsInt() : 0;
        if (args.has("path") && !args.get("path").isJsonNull()) {
            var target = PlanPath.parse(args.get("path").getAsString()).orElse(null);
            if (target == null) return error("path is not a plan action path");
            route = new java.util.ArrayList<>(target.route());
            index = target.index();
        } else if (args.has("route") && !args.get("route").isJsonNull()) {
            String text = args.get("route").getAsString().strip();
            if (!text.isEmpty()) {
                for (String part : text.split(",")) {
                    try {
                        route.add(Integer.parseInt(part.strip()));
                    } catch (NumberFormatException invalid) {
                        return error("route must be comma-separated integers");
                    }
                }
            }
        }
        int remove = args.has("remove") ? args.get("remove").getAsInt() : 0;
        Map<String, TaskToolDefinition> allowed = allowed(caller, all);
        Map<String, JsonObject> schemas = new LinkedHashMap<>();
        allowed.forEach((n, d) -> schemas.put(n, d.schema()));
        var parsed = QueueParser.parseFlatActions(
                args.getAsJsonArray("steps"),
                schemas,
                normalizers(allowed),
                all.keySet(),
                companion.serverSettings().tasks().queueMaxStepsPerAdd(),
                LIMITS.maxArgsChars(),
                LIMITS.maxAddChars());
        if (!parsed.ok()) return error("Invalid patch: " + String.join("; ", parsed.errors()));
        List<PlanNode> nodes = parsed.steps().stream()
                .map(step -> (PlanNode) new PlanNode.Action(bindCaller(step, allowed.get(step.tool()), caller)))
                .toList();
        // The replacement is validated with the recursive check queue_add uses, so a nested or block_in_front guard
        // naming an unknown id is refused here instead of waiting on UNKNOWN in the queue.
        String invalidGuard = validatePlanGuards(nodes, "");
        if (invalidGuard != null) return error("Invalid patch: " + invalidGuard);
        if (containsCreativeSensitive(nodes)
                && !CreativeModeService.mayStartWorldChangingTask(companion, caller.uuid())) {
            return error("Creative mode is active; only its online operator owner can request world-changing tasks.");
        }
        var result = PlanPatch.apply(
                companion.executionCoordinator().queue(), planId, expected, route, index, remove, nodes);
        return result.ok() ? ToolResult.ok(result.text()) : error(result.text());
    }

    private static ToolResult validateTool(
            CompanionEntity companion,
            JsonArray steps,
            Caller caller,
            Map<String, TaskToolDefinition> all,
            boolean autoRepair) {
        return validatePlan(
                companion,
                steps,
                caller,
                all,
                companion.serverSettings().tasks().queueMaxStepsPerAdd(),
                autoRepair);
    }

    /** Structure-only validation for tests and callers without a world companion. */
    static ToolResult validatePlan(JsonArray steps, Caller caller, Map<String, TaskToolDefinition> all, int maxSteps) {
        return validatePlan(null, steps, caller, all, maxSteps, false);
    }

    static ToolResult validatePlan(
            CompanionEntity companion,
            JsonArray steps,
            Caller caller,
            Map<String, TaskToolDefinition> all,
            int maxSteps,
            boolean autoRepair) {
        Map<String, TaskToolDefinition> allowed = allowed(caller, all);
        var parsed = parsePlan(steps, allowed, all.keySet(), maxSteps);
        if (!parsed.ok())
            return ToolResult.error("Invalid plan:\n- " + String.join("\n- ", parsed.errors()) + "\nSubmitted plan:\n"
                    + normalizeForDisplay(steps));
        String invalidGuard = validatePlanGuards(parsed.plan().nodes(), "");
        if (invalidGuard != null) return ToolResult.error("Invalid plan:\n- " + invalidGuard);
        PlanDefinition bound;
        try {
            bound = bindPlan(parsed.plan(), allowed, caller);
        } catch (IllegalArgumentException e) {
            return ToolResult.error("Invalid plan:\n- " + e.getMessage());
        }
        // The same admission checks queue_add applies, so a dry run cannot report "Valid plan" for a tree queue_add
        // then rejects: creative authorization, an idle-finishing tree and the shared guard/problem checks. A
        // structure-only caller has no world, so it keeps its structure-only answer.
        if (companion != null) {
            String admission = admissionProblem(companion, caller, bound);
            if (admission != null) return ToolResult.error("Invalid plan:\n- " + admission);
        }
        return ToolResult.ok("Valid plan (worst-case actions: " + bound.worstCaseActions() + "):\n"
                + PlanCodec.toJson(bound)
                + repairAdvice(companion, bound, allowed.keySet(), autoRepair));
    }

    /**
     * The live admission checks queue_add, plan_validate and whole-tree repair share, phrased the same way so a dry
     * run and a real add agree. A null means the plan would be admitted.
     */
    public static String admissionProblem(CompanionEntity companion, Caller caller, PlanDefinition bound) {
        if (bound == null) return "Invalid plan: the replacement tree is empty";
        String invalidGuard = validatePlanGuards(bound.nodes(), "");
        if (invalidGuard != null) return "Invalid plan: " + invalidGuard;
        if (containsCreativeSensitive(bound.nodes())
                && (companion == null || !CreativeModeService.mayStartWorldChangingTask(companion, caller.uuid()))) {
            return "Creative mode is active; only its online operator owner can request world-changing tasks.";
        }
        if (!allActions(bound.nodes()) && finishesIdle(companion, bound)) {
            return "with the companion's current state every condition skips its steps, so the plan would finish at"
                    + " once without doing anything. If the request is already done, say so; otherwise add the branch"
                    + " that runs now (an else) or queue the steps without a condition.";
        }
        return null;
    }

    /** A side-effect-free prerequisite report for the actions a plan would run; never mutates the queue. */
    private static String repairAdvice(
            CompanionEntity companion, PlanDefinition plan, Set<String> availableTools, boolean autoRepair) {
        if (companion == null) return "";
        java.util.List<dev.friendai.execution.queue.PlanRepair.Prerequisite> prerequisites = new ArrayList<>();
        try {
            CompanionGuardFacts facts = new CompanionGuardFacts(companion);
            facts.refresh();
            // The report follows the branch that would actually run now, not a flattened tree of both arms.
            java.util.List<String> unknownConditions = new ArrayList<>();
            collectPrerequisites(plan.nodes(), prerequisites, facts, unknownConditions);
            if (prerequisites.isEmpty() && unknownConditions.isEmpty()) return "";
            var advice = dev.friendai.execution.queue.PlanRepair.advise(
                    prerequisites, facts, availableTools, autoRepair, (int) Math.min(plan.worstCaseActions(), 64));
            if (advice.findings().isEmpty()) return "";
            StringBuilder text = new StringBuilder("\nPrerequisites:");
            for (var finding : advice.findings()) {
                text.append("\n- ")
                        .append(finding.prerequisite().describe())
                        .append(": ")
                        .append(finding.outcome().name().toLowerCase(java.util.Locale.ROOT));
                if (!finding.reason().isBlank())
                    text.append(" (").append(finding.reason()).append(")");
            }
            for (var step : advice.steps()) {
                text.append("\n  proposed ").append(step.tool()).append(" ").append(step.args());
            }
            for (String condition : unknownConditions)
                text.append("\n- condition unknown, both arms checked: ").append(condition);
            for (String blocker : advice.blockers())
                text.append("\n  blocked: ").append(blocker);
            if (advice.truncated()) text.append("\n  repair is bounded and was truncated");
            return text.toString();
        } catch (RuntimeException unavailable) {
            return "\nPrerequisite check unavailable: " + unavailable.getMessage();
        }
    }

    private static void collectPrerequisites(
            List<PlanNode> nodes, java.util.List<dev.friendai.execution.queue.PlanRepair.Prerequisite> out) {
        collectPrerequisites(nodes, out, null, new ArrayList<>());
    }

    /**
     * Collects the prerequisites of the branch that would actually run. A conditional is settled with the live facts
     * when one is available: TRUE inspects {@code then}, FALSE inspects {@code else}, and UNKNOWN has no honest single
     * answer, so both arms are inspected conservatively and the condition is named as unknown.
     */
    private static void collectPrerequisites(
            List<PlanNode> nodes,
            java.util.List<dev.friendai.execution.queue.PlanRepair.Prerequisite> out,
            dev.friendai.execution.queue.GuardFacts facts,
            java.util.List<String> unknownConditions) {
        for (PlanNode node : nodes) {
            switch (node) {
                case PlanNode.Action action ->
                    out.addAll(dev.friendai.execution.queue.PrerequisiteCatalog.forAction(
                            action.step().tool(), action.step().args()));
                case PlanNode.Conditional conditional -> {
                    if (facts == null) {
                        // Structure-only callers have no world: report both arms instead of guessing one.
                        collectPrerequisites(conditional.thenNodes(), out, null, unknownConditions);
                        collectPrerequisites(conditional.elseNodes(), out, null, unknownConditions);
                        continue;
                    }
                    var truth = conditional.condition().evaluate(facts);
                    if (truth == dev.friendai.execution.queue.Guard.Truth.TRUE) {
                        collectPrerequisites(conditional.thenNodes(), out, facts, unknownConditions);
                    } else if (truth == dev.friendai.execution.queue.Guard.Truth.FALSE) {
                        collectPrerequisites(conditional.elseNodes(), out, facts, unknownConditions);
                    } else {
                        unknownConditions.add(conditional.condition().describe());
                        collectPrerequisites(conditional.thenNodes(), out, facts, unknownConditions);
                        collectPrerequisites(conditional.elseNodes(), out, facts, unknownConditions);
                    }
                }
                case PlanNode.Repeat repeat -> collectPrerequisites(repeat.body(), out, facts, unknownConditions);
            }
        }
    }

    private static JsonArray normalizeForDisplay(JsonArray input) {
        JsonArray result = new JsonArray();
        for (JsonElement element : input) {
            if (!element.isJsonObject()) {
                result.add(element.deepCopy());
                continue;
            }
            JsonObject node = element.getAsJsonObject().deepCopy();
            if (node.has("tool") && node.has("args") && node.get("args").isJsonObject())
                node.addProperty("args", node.get("args").toString());
            if (node.has("then") && node.get("then").isJsonArray())
                node.add("then", normalizeForDisplay(node.getAsJsonArray("then")));
            if (node.has("else") && node.get("else").isJsonArray())
                node.add("else", normalizeForDisplay(node.getAsJsonArray("else")));
            if (node.has("repeat") && node.get("repeat").isJsonObject()) {
                JsonObject repeat = node.getAsJsonObject("repeat").deepCopy();
                if (repeat.has("steps") && repeat.get("steps").isJsonArray())
                    repeat.add("steps", normalizeForDisplay(repeat.getAsJsonArray("steps")));
                node.add("repeat", repeat);
            }
            result.add(node);
        }
        return result;
    }

    private static String planHelp(CompanionEntity c) {
        int maxSteps =
                c == null ? LIMITS.maxStepsPerAdd() : c.serverSettings().tasks().queueMaxStepsPerAdd();
        return "Plan nodes are mutually exclusive shapes: an action {\"tool\": name, optional args, priority, when, after, on_unmet, on_failure, max_attempts}; a conditional {\"when\": condition, \"then\": [nodes], \"else\": [nodes]} with else optional; or a repeat {\"repeat\": {\"steps\": [nodes], \"until\": condition, \"max_iterations\": 1..64}} with all three repeat fields required. Never mix action keys with when/then or repeat. "
                + "Conditions always use a closed type enum and only that type's fields (required fields must be present; optional fields may be omitted; wrong JSON types and unknown fields such as time_elapsed.seconds are refused). all_of/any_of take 1..8 conditions; not takes one condition; the closed guards are: "
                + conditionFieldsSummary()
                + ". Unknown world evidence never satisfies a guard; only explicit false satisfies owner_offline or nighttime. "
                + "A local pause or defer (queue_edit actions pause, resume, defer) applies to one job or one plan; a defer needs a delay in queue ticks or an until guard, and both must hold before normal guards are checked. Condition and plan nesting is limited to 8; worst-case actions must fit the queue limit (currently "
                + maxSteps + "), each args object is at most " + LIMITS.maxArgsChars()
                + " characters, and normalized plan JSON is at most " + LIMITS.maxAddChars() + " characters. "
                + "An action when array waits until every listed guard is satisfied. A missing has_item guard is eligible for one bounded obtain_item repair when the plan was added with auto_repair on; the blocked action keeps its place and resumes after the remedy. Plan one verified stage at a time and recheck the world before the next; after a partial outcome keep verified effects and plan only what remains; if the next step needs a capability or fact the inputs do not show, report a blocker instead of claiming a future result. Use plan_validate to check a tree and its declared prerequisites without queue changes.";
    }

    private static String conditionFieldsSummary() {
        java.util.List<String> rows = new java.util.ArrayList<>();
        for (Guard.GuardField field : Guard.fieldVocabulary()) {
            if ("all_of".equals(field.type()) || "any_of".equals(field.type())) {
                rows.add(field.type() + " (conditions:array required 1..8)");
                continue;
            }
            if ("not".equals(field.type())) {
                rows.add("not (condition:object required)");
                continue;
            }
            java.util.List<String> parts = new java.util.ArrayList<>();
            java.util.Set<String> integerKeys = field.integerKeys();
            for (String key : field.keys()) {
                if ("type".equals(key)) continue;
                boolean required = field.requiredStrings().contains(key)
                        || field.requiredIntegers().contains(key);
                String jsonType = integerKeys.contains(key) ? "int" : "string";
                parts.add(key + ":" + jsonType + (required ? " required" : " optional"));
            }
            java.util.Collections.sort(parts);
            rows.add(
                    parts.isEmpty()
                            ? field.type() + " (no fields)"
                            : field.type() + " (" + String.join(", ", parts) + ")");
        }
        return String.join("; ", rows);
    }

    /** Binds every action to its caller and tool traits; the same admission a new plan and a repair tree go through. */
    public static PlanDefinition bindPlan(PlanDefinition plan, Map<String, TaskToolDefinition> allowed, Caller caller) {
        return new PlanDefinition(bindNodes(plan.nodes(), allowed, caller));
    }

    private static List<PlanNode> bindNodes(
            List<PlanNode> nodes, Map<String, TaskToolDefinition> allowed, Caller caller) {
        return nodes.stream()
                .map(node -> {
                    if (node instanceof PlanNode.Action action) {
                        QueuedStep bound = bindCaller(
                                action.step(), allowed.get(action.step().tool()), caller);
                        // A queued build needs a stable id from admission onward: the site board cancels only the
                        // job that owns its record, even when the build picks its site at start or shares origin
                        // with a build in another dimension.
                        if ("build_structure".equals(bound.tool())
                                && dev.friendai.features.construction.minecraft.task.BuildTask.idFromArgs(bound.args())
                                        .isEmpty()) {
                            JsonObject args = bound.args();
                            args.addProperty(
                                    dev.friendai.features.construction.minecraft.task.BuildTask.BUILD_ID_ARG,
                                    dev.friendai.features.construction.minecraft.task.BuildTask.newId());
                            bound = new QueuedStep(
                                    bound.tool(),
                                    args,
                                    bound.priority(),
                                    bound.guards(),
                                    bound.onUnmet(),
                                    bound.onFailure(),
                                    bound.maxAttempts(),
                                    bound.afterSteps(),
                                    bound.principal(),
                                    bound.creativeSensitive());
                        }
                        return (PlanNode) new PlanNode.Action(bound);
                    }
                    if (node instanceof PlanNode.Conditional conditional)
                        return new PlanNode.Conditional(
                                conditional.condition(),
                                bindNodes(conditional.thenNodes(), allowed, caller),
                                bindNodes(conditional.elseNodes(), allowed, caller));
                    PlanNode.Repeat repeat = (PlanNode.Repeat) node;
                    return new PlanNode.Repeat(
                            bindNodes(repeat.body(), allowed, caller), repeat.until(), repeat.maxIterations());
                })
                .toList();
    }

    /**
     * The executable half of a structured plan, keyed by tool. It is built from the registered task tools rather than
     * from the requester's current subset: a step is admitted when it is emitted, against its own principal and access,
     * so an edit that adds an action the editor may run never leaves the plan without a factory for it.
     *
     * <p>{@code plannable} is not the criterion here. It says whether the model may write the tool into a plan it
     * drafts, while a template, a reflex or a routine may queue a non-plannable one — {@code stay} is the usual case —
     * and every structured plan needs a factory for a step the tree already carries. The plan's own parser already
     * refused a tool it does not know, so a factory for each registered task tool is exactly the set its steps can name.
     */
    static Map<String, PlanStepFactory> planFactories(
            QueueToolAccess access, Map<String, TaskToolDefinition> registered) {
        Map<String, PlanStepFactory> result = new LinkedHashMap<>();
        registered.forEach((name, def) -> {
            result.put(name, new PlanStepFactory() {
                @Override
                public dev.friendai.task.Task create(dev.friendai.task.TaskContext context, QueuedStep step) {
                    Caller caller = access.currentCaller(context.companion(), step.principal())
                            .withTradingScope(QueueTradeScope.read(step.args()));
                    return createTask(def, context.companion(), caller, step.args());
                }

                @Override
                public boolean authorized(dev.friendai.task.TaskContext context, QueuedStep step) {
                    return access.currentCaller(context.companion(), step.principal())
                            .access()
                            .allows(def.minAccess());
                }
            });
        });
        return result;
    }

    private static boolean allActions(List<PlanNode> nodes) {
        return nodes.stream().allMatch(PlanNode.Action.class::isInstance);
    }

    private static List<QueuedStep> flatActions(List<PlanNode> nodes) {
        return nodes.stream().map(n -> ((PlanNode.Action) n).step()).toList();
    }

    private static boolean containsCreativeSensitive(List<PlanNode> nodes) {
        for (PlanNode node : nodes) {
            if (node instanceof PlanNode.Action action && action.step().creativeSensitive()) return true;
            if (node instanceof PlanNode.Conditional conditional
                    && (containsCreativeSensitive(conditional.thenNodes())
                            || containsCreativeSensitive(conditional.elseNodes()))) return true;
            if (node instanceof PlanNode.Repeat repeat && containsCreativeSensitive(repeat.body())) return true;
        }
        return false;
    }

    /**
     * Cancels the named plan or job and reports the applied outcome. An unknown or already-finished id is an error,
     * not a silent success; cancelling one step of a structured plan cancels that whole plan, and the applied result
     * names the whole-plan cancellation instead of reporting the successful edit as a failure.
     */
    private static ToolResult cancel(CompanionEntity c, JsonObject args) {
        var queue = c.executionCoordinator().queue();
        if (args.has("plan")) {
            long planId = args.get("plan").getAsLong();
            if (queue.plan(planId).isEmpty()) return error("unknown plan #" + planId);
            c.executionCoordinator().cancelPlan(planId, "cancelled by the LLM");
            return ToolResult.ok("cancelled plan #" + planId);
        }
        if (!args.has("job")) return error("queue_edit action=cancel needs a job or plan id");
        long jobId = args.get("job").getAsLong();
        var job = queue.job(jobId).orElse(null);
        if (job == null) return error("unknown job #" + jobId);
        if (dev.friendai.execution.queue.JobQueue.terminal(job)) {
            return error("job #" + jobId + " already finished ("
                    + job.state().name().toLowerCase(java.util.Locale.ROOT)
                    + "); nothing to cancel");
        }
        boolean wholePlan = job.planId() > 0 && c.executionCoordinator().isStructuredPlan(job.planId());
        c.executionCoordinator().cancelJob(jobId, "cancelled by the LLM");
        if (wholePlan) {
            return ToolResult.ok("applied: job #" + jobId + " was a step of structured plan #" + job.planId()
                    + ", so the whole plan was cancelled");
        }
        return ToolResult.ok("cancelled job #" + jobId);
    }

    private static String findDeniedTool(JsonArray nodes, Set<String> denied) {
        for (JsonElement element : nodes)
            if (element.isJsonObject()) {
                JsonObject node = element.getAsJsonObject();
                if (node.has("tool") && denied.contains(node.get("tool").getAsString()))
                    return node.get("tool").getAsString();
                if (node.has("then") && node.get("then").isJsonArray()) {
                    String found = findDeniedTool(node.getAsJsonArray("then"), denied);
                    if (found != null) return found;
                }
                if (node.has("else") && node.get("else").isJsonArray()) {
                    String found = findDeniedTool(node.getAsJsonArray("else"), denied);
                    if (found != null) return found;
                }
                if (node.has("repeat")
                        && node.get("repeat").isJsonObject()
                        && node.getAsJsonObject("repeat").has("steps")) {
                    String found = findDeniedTool(node.getAsJsonObject("repeat").getAsJsonArray("steps"), denied);
                    if (found != null) return found;
                }
            }
        return null;
    }

    private static String validatePlanGuards(List<PlanNode> nodes, String parent) {
        for (int i = 0; i < nodes.size(); i++) {
            String path = parent.isEmpty() ? "step " + (i + 1) : parent + " #" + (i + 1);
            PlanNode node = nodes.get(i);
            if (node instanceof PlanNode.Action action) {
                String stepProblem = validateStepArguments(action.step());
                if (stepProblem != null) return path + ": " + stepProblem;
                for (Guard guard : action.step().guards()) {
                    String problem = validateGuard(guard);
                    if (problem != null) return path + ": " + problem;
                }
            } else if (node instanceof PlanNode.Conditional conditional) {
                String problem = validateGuard(conditional.condition());
                if (problem != null) return path + " → if: " + problem;
                problem = validatePlanGuards(conditional.thenNodes(), path + " → then");
                if (problem != null) return problem;
                problem = validatePlanGuards(conditional.elseNodes(), path + " → else");
                if (problem != null) return problem;
            } else {
                PlanNode.Repeat repeat = (PlanNode.Repeat) node;
                String problem = validateGuard(repeat.until());
                if (problem != null) return path + " → repeat: " + problem;
                problem = validatePlanGuards(repeat.body(), path + " → repeat");
                if (problem != null) return problem;
            }
        }
        return null;
    }

    /**
     * A step's item/block arguments must name something the registry knows. The shape check accepts any string, so a
     * plan naming {@code minecraft:raw_rabbit} (a mob, not an item) validated, queued and only blocked at activation;
     * refusing it here gives the model an actionable admission error instead of a repair turn.
     */
    private static String validateStepArguments(QueuedStep step) {
        var args = step.argsView();
        String item = stringArg(args, "item");
        if (item != null && !item.isBlank() && unknownItem(item)) return "unknown item '" + item + "'";
        if (args.has("items") && args.get("items").isJsonArray()) {
            for (var entry : args.getAsJsonArray("items")) {
                if (!entry.isJsonObject()) continue;
                String rowItem = stringArg(entry.getAsJsonObject(), "item");
                if (rowItem != null && !rowItem.isBlank() && unknownItem(rowItem)) {
                    return "unknown item '" + rowItem + "'";
                }
            }
        }
        String block = stringArg(args, "block");
        if (block != null && !block.isBlank() && unknownBlock(block)) return "unknown block '" + block + "'";
        return null;
    }

    /**
     * Whether the id is a well-formed item id the registry does not know. A registry that is not loaded (a pure unit
     * test, or an early boot) cannot answer, so the check degrades to "not provably unknown" rather than throwing.
     */
    private static boolean unknownItem(String id) {
        try {
            return ItemMatcher.parse(id).isEmpty();
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    private static boolean unknownBlock(String id) {
        try {
            return BlockMatcher.parse(id).isEmpty();
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    private static String stringArg(com.google.gson.JsonObject args, String name) {
        if (!args.has(name)
                || !args.get(name).isJsonPrimitive()
                || !args.get(name).getAsJsonPrimitive().isString()) {
            return null;
        }
        return args.get(name).getAsString();
    }

    private static String validateGuard(Guard guard) {
        if (guard instanceof Guard.HasItem item
                && ItemMatcher.parse(item.item()).isEmpty()) return "unknown item '" + item.item() + "'";
        if (guard instanceof Guard.BlockWithin block
                && BlockMatcher.parse(block.block()).isEmpty()) return "unknown block '" + block.block() + "'";
        if (guard instanceof Guard.BlockInFront block
                && BlockMatcher.parse(block.block()).isEmpty()) return "unknown block '" + block.block() + "'";
        if (guard instanceof Guard.AllOf group)
            for (Guard child : group.conditions()) {
                String bad = validateGuard(child);
                if (bad != null) return bad;
            }
        if (guard instanceof Guard.AnyOf group)
            for (Guard child : group.conditions()) {
                String bad = validateGuard(child);
                if (bad != null) return bad;
            }
        if (guard instanceof Guard.Not not) return validateGuard(not.condition());
        return null;
    }

    private ToolResult edit(CompanionEntity c, Caller caller, JsonObject args, Map<String, TaskToolDefinition> all) {
        if (!args.has("action")) return error("queue_edit requires action");
        String action = args.get("action").getAsString();
        String missingJob = missingJobRefusal(action, args);
        if (missingJob != null) {
            return error(missingJob);
        }
        var runner = c.executionCoordinator();
        var q = runner.queue();
        if (args.has("expected") && !args.get("expected").isJsonNull()) {
            String expected = args.get("expected").getAsString().strip();
            Long planId = args.has("plan")
                    ? args.get("plan").getAsLong()
                    : args.has("job")
                            ? q.job(args.get("job").getAsLong())
                                    .map(job -> job.planId() > 0 ? job.planId() : null)
                                    .orElse(null)
                            : null;
            if (planId == null) return error("expected requires a plan id, or a job that belongs to a plan");
            String actual = PlanFingerprint.of(q, planId);
            if (!actual.equals(expected)) {
                return error("the plan changed since that fingerprint; run queue_show plan " + planId + " again");
            }
        }
        try {
            switch (action) {
                case "clear" -> {
                    return ToolResult.ok(runner.clearQueue("cleared by the LLM"));
                }
                case "cancel" -> {
                    return cancel(c, args);
                }
                case "retry" -> {
                    long id;
                    Long retriedPlan = null;
                    if (!args.has("job") && args.has("plan")) {
                        long planId = args.get("plan").getAsLong();
                        if (q.plan(planId).isEmpty()) return error("unknown plan #" + planId);
                        var planJobs = q.jobsOfPlan(planId);
                        if (!c.executionCoordinator().isStructuredPlan(planId)) {
                            String named = planJobs.stream()
                                    .filter(job -> job.state() == JobState.FAILED)
                                    .map(job -> "job #" + job.id())
                                    .findFirst()
                                    .orElse("no failed job");
                            return error("plan #" + planId + " is not a structured plan; retry needs job=<id>: " + named
                                    + ".");
                        }
                        var failed = planJobs.stream()
                                .filter(job -> job.state() == JobState.FAILED)
                                .toList();
                        if (failed.isEmpty()) {
                            var stopped = planJobs.stream()
                                    .filter(job -> job.state() == JobState.SKIPPED || job.state() == JobState.CANCELLED)
                                    .toList();
                            if (!stopped.isEmpty()) {
                                Job job = stopped.getFirst();
                                return error("plan #" + planId + " has no failed step to retry; job #" + job.id()
                                        + " is " + job.state().name().toLowerCase(java.util.Locale.ROOT)
                                        + " and cannot be retried. Run queue_show plan " + planId
                                        + " to inspect its steps.");
                            }
                            return error("plan #" + planId
                                    + " has no failed step to retry; run queue_show plan " + planId
                                    + " to inspect its job ids.");
                        }
                        if (failed.size() > 1) {
                            String ids = failed.stream()
                                    .map(job -> "#" + job.id())
                                    .reduce((a, b) -> a + ", " + b)
                                    .orElse("");
                            return error("plan #" + planId + " has " + failed.size() + " failed steps (" + ids
                                    + "); pass job=<id> to retry one.");
                        }
                        id = failed.getFirst().id();
                        retriedPlan = planId;
                    } else {
                        id = required(args, "job");
                    }
                    String refusal = retryRefusal(c, q.job(id).orElse(null), all, caller);
                    if (refusal != null) return error(refusal);
                    var r = q.retry(id);
                    if (!r.ok()) return error(r.text());
                    if (retriedPlan != null) {
                        return ToolResult.ok("plan #" + retriedPlan + " step job #" + id + " will retry: " + r.text());
                    }
                }
                case "skip" -> {
                    var r = runner.skipJob(required(args, "job"));
                    if (!r.ok()) return error(r.text());
                }
                case "priority" -> {
                    if (!args.has("priority")) return error("queue_edit requires priority");
                    int p = args.get("priority").getAsInt();
                    var r = args.has("plan")
                            ? q.setPlanPriority(args.get("plan").getAsLong(), p)
                            : q.setPriority(required(args, "job"), p);
                    if (!r.ok()) return error(r.text());
                }
                case "move" -> {
                    var r = q.move(required(args, "job"), required(args, "before"));
                    if (!r.ok()) return error(r.text());
                }
                case "update" -> {
                    if (!args.has("args")) return error("queue_edit requires args");
                    long id = required(args, "job");
                    JobData.validateTool(q.job(id).orElse(null), all, caller);
                    Job currentJob = q.job(id).orElse(null);
                    TaskToolDefinition d = all.get(currentJob.tool());
                    JsonObject obj = updateArgs(d, args.get("args").getAsString());
                    // A spending step keeps the server-injected scope, and a model-supplied one is refused. An
                    // ordinary job drops any stale marker.
                    try {
                        obj = dev.friendai.execution.queue.QueueTradeScope.preserve(
                                obj, currentJob.argsView(), d.queueTraits().requiresTradingScope());
                    } catch (IllegalArgumentException scopeProblem) {
                        return error("Invalid update: " + scopeProblem.getMessage());
                    }
                    if (d.creativeSensitive() && !CreativeModeService.mayStartWorldChangingTask(c, caller.uuid()))
                        return error(
                                "Creative mode is active; only its online operator owner can request world-changing tasks.");
                    var issues = ArgValidator.validate(d.schema(), obj);
                    if (!issues.isEmpty()) return error(String.join("; ", issues));
                    var r = q.updateArgs(id, obj, caller.uuid(), d.creativeSensitive());
                    if (!r.ok()) {
                        if ("job cannot be updated".equals(r.text())) {
                            var current = q.job(id).orElse(null);
                            if (current == null) {
                                return error("job #" + id + " no longer exists; run queue_show to pick a live job.");
                            }
                            return error(updateRefusal(current));
                        }
                        return error(r.text());
                    }
                    registerFactories(access, c, List.of(id), all);
                }
                case "replace" -> {
                    if (!args.has("steps")) return error("queue_edit requires steps");
                    long id = required(args, "job");
                    var patchReject = dev.friendai.execution.queue.PlanPatchPolicy.reject(q, id);
                    if (patchReject.isPresent()) return error(patchReject.get());
                    var old = q.job(id).orElse(null);
                    JobData.validateTool(old, all, caller);
                    Map<String, TaskToolDefinition> allowed = allowed(caller, all);
                    Map<String, JsonObject> schemas = new LinkedHashMap<>();
                    allowed.forEach((n, d) -> schemas.put(n, d.schema()));
                    var parsed = QueueParser.parseFlatActions(
                            args.getAsJsonArray("steps"),
                            schemas,
                            normalizers(allowed),
                            all.keySet(),
                            c.serverSettings().tasks().queueMaxStepsPerAdd(),
                            LIMITS.maxArgsChars(),
                            LIMITS.maxAddChars());
                    if (!parsed.ok()) return error("Invalid replacement: " + String.join("; ", parsed.errors()));
                    String invalidGuard = validateGuards(parsed.steps());
                    if (invalidGuard != null) return error("Invalid replacement: " + invalidGuard);
                    List<QueuedStep> steps = parsed.steps().stream()
                            .map(step -> bindCaller(step, allowed.get(step.tool()), caller))
                            .toList();
                    // A replacement keeps the original job's server-injected trading scope; the model may not supply
                    // one. Without this a spending step loses its scope and its activation is refused.
                    List<QueuedStep> scoped = new ArrayList<>(steps.size());
                    for (QueuedStep step : steps) {
                        try {
                            var def = allowed.get(step.tool());
                            JsonObject args2 = step.args();
                            JsonObject preserved = dev.friendai.execution.queue.QueueTradeScope.preserve(
                                    args2,
                                    old == null ? new JsonObject() : old.argsView(),
                                    def != null && def.queueTraits().requiresTradingScope());
                            scoped.add(new QueuedStep(
                                    step.tool(),
                                    preserved,
                                    step.priority(),
                                    step.guards(),
                                    step.onUnmet(),
                                    step.onFailure(),
                                    step.maxAttempts(),
                                    step.afterSteps(),
                                    step.principal(),
                                    step.creativeSensitive()));
                        } catch (IllegalArgumentException scopeProblem) {
                            return error("Invalid replacement: " + scopeProblem.getMessage());
                        }
                    }
                    steps = scoped;
                    if (old != null && old.state() == dev.friendai.execution.queue.JobState.FAILED) {
                        dev.friendai.task.queue.CompanionGuardFacts live =
                                new dev.friendai.task.queue.CompanionGuardFacts(c);
                        live.refresh();
                        try {
                            steps = dev.friendai.execution.queue.PlanPatchPolicy.withoutSatisfiedStock(steps, live);
                        } catch (IllegalArgumentException invalid) {
                            return error("Invalid replacement: " + invalid.getMessage());
                        }
                    }
                    if (steps.stream().anyMatch(QueuedStep::creativeSensitive)
                            && !CreativeModeService.mayStartWorldChangingTask(c, caller.uuid()))
                        return error(
                                "Creative mode is active; only its online operator owner can request world-changing tasks.");
                    long firstNewId = q.nextJobId();
                    var r = q.replace(id, steps);
                    if (!r.ok()) return error(r.text());
                    List<Long> replaced = new ArrayList<>();
                    for (int i = 0; i < steps.size(); i++) {
                        long newId = firstNewId + i;
                        // A started structured plan emits its replacement steps itself on the next queue advance;
                        // only the jobs a flat replacement creates right now carry an id to register.
                        if (q.job(newId).isPresent()) replaced.add(newId);
                    }
                    registerFactories(access, c, replaced, all);
                }
                case "pause", "resume", "defer" -> {
                    Long plan = args.has("plan") ? args.get("plan").getAsLong() : null;
                    Long job = args.has("job") ? args.get("job").getAsLong() : null;
                    if ((plan == null) == (job == null)) {
                        return error("name exactly one of job or plan");
                    }
                    long id = plan != null ? plan : job;
                    HoldKey key = plan != null ? HoldKey.plan(id) : HoldKey.job(id);
                    if (plan != null) {
                        if (q.plan(id).isEmpty()) return error("unknown plan #" + id);
                    } else {
                        var target = q.job(id).orElse(null);
                        if (target == null) return error("unknown job #" + id);
                        if (JobQueue.terminal(target)) return error("#" + id + " is already terminal");
                    }
                    String reason = args.has("reason") ? args.get("reason").getAsString() : "";
                    String actor = caller.access().name().toLowerCase(java.util.Locale.ROOT);
                    String heldBy = reason.isBlank() ? actor : actor + ": " + reason;
                    if (action.equals("resume")) {
                        q.release(key);
                        runner.wakeQueue();
                        return ToolResult.ok("resumed " + key.describe());
                    }
                    if (action.equals("pause")) {
                        q.setHold(key, QueueHold.pause(heldBy));
                        runner.wakeQueue();
                        // The acknowledgement names the boundary: an action already running stops at its next
                        // tick, before it changes the world again.
                        boolean midAction = plan == null ? runner.runningJobIs(id) : runner.runningJobIsInPlan(id);
                        return ToolResult.ok("paused " + key.describe()
                                + (midAction ? "; the action in progress stops at its next tick" : ""));
                    }
                    long delay = args.has("delay") ? args.get("delay").getAsLong() : 0;
                    if (delay < 0 || delay > QueueHold.MAX_DELAY_TICKS) {
                        return error("delay must be 1.." + QueueHold.MAX_DELAY_TICKS + " ticks");
                    }
                    Guard until = null;
                    if (args.has("until") && !args.get("until").isJsonNull()) {
                        if (!args.get("until").isJsonObject()) return error("until must be a guard object");
                        until = Guard.parse(args.getAsJsonObject("until")).orElse(null);
                        if (until == null) return error("until is not a valid guard");
                    }
                    if (delay == 0 && until == null) {
                        return error("defer needs a delay or an until condition");
                    }
                    q.setHold(key, QueueHold.defer(heldBy, q.clock() + delay, until));
                    runner.wakeQueue();
                    return ToolResult.ok("deferred " + key.describe());
                }
                case "optimize" -> {
                    Long plan = args.has("plan") ? args.get("plan").getAsLong() : null;
                    var r = QueueOptimizer.apply(q, plan, mergePolicy(all));
                    List<Long> affected = new ArrayList<>();
                    if (plan == null) {
                        for (var record : q.plans()) for (var job : q.jobsOfPlan(record.id())) affected.add(job.id());
                    } else {
                        for (var job : q.jobsOfPlan(plan)) affected.add(job.id());
                    }
                    registerFactories(access, c, affected, all);
                    runner.wakeQueue();
                    return ToolResult.ok(r.text());
                }
                default -> {
                    return error("unknown queue_edit action: " + action);
                }
            }
        } catch (IllegalArgumentException e) {
            return error(e.getMessage());
        } catch (RuntimeException e) {
            return error("invalid queue edit arguments");
        }
        runner.wakeQueue();
        return ToolResult.ok("queue updated");
    }

    /**
     * The checks both retry paths share — the model's {@code queue_edit action=retry} and the owner's Tasks-tab
     * button — so the two cannot disagree about what may be replayed: the tool must still exist, an attempt that may
     * have committed without recording is refused by name, a world-changing tool needs the creative authority, and a
     * spending step keeps the owner scope it was queued under.
     *
     * @return the refusal to answer with, or null when the retry may run
     */
    public static String retryRefusal(
            CompanionEntity companion, Job job, Map<String, TaskToolDefinition> all, Caller caller) {
        try {
            JobData.validateTool(job, all, caller);
        } catch (IllegalArgumentException invalid) {
            return invalid.getMessage();
        }
        var blocked = companion.executionCoordinator().retryBlockedReason(job);
        if (blocked.isPresent()) return blocked.get();
        if (job.creativeSensitive() && !CreativeModeService.mayStartWorldChangingTask(companion, caller.uuid())) {
            return "Creative mode is active; only its online operator owner can retry world-changing tasks.";
        }
        TaskToolDefinition def = all.get(job.tool());
        boolean spending = job.args().has(TRADING_SCOPE_ARG)
                || (def != null && def.queueTraits().requiresTradingScope());
        try {
            QueueTradeScope.retry(job.args(), spending, caller.access() == AccessLevel.OWNER);
        } catch (IllegalArgumentException refused) {
            return refused.getMessage();
        }
        return null;
    }

    /**
     * The refusal for a one-job action with no job named. A plan is not moved, updated, retried or replaced as a
     * whole, so the answer names the two paths that do work on a whole plan and says when a replacement still
     * applies instead of only repeating that a job is missing.
     */
    static String missingJobRefusal(String action, JsonObject args) {
        if (args.has("job") || !JOB_ONLY_ACTIONS.contains(action)) return null;
        if ("retry".equals(action) && args.has("plan")) return null;
        return "queue_edit action=" + action + " needs job=<id>; name the queued job to change. "
                + "A whole unstarted structured plan can be replaced with plan_patch; once a plan has started its "
                + "steps cannot be replaced as a whole, so cancel the rest with queue_edit action=cancel plan=<id> "
                + "and queue the work again.";
    }

    /**
     * Why an in-place update was refused, and the repair that keeps the plan. A running job cannot take new arguments
     * without restarting its step, so the caller either lets it finish or repairs the job that stopped; cancelling the
     * whole plan discards every completed step with it.
     */
    static String updateRefusal(Job job) {
        String state = job.state().name().toLowerCase(java.util.Locale.ROOT);
        long planId = job.planId();
        if (job.state() == JobState.RUNNING) {
            return "job #" + job.id() + " is running, so its arguments cannot change mid-step. Let it finish, or when"
                    + " it stops use queue_edit action=retry to run it again"
                    + (planId > 0
                            ? " or action=replace with corrected steps to fix this job and keep plan #" + planId + "."
                            : ".")
                    + " Cancel the plan only if the goal itself changed.";
        }
        if (job.state() == JobState.FAILED) {
            // Retry only resumes a FAILED step; a CANCELLED one must be replaced or queued again.
            return "job #" + job.id() + " is failed; retry it first, then update its arguments"
                    + (planId > 0
                            ? ", or use queue_edit action=replace in place to fix this job and keep plan #" + planId
                                    + "."
                            : ", or use queue_edit action=replace in place.");
        }
        if (job.state() == JobState.CANCELLED) {
            return "job #" + job.id() + " is cancelled; it cannot be retried or updated in place. Queue the work again"
                    + (planId > 0
                            ? ", or use queue_edit action=replace to fix this step and keep plan #" + planId + "."
                            : ", or use queue_edit action=replace in place.");
        }
        return "job #" + job.id() + " is " + state + "; only a pending job can be updated in place.";
    }

    private static Map<String, TaskToolDefinition> allowed(Caller caller, Map<String, TaskToolDefinition> all) {
        Map<String, TaskToolDefinition> map = new LinkedHashMap<>();
        all.forEach((n, d) -> {
            if (caller.access().allows(d.minAccess())) map.put(n, d);
        });
        return map;
    }

    /** The documented argument aliases of the tools a plan may use, keyed by tool name. */
    private static Map<String, UnaryOperator<JsonObject>> normalizers(Map<String, TaskToolDefinition> definitions) {
        Map<String, UnaryOperator<JsonObject>> map = new LinkedHashMap<>();
        definitions.forEach((name, definition) -> map.put(name, definition.normalizer()));
        return map;
    }

    /**
     * Parses plan steps with the full schema, documented-alias and limit wiring every queue entry point uses. The
     * aliases come from the definitions, never from the caller, so a path cannot silently forget them.
     */
    static QueueParser.PlanResult parsePlan(
            JsonArray input, Map<String, TaskToolDefinition> definitions, Set<String> allTools, int maxSteps) {
        Map<String, JsonObject> schemas = new LinkedHashMap<>();
        definitions.forEach((name, definition) -> schemas.put(name, definition.schema()));
        return QueueParser.parsePlan(
                input,
                schemas,
                normalizers(definitions),
                allTools,
                maxSteps,
                LIMITS.maxArgsChars(),
                LIMITS.maxAddChars());
    }

    /**
     * The edited arguments of one {@code queue_edit update}: the raw replacement parsed and the tool's documented alias
     * applied before validation, so a repair accepts the form a top-level call accepts.
     */
    static JsonObject updateArgs(TaskToolDefinition definition, String raw) {
        return normalizeEditArgs(definition, JsonParser.parseString(raw).getAsJsonObject());
    }

    /**
     * Applies a tool's documented alias to edited arguments, so a repair is not refused for a form a top-level call
     * accepts. A rejected normalization cannot be committed as a queue edit.
     */
    static JsonObject normalizeEditArgs(TaskToolDefinition definition, JsonObject args) {
        if (definition == null || args == null) return args;
        JsonObject shaped = definition.normalizer().apply(args);
        if (shaped == null) throw new IllegalArgumentException("arguments cannot be normalized");
        // A quoted number or flag is repaired here as it is for a direct call and a plan step.
        return ArgCoercion.coerce(definition.schema(), shaped);
    }

    private static void registerFactories(
            QueueToolAccess access, CompanionEntity c, List<Long> ids, Map<String, TaskToolDefinition> definitions) {
        for (long id : ids) {
            c.executionCoordinator().registerFactory(id, TaskToolRuntime.queuedStepFactory(access, id, definitions));
        }
    }

    /** The merge contract each contributed tool declares: which argument may combine, and up to what value. */
    private static MergePolicy mergePolicy(Map<String, TaskToolDefinition> definitions) {
        return new MergePolicy() {
            @Override
            public String countArgument(String tool) {
                TaskToolDefinition definition = definitions.get(tool);
                return definition == null ? null : definition.queueTraits().mergeableCountArg();
            }

            @Override
            public int mergeLimit(String tool) {
                TaskToolDefinition definition = definitions.get(tool);
                return definition == null ? 64 : definition.queueTraits().mergeLimit();
            }
        };
    }

    private static QueuedStep bindCaller(QueuedStep step, TaskToolDefinition def, Caller caller) {
        boolean spending = def != null && def.queueTraits().requiresTradingScope();
        JsonObject scoped =
                QueueTradeScope.capture(step.args(), caller == null ? null : caller.tradingScope(), spending);
        return new QueuedStep(
                step.tool(),
                scoped,
                step.priority(),
                step.guards(),
                step.onUnmet(),
                step.onFailure(),
                spending ? 1 : step.maxAttempts(),
                step.afterSteps(),
                caller == null ? null : caller.uuid(),
                def != null && def.creativeSensitive());
    }

    private static dev.friendai.task.Task createTask(
            TaskToolDefinition def, CompanionEntity c, Caller caller, JsonObject args) {
        return TaskToolRuntime.create(def, c, caller, args);
    }

    private static String validateGuards(List<QueuedStep> steps) {
        for (int i = 0; i < steps.size(); i++)
            for (var guard : steps.get(i).guards()) {
                if (guard instanceof Guard.HasItem g
                        && ItemMatcher.parse(g.item()).isEmpty())
                    return "step " + (i + 1) + ": unknown item '" + g.item() + "'";
                if (guard instanceof Guard.BlockWithin g
                        && BlockMatcher.parse(g.block()).isEmpty())
                    return "step " + (i + 1) + ": unknown block '" + g.block() + "'";
            }
        return null;
    }

    private static long required(JsonObject a, String key) {
        if (!a.has(key)) throw new IllegalArgumentException("queue_edit requires " + key);
        return a.get(key).getAsLong();
    }

    private static ToolResult error(String text) {
        return ToolResult.error(text == null ? "invalid queue edit" : text);
    }

    private static ToolMeta metadata(String name) {
        return switch (name) {
            case "plan_validate" ->
                new ToolMeta(
                        name,
                        ToolGroup.PLANNING,
                        false,
                        "- Use plan_validate for validation-only requests or inspection of complex conditional/repeated plans; queue_add validates plans that are about to be queued.",
                        List.of(),
                        Cost.LOW);
            case "queue_add", "queue_edit", "plan_patch" ->
                new ToolMeta(name, ToolGroup.QUEUE, false, "", List.of(), Cost.LOW);
            case "plan_help", "queue_show" -> new ToolMeta(name, ToolGroup.CORE, true, "", List.of(), Cost.LOW);
            default -> throw new IllegalArgumentException("No metadata declared for queue tool: " + name);
        };
    }

    private static Tool<CompanionEntity> callerTool(
            String name, String description, JsonObject schema, AccessLevel minAccess, CallerAction action) {
        return new Tool<>() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return description;
            }

            @Override
            public JsonObject schema() {
                return schema;
            }

            @Override
            public AccessLevel minAccess() {
                return minAccess;
            }

            @Override
            public ToolResult execute(CompanionEntity companion, JsonObject args) {
                return action.run(companion, new Caller(null, "", minAccess), args);
            }

            @Override
            public ToolResult execute(CompanionEntity companion, Caller caller, JsonObject args) {
                return action.run(companion, caller, args);
            }
        };
    }

    private static Tool<CompanionEntity> instantTool(
            String name, String description, JsonObject schema, AccessLevel minAccess, Action action) {
        return new Tool<>() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return description;
            }

            @Override
            public JsonObject schema() {
                return schema;
            }

            @Override
            public AccessLevel minAccess() {
                return minAccess;
            }

            @Override
            public ToolResult execute(CompanionEntity companion, JsonObject args) {
                return action.run(companion, args);
            }
        };
    }

    @FunctionalInterface
    private interface Action {
        ToolResult run(CompanionEntity companion, JsonObject args);
    }

    @FunctionalInterface
    private interface CallerAction {
        ToolResult run(CompanionEntity companion, Caller caller, JsonObject args);
    }

    private static final class JobData {
        static void validateTool(
                dev.friendai.execution.queue.Job job, Map<String, TaskToolDefinition> all, Caller caller) {
            if (job == null) throw new IllegalArgumentException("unknown job");
            TaskToolDefinition def = all.get(job.tool());
            if (def == null) throw new IllegalArgumentException("job #" + job.id() + "'s tool is no longer available");
            if (!caller.access().allows(def.minAccess()))
                throw new IllegalArgumentException("job #" + job.id() + "'s tool is not available to this caller");
        }
    }
}
