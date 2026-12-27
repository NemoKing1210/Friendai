package dev.friendai.features.construction.base;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.spatial.Pos;
import java.util.List;
import org.junit.jupiter.api.Test;

final class RenovationPlanTest {
    @Test
    void identifiesRemovedCellsMovesAndRetainedRoute() {
        BasePlan.Facility home = new BasePlan.Facility(
                "home",
                BasePlan.FacilityKind.HOME,
                new Pos(0, 64, 0),
                5,
                5,
                5,
                "south",
                BasePlan.Stage.BUILT,
                "house",
                "");
        BasePlan.Facility before = new BasePlan.Facility(
                "workshop",
                BasePlan.FacilityKind.WORKSHOP,
                new Pos(8, 64, 0),
                5,
                5,
                5,
                "south",
                BasePlan.Stage.BUILT,
                "house",
                "");
        BasePlan.Facility after = new BasePlan.Facility(
                "workshop",
                BasePlan.FacilityKind.WORKSHOP,
                new Pos(10, 64, 0),
                7,
                5,
                5,
                "south",
                BasePlan.Stage.PLANNED,
                "house",
                "renovation");
        BasePlan.Corridor road = new BasePlan.Corridor(
                "home to workshop", home.entranceApproach(), before.entranceApproach(), 1, BasePlan.Stage.BUILT);
        BasePlan base = new BasePlan(
                3,
                "Riverside",
                "minecraft:overworld",
                new Pos(8, 64, 8),
                20,
                2,
                8,
                "oak",
                "oak_stairs",
                "oak_log",
                List.of(home, before),
                List.of(road),
                5);
        RenovationPlan.Move move = new RenovationPlan.Move(new Pos(8, 65, 2), new Pos(15, 65, 2), 12);
        RenovationPlan plan = RenovationPlan.of(base, before, after, List.of(move));

        assertFalse(plan.removals().isEmpty(), "old columns outside the proposed footprint are removed");
        assertTrue(plan.removals().contains(new Pos(8, 64, 0)));
        assertFalse(plan.removals().contains(new Pos(12, 64, 0)), "the new footprint is not removed");
        assertEquals(List.of(move), plan.moves());
        assertEquals(after.entranceApproach(), plan.retainedEntrance());
        assertFalse(plan.retainedRoute().isEmpty(), "corridors outside removals stay usable");
        assertTrue(plan.retainedRoute().size() <= RenovationPlan.MAX_ROUTE_CELLS);
    }

    @Test
    void rejectsBadMovesAndCapsRemovals() {
        BasePlan.Facility before = new BasePlan.Facility(
                "workshop",
                BasePlan.FacilityKind.WORKSHOP,
                new Pos(0, 64, 0),
                9,
                9,
                9,
                "south",
                BasePlan.Stage.BUILT,
                "house",
                "");
        BasePlan.Facility after = new BasePlan.Facility(
                "workshop",
                BasePlan.FacilityKind.WORKSHOP,
                new Pos(20, 64, 0),
                9,
                9,
                9,
                "south",
                BasePlan.Stage.PLANNED,
                "house",
                "");
        BasePlan base = new BasePlan(
                1,
                "Base",
                "minecraft:overworld",
                new Pos(0, 64, 0),
                64,
                2,
                8,
                "oak",
                "oak_stairs",
                "oak_log",
                List.of(before),
                List.of(),
                1);
        RenovationPlan plan = RenovationPlan.of(base, before, after, List.of());
        assertTrue(plan.removals().size() <= RenovationPlan.MAX_REMOVALS);
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class, () -> new RenovationPlan.Move(new Pos(0, 64, 0), new Pos(0, 64, 0), 1));
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class, () -> new RenovationPlan.Move(null, new Pos(0, 64, 0), 1));
    }
}
