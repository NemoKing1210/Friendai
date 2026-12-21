package dev.friendai.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.friendai.presentation.companion.QueueRow;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The pause/resume control must act on the plan the owner is looking at, not the lowest id. */
final class ControlTabPlanChoiceTest {
    private static QueueRow row(long planId, String state, String planStatus) {
        return new QueueRow(1, planId, "goal", planStatus, "stay", "{}", state, "", List.of(), 0, 0, 0);
    }

    @Test
    void theRunningPlanWinsOverALowerIdlePlan() {
        assertEquals(
                7,
                ControlTab.chosenPlanId(
                        List.of(row(3, "ready", "active"), row(7, "running", "active"), row(9, "ready", "active"))));
    }

    @Test
    void aDecisionPlanWinsWhenNothingRuns() {
        assertEquals(
                9, ControlTab.chosenPlanId(List.of(row(3, "ready", "active"), row(9, "blocked", "needs_decision"))));
    }

    @Test
    void theFirstActivePlanIsTheFallback() {
        assertEquals(3, ControlTab.chosenPlanId(List.of(row(3, "ready", "active"), row(7, "ready", "active"))));
    }

    @Test
    void noPlanMeansZero() {
        assertEquals(0, ControlTab.chosenPlanId(List.of(row(0, "ready", "active"))));
        assertEquals(0, ControlTab.chosenPlanId(List.of()));
    }
}
