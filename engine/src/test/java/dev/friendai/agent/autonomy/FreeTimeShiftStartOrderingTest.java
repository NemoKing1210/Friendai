package dev.friendai.agent.autonomy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.diagnostics.LogEvents;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * A shift's start is written before its plan exists, so the plan's first {@code task.start} can never precede it.
 * The plan id is zero in that record and the end record carries the linked one.
 */
class FreeTimeShiftStartOrderingTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID COMPANION = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Test
    void aStartBeforeThePlanNamesTheShiftAndAnEmptyPlan() {
        var start = FreeTimeLogEvents.start(OWNER, COMPANION, "s1", 0L, "STOCK", "stock for stage WOOD: logs 0/16");

        assertEquals(LogEvents.SHIFT_START, start.event());
        assertEquals("0", start.data().get("plan"));
        assertEquals("STOCK", start.data().get("need"));
        assertEquals("stock for stage WOOD: logs 0/16", start.data().get("goal"));
        assertTrue(start.message().startsWith("shift started:"), start.message());
    }

    @Test
    void anEndAfterLinkingNamesThePlanThatCarriedTheShift() {
        var start = FreeTimeLogEvents.start(OWNER, COMPANION, "s1", 0L, "STOCK", "collect logs");
        var end = FreeTimeLogEvents.end(OWNER, COMPANION, "s1", 12L, true, "DONE", "", "", "");

        assertEquals("0", start.data().get("plan"));
        assertEquals("12", end.data().get("plan"), "the end record carries the linked plan");
        assertTrue(end.message().startsWith("shift ended:"), end.message());
    }
}
