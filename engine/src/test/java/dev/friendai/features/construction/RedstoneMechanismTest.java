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
        assertEquals(
                RedstoneMechanism.Kind.SORTER,
                RedstoneMechanism.Kind.parse("Sorter").orElseThrow());
    }

    @Test
    void sorterBaselineAndTriggerSignalsMatchVanillaComparator() {
        assertEquals(2, RedstoneMechanism.containerSignal(45));
        assertEquals(3, RedstoneMechanism.containerSignal(46));
        assertEquals(RedstoneMechanism.SORTER_BASELINE_SIGNAL, RedstoneMechanism.containerSignal(45));
        assertEquals(RedstoneMechanism.SORTER_TRIGGER_SIGNAL, RedstoneMechanism.containerSignal(46));
        assertEquals(0, RedstoneMechanism.containerSignal(0));
        assertEquals(15, RedstoneMechanism.containerSignal(320));
    }

    @Test
    void sorterFilterLeavesRoomForOneMatchingMerge() {
        var classic = RedstoneMechanism.sorterFilter(64, 64).orElseThrow();
        assertEquals(41, classic.targetCount());
        assertEquals(4, java.util.Arrays.stream(classic.fillerSlotsCopy()).sum());
        for (int count : classic.fillerSlotsCopy()) assertEquals(1, count);

        var smallStacks = RedstoneMechanism.sorterFilter(16, 64).orElseThrow();
        assertEquals(15, smallStacks.targetCount());
        assertEquals(30, java.util.Arrays.stream(smallStacks.fillerSlotsCopy()).sum());
        for (int count : smallStacks.fillerSlotsCopy()) assertTrue(count >= 1 && count <= 64);

        assertTrue(RedstoneMechanism.sorterFilter(1, 64).isEmpty());
        assertTrue(RedstoneMechanism.sorterFilter(2, 8).isEmpty());
        assertTrue(RedstoneMechanism.sorterFilter(64, 1).isEmpty());
        assertTrue(RedstoneMechanism.complete(RedstoneMechanism.Kind.SORTER, false, false, false, true));
        assertFalse(RedstoneMechanism.complete(RedstoneMechanism.Kind.SORTER, true, true, true, false));
    }
}
