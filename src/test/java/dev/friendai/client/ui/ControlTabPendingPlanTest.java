package dev.friendai.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.plan.PendingPlanView;
import dev.friendai.protocol.control.ControlRequest;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The approval card shows the validated plan steps and its buttons address exactly that proposal id. */
final class ControlTabPendingPlanTest {
    private static PendingPlanView plan() {
        return new PendingPlanView(
                7,
                42,
                "bring four planks",
                List.of(
                        "take_items minecraft:oak_planks x4 source chest at 2 64 0",
                        "give_items minecraft:oak_planks x4"),
                "use the nearer chest",
                "four planks in the owner's hand");
    }

    @Test
    void theCardListsTheActualValidatedStepsAndOutcome() {
        List<String> lines = ControlTab.pendingPlanLines(plan());
        assertTrue(lines.contains("request:bring four planks"), lines.toString());
        assertTrue(lines.contains("1. take_items minecraft:oak_planks x4 source chest at 2 64 0"), lines.toString());
        assertTrue(lines.contains("2. give_items minecraft:oak_planks x4"), lines.toString());
        assertTrue(lines.contains("why:use the nearer chest"), lines.toString());
        assertTrue(lines.contains("expected:four planks in the owner's hand"), lines.toString());
        assertTrue(ControlTab.pendingPlanLines(PendingPlanView.NONE).isEmpty());
    }

    @Test
    void approveAndRejectAddressTheExactDisplayedIdentity() {
        var approve = ControlTab.pendingPlanDecision(plan(), true);
        var reject = ControlTab.pendingPlanDecision(plan(), false);
        assertTrue(approve instanceof ControlRequest.PlanDecision);
        assertTrue(reject instanceof ControlRequest.PlanDecision);
        assertEquals(7L, ((ControlRequest.PlanDecision) approve).proposalId());
        assertEquals(7L, ((ControlRequest.PlanDecision) reject).proposalId());
        assertTrue(((ControlRequest.PlanDecision) approve).approve());
        assertFalse(((ControlRequest.PlanDecision) reject).approve());
        assertFalse(PendingPlanView.NONE.present());
        assertFalse(new PendingPlanView(0, 10, "x", List.of("step"), "", "").present());
    }
}
