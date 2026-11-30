package dev.friendai.agent.autonomy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

class AutonomousWorkTest {
    private static final Set<String> RAILS = Set.of("attack_player", "execute_command");
    private static final Set<String> BUILDING = Set.of("build_structure", "place_block", "clear_area");

    @Test
    void ownerWorkIsNeverWithheld() {
        assertTrue(AutonomousWork.mayStart(false, false, true), "the owner may always build");
        assertTrue(AutonomousWork.mayStart(false, true, true));
    }

    @Test
    void freeTimeBuildsOnlyWhileTheSwitchIsOn() {
        assertTrue(AutonomousWork.mayStart(true, true, true));
        assertFalse(AutonomousWork.mayStart(true, false, true), "free time must not build with the switch off");
    }

    @Test
    void aNonBuildingStepOfAnAutonomousPlanStillRuns() {
        assertTrue(AutonomousWork.mayStart(true, false, false), "a gather step is not construction");
    }

    @Test
    void theDeniedSetAddsBuildingToTheRailsOnlyWhenTheSwitchIsOff() {
        assertEquals(RAILS, AutonomousWork.denied(RAILS, BUILDING, true), "building is allowed, so nothing is added");
        Set<String> denied = AutonomousWork.denied(RAILS, BUILDING, false);
        assertTrue(denied.containsAll(RAILS), "the permanent rails stay");
        assertTrue(denied.containsAll(BUILDING), "every building tool joins them");
        assertEquals(RAILS.size() + BUILDING.size(), denied.size());
    }

    @Test
    void refusingNamesTheTool() {
        assertTrue(AutonomousWork.refusal("build_structure").contains("build_structure"));
    }
}
