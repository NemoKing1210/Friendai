package dev.friendai.protocol.debug;

import java.util.List;

/** Pure engine representation of the operator-only action overlay drawn above each companion. */
public record ActionDebugView(List<CompanionActivity> companions) {
    public static final int MAX_COMPANIONS = 8;
    public static final int MAX_TEXT_CHARS = 120;
    public static final int MAX_UPCOMING_STEPS = 2;

    public ActionDebugView {
        companions = companions == null ? List.of() : List.copyOf(companions);
    }

    public static ActionDebugView empty() {
        return new ActionDebugView(List.of());
    }

    /** One companion's snapshot: what it is doing, why it waits and what its turn is thinking about. */
    public record CompanionActivity(
            int companionId,
            boolean thinking,
            String turnPhase,
            String playerText,
            String task,
            String taskStatus,
            int waitingTicks,
            int waitingLimitTicks,
            String holdReason,
            String intent,
            String navState,
            int failedPlans,
            String navGoal,
            String navDetail,
            int routeStep,
            int routeTotal,
            List<String> upcomingSteps,
            String freeTimeState,
            String freeTimeText,
            String goal,
            String combatAction,
            String combatReason,
            String targetAction,
            String targetDetail,
            String error) {
        public CompanionActivity {
            upcomingSteps = upcomingSteps == null ? List.of() : List.copyOf(upcomingSteps);
        }
    }
}
