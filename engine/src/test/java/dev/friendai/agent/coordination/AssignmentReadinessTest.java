package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class AssignmentReadinessTest {
    private static AssignmentReadiness.Facts facts(
            boolean alive,
            boolean stopped,
            boolean paused,
            boolean held,
            boolean busy,
            boolean needsTool,
            boolean hasTool,
            boolean needsSpace,
            boolean hasSpace) {
        return new AssignmentReadiness.Facts(
                alive, stopped, paused, held, busy, needsTool, hasTool, needsSpace, hasSpace);
    }

    @Test
    void aReadyWorkerPassesAndAStoppedOrPausedWorkerIsRefused() {
        assertTrue(AssignmentReadiness.evaluate(facts(true, false, false, false, false, true, true, false, true))
                .isReady());
        assertEquals(
                AssignmentReadiness.Status.REFUSED,
                AssignmentReadiness.evaluate(facts(true, true, false, false, false, false, true, false, true))
                        .status());
        assertEquals(
                AssignmentReadiness.Status.REFUSED,
                AssignmentReadiness.evaluate(facts(true, false, true, false, false, false, true, false, true))
                        .status());
        assertEquals(
                AssignmentReadiness.Status.REFUSED,
                AssignmentReadiness.evaluate(facts(false, false, false, false, false, false, true, false, true))
                        .status());
    }

    @Test
    void missingToolSpaceOrBusyStateGivesATypedUsefulBlocker() {
        var noTool = AssignmentReadiness.evaluate(facts(true, false, false, false, false, true, false, false, true));
        assertEquals(AssignmentReadiness.Status.MISSING_PREREQUISITE, noTool.status());
        assertTrue(noTool.reason().contains("tool"), noTool.reason());

        var full = AssignmentReadiness.evaluate(facts(true, false, false, false, false, false, true, true, false));
        assertEquals(AssignmentReadiness.Status.MISSING_PREREQUISITE, full.status());
        assertTrue(full.reason().contains("space"), full.reason());

        var busy = AssignmentReadiness.evaluate(facts(true, false, false, false, true, false, true, false, true));
        assertEquals(AssignmentReadiness.Status.BUSY, busy.status());
        assertFalse(busy.isReady());
    }
}
