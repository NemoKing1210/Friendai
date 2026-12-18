package dev.friendai.agent.route;

import dev.friendai.agent.plan.PlanSubject;

/**
 * Decides, without reading the player's words, whether this occasion deserves a plan and what it is about. Every
 * automatic rule is a typed event or a setting, never a phrase: a troubled plan, an unmet goal with no queued work,
 * a free-time shift and the configured eagerness. A player order is planned only when
 * {@code agent.plannerMode} is {@link PlannerMode#ALWAYS}; otherwise the model asks the planner itself.
 *
 * <p>The policy never decides authority: it may ask for a forced owner order only when the facts say the caller is
 * the owner, and it never asks for a plan on a chat turn.
 */
public final class PlanningPolicy {
    static final String NO_OCCASION = "no-plan-occasion";
    static final String PLAN_TROUBLE = "plan-trouble";
    static final String GOAL_UNMET = "goal-unmet";
    static final String FREE_TIME_SHIFT = "free-time-shift";
    static final String PLANNER_OFF = "planner-off";
    static final String PLANNER_ALWAYS = "planner-always";

    /** Decides the planning need before the first model request of the turn, with the default eagerness. */
    public PlanningDecision beforeTurn(PlanSignals signals) {
        return beforeTurn(signals, PlannerMode.AUTO);
    }

    /**
     * Decides the planning need under one eagerness setting. {@link PlannerMode#OFF} never asks about any subject;
     * {@link PlannerMode#ALWAYS} forces an owner-order plan for every non-blank owner player message, whatever the
     * words say, and leaves typed events to their own rules.
     */
    public PlanningDecision beforeTurn(PlanSignals signals, PlannerMode mode) {
        if (mode == PlannerMode.OFF) return PlanningDecision.none(PLANNER_OFF);
        if (signals == null || signals.mode() == TurnMode.CHAT) return PlanningDecision.none(NO_OCCASION);
        if (mode == PlannerMode.ALWAYS) {
            PlanningDecision forced = forcedOwnerOrder(signals);
            if (forced != null) return forced;
        }
        return automaticDecision(signals);
    }

    private PlanningDecision automaticDecision(PlanSignals signals) {
        if (signals.mode() == TurnMode.RECOVERY && troubled(signals)) {
            return new PlanningDecision(
                    PlanNeed.REQUIRED,
                    new PlanSubject.TroubledPlan(signals.troubledPlanId(), signals.failure()),
                    PLAN_TROUBLE);
        }
        if (signals.mode() == TurnMode.EVENT
                && signals.goalTickWithUnmet()
                && signals.goalHasNoQueuedWork()
                && signals.ownerCaller()
                && !signals.budgetSpent()) {
            return new PlanningDecision(
                    PlanNeed.REQUIRED, new PlanSubject.ActiveGoal(signals.goalId(), signals.unmet()), GOAL_UNMET);
        }
        if (signals.freeTimeShift() && !signals.budgetSpent()) {
            return new PlanningDecision(
                    PlanNeed.REQUIRED, new PlanSubject.FreeTimeShift(signals.shiftId()), FREE_TIME_SHIFT);
        }
        return PlanningDecision.none(NO_OCCASION);
    }

    /** The order {@link PlannerMode#ALWAYS} forces for an owner player message, or null when none applies. */
    private static PlanningDecision forcedOwnerOrder(PlanSignals signals) {
        if (signals.mode() == TurnMode.EVENT || signals.mode() == TurnMode.CHAT) return null;
        if (!signals.ownerCaller() || signals.playerText().isBlank()) return null;
        return new PlanningDecision(
                PlanNeed.REQUIRED, new PlanSubject.OwnerOrder(signals.playerText()), PLANNER_ALWAYS);
    }

    private static boolean troubled(PlanSignals signals) {
        return signals.troubledPlanQueued() && !signals.budgetSpent();
    }
}
