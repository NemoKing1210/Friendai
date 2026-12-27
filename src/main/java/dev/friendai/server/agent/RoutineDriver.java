package dev.friendai.server.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.friendai.FriendaiMod;
import dev.friendai.agent.autonomy.ShiftPolicy;
import dev.friendai.agent.routine.Routine;
import dev.friendai.agent.routine.Routine.IntervalTrigger;
import dev.friendai.agent.routine.Routine.Outcome;
import dev.friendai.agent.routine.Routine.Phase;
import dev.friendai.agent.routine.Routine.PhaseTrigger;
import dev.friendai.agent.routine.Routine.Step;
import dev.friendai.agent.routine.Routine.Trigger;
import dev.friendai.agent.routine.RoutineRepository;
import dev.friendai.agent.routine.RoutineSchedule;
import dev.friendai.agent.routine.RoutineText;
import dev.friendai.agent.turn.AgentSettings;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.queue.PlanArchive;
import dev.friendai.execution.queue.PlanRecord;
import dev.friendai.execution.queue.PlanStatus;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.QueueParser;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.execution.tools.QueueTools;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.server.MinecraftServer;

/**
 * Runs owner-defined routines on the server thread, once per agent tick.
 *
 * <p>A routine is not a second scheduler: a due occurrence becomes one ordinary {@link QueueTools#addPlan} call with
 * the owner's caller, and the routine only watches that plan's terminal state. Owner work always wins; a non-safety
 * free-time shift is stopped at its safe boundary so the routine can run; a safety reflex is left alone. Every
 * decision is bounded and uses game ticks, never wall time.
 */
public final class RoutineDriver {
    private static final Pattern PLAN_ID = Pattern.compile("plan #(\\d+)");
    private static final int ROUTINE_PRIORITY = -5;

    private final MinecraftServer server;
    private final CompanionSessions brains;
    private final Supplier<ServerConfig> config;
    private final RoutineRepository routines;
    private final Map<String, TaskToolDefinition> planTools;
    /** One paused line per owner per disabled episode, so the owner is told once rather than every second. */
    private final Set<UUID> pausedSaid = new HashSet<>();
    /**
     * Plan ids whose routine was cancelled while its owning body was unloaded. A bounded tombstone: the plan is
     * cancelled the moment that body loads again, so a routine the owner cancelled never runs after a reload with no
     * routine link left to explain it.
     */
    private final Map<Long, UUID> pendingCancels = new LinkedHashMap<>();

    private static final int MAX_PENDING_CANCELS = 32;

    RoutineDriver(
            MinecraftServer server,
            CompanionSessions brains,
            Supplier<ServerConfig> config,
            RoutineRepository routines,
            Map<String, TaskToolDefinition> planTools) {
        this.server = server;
        this.brains = brains;
        this.config = config;
        this.routines = routines;
        this.planTools = planTools;
    }

    /** Routines are off on this server ({@code freeTime.enabled} or a passive {@code agent.initiative}). */
    public boolean disabled() {
        ServerConfig cfg = config.get();
        return !cfg.freeTime.enabled
                || AgentSettings.Initiative.parse(cfg.agent.initiative) == AgentSettings.Initiative.PASSIVE;
    }

    /** The first stored routine, kept for legacy single-routine readers. */
    public Optional<Routine> state(UUID owner) {
        return routines.state(owner);
    }

    /** Every routine this owner keeps, in stable insertion order. */
    public List<Routine> states(UUID owner) {
        return routines.all(owner);
    }

    /** The menu/tool line for the owner's routines, or empty when there are none. */
    public String status(UUID owner) {
        List<Routine> all = routines.all(owner);
        if (all.isEmpty()) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        for (Routine routine : all) {
            if (!text.isEmpty()) text.append('\n');
            text.append(RoutineText.describe(routine, gameTime()));
        }
        return text.toString();
    }

    private Optional<Routine> routine(UUID owner, String name) {
        return routines.all(owner).stream()
                .filter(routine -> routine.name().equalsIgnoreCase(name))
                .findFirst();
    }

    /** Replaces one routine by its stable name, keeping every other routine in its original order. */
    private void saveRoutine(UUID owner, Routine updated) {
        List<Routine> all = new ArrayList<>(routines.all(owner));
        boolean replaced = false;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).name().equalsIgnoreCase(updated.name())) {
                all.set(i, updated);
                replaced = true;
                break;
            }
        }
        if (!replaced) all.add(updated);
        routines.saveAll(owner, all);
    }

    /** The one-second driver pass, before free time so a routine's jobs are visible to the free-time policy. */
    public void tick() {
        long now = gameTime();
        long dayTime = dayTime();
        java.util.LinkedHashSet<UUID> owners = new java.util.LinkedHashSet<>();
        for (CompanionEntity companion : CompanionManager.get(server).all()) {
            UUID owner = companion.ownerUuid();
            if (owner != null) owners.add(owner);
        }
        for (UUID owner : owners) {
            tick(owner, now, dayTime);
        }
    }

    /**
     * The same pass for one owner. A routine's due moment is read from the server clocks, which are shared by every
     * owner, so a check about one routine must not be accompanied by another owner's dispatch or skip.
     */
    public void tick(UUID owner) {
        tick(owner, gameTime(), dayTime());
    }

    private void tick(UUID owner, long now, long dayTime) {
        applyPendingCancels(owner);
        List<Routine> stored = routines.all(owner);
        if (stored.isEmpty()) {
            pausedSaid.remove(owner);
            return;
        }
        for (Routine routine : stored) {
            CompanionEntity companion = evaluationBody(owner, routine);
            if (companion == null) {
                continue;
            }
            try {
                evaluate(owner, companion, routine, now, dayTime);
            } catch (RuntimeException failure) {
                FriendaiMod.LOGGER.warn("Routine failed for {}", owner, failure);
            }
        }
    }

    /**
     * The body this routine belongs to: its running worker when scoped, otherwise the primary for a new occurrence.
     * A legacy RUNNING record without a worker adopts the unique body whose queue or archives hold its verified
     * occurrence, never a sibling chosen by a bare local plan number.
     */
    private CompanionEntity evaluationBody(UUID owner, Routine routine) {
        CompanionManager manager = CompanionManager.get(server);
        if (routine.companion() != null) {
            CompanionEntity scoped = manager.findById(routine.companion())
                    .filter(body -> owner.equals(body.ownerUuid()))
                    .orElse(null);
            if (scoped != null) return scoped;
            if (routine.lastOutcome() == Outcome.RUNNING) return null;
            return manager.find(owner).orElse(null);
        }
        if (routine.lastOutcome() == Outcome.RUNNING) {
            List<CompanionEntity> holders = manager.loadedForOwner(owner).stream()
                    .filter(body -> holdsOccurrence(body, routine, true))
                    .limit(2)
                    .toList();
            if (holders.size() == 1) return holders.getFirst();
            return manager.find(owner).orElse(null);
        }
        return manager.find(owner).orElse(null);
    }

    private static boolean holdsOccurrence(CompanionEntity body, Routine routine, boolean alreadyRunning) {
        var queue = body.executionCoordinator().queue();
        for (PlanRecord plan : queue.plans()) {
            if (matchesOccurrence(plan.goal(), routine, alreadyRunning)) return true;
        }
        for (PlanArchive archive : queue.archives()) {
            if (matchesOccurrence(archive.goal(), routine, alreadyRunning)) return true;
        }
        return false;
    }

    private void evaluate(UUID owner, CompanionEntity companion, Routine selected, long now, long dayTime) {
        Routine routine = routine(owner, selected.name()).orElse(null);
        if (routine == null) {
            return;
        }
        if (routine.lastOutcome() == Outcome.RUNNING) {
            finishIfTerminal(owner, companion, routine);
            return;
        }
        routine = routine(owner, selected.name()).orElse(null);
        if (routine == null || !routine.enabled()) {
            return;
        }
        if (routine.exhausted()) {
            saveRoutine(owner, routine.withEnabled(false).withOutcome(Outcome.EXHAUSTED, "finished the planned runs"));
            report(
                    owner,
                    companion,
                    BrainEvent.AutonomyNotice.Kind.ROUTINE_EXHAUSTED,
                    routine.name(),
                    "",
                    "routine \"" + routine.name() + "\" finished its planned runs");
            return;
        }
        if (disabled()) {
            if (pausedSaid.add(owner)) {
                report(
                        owner,
                        companion,
                        BrainEvent.AutonomyNotice.Kind.ROUTINE_PAUSED,
                        routine.name(),
                        "",
                        "routine \"" + routine.name()
                                + "\" is paused because free time is off or initiative is passive");
            }
            return;
        }
        pausedSaid.remove(owner);
        // The owner paused the companion: nothing new may be admitted, routine or not.
        if (companion.executionCoordinator().manualPause()) {
            return;
        }
        // The owner stopped the work: a due occurrence waits for a new order, like any other automatic work.
        if (companion.executionCoordinator().stoppedByOrder()) {
            return;
        }
        // Settle a missed phase window before checking due(): a day jump makes phaseDue false, yet the stored
        // occurrence must still advance so later occurrences are not stranded.
        if (missed(routine, now, dayTime)) {
            saveRoutine(
                    owner, routine.skipped(next(routine, now, dayTime), "missed its window while the server was off"));
            return;
        }
        if (!due(routine, now, dayTime)) {
            return;
        }
        if (adoptOrFinishExisting(owner, companion, routine, now, false)) {
            return;
        }
        var freeTime = brains.freeTime();
        if (freeTime.state(owner).on()) {
            var shift = freeTime.state(owner).shiftFor(companion.companionId().orElse(null));
            if (shift != null) {
                if (ShiftPolicy.cancelsRunningShift(shift.need())) {
                    // A safety reflex on the same worker is never stopped by a routine.
                    return;
                }
                // Only this worker's non-safety shift yields; sibling shifts and safety work continue.
                if (freeTime.yieldForRoutine(companion, "a routine is due")) {
                    return;
                }
                return;
            }
        }
        if (companion.executionCoordinator().readyWorkAhead()) {
            return;
        }
        dispatch(owner, companion, routine, now);
    }

    /**
     * Looks for the occurrence this routine already enqueued. A matching live plan is adopted; a matching archived
     * plan is recorded as finished; neither is re-enqueued. This is the crash recovery path, so a lost routine write
     * cannot duplicate completed work.
     */
    private boolean adoptOrFinishExisting(
            UUID owner, CompanionEntity companion, Routine routine, long now, boolean alreadyRunning) {
        for (PlanRecord plan : companion.executionCoordinator().queue().plans()) {
            if (!matchesOccurrence(plan.goal(), routine, alreadyRunning)) {
                continue;
            }
            PlanStatus status = companion.executionCoordinator().queue().planStatus(plan.id());
            CompanionId worker = companion.companionId().orElse(null);
            if (status == PlanStatus.ACTIVE || status == PlanStatus.NEEDS_DECISION) {
                saveRoutine(
                        owner,
                        alreadyRunning
                                ? routine.withPlan(plan.id())
                                : routine.started(now, next(routine, now, dayTime()), plan.id(), worker));
                return true;
            }
            // A settled occurrence found for a record that never dispatched it was not counted at dispatch: it
            // consumes the run and advances now, once, so a capped routine is never given an extra occurrence.
            finish(
                    owner,
                    companion,
                    alreadyRunning ? routine : routine.started(now, next(routine, now, dayTime()), plan.id(), worker),
                    status == PlanStatus.DONE,
                    "plan #" + plan.id() + " " + status);
            return true;
        }
        for (PlanArchive archive : companion.executionCoordinator().queue().archives()) {
            if (!matchesOccurrence(archive.goal(), routine, alreadyRunning)) {
                continue;
            }
            CompanionId worker = companion.companionId().orElse(null);
            // A recovered archived occurrence still consumes one run from the run cap, once.
            finish(
                    owner,
                    companion,
                    alreadyRunning
                            ? routine
                            : routine.started(now, next(routine, now, dayTime()), archive.id(), worker),
                    archive.success(),
                    archive.summary());
            return true;
        }
        return false;
    }

    /**
     * A plan belongs to this occurrence only: the current due tick when the record is settled, or a tick that the
     * running occurrence actually started from when the record already says RUNNING. A plan from an earlier
     * occurrence is never adopted or reported again.
     */
    private static boolean matchesOccurrence(String goal, Routine routine, boolean alreadyRunning) {
        if (goal == null) {
            return false;
        }
        if (alreadyRunning && !routine.occurrenceGoal().isEmpty()) {
            return goal.equals(routine.occurrenceGoal());
        }
        if (routine.trigger() instanceof Routine.PhaseTrigger) {
            // A running occurrence queued its plan for the day before the record's own next due day.
            return goal.equals(
                    routine.phaseOccurrenceKey(alreadyRunning ? routine.dispatchedDay() : routine.nextDueDay()));
        }
        String prefix = "routine:" + routine.name() + "#";
        if (!goal.startsWith(prefix)) {
            return false;
        }
        long tick;
        try {
            tick = Long.parseLong(goal.substring(prefix.length()));
        } catch (NumberFormatException invalid) {
            return false;
        }
        if (!alreadyRunning) {
            return tick == routine.nextDueTick();
        }
        return tick <= routine.lastStartedTick()
                && routine.lastStartedTick() - tick < RoutineSchedule.period(routine.trigger());
    }

    private boolean finishIfTerminal(UUID owner, CompanionEntity companion, Routine routine) {
        long planId = routine.lastPlanId();
        if (planId <= 0) {
            // The occurrence was saved before enqueueing; adopt the plan with the stable routine goal if it exists.
            if (adoptOrFinishExisting(owner, companion, routine, gameTime(), true)) {
                return true;
            }
            interrupt(owner, companion, routine, "the plan was not recorded");
            return true;
        }
        var queue = companion.executionCoordinator().queue();
        Optional<PlanRecord> plan = queue.plan(planId);
        if (plan.isEmpty()) {
            Optional<PlanArchive> archive = queue.archives().stream()
                    .filter(a -> a.id() == planId && matchesOccurrence(a.goal(), routine, true))
                    .findFirst();
            if (archive.isPresent()) {
                finish(
                        owner,
                        companion,
                        routine,
                        archive.get().success(),
                        archive.get().summary());
            } else if (queue.archives().stream().anyMatch(a -> a.id() == planId)) {
                interrupt(owner, companion, routine, "the recorded plan is not this occurrence");
            } else {
                interrupt(owner, companion, routine, "the plan is gone");
            }
            return true;
        }
        if (!matchesOccurrence(plan.get().goal(), routine, true)) {
            if (adoptOrFinishExisting(owner, companion, routine, gameTime(), true)) {
                return true;
            }
            interrupt(owner, companion, routine, "the recorded plan is not this occurrence");
            return true;
        }
        PlanStatus status = queue.planStatus(planId);
        if (status == PlanStatus.ACTIVE || status == PlanStatus.NEEDS_DECISION) {
            return false;
        }
        finish(owner, companion, routine, status == PlanStatus.DONE, "plan #" + planId + " " + status);
        return true;
    }

    /** Whether this routine's occurrence is due now; a phase follows the day clock, an interval the game clock. */
    private static boolean due(Routine routine, long now, long dayTime) {
        return switch (routine.trigger()) {
            case Routine.PhaseTrigger phase -> RoutineSchedule.phaseDue(phase, dayTime, routine.nextDueDay());
            case Routine.IntervalTrigger ignored -> RoutineSchedule.due(now, routine.nextDueTick());
        };
    }

    private static boolean missed(Routine routine, long now, long dayTime) {
        return switch (routine.trigger()) {
            case Routine.PhaseTrigger phase -> RoutineSchedule.phaseMissed(phase, dayTime, routine.nextDueDay());
            case Routine.IntervalTrigger ignored ->
                RoutineSchedule.missed(routine.trigger(), now, routine.nextDueTick());
        };
    }

    /** The next occurrence after this one; neither a slept-through window nor a fixed 24k game-tick step. */
    private static RoutineSchedule.Next next(Routine routine, long now, long dayTime) {
        return switch (routine.trigger()) {
            case Routine.PhaseTrigger phase -> RoutineSchedule.afterPhase(phase, now, dayTime, routine.nextDueDay());
            case Routine.IntervalTrigger ignored ->
                new RoutineSchedule.Next(
                        RoutineSchedule.advance(routine.trigger(), now, Math.max(1, routine.nextDueTick())), 0);
        };
    }

    /**
     * The schedule a settled occurrence keeps: it already moved at dispatch, so settling never moves it again, and a
     * window the run overran is skipped rather than replayed.
     */
    private static RoutineSchedule.Next forward(Routine routine, long now, long dayTime) {
        return switch (routine.trigger()) {
            case Routine.PhaseTrigger phase -> RoutineSchedule.forwardPhase(phase, now, dayTime, routine.nextDueDay());
            case Routine.IntervalTrigger ignored ->
                new RoutineSchedule.Next(
                        RoutineSchedule.advance(routine.trigger(), now, Math.max(1, routine.nextDueTick())), 0);
        };
    }

    private void finish(UUID owner, CompanionEntity companion, Routine routine, boolean success, String summary) {
        boolean capped = routine.exhausted();
        Outcome outcome = capped && success ? Outcome.EXHAUSTED : success ? Outcome.SUCCEEDED : Outcome.FAILED;
        Routine finished = routine.finished(
                        outcome, Routine.cut(summary, Routine.MAX_SUMMARY), forward(routine, gameTime(), dayTime()))
                .withEnabled(!capped);
        if (success) {
            // A success resolves whatever the last failure was, so the next failure is news again.
            saveRoutine(owner, finished.withBlocker(""));
            if (capped) {
                report(
                        owner,
                        companion,
                        BrainEvent.AutonomyNotice.Kind.ROUTINE_EXHAUSTED,
                        routine.name(),
                        "",
                        "routine \"" + routine.name() + "\" finished its planned runs");
            } else if (routine.report()) {
                report(
                        owner,
                        companion,
                        BrainEvent.AutonomyNotice.Kind.ROUTINE_DONE,
                        routine.name(),
                        Routine.cut(summary, Routine.MAX_SUMMARY),
                        "routine \"" + routine.name() + "\" finished its run"
                                + (summary == null || summary.isBlank() ? "" : ": " + summary));
            }
            return;
        }
        boolean news = isNewBlocker(routine, summary);
        saveRoutine(owner, news ? finished.withBlocker(Routine.blockerKey(summary)) : finished);
        if (news) {
            String reason = Routine.cut(summary, Routine.MAX_SUMMARY);
            report(
                    owner,
                    companion,
                    BrainEvent.AutonomyNotice.Kind.ROUTINE_FAILED,
                    routine.name(),
                    reason,
                    "routine \"" + routine.name() + "\" failed"
                            + (reason.isBlank() ? " with no detail" : ": " + reason));
        }
    }

    /** Whether this failure's cause differs from the one the owner was last told about. */
    private static boolean isNewBlocker(Routine routine, String summary) {
        return !Routine.blockerKey(summary).equals(routine.lastBlocker());
    }

    /**
     * An occurrence that was recorded but whose plan cannot be found. It is a failure like any other, so the same
     * lost plan is not announced every time the driver looks.
     */
    private void interrupt(UUID owner, CompanionEntity companion, Routine routine, String reason) {
        Routine finished = routine.finished(
                Outcome.INTERRUPTED, Routine.cut(reason, Routine.MAX_SUMMARY), forward(routine, gameTime(), dayTime()));
        boolean news = isNewBlocker(routine, reason);
        saveRoutine(owner, news ? finished.withBlocker(Routine.blockerKey(reason)) : finished);
        if (news) {
            report(
                    owner,
                    companion,
                    BrainEvent.AutonomyNotice.Kind.ROUTINE_INTERRUPTED,
                    routine.name(),
                    Routine.cut(reason, Routine.MAX_SUMMARY),
                    "routine \"" + routine.name() + "\" was interrupted: " + Routine.cut(reason, Routine.MAX_SUMMARY));
        }
    }

    private void dispatch(UUID owner, CompanionEntity companion, Routine routine, long now) {
        RoutineSchedule.Next next = next(routine, now, dayTime());
        Routine running = routine.started(now, next, 0, companion.companionId().orElse(null));
        // Save the intent first: a crash after this line becomes INTERRUPTED, never a replay.
        saveRoutine(owner, running);
        ToolResult result = QueueTools.addPlan(
                brains,
                companion,
                FreeTimeDriver.ownerCaller(owner),
                planArgs(routine),
                planTools,
                false,
                FreeTimeDriver.DENIED,
                null,
                null,
                null,
                // A routine is the owner's own timetable, not new work given now: it never releases their stop.
                false);
        Matcher matcher = PLAN_ID.matcher(result.content());
        if (result.error() || !matcher.find()) {
            String reason = Routine.cut(result.content(), Routine.MAX_SUMMARY);
            Routine failed = running.finished(Outcome.FAILED, reason, next);
            boolean news = isNewBlocker(running, result.content());
            saveRoutine(owner, news ? failed.withBlocker(Routine.blockerKey(result.content())) : failed);
            if (news) {
                report(
                        owner,
                        companion,
                        BrainEvent.AutonomyNotice.Kind.ROUTINE_FAILED,
                        running.name(),
                        reason,
                        "routine \"" + running.name() + "\" failed: " + reason);
            }
            return;
        }
        saveRoutine(owner, running.withPlan(Long.parseLong(matcher.group(1))));
    }

    private static JsonObject planArgs(Routine routine) {
        JsonObject args = new JsonObject();
        args.addProperty("goal", routine.occurrenceKey());
        JsonArray steps = new JsonArray();
        for (Step step : routine.steps()) {
            JsonObject row = new JsonObject();
            row.addProperty("tool", step.tool());
            row.addProperty("args", step.args().toString());
            steps.add(row);
        }
        args.add("steps", steps);
        args.addProperty("priority", ROUTINE_PRIORITY);
        args.addProperty("on_failure", "stop_plan");
        args.addProperty("time_limit_min", 0);
        return args;
    }

    /** The body that admitted the running occurrence; legacy records use a unique verified holder, never a guess. */
    private CompanionEntity cancelWorker(UUID owner, CompanionEntity addressed, Routine routine) {
        CompanionManager manager = CompanionManager.get(server);
        if (routine.companion() != null) {
            return manager.findById(routine.companion())
                    .filter(body -> owner.equals(body.ownerUuid()))
                    .orElse(null);
        }
        if (routine.occurrenceGoal().isEmpty() && routine.lastPlanId() > 0) {
            List<CompanionEntity> holders = manager.loadedForOwner(owner).stream()
                    .filter(body -> {
                        var queue = body.executionCoordinator().queue();
                        long planId = routine.lastPlanId();
                        return queue.plan(planId).isPresent()
                                || queue.archives().stream().anyMatch(a -> a.id() == planId);
                    })
                    .limit(2)
                    .toList();
            return holders.size() == 1 ? holders.getFirst() : null;
        }
        return manager.loadedForOwner(owner).contains(addressed) ? addressed : null;
    }

    private void report(
            UUID owner,
            CompanionEntity companion,
            BrainEvent.AutonomyNotice.Kind kind,
            String routineName,
            String detail,
            String awayFact) {
        if (companion.ownerUuid() == null || !owner.equals(companion.ownerUuid())) {
            return;
        }
        brains.freeTime().notice(owner, companion, new BrainEvent.AutonomyNotice(kind, routineName, detail), awayFact);
    }

    /** Sets or replaces the owner's one routine from the normalized `set_routine` arguments. */
    public ToolResult set(CompanionEntity companion, Caller caller, JsonObject args) {
        UUID owner = companion.ownerUuid();
        if (owner == null) {
            return ToolResult.error("this companion has no owner");
        }
        String name = string(args, "name");
        List<Routine> existing = routines.all(owner);
        Optional<Routine> sameName = existing.stream()
                .filter(routine -> routine.name().equalsIgnoreCase(name.strip()))
                .findFirst();
        if (sameName.isPresent() && sameName.get().lastOutcome() == Outcome.RUNNING) {
            return ToolResult.error("a routine is running; cancel it first");
        }
        if (sameName.isEmpty() && existing.size() >= Routine.MAX_ROUTINES) {
            return ToolResult.error("at most " + Routine.MAX_ROUTINES + " routines are kept; cancel one first");
        }
        boolean hasPhase = args.has("phase") && !args.get("phase").isJsonNull();
        boolean hasInterval =
                args.has("interval_min") && !args.get("interval_min").isJsonNull();
        if (hasPhase == hasInterval) {
            return ToolResult.error("give exactly one of phase or interval_min");
        }
        Trigger trigger;
        try {
            trigger = hasPhase
                    ? new PhaseTrigger(
                            Phase.valueOf(string(args, "phase").strip().toUpperCase(java.util.Locale.ROOT)))
                    : new IntervalTrigger(args.get("interval_min").getAsInt());
        } catch (RuntimeException invalid) {
            return ToolResult.error("invalid phase or interval");
        }
        JsonArray input =
                args.has("steps") && args.get("steps").isJsonArray() ? args.getAsJsonArray("steps") : new JsonArray();
        Map<String, TaskToolDefinition> allowed = new LinkedHashMap<>();
        planTools.forEach((tool, definition) -> {
            if (!FreeTimeDriver.DENIED.contains(tool)
                    && (caller == null || caller.access().allows(definition.minAccess()))) {
                allowed.put(tool, definition);
            }
        });
        Map<String, JsonObject> schemas = new LinkedHashMap<>();
        Map<String, UnaryOperator<JsonObject>> normalizers = new LinkedHashMap<>();
        allowed.forEach((tool, definition) -> {
            schemas.put(tool, definition.schema());
            normalizers.put(tool, definition.normalizer());
        });
        var parsed = QueueParser.parseFlatActions(
                input,
                schemas,
                normalizers,
                allowed.keySet(),
                Routine.MAX_STEPS,
                Routine.MAX_ARGS_CHARS,
                Routine.MAX_STEPS_JSON_CHARS);
        if (!parsed.ok()) {
            return ToolResult.error("Invalid routine: " + String.join("; ", parsed.errors()));
        }
        List<Step> steps = new ArrayList<>();
        for (QueuedStep step : parsed.steps()) {
            steps.add(new Step(step.tool(), step.args()));
        }
        int maxRuns = args.has("max_runs") && !args.get("max_runs").isJsonNull()
                ? args.get("max_runs").getAsInt()
                : 0;
        boolean report = args.has("report")
                && !args.get("report").isJsonNull()
                && args.get("report").getAsBoolean();
        Routine routine;
        try {
            routine = Routine.create(name, trigger, steps, maxRuns, gameTime(), dayTime(), report);
            if (args.has("enabled") && !args.get("enabled").isJsonNull()) {
                routine = routine.withEnabled(args.get("enabled").getAsBoolean());
            }
        } catch (IllegalArgumentException invalid) {
            return ToolResult.error("Invalid routine: " + invalid.getMessage());
        }
        List<Routine> next = new ArrayList<>();
        boolean replaced = false;
        for (Routine old : existing) {
            if (old.name().equalsIgnoreCase(routine.name())) {
                next.add(routine);
                replaced = true;
            } else {
                next.add(old);
            }
        }
        if (!replaced) next.add(routine);
        try {
            routines.saveAll(owner, next);
        } catch (dev.friendai.foundation.persistence.UnsupportedStoreVersionException unreadable) {
            return ToolResult.error("the routine file is from a newer version and stays read-only");
        }
        return ToolResult.ok("routine " + routine.name() + " set: " + RoutineText.describe(routine, gameTime()));
    }

    public ToolResult list(CompanionEntity companion) {
        UUID owner = companion.ownerUuid();
        if (owner == null) {
            return ToolResult.error("this companion has no owner");
        }
        List<Routine> all = routines.all(owner);
        if (all.isEmpty()) {
            return ToolResult.ok("no routine");
        }
        StringBuilder text = new StringBuilder();
        for (Routine routine : all) {
            if (!text.isEmpty()) text.append('\n');
            text.append(RoutineText.describe(routine, gameTime()));
        }
        return ToolResult.ok(text.toString());
    }

    /**
     * Cancels any plan a tombstone still names once its owner's bodies are loaded. Runs once per routine tick, before
     * the due evaluation, so a deferred cancellation lands before the same routine could be considered again.
     */
    private void applyPendingCancels(UUID owner) {
        if (pendingCancels.isEmpty()) return;
        var manager = CompanionManager.get(server);
        var iterator = pendingCancels.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (!entry.getValue().equals(owner)) continue;
            long planId = entry.getKey();
            for (CompanionEntity body : manager.loadedForOwner(owner)) {
                var queue = body.executionCoordinator().queue();
                if (queue.plan(planId).isPresent()) {
                    body.executionCoordinator().cancelPlan(planId, "routine cancelled");
                    iterator.remove();
                    break;
                }
                if (queue.archives().stream().anyMatch(a -> a.id() == planId)) {
                    iterator.remove();
                    break;
                }
            }
        }
    }

    public ToolResult cancel(CompanionEntity companion, Caller caller, JsonObject args) {
        UUID owner = companion.ownerUuid();
        if (owner == null) {
            return ToolResult.error("this companion has no owner");
        }
        List<Routine> all = routines.all(owner);
        if (all.isEmpty()) {
            return ToolResult.ok("no routine to cancel");
        }
        String name = string(args, "name");
        Routine routine;
        if (name.isBlank()) {
            if (all.size() > 1) {
                return ToolResult.error("name the routine to cancel");
            }
            routine = all.getFirst();
        } else {
            routine = all.stream()
                    .filter(candidate -> candidate.name().equalsIgnoreCase(name))
                    .findFirst()
                    .orElse(null);
            if (routine == null) {
                return ToolResult.error(
                        all.size() == 1
                                ? "the routine is named " + all.getFirst().name()
                                : "no routine is named " + name);
            }
        }
        if (routine.lastPlanId() > 0) {
            CompanionEntity worker = cancelWorker(owner, companion, routine);
            long planId = routine.lastPlanId();
            if (worker != null) {
                var queue = worker.executionCoordinator().queue();
                boolean matches = queue.plan(planId)
                        .map(plan -> matchesOccurrence(plan.goal(), routine, true))
                        .orElseGet(() -> queue.archives().stream()
                                .anyMatch(archive ->
                                        archive.id() == planId && matchesOccurrence(archive.goal(), routine, true)));
                if (matches) {
                    worker.executionCoordinator().cancelPlan(planId, "routine cancelled");
                }
            } else {
                // The owning body is not loaded: keep a bounded tombstone so the plan is cancelled when it returns
                // instead of running with the routine record already cleared.
                if (pendingCancels.size() >= MAX_PENDING_CANCELS) {
                    var oldest = pendingCancels.keySet().iterator();
                    if (oldest.hasNext()) {
                        oldest.next();
                        oldest.remove();
                    }
                }
                pendingCancels.put(planId, owner);
            }
        }
        List<Routine> remaining = new ArrayList<>(all);
        remaining.removeIf(candidate -> candidate.name().equalsIgnoreCase(routine.name()));
        try {
            if (remaining.isEmpty()) routines.clear(owner);
            else routines.saveAll(owner, remaining);
        } catch (dev.friendai.foundation.persistence.UnsupportedStoreVersionException unreadable) {
            return ToolResult.error("the routine file is from a newer version and stays read-only");
        }
        if (remaining.isEmpty()) pausedSaid.remove(owner);
        return ToolResult.ok("routine " + routine.name() + " cancelled");
    }

    private static String string(JsonObject root, String key) {
        return root.has(key) && !root.get(key).isJsonNull() ? root.get(key).getAsString() : "";
    }

    private long gameTime() {
        return server.overworld().getGameTime();
    }

    private long dayTime() {
        return server.overworld().getDefaultClockTime();
    }
}
