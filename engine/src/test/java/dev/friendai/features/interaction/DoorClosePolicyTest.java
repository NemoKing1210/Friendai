package dev.friendai.features.interaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class DoorClosePolicyTest {
    private static DoorClosePolicy.Opened door(boolean byRoute, boolean wooden, boolean gate) {
        return new DoorClosePolicy.Opened(1, 64, 2, "minecraft:overworld", 10L, byRoute, wooden, gate);
    }

    private static DoorClosePolicy.Check check(
            boolean open, boolean powered, boolean occupied, boolean passed, boolean hold) {
        return new DoorClosePolicy.Check(open, powered, occupied, hold, false, passed, true);
    }

    @Test
    void remembersOnlyRouteOpenedDoorsAndCapsOldest() {
        List<DoorClosePolicy.Entry> entries = List.of();
        entries = DoorClosePolicy.remember(entries, door(false, true, false));
        assertTrue(entries.isEmpty(), "a door already open before us is never tracked");
        entries = DoorClosePolicy.remember(entries, door(true, true, false));
        assertEquals(1, entries.size());
        entries = DoorClosePolicy.remember(entries, door(true, true, false));
        assertEquals(1, entries.size(), "repeat position replaces instead of duplicating");
        for (int i = 0; i < DoorClosePolicy.MAX_TRACKED + 4; i++) {
            entries = DoorClosePolicy.remember(
                    entries,
                    new DoorClosePolicy.Opened(i + 10, 64, 0, "minecraft:overworld", 20L + i, true, true, false));
        }
        assertEquals(DoorClosePolicy.MAX_TRACKED, DoorClosePolicy.size(entries));
    }

    @Test
    void closesOncePassedAndClearAndForgetsOnExclusions() {
        var entry = new DoorClosePolicy.Entry(door(true, true, false), 0);
        assertEquals(
                DoorClosePolicy.Decision.CLOSE,
                DoorClosePolicy.evaluate(entry, check(true, false, false, true, false))
                        .decision());
        assertEquals(
                DoorClosePolicy.Decision.WAIT,
                DoorClosePolicy.evaluate(entry, check(true, false, true, true, false))
                        .decision());
        assertEquals(
                DoorClosePolicy.Decision.FORGET,
                DoorClosePolicy.evaluate(entry, check(false, false, false, true, false))
                        .decision(),
                "already closed");
        assertEquals(
                DoorClosePolicy.Decision.FORGET,
                DoorClosePolicy.evaluate(entry, check(true, true, false, true, false))
                        .decision(),
                "powered");
        assertEquals(
                DoorClosePolicy.Decision.FORGET,
                DoorClosePolicy.evaluate(entry, check(true, false, false, false, false))
                        .decision(),
                "companion has not passed");
        assertEquals(
                DoorClosePolicy.Decision.FORGET,
                DoorClosePolicy.evaluate(entry, check(true, false, false, true, true))
                        .decision(),
                "room hold owns the door");
        assertEquals(
                DoorClosePolicy.Decision.FORGET,
                DoorClosePolicy.evaluate(
                                new DoorClosePolicy.Entry(door(false, true, false), 0),
                                check(true, false, false, true, false))
                        .decision(),
                "foreign-opened door");
        var blocked = new DoorClosePolicy.Entry(door(true, false, true), DoorClosePolicy.MAX_BLOCKED_RETRIES);
        assertEquals(
                DoorClosePolicy.Decision.FORGET,
                DoorClosePolicy.evaluate(blocked, check(true, false, true, true, false))
                        .decision());
        var gate = new DoorClosePolicy.Entry(door(true, false, true), 4);
        assertEquals(
                DoorClosePolicy.Decision.CLOSE,
                DoorClosePolicy.evaluate(gate, check(true, false, false, true, false))
                        .decision());
        assertEquals(0, DoorClosePolicy.remove(List.of(entry), entry.opened()).size());
    }
}
