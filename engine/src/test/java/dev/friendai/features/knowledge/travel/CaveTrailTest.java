package dev.friendai.features.knowledge.travel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class CaveTrailTest {
    @Test
    void samplesUndergroundOnlyCollapsesDetoursAndCapsNodes() {
        CaveTrail trail = new CaveTrail(64);
        trail.sample(new CaveTrail.Cell(0, 30, 0), true, true);
        trail.sample(new CaveTrail.Cell(1, 30, 0), true, true);
        trail.sample(new CaveTrail.Cell(2, 30, 0), true, true);
        trail.sample(new CaveTrail.Cell(1, 30, 0), true, true);
        assertEquals(
                List.of(new CaveTrail.Cell(0, 30, 0), new CaveTrail.Cell(1, 30, 0)),
                trail.nodes(),
                "revisiting a junction removes the detour after it");
        trail.sample(new CaveTrail.Cell(9, 64, 9), false, true);
        trail.sample(new CaveTrail.Cell(9, 30, 9), true, false);
        assertEquals(2, trail.nodes().size());
        for (int i = 0; i < CaveTrail.MAX_NODES + 20; i++) {
            trail.sample(new CaveTrail.Cell(i + 100, 20, i), true, true);
        }
        assertEquals(CaveTrail.MAX_NODES, trail.nodes().size());
        List<CaveTrail.Cell> route = trail.routeOut(new CaveTrail.Cell(999, 20, 999));
        assertEquals(new CaveTrail.Cell(999, 20, 999), route.getFirst());
        assertEquals(trail.nodes().getLast(), route.get(1));
    }

    @Test
    void aCurrentPositionAlreadyOnTheDescentIsNotPrependedAgain() {
        CaveTrail trail = new CaveTrail(64);
        CaveTrail.Cell a = new CaveTrail.Cell(0, 30, 0);
        CaveTrail.Cell b = new CaveTrail.Cell(1, 29, 0);
        CaveTrail.Cell c = new CaveTrail.Cell(2, 28, 0);
        CaveTrail.Cell d = new CaveTrail.Cell(3, 27, 0);
        for (CaveTrail.Cell cell : java.util.List.of(a, b, c, d)) trail.sample(cell, true, true);

        // The descent is the recorded walk a -> b -> c -> d; from d the way out is the reverse of that walk.
        java.util.List<CaveTrail.Cell> route = trail.routeOut(d);

        assertEquals(java.util.List.of(d, c, b, a), route, "the walk out is the reversed descent");
        for (CaveTrail.Cell cell : java.util.List.of(a, b, c, d)) {
            assertEquals(
                    route.indexOf(cell),
                    route.lastIndexOf(cell),
                    "a position already on the descent must appear once: " + route);
        }
    }

    @Test
    void stairPlanNeedsDryNaturalGroundAndRefusesPlayerBuiltFluidAndUnsafeDrops() {
        CaveTrail.Cell start = new CaveTrail.Cell(0, 30, 1);
        CaveTrail.BlockProbe open = new CaveTrail.BlockProbe() {
            @Override
            public boolean naturalSolid(int x, int y, int z) {
                return y <= 32;
            }

            @Override
            public boolean fluid(int x, int y, int z) {
                return false;
            }

            @Override
            public boolean airOrPassable(int x, int y, int z) {
                return y > 30;
            }

            @Override
            public boolean playerPlaced(int x, int y, int z) {
                return false;
            }
        };
        var plan = assertInstanceOf(CaveTrail.StairPlan.class, CaveTrail.planStairs(open, start, 33, 8));
        assertEquals(3, plan.steps().size());
        assertEquals(33, plan.steps().getLast().y() + 1);

        CaveTrail.BlockProbe built = new CaveTrail.BlockProbe() {
            @Override
            public boolean naturalSolid(int x, int y, int z) {
                return y <= 30;
            }

            @Override
            public boolean fluid(int x, int y, int z) {
                return false;
            }

            @Override
            public boolean airOrPassable(int x, int y, int z) {
                return y > 30;
            }

            @Override
            public boolean playerPlaced(int x, int y, int z) {
                return x == 1 && y == 31;
            }
        };
        assertEquals(
                CaveTrail.RefusalReason.PLAYER_BUILT,
                ((CaveTrail.StairRefused) CaveTrail.planStairs(built, start, 32, 8)).reason());

        CaveTrail.BlockProbe fluid = new CaveTrail.BlockProbe() {
            @Override
            public boolean naturalSolid(int x, int y, int z) {
                return y <= 30;
            }

            @Override
            public boolean fluid(int x, int y, int z) {
                return y == 31;
            }

            @Override
            public boolean airOrPassable(int x, int y, int z) {
                return y > 31;
            }

            @Override
            public boolean playerPlaced(int x, int y, int z) {
                return false;
            }
        };
        assertEquals(
                CaveTrail.RefusalReason.FLUID,
                ((CaveTrail.StairRefused) CaveTrail.planStairs(fluid, start, 32, 8)).reason());

        assertEquals(
                CaveTrail.RefusalReason.TOO_FAR,
                ((CaveTrail.StairRefused) CaveTrail.planStairs(open, start, 40, 4)).reason());
        assertEquals(
                CaveTrail.RefusalReason.NOT_UNDERGROUND,
                ((CaveTrail.StairRefused) CaveTrail.planStairs(open, start, 30, 4)).reason());

        CaveTrail.BlockProbe hole = new CaveTrail.BlockProbe() {
            @Override
            public boolean naturalSolid(int x, int y, int z) {
                return false;
            }

            @Override
            public boolean fluid(int x, int y, int z) {
                return false;
            }

            @Override
            public boolean airOrPassable(int x, int y, int z) {
                return true;
            }

            @Override
            public boolean playerPlaced(int x, int y, int z) {
                return false;
            }
        };
        assertEquals(
                CaveTrail.RefusalReason.NO_NATURAL_GROUND,
                ((CaveTrail.StairRefused) CaveTrail.planStairs(hole, start, 32, 8)).reason());
        assertTrue(!CaveTrail.planStairs(open, start, 32, 8).toString().contains("PLAYER"));
    }
}
