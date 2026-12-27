package dev.friendai.agent.tick;

import dev.friendai.agent.autonomy.Executor;
import dev.friendai.agent.autonomy.NeedKind;
import dev.friendai.agent.turn.AgentSettings.Initiative;
import java.util.List;

/**
 * Decides, without reading the world, whether a companion whose current work is nearly done should prepare the next
 * piece of work now. It answers at most one subject: an active goal's next stage, the next free-time activity, or an
 * outstanding team wave. Every gate is read from immutable facts; the server adapter turns the answer into an existing
 * planner or template call.
 */
public final class LookaheadPolicy {
    /** A plan with at most this many actions left is in its tail and may have its successor prepared. */
    public static final int TAIL_STEPS = 2;

    /** How long before the idle spell expires the next free-time activity may be prepared. */
    public static final long IDLE_LEAD_MILLIS = 15_000L;

    private LookaheadPolicy() {}

    /** What to prepare next, or {@link None} when nothing may be prepared now. */
    public sealed interface Subject permits GoalStage, ShiftNext, TeamWave, None {}

    /** The active goal's next plan stage; {@code planId} is the plan whose tail is running. */
    public record GoalStage(long goalId, long planId, List<String> unmet) implements Subject {
        public GoalStage {
            unmet = unmet == null ? List.of() : List.copyOf(unmet);
        }
    }

    /** The next free-time activity: a running shift's successor or the activity for a soon-expiring idle spell. */
    public record ShiftNext(long shiftId, NeedKind need, Executor executor, boolean running, long planId)
            implements Subject {}

    /** A team or delegation run still has waves waiting for a free worker. */
    public record TeamWave() implements Subject {}

    /** Nothing should be prepared on this check. */
    public record None() implements Subject {}

    /**
     * The common gates. {@code ownerTurnPending} covers a pending or in-flight owner message/turn; {@code
     * planningInFlight} covers a planner request for this owner that has not settled.
     */
    public record Gate(
            Initiative initiative,
            boolean ownerOnline,
            boolean whileOffline,
            boolean pausedOrStopped,
            boolean suspended,
            boolean combatOrAsleep,
            boolean ownerTurnPending,
            boolean planningInFlight) {
        public boolean allowsWork() {
            return initiative != null
                    && initiative != Initiative.PASSIVE
                    && (ownerOnline || whileOffline)
                    && !pausedOrStopped
                    && !suspended
                    && !combatOrAsleep
                    && !ownerTurnPending
                    && !planningInFlight;
        }
    }

    /** The active goal and the state of the plan serving it; {@code remainingSteps} is -1 when no live plan exists. */
    public record GoalCandidate(
            long goalId, long planId, int remainingSteps, boolean planLive, List<String> unmet, boolean budgetAllows) {
        public GoalCandidate {
            unmet = unmet == null ? List.of() : List.copyOf(unmet);
        }

        public boolean due() {
            return budgetAllows && planLive && !unmet.isEmpty() && remainingSteps >= 0 && remainingSteps <= TAIL_STEPS;
        }
    }

    /**
     * Free time's next activity and its template availability. A running shift prepares its successor when its plan
     * is in the tail; with no shift, a soon-expiring idle spell prepares the first activity. {@code quietAllows}
     * is the owner quiet period free time already honours before starting a new shift.
     */
    public record ShiftCandidate(
            long shiftId,
            long planId,
            NeedKind need,
            Executor executor,
            boolean ownerWish,
            boolean running,
            boolean planLive,
            int remainingSteps,
            boolean idleSpellDue,
            long idleSpellRemainingMillis,
            boolean templateAvailable,
            boolean budgetAllows,
            boolean quietAllows) {
        public boolean due() {
            if (!budgetAllows || !templateAvailable || ownerWish || !quietAllows) {
                return false;
            }
            if (running) {
                return planLive && remainingSteps >= 0 && remainingSteps <= TAIL_STEPS;
            }
            return idleSpellDue && idleSpellRemainingMillis >= 0 && idleSpellRemainingMillis <= IDLE_LEAD_MILLIS;
        }
    }

    /** Whether a team or delegation run has outstanding waves and its budget allows another one. */
    public record TeamCandidate(boolean outstandingWaves, boolean budgetAllows) {
        public boolean due() {
            return outstandingWaves && budgetAllows;
        }
    }

    /** All facts one lookahead decision reads; missing candidates mean that subject is not available. */
    public record Facts(Gate gate, GoalCandidate goal, ShiftCandidate shift, TeamCandidate team) {}

    /** The one next work subject, with goal first, then free-time activity, then team wave. */
    public static Subject decide(Facts facts) {
        if (facts == null || facts.gate() == null || !facts.gate().allowsWork()) {
            return new None();
        }
        GoalCandidate goal = facts.goal();
        if (goal != null && goal.due()) {
            return new GoalStage(goal.goalId(), goal.planId(), goal.unmet());
        }
        ShiftCandidate shift = facts.shift();
        if (shift != null && shift.due()) {
            return new ShiftNext(
                    shift.shiftId(),
                    shift.need(),
                    shift.executor(),
                    shift.running(),
                    shift.running() ? shift.planId() : 0L);
        }
        TeamCandidate team = facts.team();
        if (team != null && team.due()) {
            return new TeamWave();
        }
        return new None();
    }
}
