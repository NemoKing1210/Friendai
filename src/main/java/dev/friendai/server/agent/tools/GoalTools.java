package dev.friendai.server.agent.tools;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.agent.goal.Criterion;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalBoard;
import dev.friendai.agent.goal.GoalCoverage;
import dev.friendai.agent.goal.GoalDeadline;
import dev.friendai.agent.goal.GoalResult;
import dev.friendai.agent.goal.GoalService;
import dev.friendai.agent.goal.GoalStatus;
import dev.friendai.agent.goal.OrderIntent;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.agent.verify.LoopMetrics;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;

/** Persistent owner goals and their terminal skill outcomes. */
public final class GoalTools implements FeatureToolContributor {
    private static final String SET_GOAL = "set_goal";
    private static final String UPDATE_GOAL = "update_goal";
    private static final String FINISH_GOAL = "finish_goal";

    private final GoalToolAccess access;
    /** The order this turn is answering, when the caller knows it; empty for panel edits and older callers. */
    private final java.util.function.Function<CompanionEntity, String> currentOrder;

    public GoalTools(GoalToolAccess access) {
        this(access, companion -> "");
    }

    public GoalTools(GoalToolAccess access, java.util.function.Function<CompanionEntity, String> currentOrder) {
        this.access = Objects.requireNonNull(access);
        this.currentOrder = Objects.requireNonNull(currentOrder);
    }

    @Override
    public void register(FeatureToolRegistry registry) {
        var criterionSchema = criterionSchema();
        registerTool(
                registry,
                SET_GOAL,
                "Record what you are working toward so it survives plans, failures and restarts. Use it for a "
                        + "multi-step objective, not for a single action. Each criterion has a short text; add a "
                        + "type with its fields (for example type has_item, item minecraft:oak_log, count 12, or "
                        + "type handed_over, item minecraft:oak_log, count 12 for items given to the owner after "
                        + "this goal was set, or type possesses, item minecraft:oak_log, count 12 when the owner "
                        + "only needs to have them, or "
                        + "type block_at, block minecraft:oak_planks, x 10, y 64, z -3 for one exact position) when "
                        + "the world can check it by itself. One primary goal at a time; background:true adds one "
                        + "of at most three side goals. deadline_minutes says how soon it is due. Pass plan to make "
                        + "the goal follow a plan that is already queued; leave it out for a planless goal.",
                SchemaBuilder.object()
                        .string("text", "The goal in one short sentence")
                        .array("criteria", "How you will know it is done", criterionSchema, 0, 6)
                        .string("order", "The owner phrase this goal answers; filled from the current turn")
                        .bool("background", "Add as a background goal instead of the primary one")
                        .integer(
                                "deadline_minutes",
                                "Minutes from now the goal is due (1 to 10080); leave it out for no deadline",
                                1,
                                GoalDeadline.MAX_MINUTES)
                        .integer("plan", "Queue plan this goal follows, when one is already queued")
                        .required("text")
                        .build(),
                (companion, args) -> withBoard(companion, (owner, goals, board) -> {
                    long now = companion.level().getGameTime();
                    GoalResult<Long> due = deadline(args, now, 1);
                    if (!due.ok()) {
                        return ToolResult.error(due.error());
                    }
                    if (args.has("plan")) {
                        var refusal = access.rejectExistingPlan(
                                companion,
                                owner,
                                args.get("plan").getAsLong(),
                                args.get("text").getAsString());
                        if (refusal.isPresent()) return ToolResult.error(refusal.get());
                    }
                    GoalResult<Goal> result = board.set(
                            args.get("text").getAsString(),
                            criteria(args, companion.level().getGameTime(), currentDimension(companion)),
                            args.has("background") && args.get("background").getAsBoolean(),
                            now,
                            due.value(),
                            orderFor(companion, args));
                    if (!result.ok()) {
                        return ToolResult.error(result.error());
                    }
                    Goal goal = result.value();
                    access.goalCreated(companion, goal);
                    if (args.has("plan")) {
                        long planId = args.get("plan").getAsLong();
                        if (companion
                                .executionCoordinator()
                                .queue()
                                .plan(planId)
                                .isEmpty()) {
                            return ToolResult.ok("goal #" + goal.id() + " set; plan #" + planId
                                    + " is not queued, so the goal stays planless: " + goal.text());
                        }
                        var definition = companion
                                .executionCoordinator()
                                .queue()
                                .plan(planId)
                                .map(dev.friendai.execution.queue.PlanRecord::definition)
                                .orElse(null);
                        board.linkPlan(
                                goal.id(),
                                planId,
                                GoalCoverage.sitesInWorld(definition, currentDimension(companion)),
                                companion.companionId().orElse(null));
                        goal = board.find(goal.id()).orElse(goal);
                    }
                    // The order is proved where the goal's plan builds, and that place stays with the goal after the
                    // plan ends: a block that happens to match somewhere else is not the structure.
                    OrderIntent intent = goal.intent().withBuildSites(goal.sites());
                    GoalCoverage.Result coverage = GoalCoverage.checkProof(intent, goal.criteria());
                    if (intent.recognised() && !coverage.covered()) {
                        // The goal is recorded and its plan is linked; the warning only says completion will be
                        // refused until the missing evidence exists.
                        return ToolResult.ok("goal #" + goal.id() + " set, but it does not cover the order yet: "
                                + coverage.describeMissing()
                                + ". Add criteria that prove every requested item and quantity before finishing.");
                    }
                    return describe("set", goal);
                }));
        registerTool(
                registry,
                UPDATE_GOAL,
                "Change a goal's text, criteria, status (active or blocked) or deadline"
                        + " (deadline_minutes:0 removes it). Use finish_goal to end it.",
                SchemaBuilder.object()
                        .integer("id", "Goal id")
                        .string("text", "New goal sentence")
                        .array("criteria", "Replacement criteria", criterionSchema, 0, 6)
                        .enumeration("status", "New status", "active", "blocked")
                        .integer(
                                "deadline_minutes",
                                "Minutes from now the goal is due (1 to 10080), or 0 to remove the deadline",
                                0,
                                GoalDeadline.MAX_MINUTES)
                        .required("id")
                        .build(),
                (companion, args) -> withBoard(companion, (owner, goals, board) -> {
                    Optional<List<Criterion>> criteria = args.has("criteria")
                            ? Optional.of(criteria(args, companion.level().getGameTime(), currentDimension(companion)))
                            : Optional.empty();
                    Optional<GoalStatus> status = args.has("status")
                            ? Optional.of(GoalStatus.valueOf(
                                    args.get("status").getAsString().toUpperCase(Locale.ROOT)))
                            : Optional.empty();
                    GoalResult<Long> due = deadline(args, companion.level().getGameTime(), 0);
                    if (!due.ok()) {
                        return ToolResult.error(due.error());
                    }
                    GoalResult<Goal> result = goals.update(
                            owner,
                            args.get("id").getAsLong(),
                            args.has("text") ? Optional.of(args.get("text").getAsString()) : Optional.empty(),
                            criteria,
                            status,
                            args.has("deadline_minutes") ? Optional.of(due.value()) : Optional.empty());
                    return result.ok() ? describe("updated", result.value()) : ToolResult.error(result.error());
                }));
        registerTool(
                registry,
                FINISH_GOAL,
                "End a goal: done:true when its criteria are met, done:false to abandon it. Give a short reason.",
                SchemaBuilder.object()
                        .integer("id", "Goal id")
                        .bool("done", "True if achieved, false if abandoned")
                        .string("reason", "Why it ended")
                        .required("id", "done")
                        .build(),
                (companion, args) -> withBoard(companion, (owner, goals, board) -> {
                    boolean done = args.get("done").getAsBoolean();
                    LoopMetrics metrics = companion.executionCoordinator().loopMetrics();
                    boolean worldCheckable = false;
                    // A completion claim is checked against the world first: a criterion the world can test must
                    // hold, or the goal stays active and the model is told exactly what is still missing.
                    if (done) {
                        long id = args.get("id").getAsLong();
                        Optional<Goal> found = board.find(id);
                        if (found.isPresent()) {
                            // The places the goal's builds were meant to happen, recorded when its plan linked and kept
                            // after that plan ended, so a released plan still proves the build where it stood.
                            OrderIntent intent = found.get()
                                    .intent()
                                    .withBuildSites(found.get().sites());
                            if (intent.recognised()) {
                                var coverage = GoalCoverage.checkProof(
                                        intent, found.get().criteria());
                                if (!coverage.covered()) {
                                    metrics.completionRefused();
                                    return ToolResult.error("Not done yet: the order needs "
                                            + coverage.describeMissing()
                                            + ". Finish the missing work or add criteria that prove it.");
                                }
                            }
                            // A free-form criterion names a result the world cannot test. A completion claim needs
                            // evidence for every criterion, so one that cannot be checked keeps the goal open.
                            var unchecked = found.get().criteria().stream()
                                    .filter(criterion -> criterion.check().isEmpty())
                                    .map(dev.friendai.agent.goal.Criterion::text)
                                    .toList();
                            if (!unchecked.isEmpty()) {
                                metrics.completionRefused();
                                return ToolResult.error("Not done yet: no evidence confirms "
                                        + String.join("; ", unchecked)
                                        + ". Add a checkable criterion or report what still has to happen.");
                            }
                            worldCheckable = found.get().criteria().stream()
                                    .anyMatch(criterion -> criterion.check().isPresent());
                            var facts = new dev.friendai.task.queue.CompanionGuardFacts(companion);
                            facts.refresh();
                            var unmet = board.unmet(id, facts);
                            if (!unmet.isEmpty()) {
                                metrics.completionRefused();
                                return ToolResult.error("Not done yet: the world does not confirm "
                                        + String.join(
                                                "; ",
                                                unmet.stream()
                                                        .map(dev.friendai.agent.goal.Criterion::text)
                                                        .toList()));
                            }
                        }
                    }
                    GoalResult<GoalBoard.Finished> result = board.finish(
                            args.get("id").getAsLong(),
                            done,
                            args.has("reason") ? args.get("reason").getAsString() : "");
                    if (result.ok() && done) {
                        // Verified means the world could check the goal and did; a goal with nothing checkable
                        // ended on the model's word alone.
                        if (worldCheckable) {
                            metrics.goalVerified();
                        } else {
                            metrics.goalUnverified();
                        }
                    }
                    if (result.ok() && companion.level() instanceof ServerLevel level) {
                        access.goalOutcome(level, owner, result.value());
                    }
                    return result.ok() ? describe("finished", result.value().goal()) : ToolResult.error(result.error());
                }));
    }

    private void registerTool(
            FeatureToolRegistry registry, String name, String description, JsonObject schema, Action action) {
        registry.registerTool(
                new Tool<>() {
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
                        return AccessLevel.OWNER;
                    }

                    @Override
                    public ToolResult execute(CompanionEntity companion, JsonObject args) {
                        return action.run(companion, args);
                    }
                },
                metadata(name));
    }

    private ToolResult withBoard(CompanionEntity companion, BoardAction action) {
        UUID owner = companion.ownerUuid();
        if (owner == null || !(companion.level() instanceof ServerLevel level)) {
            return ToolResult.error("This companion has no owner, so goals cannot be saved.");
        }
        GoalService goals = access.goals(level);
        ToolResult result = action.run(owner, goals, goals.board(owner));
        // A refused action changed nothing: the write is requested only for the work that really landed.
        if (!result.error()) {
            goals.save(owner);
        }
        return result;
    }

    private static JsonObject criterionSchema() {
        JsonObject item = new JsonObject();
        item.addProperty("type", "object");
        JsonObject props = new JsonObject();
        for (String name : List.of("text", "type", "item", "block", "dimension")) {
            JsonObject property = new JsonObject();
            property.addProperty("type", "string");
            props.add(name, property);
        }
        for (String name : List.of("count", "slots", "percent", "blocks", "radius", "x", "y", "z", "after")) {
            JsonObject property = new JsonObject();
            property.addProperty("type", "integer");
            props.add(name, property);
        }
        item.add("properties", props);
        return item;
    }

    /**
     * The owner phrase a goal answers: an explicit {@code order} argument from a restore or a test, otherwise the
     * player text of the current turn. The goal keeps its own copy, so a later turn cannot rewrite the contract.
     */
    private String orderFor(CompanionEntity companion, JsonObject args) {
        if (args.has("order") && args.get("order").isJsonPrimitive()) {
            return args.get("order").getAsString();
        }
        return currentOrder.apply(companion);
    }

    private static List<Criterion> criteria(JsonObject args, long nowTick, String dimension) {
        List<Criterion> list = new ArrayList<>();
        if (args.has("criteria") && args.get("criteria").isJsonArray()) {
            for (JsonElement element : args.getAsJsonArray("criteria")) {
                if (element.isJsonObject()) {
                    list.add(parseCriterion(element.getAsJsonObject(), nowTick, dimension));
                }
            }
        }
        return list;
    }

    /** The world the companion acts in, the one a block criterion belongs to; empty when the level cannot name it. */
    private static String currentDimension(CompanionEntity companion) {
        return companion.level().dimension().identifier().toString();
    }

    /**
     * The {@code deadline_minutes} argument as an absolute game tick, zero for no deadline.
     *
     * @param minMinutes 1 when the goal must gain a deadline, 0 when zero may clear one
     * @return the tick, or the message the model must read
     */
    static GoalResult<Long> deadline(JsonObject args, long nowTick, int minMinutes) {
        if (!args.has("deadline_minutes")) {
            return GoalResult.ok(0L);
        }
        int minutes = args.get("deadline_minutes").getAsInt();
        if (minutes < minMinutes || minutes > GoalDeadline.MAX_MINUTES) {
            return GoalResult.fail("deadline_minutes must be " + minMinutes + " to " + GoalDeadline.MAX_MINUTES
                    + " minutes; leave it out for no deadline.");
        }
        return GoalResult.ok(GoalDeadline.tickFrom(nowTick, minutes));
    }

    /** An object with a valid guard {@code type} keeps its check; otherwise only its text counts. */
    static Criterion parseCriterion(JsonObject object) {
        return parseCriterion(object, 0L);
    }

    /** As above, filling the "after" tick of a delivery criterion with the goal's creation tick. */
    static Criterion parseCriterion(JsonObject object, long nowTick) {
        return parseCriterion(object, nowTick, null);
    }

    /**
     * As above, with the world the goal is being set in. A {@code block_at} criterion belongs to one world: the model
     * may name it, but a name that is not the companion's world is refused, and one it leaves out takes the
     * companion's world, so a goal can never wait on a position it could not inspect.
     */
    static Criterion parseCriterion(JsonObject object, long nowTick, String dimension) {
        String text = object.has("text") && object.get("text").isJsonPrimitive()
                ? object.get("text").getAsString().strip()
                : "";
        // A criterion carries its human text beside the guard fields; the guard parser accepts only its own keys.
        object = object.deepCopy();
        object.remove("text");
        if (object.has("type")
                && object.get("type").isJsonPrimitive()
                && ("handed_over".equals(object.get("type").getAsString())
                        || "picked_up".equals(object.get("type").getAsString()))
                && !object.has("after")) {
            object.addProperty("after", nowTick);
        }
        if (dimension != null
                && !dimension.isBlank()
                && object.has("type")
                && object.get("type").isJsonPrimitive()
                && "block_at".equals(object.get("type").getAsString())) {
            String named = object.has("dimension") && object.get("dimension").isJsonPrimitive()
                    ? object.get("dimension").getAsString().strip()
                    : "";
            if (!named.isEmpty() && !named.equals(dimension)) {
                throw new IllegalArgumentException("a block criterion must be in " + dimension
                        + ", the world the companion is in; " + named + " cannot be checked from here");
            }
            object.addProperty("dimension", dimension);
        }
        Optional<Guard> guard = object.has("type") ? Guard.parse(object) : Optional.empty();
        if (text.isEmpty() && guard.isPresent()) {
            text = guard.get().describe();
        }
        return new Criterion(text, guard);
    }

    private static ToolMeta metadata(String name) {
        return switch (name) {
            case SET_GOAL, UPDATE_GOAL, FINISH_GOAL ->
                new ToolMeta(name, ToolGroup.QUEUE, false, "", List.of(), Cost.LOW);
            default -> throw new IllegalArgumentException("No metadata declared for goal tool: " + name);
        };
    }

    private static ToolResult describe(String verb, Goal goal) {
        return ToolResult.ok("goal #" + goal.id() + " " + verb + ": " + goal.text()
                + (goal.background() ? " (background)" : "") + " ["
                + goal.status().name().toLowerCase(Locale.ROOT)
                + "]");
    }

    @FunctionalInterface
    private interface Action {
        ToolResult run(CompanionEntity companion, JsonObject args);
    }

    @FunctionalInterface
    private interface BoardAction {
        ToolResult run(UUID owner, GoalService goals, GoalBoard board);
    }
}
