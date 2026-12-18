package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class CrewFormationTest {
    @Test
    void openSlotsAreDistinctAndConstrainedSlotsFormAFile() {
        List<CrewFormation.Slot> open = CrewFormation.slots(3, false);
        assertEquals(3, open.size());
        for (int i = 0; i < open.size(); i++) {
            for (int j = i + 1; j < open.size(); j++) {
                double gap = Math.hypot(
                        open.get(i).right() - open.get(j).right(),
                        open.get(i).forward() - open.get(j).forward());
                assertTrue(gap >= CrewFormation.OPEN_SPACING - 0.001, "open slots do not overlap: " + gap);
            }
        }
        List<CrewFormation.Slot> file = CrewFormation.slots(3, true);
        assertEquals(3, file.size());
        assertTrue(file.stream().allMatch(CrewFormation.Slot::singleFile));
        assertEquals(0.0, file.getFirst().right());
        assertEquals(-CrewFormation.FILE_SPACING, file.getFirst().forward(), 1e-9);
        assertEquals(-CrewFormation.FILE_SPACING * 2, file.get(1).forward(), 1e-9);
        assertFalse(CrewFormation.validOffset(Double.NaN, 0, 5));
        assertFalse(CrewFormation.validOffset(0, 9, 5));
        assertTrue(CrewFormation.validOffset(1.8, -1.8, 5));
    }

    @Test
    void followerOrderIsStableAndSlotIndexIsClamped() {
        List<String> ordered = CrewFormation.ordered(List.of("b", "a", "c"), java.util.Comparator.naturalOrder());
        assertEquals(List.of("a", "b", "c"), ordered);
        assertEquals(CrewFormation.slots(2, true).getLast(), CrewFormation.slotFor(9, 2, true));
    }
}
