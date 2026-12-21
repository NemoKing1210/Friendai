package dev.friendai.server.execution.persistence;

import com.google.gson.JsonObject;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.PlanRecord;
import dev.friendai.execution.queue.QueueTradeScope;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.tool.Caller;
import dev.friendai.features.acquisition.ObtainOptions;
import dev.friendai.features.acquisition.minecraft.task.BatchObtainTask;
import dev.friendai.features.acquisition.minecraft.task.ObtainTask;
import dev.friendai.features.acquisition.minecraft.task.SearchResourceTask;
import dev.friendai.features.construction.minecraft.task.BuildCheckpoints;
import dev.friendai.features.construction.minecraft.task.FoundationCheckpoints;
import dev.friendai.features.farming.minecraft.task.FarmCheckpoints;
import dev.friendai.features.mining.minecraft.task.MineBlocksCheckpoints;
import dev.friendai.features.navigation.minecraft.task.NavigationCheckpoints;
import dev.friendai.server.configuration.ServerSettings;
import dev.friendai.server.execution.tools.CheckpointRestorer;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import dev.friendai.server.execution.tools.TaskToolRuntime;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskState;
import dev.friendai.task.plan.PlanEntry;
import dev.friendai.task.plan.PlanSave;
import dev.friendai.task.plan.PlanStepFactory;
import dev.friendai.task.plan.SequenceTask;
import dev.friendai.task.plan.StepFactory;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import net.minecraft.server.level.ServerLevel;

/** Resolves persisted tool/task keys against this server's current fixed contribution set. */
public final class TaskRestoreRegistry {
    /** Checkpoint decoders composed from the current contribution set, keyed by the persisted task type. */
    private static final Map<String, CheckpointRestorer> BUILTIN_CHECKPOINTS = Map.of(
            "follow",
            NavigationCheckpoints::follow,
            "stay",
            NavigationCheckpoints::stay,
            "go_to",
            NavigationCheckpoints::goTo,
            "tend_farm",
            FarmCheckpoints::tendFarm,
            "mine_blocks",
            MineBlocksCheckpoints::mine,
            "build_structure",
            (state, context) -> BuildCheckpoints.build(
                    state,
                    context,
                    dev.friendai.features.construction.minecraft.task.BuildTask.ObtainFactory.UNAVAILABLE),
            dev.friendai.features.construction.minecraft.task.FoundationTask.TYPE,
            (state, context) -> FoundationCheckpoints.build(
                    state,
                    context,
                    dev.friendai.features.construction.minecraft.task.BuildTask.ObtainFactory.UNAVAILABLE));

    /** Contributions that change the world before they finish: a withdrawal, a furnace load, a broken block. */
    private final Map<String, TaskToolDefinition> taskTools;

    private final Map<String, TaskToolDefinition> planTools;
    private final Map<String, CheckpointRestorer> checkpoints;
    private final Supplier<ServerSettings> settings;
    private final BiFunction<UUID, UUID, Caller> callers;

    public TaskRestoreRegistry(
            Map<String, TaskToolDefinition> taskTools,
            Map<String, TaskToolDefinition> planTools,
            Supplier<ServerSettings> settings,
            BiFunction<UUID, UUID, Caller> callers) {
        this(taskTools, planTools, taskTools.keySet(), settings, callers);
    }

    public TaskRestoreRegistry(
            Map<String, TaskToolDefinition> taskTools,
            Map<String, TaskToolDefinition> planTools,
            Set<String> restorableTaskNames,
            Supplier<ServerSettings> settings,
            BiFunction<UUID, UUID, Caller> callers) {
        this.taskTools = restorable(taskTools, restorableTaskNames);
        this.planTools = restorable(planTools, restorableTaskNames);
        this.checkpoints = checkpoints(this.taskTools);
        this.settings = settings;
        this.callers = callers;
    }

    private static Map<String, TaskToolDefinition> restorable(
            Map<String, TaskToolDefinition> tools, Set<String> restorableTaskNames) {
        Map<String, TaskToolDefinition> eligible = new HashMap<>();
        tools.forEach((name, definition) -> {
            if (restorableTaskNames.contains(name)) eligible.put(name, definition);
        });
        return Map.copyOf(eligible);
    }

    public Map<Long, StepFactory> stepFactories(JobQueue queue) {
        Map<Long, StepFactory> factories = new HashMap<>();
        for (Job job : queue.jobs()) {
            TaskToolDefinition def = taskTools.get(job.tool());
            if (def == null) continue;
            JsonObject args = job.args();
            UUID principal = job.principal();
            factories.put(job.id(), new StepFactory() {
                @Override
                public Task create(TaskContext context) {
                    return TaskRestoreRegistry.this.create(def, context, principal, args);
                }

                @Override
                public boolean authorized(TaskContext context) {
                    return callers.apply(context.companion().ownerUuid(), principal)
                            .access()
                            .allows(def.minAccess());
                }
            });
        }
        return factories;
    }

    /**
     * One factory per restorable tool for every restored structured plan, not only the tools its current tree names: an
     * edit after the reload may add an action the plan never carried before, and a missing factory would abort the
     * whole plan at that emission. {@code plannable} is not the filter: it says whether the model may draft the tool,
     * while a template or a reflex may have queued a non-plannable one such as {@code stay}, and the plan still needs
     * to run it after the reload. Each factory still authorizes the emitted step's own principal.
     */
    public Map<Long, Map<String, PlanStepFactory>> planFactories(JobQueue queue) {
        Map<Long, Map<String, PlanStepFactory>> result = new HashMap<>();
        for (PlanRecord plan : queue.plans()) {
            if (plan.definition() == null || plan.cursor() == null) continue;
            Map<String, PlanStepFactory> byTool = new HashMap<>();
            for (var entry : taskTools.entrySet()) {
                TaskToolDefinition def = entry.getValue();
                if (def == null) continue;
                byTool.put(entry.getKey(), new PlanStepFactory() {
                    @Override
                    public Task create(TaskContext context, QueuedStep step) {
                        JsonObject args = step.args();
                        return TaskRestoreRegistry.this.create(def, context, step.principal(), args);
                    }

                    @Override
                    public boolean authorized(TaskContext context, QueuedStep step) {
                        return callers.apply(context.companion().ownerUuid(), step.principal())
                                .access()
                                .allows(def.minAccess());
                    }
                });
            }
            result.put(plan.id(), Map.copyOf(byTool));
        }
        return result;
    }

    public boolean hasTaskTool(String tool) {
        return taskTools.containsKey(tool);
    }

    /**
     * Whether every step of a saved tree still has a registered tool. {@code plannable} is not asked: a template or a
     * reflex may have queued a step the model could not draft (a {@code stay}, for instance), and refusing the plan for
     * that would discard work the player was relying on. A tool absent from the restorable registry is the real reason
     * a restored plan cannot run, because the tool set changed between versions or an integration is missing.
     */
    public boolean hasPlanTools(PlanRecord plan) {
        if (plan.definition() == null) return plan.cursor() == null;
        Map<String, TaskToolDefinition> definitions = new HashMap<>();
        collectPlanTools(plan.definition().nodes(), definitions);
        return definitions.values().stream().allMatch(java.util.Objects::nonNull);
    }

    public boolean authorized(Job job, UUID owner) {
        TaskToolDefinition def = taskTools.get(job.tool());
        return def != null && callers.apply(owner, job.principal()).access().allows(def.minAccess());
    }

    public boolean requiresFreshAuthority(Job job) {
        TaskToolDefinition def = taskTools.get(job.tool());
        return QueueTradeScope.requiresFreshAuthority(
                job.args(), def != null && def.queueTraits().requiresTradingScope());
    }

    public boolean requiresFreshAuthority(PlanRecord plan) {
        return plan.definition() != null
                && structuredPlanNeedsFreshAuthority(plan.definition().nodes());
    }

    public Optional<Task> restore(TaskState state, dev.friendai.entity.CompanionEntity companion) {
        if (state == null || !(companion.level() instanceof ServerLevel level)) return Optional.empty();
        return restore(state, new TaskContext(companion, level));
    }

    /** The same decoders a reload uses, for a retry that continues the progress its failed attempt saved. */
    public dev.friendai.server.execution.tools.CheckpointRestorer retryRestorer() {
        return this::restore;
    }

    /** Restores through the contributed decoders; caller and creative authority are checked before activation. */
    public Optional<Task> restore(TaskState state, TaskContext context) {
        if (state == null || context == null) return Optional.empty();
        if (state.type().equals("run_plan"))
            return restorePlan(state.data(), context.companion(), (ServerLevel) context.level());
        CheckpointRestorer restorer = checkpoints.get(state.type());
        return restorer == null ? Optional.empty() : restorer.restore(state, context);
    }

    /**
     * Level-based restore for tests and diagnostics over the same contributor methods; production restore uses the
     * decoders that task definitions contribute to this registry.
     */
    public static Optional<Task> restoreCheckpoint(TaskState saved, ServerLevel level) {
        if (saved == null) return Optional.empty();
        CheckpointRestorer restorer = BUILTIN_CHECKPOINTS.get(saved.type());
        if (restorer == null) return Optional.empty();
        return restorer.restore(saved, new TaskContext(null, level, null, null, null));
    }

    /**
     * A search hidden inside an acquire step still has no safe checkpoint: it is cancelled rather than resumed by
     * guesswork. The saved phase decides, so an omitted {@code explore} and an explicit {@code true} behave the same;
     * a legacy save that kept only the child's checkpoint is read from that child's type, and a save with no checkpoint
     * at all falls back to the job's effective option. The search tools themselves are handled by
     * {@link #recoverableSearch(Job)}.
     */
    public boolean interruptedSearch(Job job, TaskState checkpoint) {
        if (!isAcquisition(job)) {
            return false;
        }
        if (checkpoint == null) {
            return explores(job);
        }
        if (ObtainTask.TYPE.equals(checkpoint.type())) {
            return ObtainTask.Saved.decode(checkpoint.data())
                    .map(saved -> saved.phase() == ObtainTask.Phase.NESTED_SEARCH)
                    .orElse(true);
        }
        if (BatchObtainTask.TYPE.equals(checkpoint.type())) {
            return BatchObtainTask.Saved.decode(checkpoint.data())
                    .map(saved -> saved.phase() == BatchObtainTask.Phase.NESTED_SEARCH)
                    .orElse(true);
        }
        // Before an acquisition saved its own boundary it wrote its child's checkpoint, so the child type is the only
        // evidence of the phase: a search is cancelled, any other step is rebuilt from the live bag instead.
        return SearchResourceTask.TYPE.equals(checkpoint.type());
    }

    /** True for the composed acquisition jobs; their child checkpoint is never restored as the whole job. */
    public boolean isAcquisition(Job job) {
        return ObtainTask.TYPE.equals(job.tool()) || BatchObtainTask.TYPE.equals(job.tool());
    }

    /** True for an acquisition boundary this version writes; a save from before it kept the child's checkpoint. */
    public boolean savesOwnBoundary(String type) {
        return ObtainTask.TYPE.equals(type) || BatchObtainTask.TYPE.equals(type);
    }

    /**
     * The resource search tools rebuild after a restart: from their contributed checkpoint when one was saved, or
     * from the job arguments as a bounded retry when the save predates that checkpoint. Both paths re-resolve the
     * caller and re-check the search's own readiness, access and return conditions before any leg starts.
     */
    public boolean recoverableSearch(Job job) {
        return job.tool().equals("search_resource")
                || job.tool().equals("find_target")
                || job.tool().equals("find_structure")
                || job.tool().equals("search_structure");
    }

    /**
     * True for a contribution that changes the world before it finishes: a transfer that already withdrew items,
     * a batch already loaded into a furnace, a miner that already broke a block. Such work resumes only from its
     * saved checkpoint; when no usable one exists the job stops for a decision instead of repeating the request.
     *
     * <p>The answer is the definition's own {@link TaskToolDefinition.RestartPolicy}, so the reload and the retry
     * cannot disagree and a new task states the rule once, where it is registered. A tool this registry does not
     * know (a save from another build, a test registry) commits nothing.
     */
    public boolean commitsWorldEffects(String tool) {
        TaskToolDefinition definition = taskTools.get(tool);
        return definition != null
                && definition.effectiveRestartPolicy() == TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS;
    }

    /** An interrupted search is not resumed by guesswork: the job's own effective explore option says it may look far away. */
    private static boolean explores(Job job) {
        return ObtainOptions.explore(job.args());
    }

    private Task create(TaskToolDefinition def, TaskContext context, UUID principal, JsonObject args) {
        Caller caller =
                callers.apply(context.companion().ownerUuid(), principal).withTradingScope(QueueTradeScope.read(args));
        return TaskToolRuntime.create(def, context.companion(), caller, args);
    }

    /**
     * Whether a saved plan step's principal may still run that registered tool. Plannable is deliberately not
     * checked: a template or reflex may legitimately queue a non-plannable tool such as {@code stay}, and a saved plan
     * carrying one must still restore. Only an unknown tool or a revoked principal refuses.
     */
    boolean authorized(dev.friendai.entity.CompanionEntity companion, TaskToolDefinition def, UUID principal) {
        return authorized(companion == null ? null : companion.ownerUuid(), def, principal);
    }

    /** The same check against an owner id alone, so the rule is testable without a live body. */
    boolean authorized(UUID owner, TaskToolDefinition def, UUID principal) {
        if (def == null || principal == null) return false;
        return callers.apply(owner, principal).access().allows(def.minAccess());
    }

    private Optional<Task> restorePlan(String saved, dev.friendai.entity.CompanionEntity companion, ServerLevel level) {
        Optional<PlanSave.Saved> decoded = PlanSave.decode(saved);
        if (decoded.isEmpty()) return Optional.empty();
        PlanSave.Saved data = decoded.get();
        if (data.steps().stream().anyMatch(step -> {
            TaskToolDefinition def = planTools.get(step.tool());
            return QueueTradeScope.requiresFreshAuthority(
                    step.args(), def != null && def.queueTraits().requiresTradingScope());
        })) return Optional.empty();
        List<PlanEntry> entries = new ArrayList<>(data.steps().size());
        for (PlanSave.Step step : data.steps()) {
            TaskToolDefinition def = planTools.get(step.tool());
            if (def == null || step.principal() == null || !authorized(companion, def, step.principal()))
                return Optional.empty();
            JsonObject args = step.args();
            UUID principal = step.principal();
            entries.add(new PlanEntry(step.tool(), args, principal, context -> {
                Caller caller = callers.apply(context.companion().ownerUuid(), principal)
                        .withTradingScope(QueueTradeScope.read(args));
                if (!caller.access().allows(def.minAccess()))
                    throw new IllegalArgumentException("saved actor no longer has access");
                return TaskToolRuntime.create(def, context.companion(), caller, args);
            }));
        }
        Task active =
                data.active() == null ? null : restore(data.active(), companion).orElse(null);
        if (data.active() != null && active == null) return Optional.empty();
        return Optional.of(SequenceTask.resumed(
                data.goal(),
                entries,
                data.index(),
                data.done(),
                active,
                () -> settings.get().tasks().taskTimeoutSec() * 20));
    }

    private static Map<String, CheckpointRestorer> checkpoints(Map<String, TaskToolDefinition> tools) {
        Map<String, CheckpointRestorer> result = new HashMap<>();
        for (TaskToolDefinition definition : tools.values()) {
            if (definition.checkpointRestorer() == null) continue;
            CheckpointRestorer previous = result.put(definition.checkpointType(), definition.checkpointRestorer());
            if (previous != null)
                throw new IllegalArgumentException("duplicate checkpoint type: " + definition.checkpointType());
        }
        return Map.copyOf(result);
    }

    private void collectPlanTools(List<PlanNode> nodes, Map<String, TaskToolDefinition> result) {
        for (PlanNode node : nodes) {
            if (node instanceof PlanNode.Action action)
                result.put(action.step().tool(), planTools.get(action.step().tool()));
            else if (node instanceof PlanNode.Conditional conditional) {
                collectPlanTools(conditional.thenNodes(), result);
                collectPlanTools(conditional.elseNodes(), result);
            } else collectPlanTools(((PlanNode.Repeat) node).body(), result);
        }
    }

    private boolean structuredPlanNeedsFreshAuthority(List<PlanNode> nodes) {
        for (PlanNode node : nodes) {
            if (node instanceof PlanNode.Action action) {
                TaskToolDefinition def = planTools.get(action.step().tool());
                if (QueueTradeScope.requiresFreshAuthority(
                        action.step().args(), def != null && def.queueTraits().requiresTradingScope())) return true;
            } else if (node instanceof PlanNode.Conditional conditional) {
                if (structuredPlanNeedsFreshAuthority(conditional.thenNodes())
                        || structuredPlanNeedsFreshAuthority(conditional.elseNodes())) return true;
            } else if (structuredPlanNeedsFreshAuthority(((PlanNode.Repeat) node).body())) return true;
        }
        return false;
    }
}
