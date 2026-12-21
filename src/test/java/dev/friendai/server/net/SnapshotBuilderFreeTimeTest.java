package dev.friendai.server.net;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.friendai.agent.autonomy.FreeTime;
import dev.friendai.agent.autonomy.NeedKind;
import dev.friendai.agent.autonomy.Shift;
import dev.friendai.agent.autonomy.ShiftStopWhen;
import dev.friendai.foundation.companion.CompanionId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SnapshotBuilderFreeTimeTest {
    private static Shift shift(long id, String goal, CompanionId companion) {
        return new Shift(
                id,
                goal,
                List.of(),
                "why",
                0,
                0,
                0,
                false,
                NeedKind.STOCK,
                "purpose",
                "budget",
                ShiftStopWhen.WORK_CONFLICTS,
                companion);
    }

    private static FreeTime twoShifts(CompanionId first, CompanionId second) {
        // The legacy owner shift is the newest one; the per-companion map holds both companions' own shifts.
        java.util.Map<CompanionId, Shift> own = new java.util.LinkedHashMap<>();
        own.put(first, shift(1, "mine stone", first));
        own.put(second, shift(2, "chop wood", second));
        return new FreeTime(
                true,
                FreeTime.Origin.COMMAND,
                "",
                0,
                shift(2, "chop wood", second),
                false,
                3,
                List.of(),
                List.of(),
                Map.of(),
                List.of(),
                own,
                java.util.Set.of(),
                Map.of());
    }

    @Test
    void eachSelectedCompanionShowsItsOwnActivity() {
        CompanionId first = new CompanionId(UUID.randomUUID());
        CompanionId second = new CompanionId(UUID.randomUUID());
        FreeTime state = twoShifts(first, second);

        assertEquals("mine stone", SnapshotBuilder.freeTimeActivity(state, first), "the older sibling's own shift");
        assertEquals("chop wood", SnapshotBuilder.freeTimeActivity(state, second), "the newer sibling's own shift");
    }

    @Test
    void anIdleSelectedCompanionShowsNoBorrowedActivity() {
        CompanionId first = new CompanionId(UUID.randomUUID());
        CompanionId idle = new CompanionId(UUID.randomUUID());
        FreeTime state = twoShifts(first, new CompanionId(UUID.randomUUID()));

        assertEquals(
                "",
                SnapshotBuilder.freeTimeActivity(state, idle),
                "an idle companion must not show a sibling's activity");
    }

    @Test
    void theOwnerWideFallbackStillWorksWithoutASelection() {
        CompanionId first = new CompanionId(UUID.randomUUID());
        FreeTime state = twoShifts(first, first);
        assertEquals("chop wood", SnapshotBuilder.freeTimeActivity(state, null), "the legacy owner-wide shift");
    }
}
