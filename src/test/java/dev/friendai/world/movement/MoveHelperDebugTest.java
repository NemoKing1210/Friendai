package dev.friendai.world.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** A mover that was never asked to walk anywhere is idle, not out of route. */
class MoveHelperDebugTest {
    @Test
    void idleMoverReportsIdleRatherThanNoRoute() {
        MoveHelper helper = new MoveHelper(1.0, 3.0);
        assertEquals("idle", helper.debugStatus());
    }
}
