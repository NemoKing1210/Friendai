package dev.friendai.server.execution.tools;

import dev.friendai.agent.goal.Goal;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.Caller;
import java.util.Optional;
import java.util.UUID;

/** Server capabilities needed to recheck queued-task authority and link queued plans to owner goals. */
public interface QueueToolAccess {
    Caller currentCaller(CompanionEntity companion, UUID principal);
    /**
     * The transcript request line that admitted work for this companion right now, or 0 when the caller is not an
     * owner request or no transcript line is visible.
     */
    default long sourceRequestId(CompanionEntity companion) {
        return 0L;
    }

    /** Selects the explicit owner goal or the goal created in this same owner turn. */
    default Optional<Goal> goalForPlan(CompanionEntity companion, Caller caller, Long goalId) {
        if (goalId != null) throw new IllegalArgumentException("goal linking is unavailable");
        return Optional.empty();
    }

    /** Attaches the previously selected, still-current goal before the plan starts. */
    default void linkPlan(CompanionEntity companion, long planId, Goal goal) {
        throw new IllegalArgumentException("goal linking is unavailable");
    }

    /**
     * A plan just entered the queue. A caller that keeps goal records for queued work (the runtime's finished-goal
     * evidence) re-reads its live references here, after the plan exists but before its first job can start.
     */
    default void onPlanQueued(CompanionEntity companion) {}

    /**
     * An owner order about to be queued on this companion, before it enters the queue. The runtime may divide a
     * simple acquisition plan between the owner's leader and idle teammates and return the reduced leader plan; the
     * default leaves every plan whole.
     */
    default dev.friendai.execution.queue.PlanDefinition splitLeaderPlan(
            CompanionEntity companion, Caller caller, dev.friendai.execution.queue.PlanDefinition plan) {
        return plan;
    }

    /**
     * The measurable owner order a fresh plan is admitted against: the goal's own order when the plan links one, the
     * line the owner just spoke otherwise, and the plan's objective when no player turn is live to carry one. Empty
     * when this plan answers no owner order at all.
     */
    default java.util.Optional<dev.friendai.agent.goal.OrderIntent> orderForNewPlan(
            CompanionEntity companion,
            Caller caller,
            java.util.Optional<Goal> linked,
            String objective,
            dev.friendai.execution.queue.PlanDefinition plan) {
        return java.util.Optional.empty();
    }
}
