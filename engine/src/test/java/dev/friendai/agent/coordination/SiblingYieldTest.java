package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.spatial.Pos;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SiblingYieldTest {
    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Test
    void anIdleSiblingYieldsToAWorkingOne() {
        var working = new SiblingYield.Sibling(B, new Pos(1, 64, 0), true);
        assertTrue(SiblingYield.yields(A, false, working));
        assertTrue(SiblingYield.yields(A, true, working));
        assertFalse(SiblingYield.yields(A, false, new SiblingYield.Sibling(A, new Pos(1, 64, 0), true)));
    }

    @Test
    void equalPriorityBreaksTiesByCompanionIdDeterministically() {
        var working = new SiblingYield.Sibling(B, new Pos(1, 64, 0), true);
        var other = new SiblingYield.Sibling(B, new Pos(1, 64, 0), false);
        assertTrue(SiblingYield.yields(A, true, working));
        assertFalse(SiblingYield.yields(A, true, other));
        assertEquals(
                SiblingYield.yields(A, true, working),
                !SiblingYield.yields(B, true, new SiblingYield.Sibling(A, new Pos(0, 64, 0), true)));
    }

    @Test
    void waitingYieldsToTravellersAndWorkersAndTheyIgnoreWaiting() {
        assertTrue(SiblingYield.yields(A, SiblingYield.Role.WAITING, B, SiblingYield.Role.TRAVELLING));
        assertTrue(SiblingYield.yields(A, SiblingYield.Role.WAITING, B, SiblingYield.Role.WORKING));
        assertFalse(SiblingYield.yields(A, SiblingYield.Role.TRAVELLING, B, SiblingYield.Role.WAITING));
        assertFalse(SiblingYield.yields(A, SiblingYield.Role.WORKING, B, SiblingYield.Role.WAITING));
        assertFalse(SiblingYield.yields(A, SiblingYield.Role.TRAVELLING, B, SiblingYield.Role.WORKING));
        assertFalse(SiblingYield.yields(A, SiblingYield.Role.WAITING, B, SiblingYield.Role.WAITING));
        assertFalse(SiblingYield.yields(A, SiblingYield.Role.WORKING, B, SiblingYield.Role.WORKING));
    }

    @Test
    void headOnTravellersYieldOnlyTheLowerId() {
        assertTrue(SiblingYield.yields(A, SiblingYield.Role.TRAVELLING, B, SiblingYield.Role.TRAVELLING));
        assertFalse(SiblingYield.yields(B, SiblingYield.Role.TRAVELLING, A, SiblingYield.Role.TRAVELLING));
    }

    @Test
    void sideStepsArePerpendicularAndBounded() {
        List<Pos> steps = SiblingYield.sideSteps(new Pos(0, 64, 0), new Pos(1, 64, 0));
        assertEquals(List.of(new Pos(0, 64, 1), new Pos(0, 64, -1), new Pos(-1, 64, 0)), steps);
        assertTrue(steps.stream().allMatch(pos -> !pos.equals(new Pos(0, 64, 0))));
    }

    @Test
    void freeSideStepSkipsBlockedCellsAndReportsNoRoom() {
        var self = new Pos(0, 64, 0);
        var blocker = new Pos(1, 64, 0);
        assertEquals(
                java.util.Optional.of(new Pos(0, 64, -1)),
                SiblingYield.freeSideStep(self, blocker, pos -> pos.z() < 0));
        assertEquals(
                java.util.Optional.of(new Pos(-1, 64, 0)),
                SiblingYield.freeSideStep(self, blocker, pos -> pos.x() < 0));
        assertTrue(SiblingYield.freeSideStep(self, blocker, pos -> false).isEmpty());
    }

    @Test
    void obstructionChecksHorizontalReachAndAdjacentHeight() {
        assertTrue(SiblingYield.obstructs(new Pos(0, 64, 0), new Pos(1, 64, 0)));
        assertTrue(SiblingYield.obstructs(new Pos(0, 64, 0), new Pos(1, 65, 0)));
        assertFalse(SiblingYield.obstructs(new Pos(0, 64, 0), new Pos(2, 64, 0)));
        assertFalse(SiblingYield.obstructs(new Pos(0, 64, 0), new Pos(1, 66, 0)));
    }
}
