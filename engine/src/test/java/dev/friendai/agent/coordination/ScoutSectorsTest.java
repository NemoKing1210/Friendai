package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.companion.CompanionId;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ScoutSectorsTest {
    @Test
    void scoutsGetDistinctSectorsAndCoveredGroundIsSkipped() {
        CompanionId a = CompanionId.create();
        CompanionId b = CompanionId.create();
        var first = ScoutSectors.plan(java.util.List.of(a, b), 1, Set.of(), Set.of());
        assertEquals(2, first.size());
        assertFalse(first.get(0).sector().equals(first.get(1).sector()));

        var covered = Set.of(first.get(0).sector());
        var next = ScoutSectors.plan(java.util.List.of(a, b), 1, covered, Set.of());
        assertTrue(
                next.stream().noneMatch(row -> row.sector().equals(first.get(0).sector())));
        assertTrue(ScoutSectors.usable(new ScoutSectors.Outcome(first.get(0).sector(), true, "iron at 10 64 20", "")));
        assertFalse(ScoutSectors.usable(new ScoutSectors.Outcome(first.get(0).sector(), false, "", "exhausted")));
    }
}
