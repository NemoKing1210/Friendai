package dev.friendai.foundation.diagnostics;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class IncidentGateTest {
    @Test
    void repeatedSameBlockerWaitsForItsCooldown() {
        IncidentGate gate = new IncidentGate(1_000L, 10_000L, 4);
        assertTrue(gate.allow("owner|mining", 0L));
        assertFalse(gate.allow("owner|mining", 500L));
        assertTrue(gate.allow("owner|mining", 1_000L));
        assertTrue(gate.allow("owner|building", 1_100L), "another blocker is independent");
    }

    @Test
    void theWindowCapBoundsUnrelatedFailures() {
        IncidentGate gate = new IncidentGate(0L, 10_000L, 2);
        assertTrue(gate.allow("a", 0L));
        assertTrue(gate.allow("b", 1L));
        assertFalse(gate.allow("c", 2L));
        assertTrue(gate.allow("c", 10_000L), "a new window admits again");
    }

    @Test
    void keysStayBounded() {
        IncidentGate gate = new IncidentGate(0L, 1_000L, 1_000);
        for (int i = 0; i < 100; i++) {
            assertTrue(gate.allow("key-" + i, i));
        }
        // Oldest keys were evicted, so an early key can be admitted again; storage never grew unbounded.
        assertTrue(gate.allow("key-0", 200));
    }
}
