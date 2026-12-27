package dev.friendai.server.agent;

import dev.friendai.FriendaiMod;
import dev.friendai.agent.autonomy.AutonomyFacts;
import dev.friendai.agent.autonomy.Executor;
import dev.friendai.agent.autonomy.FreeTime;
import dev.friendai.agent.autonomy.FreeTimeService;
import dev.friendai.agent.autonomy.FreeTimeSettings;
import dev.friendai.agent.autonomy.Need;
import dev.friendai.agent.autonomy.NeedKind;
import dev.friendai.agent.autonomy.NeedsAssessor;
import dev.friendai.agent.autonomy.ReflexPlans;
import dev.friendai.agent.autonomy.Shift;
import dev.friendai.agent.autonomy.ShiftBudget;
import dev.friendai.agent.autonomy.ShiftPolicy;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalBoard;
import dev.friendai.agent.goal.GoalRevision;
import dev.friendai.agent.goal.GoalService;
import dev.friendai.agent.goal.GoalStatus;
import dev.friendai.agent.plan.PlanAuthority;
import dev.friendai.agent.plan.PlanFailure;
import dev.friendai.agent.plan.PlanProposal;
import dev.friendai.agent.plan.PlanSubject;
import dev.friendai.agent.plan.PlannerException;
import dev.friendai.agent.plan.PlannerInput;
import dev.friendai.agent.route.PlannerMode;
import dev.friendai.agent.tick.LookaheadPolicy;
import dev.friendai.agent.turn.AgentSettings.Initiative;
import dev.friendai.agent.turn.PlannerAttempt;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.PlanInterpreter;
import dev.friendai.execution.queue.PlanRecord;
import dev.friendai.execution.queue.PlanStatus;
import dev.friendai.execution.queue.QueueEpoch;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import dev.friendai.task.queue.CompanionGuardFacts;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.server.MinecraftServer;

/**
 * Prepares the next piece of companion work while the current plan runs its tail. The decision is pure
 * {@link LookaheadPolicy}; this adapter owns the in-memory prepared entries, one in-flight planner request per owner,
 * and the server-thread admission at the plan or free-time boundary. Nothing is persisted: a reload loses the entries
 * and falls back to the ordinary nudge or director path.
 */
final class LookaheadDriver {
    private static final Pattern PLAN_ID = Pattern.compile("plan #(\\d+)");

    private record BodyKey(UUID owner, CompanionId companion) {}

    private record ActiveRequest(
            UUID owner,
            CompanionId companion,
            ShiftPlanRequester.Request request,
            LookaheadPolicy.GoalStage subject,
            String queueEpoch,
            long startedNanos) {}

    private record PreparedPlan(
            LookaheadPolicy.GoalStage subject,
            Goal goalSnapshot,
            PlanProposal proposal,
            Caller actor,
            String queueEpoch,
            long startedNanos,
            long readyNanos) {}

    private record PreparedTemplate(
            LookaheadPolicy.ShiftNext subject,
            NeedKind need,
            Executor executor,
            long planId,
            String queueEpoch,
            long preparedAtMillis) {}

    private record Option(NeedKind need, Executor executor) {}

    private final MinecraftServer server;
    private final CompanionSessions brains;
    private final Supplier<ServerConfig> config;
    private final GoalService goals;
    private final FreeTimeService freeTimeService;
    private final FreeTimeDriver freeTime;
    private final Map<String, TaskToolDefinition> planTools;
    private final Map<String, TaskToolDefinition> taskTools;

    private final Map<UUID, ActiveRequest> requests = new HashMap<>();
    private final Map<BodyKey, PreparedPlan> preparedPlans = new HashMap<>();
    private final Map<BodyKey, PreparedTemplate> preparedTemplates = new HashMap<>();
    /** Bounded cooldown for an unchanged failed speculative goal request, keyed by goal and evidence revision. */
    private final Map<String, Long> failedGoalUntilNanos = new HashMap<>();

    private static final long FAILED_GOAL_BACKOFF_NANOS = 30_000_000_000L;

    LookaheadDriver(
            MinecraftServer server,
            CompanionSessions brains,
            Supplier<ServerConfig> config,
            GoalService goals,
            FreeTimeService freeTimeService,
            FreeTimeDriver freeTime,
            Map<String, TaskToolDefinition> planTools,
            Map<String, TaskToolDefinition> taskTools) {
        this.server = server;
        this.brains = brains;
        this.config = config;
        this.goals = goals;
        this.freeTimeService = freeTimeService;
        this.freeTime = freeTime;
        this.planTools = planTools;
        this.taskTools = taskTools;
    }

    /** Drops prepared work and cancels any lookahead request for this owner. */
    void invalidate(UUID owner) {
        if (owner == null) return;
        ActiveRequest active = requests.remove(owner);
        if (active != null) active.request().cancel();
        preparedPlans.keySet().removeIf(key -> key.owner().equals(owner));
        preparedTemplates.keySet().removeIf(key -> key.owner().equals(owner));
    }

    /** Drops prepared work and cancels the lookahead request only when it belongs to this body. */
    void invalidate(UUID owner, CompanionId companion) {
        if (owner == null) return;
        ActiveRequest active = requests.get(owner);
        if (active != null && Objects.equals(active.companion(), companion)) {
            requests.remove(owner);
            active.request().cancel();
        }
        BodyKey key = new BodyKey(owner, companion);
        preparedPlans.remove(key);
        preparedTemplates.remove(key);
    }

    /** Cancels every in-flight lookahead request and clears the in-memory entries. */
    void close() {
        for (ActiveRequest active : requests.values()) {
            active.request().cancel();
        }
        requests.clear();
        preparedPlans.clear();
        preparedTemplates.clear();
        failedGoalUntilNanos.clear();
    }

    /** Once-per-second check for every loaded companion; bounded work and never runs for a removed body. */
    void tick(long wallNow) {
        ServerConfig cfg = config.get();
        if (cfg == null) return;
        for (CompanionEntity companion : CompanionManager.get(server).all()) {
            tickCompanion(wallNow, companion);
        }
    }

    /** One companion's slice of the lookahead pass, so the idle pass can spread companions across ticks. */
    void tickCompanion(long wallNow, CompanionEntity companion) {
        ServerConfig cfg = config.get();
        if (cfg == null || companion == null || companion.isRemoved() || !companion.isAlive()) return;
        UUID owner = companion.ownerUuid();
        if (owner == null) return;
        try {
            check(owner, companion, wallNow, cfg);
        } catch (RuntimeException failure) {
            FriendaiMod.LOGGER.warn("Lookahead check failed for {}", owner, failure);
        }
    }

    /** Whether this body has a background lookahead planning request in flight. */
    boolean planningInFlight(UUID owner, CompanionId companion) {
        ActiveRequest active = requests.get(owner);
        return active != null && companion != null && companion.equals(active.companion());
    }

    private void check(UUID owner, CompanionEntity companion, long wallNow, ServerConfig cfg) {
        CompanionSession session = brains.sessionFor(companion).orElse(null);
        var runner = companion.executionCoordinator();
        var queue = runner.queue();
        GoalBoard board = goals.board(owner);
        CompanionId body = companion.companionId().orElse(null);
        LookaheadPolicy.Gate gate = gate(owner, companion, session, cfg);
        validatePrepared(owner, companion, body, board, queue, gate, wallNow);
        if (!gate.allowsWork()) return;

        boolean plannerEnabled = PlannerMode.parse(cfg.agent.plannerMode) != PlannerMode.OFF;
        LookaheadPolicy.GoalCandidate goalCandidate = null;
        Goal primary = board.primary().orElse(null);
        if (plannerEnabled
                && primary != null
                && primary.status() == GoalStatus.ACTIVE
                && primary.planId() > 0
                && CompanionSessions.goalMatchesPlan(owner, primary, primary.planId(), companion)) {
            PlanRecord plan = queue.plan(primary.planId()).orElse(null);
            if (plan != null && queue.planStatus(primary.planId()) == PlanStatus.ACTIVE) {
                CompanionGuardFacts facts = new CompanionGuardFacts(companion);
                facts.scopeCommittedTo(primary.id());
                facts.refresh();
                List<String> unmet = board.unmet(primary.id(), facts).stream()
                        .map(dev.friendai.agent.goal.Criterion::text)
                        .toList();
                int remaining = remainingSteps(companion, plan);
                goalCandidate =
                        new LookaheadPolicy.GoalCandidate(primary.id(), primary.planId(), remaining, true, unmet, true);
            }
        }

        LookaheadPolicy.ShiftCandidate shiftCandidate =
                shiftCandidate(owner, companion, body, session, gate, board, queue, wallNow, cfg);

        boolean outstandingTeam = ServerRuntimeRegistry.find(server)
                .map(runtime -> runtime.coordination().hasOutstandingTeamWave(owner))
                .orElse(false);
        LookaheadPolicy.Facts facts = new LookaheadPolicy.Facts(
                gate, goalCandidate, shiftCandidate, new LookaheadPolicy.TeamCandidate(outstandingTeam, true));
        LookaheadPolicy.Subject decision = LookaheadPolicy.decide(facts);
        if (decision instanceof LookaheadPolicy.GoalStage stage) {
            if (!preparedPlans.containsKey(new BodyKey(owner, body)) && !requests.containsKey(owner)) {
                requestGoalStage(owner, companion, stage, board, queue, session, wallNow);
            }
        } else if (decision instanceof LookaheadPolicy.ShiftNext next) {
            prepareTemplate(owner, companion, body, next, queue, wallNow);
        } else if (decision instanceof LookaheadPolicy.TeamWave) {
            ServerRuntimeRegistry.find(server)
                    .ifPresent(runtime -> runtime.coordination().pumpTeamWave(owner));
        }
    }

    private LookaheadPolicy.Gate gate(
            UUID owner, CompanionEntity companion, CompanionSession session, ServerConfig cfg) {
        var runner = companion.executionCoordinator();
        boolean online = companion.owner().isPresent();
        boolean pausedOrStopped = runner.automaticWorkBlocked() || runner.stoppedByOrder();
        boolean combatOrAsleep = companion.isSleeping()
                || companion.getTarget() != null
                || companion.combatController().state()
                        != dev.friendai.features.combat.minecraft.CombatController.State.IDLE;
        boolean ownerTurnPending = session != null && (session.isThinking() || session.hasPendingWork());
        boolean planning = requests.containsKey(owner) || freeTime.planningInFlight(owner);
        return new LookaheadPolicy.Gate(
                Initiative.parse(cfg.agent.initiative),
                online,
                cfg.freeTime.toSettings().whileOffline(),
                pausedOrStopped,
                runner.suspended(),
                combatOrAsleep,
                ownerTurnPending,
                planning);
    }

    private LookaheadPolicy.ShiftCandidate shiftCandidate(
            UUID owner,
            CompanionEntity companion,
            CompanionId body,
            CompanionSession session,
            LookaheadPolicy.Gate gate,
            GoalBoard board,
            JobQueue queue,
            long wallNow,
            ServerConfig cfg) {
        if (!cfg.freeTime.enabled) return null;
        FreeTime state = freeTimeService.state(owner);
        boolean running = state.on() && state.shiftFor(body) != null;
        Shift shift = running ? state.shiftFor(body) : null;
        long shiftPlanId = 0L;
        boolean planLive = false;
        int remaining = -1;
        if (running && shift.planId() > 0) {
            PlanRecord plan = queue.plan(shift.planId()).orElse(null);
            if (plan != null && queue.planStatus(shift.planId()) == PlanStatus.ACTIVE) {
                planLive = true;
                shiftPlanId = shift.planId();
                remaining = remainingSteps(companion, plan);
            }
        }
        boolean ownerGoalActive = ownerGoalRunsOn(owner, companion, board);
        boolean online = companion.owner().isPresent();
        long idleRemaining = !state.on()
                ? freeTime.idleSpellRemainingMillis(
                        owner, companion, ownerGoalActive, gate.combatOrAsleep(), online, wallNow)
                : -1L;
        boolean tail = running && planLive && remaining >= 0 && remaining <= LookaheadPolicy.TAIL_STEPS;
        boolean idleDue = !running && idleRemaining >= 0 && idleRemaining <= LookaheadPolicy.IDLE_LEAD_MILLIS;
        if (!tail && !idleDue) return null;
        AutonomyFacts facts = freeTime.factsFor(companion, owner, wallNow);
        FreeTimeSettings settings = cfg.freeTime.toSettings();
        Option option = deterministicOption(owner, companion, body, facts, state, settings, wallNow, online);
        boolean quiet = freeTime.quietAllows(owner, companion, wallNow);
        boolean ownerWish = running && !state.wish().isBlank() && state.wish().equals(shift.goal());
        return new LookaheadPolicy.ShiftCandidate(
                running ? shift.id() : 0L,
                shiftPlanId,
                option != null ? option.need() : NeedKind.EXPLORE,
                option != null ? option.executor() : Executor.DIRECTOR,
                ownerWish,
                running,
                planLive,
                remaining,
                idleDue,
                idleRemaining,
                option != null,
                option != null,
                quiet);
    }

    private Option deterministicOption(
            UUID owner,
            CompanionEntity companion,
            CompanionId body,
            AutonomyFacts facts,
            FreeTime state,
            FreeTimeSettings settings,
            long nowMillis,
            boolean online) {
        List<Need> agenda = NeedsAssessor.assess(facts, state.forCompanion(body), settings);
        for (Need need : agenda) {
            if (need.executor() != Executor.REFLEX) continue;
            if (ReflexPlans.plan(need, facts, settings).isPresent()) {
                return new Option(need.kind(), Executor.REFLEX);
            }
        }
        ShiftBudget budget = freeTime.budget(owner, body);
        int perHour = online ? settings.maxShiftsPerHour() : settings.offlineShiftsPerHour();
        if (ShiftPolicy.directorAllowed(budget, nowMillis, perHour)) {
            return null;
        }
        for (NeedKind kind : ShiftPolicy.FALLBACK_ORDER) {
            for (Need need : agenda) {
                if (need.kind() != kind) continue;
                if (ReflexPlans.fallback(need, facts).isPresent()) {
                    return new Option(need.kind(), need.executor());
                }
            }
        }
        return null;
    }

    private void validatePrepared(
            UUID owner,
            CompanionEntity companion,
            CompanionId body,
            GoalBoard board,
            JobQueue queue,
            LookaheadPolicy.Gate gate,
            long wallNow) {
        BodyKey key = new BodyKey(owner, body);
        PreparedPlan plan = preparedPlans.get(key);
        if (plan != null) {
            Goal live = board.find(plan.subject().goalId()).orElse(null);
            String reason = preparedPlanStaleReason(plan, live, gate, queue);
            if (!reason.isEmpty()) {
                preparedPlans.remove(key, plan);
                noteStale(owner, companion, plan.subject(), plan.startedNanos(), plan.readyNanos(), "prepared", reason);
            }
        }
        PreparedTemplate template = preparedTemplates.get(key);
        if (template != null) {
            boolean stale;
            if (template.subject().running()) {
                FreeTime state = freeTimeService.state(owner);
                Shift shift = state.on() ? state.shiftFor(body) : null;
                stale = !state.on()
                        || shift == null
                        || shift.id() != template.subject().shiftId()
                        || shift.planId() != template.planId()
                        || queue.plan(template.planId()).isEmpty()
                        || !QueueEpoch.of(queue, template.planId()).equals(template.queueEpoch())
                        || gate.pausedOrStopped()
                        || gate.suspended()
                        || gate.combatOrAsleep();
            } else {
                FreeTime state = freeTimeService.state(owner);
                Shift shift = state.shiftFor(body);
                stale = state.on() && (shift != null || state.awaitingChoiceFor(body))
                        || !QueueEpoch.of(queue, 0L).equals(template.queueEpoch())
                        || gate.pausedOrStopped()
                        || gate.suspended()
                        || gate.combatOrAsleep();
            }
            if (stale) {
                preparedTemplates.remove(key, template);
                companion.executionCoordinator().loopMetrics().preparedPlanStale();
                brains.plannerDebug(
                        owner, "preparedPlan.stale free-time " + template.need().name());
            }
        }
    }

    private boolean ownerGoalRunsOn(UUID owner, CompanionEntity companion, GoalBoard board) {
        Goal primary = board.primary().orElse(null);
        if (primary == null || primary.status() != GoalStatus.ACTIVE || primary.planId() <= 0) return false;
        if (!CompanionSessions.goalMatchesPlan(owner, primary, primary.planId(), companion)) return false;
        var queue = companion.executionCoordinator().queue();
        if (queue.plan(primary.planId()).isEmpty()) return false;
        PlanStatus status = queue.planStatus(primary.planId());
        return status == PlanStatus.ACTIVE || status == PlanStatus.NEEDS_DECISION;
    }

    private int remainingSteps(CompanionEntity companion, PlanRecord plan) {
        if (plan.definition() != null && plan.cursor() != null) {
            CompanionGuardFacts facts = new CompanionGuardFacts(companion);
            facts.refresh(plan.cursor().startTick(), plan.cursor().startDistance());
            return PlanInterpreter.remaining(plan.definition(), plan.cursor(), facts)
                    .actions();
        }
        return (int) companion.executionCoordinator().queue().jobsOfPlan(plan.id()).stream()
                .filter(job -> !JobQueue.terminal(job))
                .count();
    }

    private void requestGoalStage(
            UUID owner,
            CompanionEntity companion,
            LookaheadPolicy.GoalStage stage,
            GoalBoard board,
            JobQueue queue,
            CompanionSession session,
            long wallNow) {
        Goal goalSnapshot = board.find(stage.goalId()).orElse(null);
        if (goalSnapshot == null
                || goalSnapshot.status() != GoalStatus.ACTIVE
                || goalSnapshot.planId() != stage.planId()
                || stage.unmet().isEmpty()) {
            return;
        }
        String failureKey = goalFailureKey(owner, companion, stage, goalSnapshot, queue);
        long nowNanos = System.nanoTime();
        Long retryAt = failedGoalUntilNanos.get(failureKey);
        if (retryAt != null && retryAt > nowNanos) {
            brains.plannerDebug(owner, "preparedPlan.skipped cooldown goal #" + stage.goalId());
            return;
        }
        List<Job> jobs = queue.jobsOfPlan(stage.planId());
        var planRecord = queue.plan(stage.planId());
        var definition = planRecord
                .map(dev.friendai.execution.queue.PlanRecord::definition)
                .orElse(null);
        UUID principal;
        boolean held;
        if (jobs.isEmpty() && definition != null) {
            // A structured plan has no jobs until it starts: its own action principals decide who may continue it.
            principal = PlanAuthority.soleActionPrincipal(definition).orElse(null);
            Caller actor = principal == null ? null : brains.currentCaller(companion, principal);
            held = actor != null
                    && actor.access() == AccessLevel.OWNER
                    && PlanAuthority.holdsTree(definition, actor, this::requiredAccess);
        } else {
            principal = PlanAuthority.principal(jobs, owner);
            Caller actor = brains.currentCaller(companion, principal);
            held = actor != null
                    && actor.access() == AccessLevel.OWNER
                    && PlanAuthority.holds(jobs, actor, this::requiredAccess);
        }
        if (!held) {
            companion.executionCoordinator().loopMetrics().preparedPlanRefused();
            brains.plannerDebug(owner, "preparedPlan.refused authority goal #" + stage.goalId());
            return;
        }
        Caller actor = brains.currentCaller(companion, principal);
        Optional<PlannerInput> input = brains.plannerInputs(owner, companion)
                .build(new PlanSubject.ActiveGoal(stage.goalId(), stage.unmet()), actor, "");
        if (input.isEmpty()) {
            companion.executionCoordinator().loopMetrics().preparedPlanRefused();
            brains.plannerDebug(owner, "preparedPlan.refused no-input goal #" + stage.goalId());
            return;
        }
        String queueEpoch = QueueEpoch.of(queue, stage.planId());
        ShiftPlanRequester.Request request = new ShiftPlanRequester.Request();
        ActiveRequest active = new ActiveRequest(
                owner, companion.companionId().orElse(null), request, stage, queueEpoch, System.nanoTime());
        ActiveRequest previous = requests.put(owner, active);
        if (previous != null) previous.request().cancel();
        brains.logPlanner(
                owner,
                companion,
                new PlannerAttempt(
                        new PlanSubject.ActiveGoal(stage.goalId(), stage.unmet()), 1, "request", "", -1L, 0L));
        CompletableFuture<PlanProposal> future;
        try {
            future = brains.propose(owner, companion, input.get(), false, request::isCancelled, actor);
        } catch (RuntimeException failure) {
            future = CompletableFuture.failedFuture(failure);
        }
        future.whenComplete((proposal, error) -> brains.onServerThread(
                () -> onGoalAnswer(owner, companion, active, goalSnapshot, actor, proposal, error)));
    }

    private static String goalFailureKey(
            UUID owner, CompanionEntity companion, LookaheadPolicy.GoalStage stage, Goal goal, JobQueue queue) {
        String body = companion
                .companionId()
                .map(CompanionId::toString)
                .orElse(companion.getUUID().toString());
        return owner
                + "|"
                + body
                + "|"
                + stage.goalId()
                + "|"
                + stage.planId()
                + "|"
                + QueueEpoch.of(queue, stage.planId())
                + "|"
                + stage.unmet()
                + "|"
                + goal.text()
                + "|"
                + goal.criteria()
                + "|"
                + goal.lessons()
                + "|"
                + goal.deadlineTick()
                + "|"
                + goal.order();
    }

    private void onGoalAnswer(
            UUID owner,
            CompanionEntity companion,
            ActiveRequest active,
            Goal goalSnapshot,
            Caller actor,
            PlanProposal proposal,
            Throwable error) {
        long durationMs = (System.nanoTime() - active.startedNanos()) / 1_000_000L;
        boolean current = requests.remove(owner, active);
        PlanSubject subject = new PlanSubject.ActiveGoal(
                active.subject().goalId(), active.subject().unmet());
        if (!current || active.request().isCancelled() || error != null || proposal == null) {
            if (!current || active.request().isCancelled()) {
                noteStale(owner, companion, active.subject(), active.startedNanos(), -1L, "request", "cancelled");
            } else {
                PlanFailure failure =
                        PlanFailure.unwrap(error) instanceof PlannerException planner ? planner.failure() : null;
                String code =
                        failure == null ? "REQUEST_FAILED" : failure.code().name();
                Goal failedSnapshot =
                        goals.board(owner).find(active.subject().goalId()).orElse(null);
                if (failedSnapshot != null) {
                    String key = goalFailureKey(
                            owner,
                            companion,
                            active.subject(),
                            failedSnapshot,
                            companion.executionCoordinator().queue());
                    if (failedGoalUntilNanos.size() > 64) failedGoalUntilNanos.clear();
                    failedGoalUntilNanos.put(key, System.nanoTime() + FAILED_GOAL_BACKOFF_NANOS);
                }
                brains.logPlanner(owner, companion, new PlannerAttempt(subject, 1, "failed", code, durationMs, 0L));
                brains.plannerDebug(
                        owner,
                        "preparedPlan.missed failed goal #" + active.subject().goalId());
                companion.executionCoordinator().loopMetrics().preparedPlanMissed();
            }
            return;
        }
        if (!brains.acceptingWork() || !isCurrentBody(owner, companion)) {
            noteStale(owner, companion, active.subject(), active.startedNanos(), -1L, "request", "body-changed");
            return;
        }
        GoalBoard board = goals.board(owner);
        Goal live = board.find(active.subject().goalId()).orElse(null);
        if (live == null
                || live.status() != GoalStatus.ACTIVE
                || live.planId() != active.subject().planId()
                || !GoalRevision.same(live, goalSnapshot)) {
            noteStale(owner, companion, active.subject(), active.startedNanos(), -1L, "request", "goal-changed");
            return;
        }
        LookaheadPolicy.Gate gate =
                gate(owner, companion, brains.sessionFor(companion).orElse(null), config.get());
        if (!answersStillAllowed(owner, companion, gate)) {
            noteStale(owner, companion, active.subject(), active.startedNanos(), -1L, "request", "gate-changed");
            return;
        }
        var currentQueue = companion.executionCoordinator().queue();
        String epoch = QueueEpoch.of(currentQueue, active.subject().planId());
        if (!epoch.equals(active.queueEpoch())) {
            noteStale(owner, companion, active.subject(), active.startedNanos(), -1L, "request", "queue-changed");
            return;
        }
        BodyKey key = bodyKey(owner, companion);
        failedGoalUntilNanos.remove(goalFailureKey(owner, companion, active.subject(), goalSnapshot, currentQueue));
        preparedPlans.put(
                key,
                new PreparedPlan(
                        active.subject(),
                        goalSnapshot,
                        proposal,
                        actor,
                        active.queueEpoch(),
                        active.startedNanos(),
                        System.nanoTime()));
        brains.plannerDebug(
                owner, "preparedPlan.prepared goal #" + active.subject().goalId());
    }

    /** The bounded stale reason for one prepared goal plan, or empty while it is still valid. */
    private static String preparedPlanStaleReason(
            PreparedPlan plan, Goal live, LookaheadPolicy.Gate gate, JobQueue queue) {
        if (live == null
                || live.status() != GoalStatus.ACTIVE
                || live.planId() != plan.subject().planId()) {
            return "goal-changed";
        }
        if (!GoalRevision.same(live, plan.goalSnapshot())) return "goal-changed";
        if (gate.pausedOrStopped() || gate.suspended() || gate.combatOrAsleep()) return "gate-changed";
        if (gate.initiative() == null || gate.initiative() == Initiative.PASSIVE) return "gate-changed";
        if (!QueueEpoch.of(queue, plan.subject().planId()).equals(plan.queueEpoch())) return "queue-changed";
        return "";
    }

    private boolean answersStillAllowed(UUID owner, CompanionEntity companion, LookaheadPolicy.Gate gate) {
        if (gate.initiative() == null || gate.initiative() == Initiative.PASSIVE) return false;
        if (gate.pausedOrStopped() || gate.suspended() || gate.combatOrAsleep()) return false;
        if (gate.ownerTurnPending() || freeTime.planningInFlight(owner)) return false;
        if (PlannerMode.parse(config.get().agent.plannerMode) == PlannerMode.OFF) return false;
        return companion.ownerUuid() != null && companion.ownerUuid().equals(owner);
    }

    private boolean isCurrentBody(UUID owner, CompanionEntity companion) {
        CompanionId body = companion.companionId().orElse(null);
        if (body == null || companion.ownerUuid() == null || !owner.equals(companion.ownerUuid())) return false;
        return CompanionManager.get(server).findById(body).orElse(null) == companion;
    }

    /** Admits a prepared goal plan at the plan boundary; true means the next plan was queued on this tick. */
    boolean onPlanBoundary(UUID owner, CompanionEntity companion, long planId) {
        BodyKey key = bodyKey(owner, companion);
        PreparedPlan prepared = preparedPlans.remove(key);
        if (prepared == null || prepared.subject().planId() != planId) {
            if (prepared != null) {
                noteStale(
                        owner,
                        companion,
                        prepared.subject(),
                        prepared.startedNanos(),
                        prepared.readyNanos(),
                        "boundary",
                        "wrong-plan");
            }
            if (hasActiveGoal(owner)) {
                noteMissed(owner, companion, "goal");
            }
            return false;
        }
        long nowNanos = System.nanoTime();
        long durationMs = (nowNanos - prepared.startedNanos()) / 1_000_000L;
        long providerMs = Math.max(0L, (prepared.readyNanos() - prepared.startedNanos()) / 1_000_000L);
        long heldMs = Math.max(0L, (nowNanos - prepared.readyNanos()) / 1_000_000L);
        PlanSubject.ActiveGoal subject = new PlanSubject.ActiveGoal(
                prepared.subject().goalId(), prepared.subject().unmet());
        GoalBoard board = goals.board(owner);
        Goal live = board.find(prepared.subject().goalId()).orElse(null);
        LookaheadPolicy.Gate gate =
                gate(owner, companion, brains.sessionFor(companion).orElse(null), config.get());
        // The plan boundary advanced the goal's stage by exactly the work the just-finished plan proved; the prepared
        // next-stage plan was drafted for that next stage, so a stage-only difference is not staleness. Any real change
        // (criteria, order, owner, lessons, budget) still rejects it, and the snapshot is refreshed to the live goal so
        // the admission below sees the current stage rather than the pre-boundary one.
        boolean stageOnly = live != null && GoalRevision.sameIgnoringStage(live, prepared.goalSnapshot());
        String boundaryReason = "";
        if (live == null
                || live.status() != GoalStatus.ACTIVE
                || live.planId() != 0
                || !(stageOnly || GoalRevision.same(live, prepared.goalSnapshot()))) {
            boundaryReason = "goal-changed";
        } else if (!answersStillAllowed(owner, companion, gate)) {
            boundaryReason = "gate-changed";
        } else if (!QueueEpoch.of(companion.executionCoordinator().queue(), planId)
                .equals(prepared.queueEpoch())) {
            boundaryReason = "queue-changed";
        }
        if (!boundaryReason.isEmpty()) {
            rejectPrepared(owner, companion, subject, durationMs, providerMs, heldMs, boundaryReason, "boundary");
            return false;
        }
        Caller liveActor = brains.currentCaller(companion, prepared.actor().uuid());
        if (liveActor == null
                || liveActor.access() == null
                || prepared.actor().access() == null
                || liveActor.access().ordinal() < prepared.actor().access().ordinal()) {
            rejectPrepared(owner, companion, subject, durationMs, providerMs, heldMs, "authority-changed", "boundary");
            return false;
        }
        Optional<ToolResult> admitted = brains.admitPrepared(
                owner,
                companion,
                prepared.actor(),
                subject,
                live == null ? prepared.goalSnapshot() : live,
                prepared.proposal());
        if (admitted.isEmpty()) {
            rejectPrepared(owner, companion, subject, durationMs, providerMs, heldMs, "admission-refused", "boundary");
            return false;
        }
        ToolResult result = admitted.get();
        if (result.error()) {
            String content = result.content() == null ? "" : result.content();
            boolean stale = content.contains("goal changed")
                    || content.contains("unmet work changed")
                    || content.contains("already met")
                    || content.contains("access was revoked");
            String code = stale ? "stale" : "refused";
            String reason = !stale
                    ? "admission-refused"
                    : content.contains("access was revoked") ? "access-revoked" : "goal-changed";
            if (stale) companion.executionCoordinator().loopMetrics().preparedPlanStale();
            else companion.executionCoordinator().loopMetrics().preparedPlanRefused();
            brains.logPlanner(
                    owner,
                    companion,
                    attemptWithFacts(subject, "fallback", code, durationMs, "boundary", reason, providerMs, heldMs));
            brains.plannerDebug(owner, "preparedPlan." + code + " goal #" + subject.goalId() + " " + reason);
            return false;
        }
        long newPlanId = planIdIn(result.content());
        companion.executionCoordinator().loopMetrics().preparedPlanHit();
        brains.logPlanner(owner, companion, new PlannerAttempt(subject, 1, "delivered", "", durationMs, newPlanId));
        brains.plannerDebug(owner, "preparedPlan.hit goal #" + subject.goalId() + " plan #" + newPlanId);
        return true;
    }

    private boolean hasActiveGoal(UUID owner) {
        Goal primary = goals.board(owner).primary().orElse(null);
        return primary != null && primary.status() == GoalStatus.ACTIVE;
    }

    private void prepareTemplate(
            UUID owner,
            CompanionEntity companion,
            CompanionId body,
            LookaheadPolicy.ShiftNext next,
            JobQueue queue,
            long wallNow) {
        BodyKey key = new BodyKey(owner, body);
        PreparedTemplate existing = preparedTemplates.get(key);
        if (existing != null
                && existing.subject().running() == next.running()
                && existing.subject().shiftId() == next.shiftId()
                && existing.planId() == next.planId()
                && existing.need() == next.need()
                && existing.executor() == next.executor()) {
            return;
        }
        long planId = next.running() ? next.planId() : 0L;
        String epoch = QueueEpoch.of(queue, planId);
        preparedTemplates.put(key, new PreparedTemplate(next, next.need(), next.executor(), planId, epoch, wallNow));
        brains.plannerDebug(
                owner, "preparedPlan.prepared free-time " + next.need().name() + (next.running() ? " next" : " idle"));
    }

    private boolean preparedTemplateStillAllowed(
            UUID owner, CompanionEntity companion, PreparedTemplate template, long planId, long nowMillis) {
        FreeTime state = freeTimeService.state(owner);
        if (!state.on() || state.shiftFor(companion.companionId().orElse(null)) != null) return false;
        FreeTimeSettings settings = config.get().freeTime.toSettings();
        var admission = dev.friendai.agent.autonomy.PlanAdmission.admit(
                state,
                settings,
                Initiative.parse(config.get().agent.initiative),
                companion.owner().isPresent());
        if (admission instanceof dev.friendai.agent.autonomy.PlanAdmission.Refused) return false;
        if (!freeTime.quietAllows(owner, companion, nowMillis)) return false;
        return QueueEpoch.of(companion.executionCoordinator().queue(), planId).equals(template.queueEpoch());
    }

    /** Offers the free-time plan boundary after the driver closed the finished shift. */
    void onFreeTimePlanEnded(UUID owner, CompanionEntity companion, long planId) {
        if (owner == null || companion == null) return;
        BodyKey key = bodyKey(owner, companion);
        PreparedTemplate prepared = preparedTemplates.remove(key);
        long now = FreeTimeDriver.now();
        if (prepared != null) {
            if (!prepared.subject().running() || prepared.planId() != planId) {
                companion.executionCoordinator().loopMetrics().preparedPlanStale();
                brains.plannerDebug(owner, "preparedPlan.stale free-time plan #" + planId);
            } else if (!preparedTemplateStillAllowed(owner, companion, prepared, planId, now)) {
                companion.executionCoordinator().loopMetrics().preparedPlanStale();
                brains.plannerDebug(owner, "preparedPlan.stale free-time plan #" + planId);
            } else {
                boolean ownerGoalActive = ownerGoalRunsOn(owner, companion, goals.board(owner));
                if (freeTime.admitTemplate(companion, prepared.need(), prepared.executor(), now, ownerGoalActive)) {
                    companion.executionCoordinator().loopMetrics().preparedPlanHit();
                    brains.plannerDebug(
                            owner,
                            "preparedPlan.hit free-time " + prepared.need().name());
                    return;
                }
                companion.executionCoordinator().loopMetrics().preparedPlanRefused();
                brains.plannerDebug(
                        owner,
                        "preparedPlan.refused free-time " + prepared.need().name());
            }
        } else {
            companion.executionCoordinator().loopMetrics().preparedPlanMissed();
            brains.plannerDebug(owner, "preparedPlan.missed free-time plan #" + planId);
        }
        boolean ownerGoalActive = ownerGoalRunsOn(owner, companion, goals.board(owner));
        startDeterministicTemplate(owner, companion, now, ownerGoalActive);
    }

    /** Offers the just-started idle spell to a prepared template or an immediate deterministic reflex. */
    void onIdleStart(UUID owner, CompanionEntity companion, long nowMillis, boolean ownerGoalActive) {
        if (owner == null || companion == null) return;
        BodyKey key = bodyKey(owner, companion);
        PreparedTemplate prepared = preparedTemplates.remove(key);
        if (prepared != null) {
            if (prepared.subject().running()
                    || !preparedTemplateStillAllowed(owner, companion, prepared, 0L, nowMillis)) {
                companion.executionCoordinator().loopMetrics().preparedPlanStale();
                brains.plannerDebug(owner, "preparedPlan.stale idle");
            } else if (freeTime.admitTemplate(
                    companion, prepared.need(), prepared.executor(), nowMillis, ownerGoalActive)) {
                companion.executionCoordinator().loopMetrics().preparedPlanHit();
                brains.plannerDebug(
                        owner, "preparedPlan.hit idle " + prepared.need().name());
                return;
            } else {
                companion.executionCoordinator().loopMetrics().preparedPlanRefused();
                brains.plannerDebug(
                        owner, "preparedPlan.refused idle " + prepared.need().name());
            }
        } else {
            companion.executionCoordinator().loopMetrics().preparedPlanMissed();
            brains.plannerDebug(owner, "preparedPlan.missed idle");
        }
        startDeterministicTemplate(owner, companion, nowMillis, ownerGoalActive);
    }

    /**
     * Starts the first deterministic template that the existing agenda and budgets offer: a reflex first, or a
     * fallback template only when the director budget is spent. Never asks the model.
     */
    private boolean startDeterministicTemplate(
            UUID owner, CompanionEntity companion, long nowMillis, boolean ownerGoalActive) {
        if (!freeTime.quietAllows(owner, companion, nowMillis)) return false;
        if (!freeTimeService.state(owner).on()) return false;
        CompanionId body = companion.companionId().orElse(null);
        AutonomyFacts facts = freeTime.factsFor(companion, owner, nowMillis);
        FreeTimeSettings settings = config.get().freeTime.toSettings();
        FreeTime state = freeTime.stateFor(owner, companion);
        List<Need> agenda = NeedsAssessor.assess(facts, state, settings);
        for (Need need : agenda) {
            if (need.executor() != Executor.REFLEX) continue;
            if (ReflexPlans.plan(need, facts, settings).isEmpty()) continue;
            if (freeTime.admitTemplate(companion, need.kind(), Executor.REFLEX, nowMillis, ownerGoalActive)) {
                return true;
            }
        }
        boolean online = companion.owner().isPresent();
        int perHour = online ? settings.maxShiftsPerHour() : settings.offlineShiftsPerHour();
        if (ShiftPolicy.directorAllowed(freeTime.budget(owner, body), nowMillis, perHour)) {
            return false;
        }
        for (NeedKind kind : ShiftPolicy.FALLBACK_ORDER) {
            for (Need need : agenda) {
                if (need.kind() != kind) continue;
                if (ReflexPlans.fallback(need, facts).isEmpty()) continue;
                if (freeTime.admitTemplate(companion, need.kind(), need.executor(), nowMillis, ownerGoalActive)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void noteStale(
            UUID owner,
            CompanionEntity companion,
            LookaheadPolicy.GoalStage subject,
            long startedNanos,
            long readyNanos,
            String phase,
            String reason) {
        long nowNanos = System.nanoTime();
        long durationMs = Math.max(0L, (nowNanos - startedNanos) / 1_000_000L);
        long providerMs;
        long heldMs;
        if (readyNanos > 0L) {
            providerMs = Math.max(0L, (readyNanos - startedNanos) / 1_000_000L);
            heldMs = Math.max(0L, (nowNanos - readyNanos) / 1_000_000L);
        } else {
            providerMs = durationMs;
            heldMs = 0L;
        }
        companion.executionCoordinator().loopMetrics().preparedPlanStale();
        brains.logPlanner(
                owner,
                companion,
                attemptWithFacts(
                        new PlanSubject.ActiveGoal(subject.goalId(), subject.unmet()),
                        "fallback",
                        "stale",
                        durationMs,
                        phase,
                        reason,
                        providerMs,
                        heldMs));
        brains.plannerDebug(owner, "preparedPlan.stale goal #" + subject.goalId() + " " + phase + " " + reason);
    }

    private void rejectPrepared(
            UUID owner,
            CompanionEntity companion,
            PlanSubject.ActiveGoal subject,
            long durationMs,
            long providerMs,
            long heldMs,
            String reason,
            String phase) {
        companion.executionCoordinator().loopMetrics().preparedPlanStale();
        brains.logPlanner(
                owner,
                companion,
                attemptWithFacts(subject, "fallback", "stale", durationMs, phase, reason, providerMs, heldMs));
        brains.plannerDebug(owner, "preparedPlan.stale goal #" + subject.goalId() + " " + phase + " " + reason);
    }

    /** One fallback attempt with bounded stale reason/phase and separate provider and holding time. */
    private static PlannerAttempt attemptWithFacts(
            PlanSubject subject,
            String disposition,
            String code,
            long durationMs,
            String phase,
            String reason,
            long providerMs,
            long heldMs) {
        Map<String, String> facts = new java.util.LinkedHashMap<>();
        facts.put("phase", phase);
        facts.put("reason", reason);
        facts.put("providerMs", Long.toString(Math.max(0L, providerMs)));
        facts.put("heldMs", Long.toString(Math.max(0L, heldMs)));
        return new PlannerAttempt(subject, 1, disposition, code, durationMs, 0L, facts);
    }

    private void noteMissed(UUID owner, CompanionEntity companion, String kind) {
        companion.executionCoordinator().loopMetrics().preparedPlanMissed();
        brains.plannerDebug(owner, "preparedPlan.missed " + kind);
    }

    private BodyKey bodyKey(UUID owner, CompanionEntity companion) {
        return new BodyKey(owner, companion.companionId().orElse(null));
    }

    private AccessLevel requiredAccess(String tool) {
        var definition = planTools.get(tool);
        if (definition == null) definition = taskTools.get(tool);
        return definition == null ? null : definition.minAccess();
    }

    private static long planIdIn(String content) {
        Matcher matcher = PLAN_ID.matcher(content == null ? "" : content);
        return matcher.find() ? Long.parseLong(matcher.group(1)) : 0L;
    }
}
