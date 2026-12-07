package dev.friendai.server.execution.tools;

import com.google.gson.JsonObject;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.task.Task;
import java.util.Objects;
import java.util.function.UnaryOperator;

/** Runtime, task-factory, restore and catalog metadata contributed for one task-backed tool. */
public record TaskToolDefinition(
        String name,
        String description,
        JsonObject schema,
        Factory factory,
        CallerFactory callerFactory,
        boolean plannable,
        AccessLevel minAccess,
        QueueTraits queueTraits,
        boolean restorable,
        boolean creativeSensitive,
        ToolMeta catalogMeta,
        String checkpointType,
        CheckpointRestorer checkpointRestorer,
        UnaryOperator<JsonObject> normalizer,
        RestartPolicy restartPolicy) {
    /**
     * What a reload, a crash and a retry may do with the request when no progress was recorded.
     *
     * <p>A {@code REPEATABLE} task is verified against live state on every run — movement, a query, a search, an
     * action that rechecks the block or the bag before acting — so running it again from its arguments cannot apply
     * an effect twice. A {@code NEEDS_PROGRESS} task may spend, destroy, spawn or toggle something before it records
     * what it did, so without a readable checkpoint the job stops for the owner instead of repeating itself.
     */
    public enum RestartPolicy {
        REPEATABLE,
        NEEDS_PROGRESS
    }

    /**
     * Groups whose tasks can spend, destroy, place or spawn something. A restorable task in one of them must state
     * its policy at the registration; the other groups default to {@link RestartPolicy#REPEATABLE}.
     */
    private static final java.util.Set<ToolGroup> WORLD_CHANGING = java.util.Set.of(
            ToolGroup.GATHERING,
            ToolGroup.INVENTORY,
            ToolGroup.BUILDING,
            ToolGroup.STORAGE,
            ToolGroup.CRAFTING,
            ToolGroup.COOKING,
            ToolGroup.ENCHANT,
            ToolGroup.COMBAT,
            ToolGroup.SURVIVAL,
            ToolGroup.FARMING,
            ToolGroup.ANIMALS,
            ToolGroup.OBTAIN,
            ToolGroup.TRADING,
            ToolGroup.BLUEPRINT,
            ToolGroup.STRUCTURE,
            ToolGroup.INTERACTION,
            ToolGroup.FIRE,
            ToolGroup.CONTROL);

    public TaskToolDefinition(
            String name,
            String description,
            JsonObject schema,
            Factory factory,
            boolean plannable,
            QueueTraits queueTraits,
            ToolMeta catalogMeta) {
        this(
                name,
                description,
                schema,
                factory,
                null,
                plannable,
                AccessLevel.TRUSTED,
                queueTraits,
                true,
                true,
                catalogMeta,
                null,
                null,
                null,
                null);
    }

    public TaskToolDefinition(
            String name,
            String description,
            JsonObject schema,
            Factory factory,
            boolean plannable,
            ToolMeta catalogMeta) {
        this(name, description, schema, factory, plannable, QueueTraits.DEFAULT, catalogMeta);
    }

    public TaskToolDefinition {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("task tool name is required");
        if (description == null || description.isBlank())
            throw new IllegalArgumentException("task tool description is required");
        Objects.requireNonNull(schema, "task tool schema");
        if (factory == null && callerFactory == null)
            throw new IllegalArgumentException("task tool requires a task factory");
        Objects.requireNonNull(minAccess, "task tool minimum access");
        Objects.requireNonNull(queueTraits, "task tool queue traits");
        Objects.requireNonNull(catalogMeta, "task tool catalog metadata");
        // Placement is a property of the group, so a new placing tool is covered the day the catalog gains it rather
        // than the day someone remembers to mark it.
        queueTraits = queueTraits.withGroup(catalogMeta.group());
        if (!name.equals(catalogMeta.name()))
            throw new IllegalArgumentException("task tool and catalog names must match: " + name);
        if (checkpointRestorer == null) {
            if (checkpointType != null && !checkpointType.isBlank())
                throw new IllegalArgumentException("checkpoint type requires a restorer: " + name);
            checkpointType = null;
        } else if (checkpointType == null || checkpointType.isBlank()) {
            throw new IllegalArgumentException("checkpoint restorer requires a stable type: " + name);
        }
        if (checkpointRestorer != null && !restorable)
            throw new IllegalArgumentException("a checkpoint restorer requires a restorable task: " + name);
        if (normalizer == null) normalizer = args -> args;
        // The record keeps an undeclared policy as null so the audit can tell a deliberate safe repeat from the
        // default. A restorable world-changing task with no declaration asks for the owner (see
        // effectiveRestartPolicy), so a new tool that forgets to state the rule fails safe instead of replaying an
        // effect, and FeatureToolRegistry refuses it at the registration.
    }

    /** Whether a task in this group can spend, break, place or spawn something before it records progress. */
    public boolean mayChangeWorld() {
        return WORLD_CHANGING.contains(catalogMeta.group());
    }

    /**
     * What a reload, a crash and a retry may do without a readable checkpoint. A declared policy wins; otherwise a
     * restorable world-changing task asks, and movement, body, query, search and place tasks repeat from their
     * arguments because they re-read the live world before every step.
     */
    public RestartPolicy effectiveRestartPolicy() {
        if (restartPolicy != null) return restartPolicy;
        return restorable && mayChangeWorld() ? RestartPolicy.NEEDS_PROGRESS : RestartPolicy.REPEATABLE;
    }

    /** The legacy shape without a contributed checkpoint; restorable tasks add one with {@link #withCheckpoint}. */
    public TaskToolDefinition(
            String name,
            String description,
            JsonObject schema,
            Factory factory,
            CallerFactory callerFactory,
            boolean plannable,
            AccessLevel minAccess,
            QueueTraits queueTraits,
            boolean restorable,
            boolean creativeSensitive,
            ToolMeta catalogMeta) {
        this(
                name,
                description,
                schema,
                factory,
                callerFactory,
                plannable,
                minAccess,
                queueTraits,
                restorable,
                creativeSensitive,
                catalogMeta,
                null,
                null,
                null,
                null);
    }

    /** The full definition before the restart policy existed; {@link #effectiveRestartPolicy()} derives it. */
    public TaskToolDefinition(
            String name,
            String description,
            JsonObject schema,
            Factory factory,
            CallerFactory callerFactory,
            boolean plannable,
            AccessLevel minAccess,
            QueueTraits queueTraits,
            boolean restorable,
            boolean creativeSensitive,
            ToolMeta catalogMeta,
            String checkpointType,
            CheckpointRestorer checkpointRestorer,
            UnaryOperator<JsonObject> normalizer) {
        this(
                name,
                description,
                schema,
                factory,
                callerFactory,
                plannable,
                minAccess,
                queueTraits,
                restorable,
                creativeSensitive,
                catalogMeta,
                checkpointType,
                checkpointRestorer,
                normalizer,
                null);
    }

    /** Adds or replaces the contributed checkpoint decoder for this task. */
    public TaskToolDefinition withCheckpoint(String type, CheckpointRestorer restorer) {
        return new TaskToolDefinition(
                name,
                description,
                schema,
                factory,
                callerFactory,
                plannable,
                minAccess,
                queueTraits,
                restorable,
                creativeSensitive,
                catalogMeta,
                type,
                restorer,
                normalizer,
                // Whether a checkpoint exists says nothing about what repeating the request may do, so the policy
                // stays exactly as the registration declared it. A world-changing task without a declaration is
                // refused by FeatureToolRegistry instead of inheriting a guess.
                restartPolicy);
    }

    /** Declares what a reload, a crash and a retry may do when no progress was recorded. */
    public TaskToolDefinition withRestartPolicy(RestartPolicy policy) {
        Objects.requireNonNull(policy, "restart policy");
        return new TaskToolDefinition(
                name,
                description,
                schema,
                factory,
                callerFactory,
                plannable,
                minAccess,
                queueTraits,
                restorable,
                creativeSensitive,
                catalogMeta,
                checkpointType,
                checkpointRestorer,
                normalizer,
                policy);
    }

    /**
     * Declares the documented argument aliases this tool accepts. The runtime applies the mapping before validation,
     * so an alias must produce the canonical schema shape rather than bypassing it.
     */
    public TaskToolDefinition withNormalizer(UnaryOperator<JsonObject> mapper) {
        return new TaskToolDefinition(
                name,
                description,
                schema,
                factory,
                callerFactory,
                plannable,
                minAccess,
                queueTraits,
                restorable,
                creativeSensitive,
                catalogMeta,
                checkpointType,
                checkpointRestorer,
                mapper,
                restartPolicy);
    }

    public TaskToolDefinition asCreativeSafe() {
        return new TaskToolDefinition(
                name,
                description,
                schema,
                factory,
                callerFactory,
                plannable,
                minAccess,
                queueTraits,
                restorable,
                false,
                catalogMeta,
                checkpointType,
                checkpointRestorer,
                normalizer,
                restartPolicy);
    }

    @FunctionalInterface
    public interface Factory {
        Task create(CompanionEntity companion, JsonObject args);
    }

    @FunctionalInterface
    public interface CallerFactory {
        Task create(CompanionEntity companion, Caller caller, JsonObject args);
    }

    /**
     * How one task behaves in the queue. {@code mergeableCountArg} names the argument the optimizer may combine;
     * {@code mergeLimit} is the largest combined value the tool's own admission accepts, so a merge never produces
     * arguments the task would refuse; {@code builds} marks a tool that raises, places or clears construction, which
     * {@code autonomy.allowBuilding} withholds from free time.
     */
    public record QueueTraits(
            boolean interrupts,
            String mergeableCountArg,
            int mergeLimit,
            boolean requiresTradingScope,
            boolean builds) {
        public static final QueueTraits DEFAULT = new QueueTraits(false, null, 64, false, false);

        public QueueTraits(boolean interrupts, String mergeableCountArg, int mergeLimit, boolean requiresTradingScope) {
            this(interrupts, mergeableCountArg, mergeLimit, requiresTradingScope, false);
        }

        public QueueTraits(boolean interrupts, String mergeableCountArg, boolean requiresTradingScope) {
            this(interrupts, mergeableCountArg, 64, requiresTradingScope, false);
        }

        public QueueTraits(boolean interrupts, String mergeableCountArg) {
            this(interrupts, mergeableCountArg, 64, false, false);
        }

        public QueueTraits(boolean interrupts, String mergeableCountArg, int mergeLimit) {
            this(interrupts, mergeableCountArg, mergeLimit, false, false);
        }

        /** The same traits marked as building, for a task the catalog cannot classify from its group. */
        public QueueTraits building() {
            return builds
                    ? this
                    : new QueueTraits(interrupts, mergeableCountArg, mergeLimit, requiresTradingScope, true);
        }

        /**
         * The traits with the building flag the definition's own registration implies. A tool in the building, blueprint
         * or structure family builds, and a tool registered as building elsewhere keeps that flag, so the result is the
         * union of the two and a new placing tool is covered the day its family exists.
         */
        QueueTraits withGroup(ToolGroup group) {
            boolean places =
                    group == ToolGroup.BUILDING || group == ToolGroup.BLUEPRINT || group == ToolGroup.STRUCTURE;
            boolean marked = builds || places;
            return marked == builds
                    ? this
                    : new QueueTraits(interrupts, mergeableCountArg, mergeLimit, requiresTradingScope, marked);
        }
    }
}
