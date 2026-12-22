package dev.friendai.features.construction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RedstoneMechanismTest {
    @Test
    void pistonOutcomesFollowPowerAndClearance() {
        assertEquals(RedstoneMechanism.PistonOutcome.RETRACTED, RedstoneMechanism.piston(false, true, true));
        assertEquals(RedstoneMechanism.PistonOutcome.EXTENDED, RedstoneMechanism.piston(true, true, true));
        assertEquals(RedstoneMechanism.PistonOutcome.BLOCKED, RedstoneMechanism.piston(true, false, true));
        assertEquals(RedstoneMechanism.PistonOutcome.BLOCKED, RedstoneMechanism.piston(true, true, false));
    }

    @Test
    void dispenserCooldownAndHopperStepAreBounded() {
        assertFalse(RedstoneMechanism.dispenserFires(0, false));
        assertFalse(RedstoneMechanism.dispenserFires(2, true));
        assertTrue(RedstoneMechanism.dispenserFires(0, true));
        assertEquals(0, RedstoneMechanism.hopperMoved(0));
        assertEquals(1, RedstoneMechanism.hopperMoved(64));
        assertEquals(RedstoneMechanism.HOPPER_TRANSFER_TICKS, 8);
        assertEquals(
                RedstoneMechanism.Kind.PISTON,
                RedstoneMechanism.Kind.parse("Piston").orElseThrow());
        assertTrue(RedstoneMechanism.Kind.parse("unknown").isEmpty());
    }
}
