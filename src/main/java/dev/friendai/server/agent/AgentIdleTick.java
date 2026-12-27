package dev.friendai.server.agent;

import dev.friendai.FriendaiMod;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalService;
import dev.friendai.agent.goal.GoalStatus;
import dev.friendai.agent.turn.AgentSettings;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.queue.PlanStatus;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.infrastructure.config.ServerConfig;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.server.MinecraftServer;

/**
 * Once a second: ticks routines and free time, then nudges idle companions toward an unfinished goal as the
 * initiative setting allows. All work stays on the server thread.
 */
final class AgentIdleTick {
    private final MinecraftServer server;
    private final Supplier<ServerConfig> config;
    private final RoutineDriver routines;
    private final FreeTimeDriver freeTime;
    private final LookaheadDriver lookahead;
    private final GoalService goals;
    /** Creates the owner's brain when free time needs its task listener, or empty without a companion. */
    private final Function<CompanionEntity, Optional<CompanionSession>> entryFor;
    /** Reads a session without creating one. */
    private final Function<CompanionEntity, CompanionSession> lookup;

    private final Supplier<List<CompanionSession>> sessions;
    private final BiConsumer<CompanionSession, BrainEvent> poster;
    /** Bounded blocked team facts for an owner, or empty when no team plan left anything open. */
    private final Function<UUID, List<String>> teamBlockers;

    private static final long IDLE_SLICE_BUDGET_NANOS = 3_000_000L;

    private long lastAgentCheck;
    /** Bounded slices of the current once-per-second pass, spread over the server ticks of that second. */
    private final java.util.ArrayDeque<Runnable> pending = new java.util.ArrayDeque<>();
    /** Owners whose goal board already failed to load once, so the same warning is not repeated every second. */
    private final Set<UUID> goalReadWarnings = new HashSet<>();

    AgentIdleTick(
            MinecraftServer server,
            Supplier<ServerConfig> config,
            RoutineDriver routines,
            FreeTimeDriver freeTime,
            LookaheadDriver lookahead,
            GoalService goals,
            Function<CompanionEntity, Optional<CompanionSession>> entryFor,
            Function<CompanionEntity, CompanionSession> lookup,
            Supplier<List<CompanionSession>> sessions,
            BiConsumer<CompanionSession, BrainEvent> poster,
            Function<UUID, List<String>> teamBlockers) {
        this.server = server;
        this.config = config;
        this.routines = routines;
        this.freeTime = freeTime;
        this.lookahead = lookahead;
        this.goals = goals;
        this.entryFor = entryFor;
        this.lookup = lookup;
        this.sessions = sessions;
        this.poster = poster;
        this.teamBlockers = teamBlockers == null ? owner -> List.of() : teamBlockers;
    }

    /** One unreadable goal board must not abort the whole idle tick; the owner is treated as having no goal. */
    private dev.friendai.agent.goal.GoalBoard goalBoard(UUID owner) {
        try {
            var board = goals.board(owner);
            goalReadWarnings.remove(owner);
            return board;
        } catch (RuntimeException e) {
            if (goalReadWarnings.add(owner)) {
                FriendaiMod.LOGGER.warn("Goal board unavailable for {}; continuing with an empty board", owner, e);
            }
            return new dev.friendai.agent.goal.GoalBoard(GoalService.MAX_BACKGROUND, 1);
        }
    }

    void tick() {
        if (!pending.isEmpty()) {
            drainSlices();
            return;
        }
        long now = server.getTickCount() * 50L;
        if (now - lastAgentCheck < 1_000L) {
            return;
        }
        lastAgentCheck = now;
        long wall = FreeTimeDriver.now();
        AgentSettings.Initiative initiative = AgentSettings.Initiative.parse(config.get().agent.initiative);
        List<CompanionEntity> companions =
                new java.util.ArrayList<>(CompanionManager.get(server).all());
        // Routines are tracked even when initiative is passive: a paused occurrence must be reported once, and a
        // running owner-scheduled plan must reach its safe boundary. Their owner slices run before companion work.
        java.util.LinkedHashSet<UUID> owners = new java.util.LinkedHashSet<>();
        for (CompanionEntity companion : companions) {
            UUID owner = companion.ownerUuid();
            if (owner != null) owners.add(owner);
        }
        for (UUID owner : owners) {
            pending.add(() -> routines.tick(owner));
        }
        if (initiative != AgentSettings.Initiative.PASSIVE) {
            for (CompanionEntity companion : companions) {
                pending.add(() -> tickCompanion(companion, wall));
            }
            pending.add(() -> scheduleSessions(now, initiative));
        }
        drainSlices();
    }

    private void drainSlices() {
        long deadline = System.nanoTime() + IDLE_SLICE_BUDGET_NANOS;
        while (!pending.isEmpty()) {
            Runnable slice = pending.removeFirst();
            try {
                slice.run();
            } catch (RuntimeException e) {
                FriendaiMod.LOGGER.warn("Idle pass failed", e);
            }
            if (!pending.isEmpty() && System.nanoTime() >= deadline) {
                return;
            }
        }
    }

    private void scheduleSessions(long now, AgentSettings.Initiative initiative) {
        for (CompanionSession session : sessions.get()) {
            pending.add(() -> tickSession(session, now, initiative));
        }
    }

    private void tickCompanion(CompanionEntity companion, long wall) {
        if (lookahead != null) lookahead.tickCompanion(wall, companion);
        UUID owner = companion.ownerUuid();
        if (owner == null || !freeTime.drives(owner, companion, wall)) {
            return;
        }
        var primary = goalBoard(owner).primary();
        // Only the body actually carrying the active goal's live plan is held by owner work; a stale link or a
        // sibling's goal never silences another companion's free time.
        boolean ownerGoalActive = primary.isPresent() && ownerGoalRunsOn(primary.get(), companion);
        // Free time needs the task listener a brain installs, even before the owner has said anything.
        CompanionSession brain =
                freeTime.state(owner).on() ? entryFor.apply(companion).orElse(null) : lookup.apply(companion);
        try {
            freeTime.tick(owner, companion, brain != null && brain.hasPendingWork(), ownerGoalActive, wall);
        } catch (RuntimeException e) {
            FriendaiMod.LOGGER.warn("Free time failed for {}", owner, e);
        }
    }

    private void tickSession(CompanionSession session, long now, AgentSettings.Initiative initiative) {
        UUID owner = session.owner();
        if (session.brain() == null) return;
        CompanionEntity companion = session.companion();
        if (companion == null) {
            return;
        }
        var board = goalBoard(owner);
        var primary = board.primary();
        boolean active = primary.isPresent() && primary.get().status() == dev.friendai.agent.goal.GoalStatus.ACTIVE;
        CompanionEntity primaryBody = CompanionManager.get(server).find(owner).orElse(null);
        // While the primary goal waits (absent or blocked), the primary body may pick one eligible background
        // goal; no sibling plans it and an explicit owner order still wins through the idle queue check below.
        if (!active && primaryBody == companion) {
            var selectionGuard = new dev.friendai.task.queue.CompanionGuardFacts(companion);
            selectionGuard.refresh();
            var background = board.selectBackground(selectionGuard, server.getTickCount());
            if (background.isPresent()) {
                var chosen = background.get();
                long lastBackground = session.lastGoalTick();
                if (lastBackground == 0L) {
                    lastBackground = now;
                    session.lastGoalTick(now);
                }
                boolean idle = queueIdleOrBlocked(companion);
                if (!idle) session.resetNudgeStreak();
                int streak = session.nudgeStreak();
                if (!dev.friendai.agent.tick.NudgeBackoff.exhausted(streak)) {
                    var backgroundFacts = new dev.friendai.agent.tick.TickFacts(
                            true,
                            idle,
                            companion.owner().isPresent(),
                            companion.executionCoordinator().paused()
                                    || companion.executionCoordinator().suspended()
                                    || companion.executionCoordinator().stoppedByOrder()
                                    || companion.isSleeping()
                                    || companion.getTarget() != null,
                            session.isThinking(),
                            now,
                            lastBackground,
                            initiative,
                            dev.friendai.agent.tick.NudgeBackoff.intervalSec(config.get().agent.goalTickSec, streak));
                    if (dev.friendai.agent.tick.GoalTickPolicy.shouldTick(backgroundFacts)) {
                        session.lastGoalTick(now);
                        session.incrementNudgeStreak();
                        var guard = new dev.friendai.task.queue.CompanionGuardFacts(companion);
                        guard.scopeCommittedTo(chosen.id());
                        guard.refresh();
                        poster.accept(
                                session,
                                new BrainEvent.GoalTick(
                                        chosen.text(),
                                        board.unmet(chosen.id(), guard).stream()
                                                .map(dev.friendai.agent.goal.Criterion::text)
                                                .toList(),
                                        teamBlockers.apply(owner),
                                        dev.friendai.agent.tick.GoalTickPolicy.checksOwnerPossession(chosen)));
                    }
                }
            }
        }
        long linkedPlan = active ? primary.get().planId() : 0L;
        // A legacy link (no planOwner) must resolve to the unique loaded holder: with equal plan numbers on two
        // companions, only the holder drives the goal, never both.
        boolean holdsPlan = linkedPlan > 0 && ownerGoalRunsOn(primary.get(), companion);
        if (!dev.friendai.agent.tick.GoalTickPolicy.drivesGoal(primaryBody == companion, linkedPlan, holdsPlan)) {
            return;
        }
        long last = session.lastGoalTick();
        if (last == 0L) {
            last = now;
            session.lastGoalTick(now);
        }
        boolean idle = queueIdleOrBlocked(companion);
        if (!idle) {
            session.resetNudgeStreak(); // a new idle spell starts with a fresh interval
        }
        int streak = session.nudgeStreak();
        if (dev.friendai.agent.tick.NudgeBackoff.exhausted(streak)) {
            return;
        }
        var facts = new dev.friendai.agent.tick.TickFacts(
                active,
                idle,
                companion.owner().isPresent(),
                companion.executionCoordinator().paused()
                        || companion.executionCoordinator().suspended()
                        // After a stop order the goal waits for new work instead of restarting it itself.
                        || companion.executionCoordinator().stoppedByOrder()
                        || companion.isSleeping()
                        || companion.getTarget() != null,
                session.isThinking(),
                now,
                last,
                initiative,
                dev.friendai.agent.tick.NudgeBackoff.intervalSec(config.get().agent.goalTickSec, streak));
        ServerConfig cfg = config.get();
        boolean freeTimeHandlesIdle = freeTime != null
                && cfg.freeTime != null
                && cfg.freeTime.enabled
                && (cfg.freeTime.idleStart || freeTime.state(owner).on());
        if (dev.friendai.agent.tick.GoalTickPolicy.shouldAskWhatNext(facts, freeTimeHandlesIdle)) {
            session.lastGoalTick(now);
            session.incrementNudgeStreak();
            poster.accept(session, new BrainEvent.IdleNudge());
        } else if (dev.friendai.agent.tick.GoalTickPolicy.shouldTick(facts)) {
            session.lastGoalTick(now);
            session.incrementNudgeStreak();
            var guard = new dev.friendai.task.queue.CompanionGuardFacts(companion);
            var goal = primary.get();
            // A committed event only proves the goal it belongs to, never a sibling's turn at the same place.
            guard.scopeCommittedTo(goal.id());
            guard.refresh();
            poster.accept(
                    session,
                    new BrainEvent.GoalTick(
                            goal.text(),
                            board.unmet(goal.id(), guard).stream()
                                    .map(dev.friendai.agent.goal.Criterion::text)
                                    .toList(),
                            teamBlockers.apply(owner),
                            dev.friendai.agent.tick.GoalTickPolicy.checksOwnerPossession(goal)));
        }
    }

    /**
     * Whether this companion's queue holds the active primary goal's live plan. A goal whose link names another body,
     * whose plan already ended, or whose link was never backed by a plan does not block free time.
     */
    private static boolean ownerGoalRunsOn(Goal goal, CompanionEntity companion) {
        if (goal == null || goal.status() != GoalStatus.ACTIVE || goal.planId() <= 0) {
            return false;
        }
        CompanionId body = companion.companionId().orElse(null);
        if (goal.planOwner() != null && !goal.planOwner().equals(body)) {
            return false;
        }
        var queue = companion.executionCoordinator().queue();
        if (queue.plan(goal.planId()).isEmpty()) {
            return false;
        }
        PlanStatus status = queue.planStatus(goal.planId());
        if (status != PlanStatus.ACTIVE && status != PlanStatus.NEEDS_DECISION) {
            return false;
        }
        if (goal.planOwner() != null) {
            return true;
        }
        // A legacy link names no body: only the unique loaded holder of that plan number owns the goal's work.
        UUID owner = companion.ownerUuid();
        if (owner == null || companion.level() == null || companion.level().getServer() == null) {
            return true;
        }
        return CompanionManager.get(companion.level().getServer()).loadedForOwner(owner).stream()
                        .filter(other -> other.executionCoordinator()
                                .queue()
                                .plan(goal.planId())
                                .isPresent())
                        .count()
                == 1;
    }

    /** Nothing runs and no plan moves by itself; a plan waiting for a decision counts as blocked. */
    private static boolean queueIdleOrBlocked(CompanionEntity companion) {
        var runner = companion.executionCoordinator();
        var queue = runner.queue();
        if (queue.jobCount() == 0) {
            return !runner.hasWork();
        }
        if (queue.active().isPresent()) {
            return false;
        }
        boolean directWork = queue.jobs().stream()
                .anyMatch(job -> job.planId() == 0 && !dev.friendai.execution.queue.JobQueue.terminal(job));
        boolean planMoving = queue.plans().stream()
                .anyMatch(plan -> queue.planStatus(plan.id()) == dev.friendai.execution.queue.PlanStatus.ACTIVE);
        return !directWork && !planMoving;
    }
}
