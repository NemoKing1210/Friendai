package dev.friendai.agent.tick;

import dev.friendai.agent.goal.Criterion;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.turn.AgentSettings.Initiative;
import dev.friendai.execution.queue.Guard;

/** Decides when an idle companion with an unfinished goal gets a nudge to carry on. */
public final class GoalTickPolicy {
    private GoalTickPolicy() {}

    /**
     * Whether the goal's criteria ask what the owner holds, so a reminder turn needs the inventory group beside the
     * team check. Nested {@code all_of}/{@code any_of}/{@code not} guards keep the check.
     */
    public static boolean checksOwnerPossession(Goal goal) {
        if (goal == null) {
            return false;
        }
        for (Criterion criterion : goal.criteria()) {
            if (criterion.check().map(GoalTickPolicy::possesses).orElse(false)) {
                return true;
            }
        }
        return false;
    }

    private static boolean possesses(Guard guard) {
        if (guard instanceof Guard.Possesses) {
            return true;
        }
        if (guard instanceof Guard.AllOf all) {
            return all.conditions().stream().anyMatch(GoalTickPolicy::possesses);
        }
        if (guard instanceof Guard.AnyOf any) {
            return any.conditions().stream().anyMatch(GoalTickPolicy::possesses);
        }
        if (guard instanceof Guard.Not not) {
            return possesses(not.condition());
        }
        return false;
    }

    /** How much longer than the goal interval an autonomous companion waits before asking what to do next. */
    public static final int IDLE_ASK_FACTOR = 4;

    /**
     * Which body drives the owner's primary goal on this idle tick. A goal linked to a queued plan is driven only by
     * the body whose queue holds that plan, so a sibling never plans the same goal a second time; a goal with no
     * linked plan, and the ask-what-next nudge when there is no active goal, belong to the primary body.
     */
    public static boolean drivesGoal(boolean primaryBody, long linkedPlanId, boolean holdsLinkedPlan) {
        if (linkedPlanId > 0) return holdsLinkedPlan;
        return primaryBody;
    }

    /**
     * An autonomous companion with no goal and nothing to do may ask its owner a question when free time cannot
     * take over the idle spell itself. Only the {@code AUTONOMOUS} level ever does this.
     */
    public static boolean shouldAskWhatNext(TickFacts f) {
        return f.initiative() == Initiative.AUTONOMOUS
                && !f.activeGoal()
                && f.queueIdleOrBlocked()
                && f.ownerOnline()
                && !f.inCombatOrPaused()
                && !f.turnInFlight()
                && f.nowMillis() - f.lastTickMillis() >= f.intervalSec() * 1000L * IDLE_ASK_FACTOR;
    }

    /**
     * The same question gated by whether free time itself will own this idle spell. When free time can start, the
     * companion begins its own agenda instead of interrupting the owner to ask what to do next.
     */
    public static boolean shouldAskWhatNext(TickFacts f, boolean freeTimeHandlesIdle) {
        return !freeTimeHandlesIdle && shouldAskWhatNext(f);
    }

    /** True only when every condition holds; a passive companion never starts anything by itself. */
    public static boolean shouldTick(TickFacts f) {
        return f.initiative() != Initiative.PASSIVE
                && f.activeGoal()
                && f.queueIdleOrBlocked()
                && f.ownerOnline()
                && !f.inCombatOrPaused()
                && !f.turnInFlight()
                && f.nowMillis() - f.lastTickMillis() >= f.intervalSec() * 1000L;
    }
}
