package dev.friendai.features.navigation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class WaterRouteTest {
    private static WaterRoute.Surface surface(Set<String> water, Set<String> land) {
        return new WaterRoute.Surface() {
            @Override
            public boolean water(int x, int z) {
                return water.contains(x + "," + z);
            }

            @Override
            public boolean land(int x, int z) {
                return land.contains(x + "," + z);
            }
        };
    }

    @Test
    void routeGoesAroundAnIslandWithLaunchAndDockBesideLand() {
        Set<String> water = new HashSet<>();
        for (int x = 0; x <= 6; x++) for (int z = 0; z <= 4; z++) water.add(x + "," + z);
        Set<String> land = Set.of("-1,2", "7,2");
        for (int z = 1; z <= 3; z++) water.remove("3," + z);
        WaterRoute.Result result =
                WaterRoute.search(surface(water, land), new WaterRoute.Cell(0, 2), new WaterRoute.Cell(6, 2), 200);
        var found = assertInstanceOf(WaterRoute.Found.class, result);
        assertEquals(new WaterRoute.Cell(0, 2), found.launch());
        assertEquals(new WaterRoute.Cell(6, 2), found.dock());
        assertTrue(
                found.path().stream().noneMatch(c -> c.x() == 3 && c.z() >= 1 && c.z() <= 3),
                "island cells are avoided");
        assertTrue(found.path().size() > 7, "path goes around the island");
        for (int i = 1; i < found.path().size(); i++) {
            var a = found.path().get(i - 1);
            var b = found.path().get(i);
            assertEquals(1, Math.abs(a.x() - b.x()) + Math.abs(a.z() - b.z()), "four-neighbour steps only");
        }
    }

    @Test
    void refusesLandGoalMissingRouteAndBudget() {
        Set<String> water = new HashSet<>(Set.of("0,0", "1,0", "0,1", "1,1", "5,5"));
        Set<String> land = Set.of("0,0");
        WaterRoute.Surface surface = surface(water, land);
        assertEquals(
                WaterRoute.Reason.GOAL_NOT_WATER,
                ((WaterRoute.Refused)
                                WaterRoute.search(surface, new WaterRoute.Cell(0, 0), new WaterRoute.Cell(4, 4), 100))
                        .reason());
        assertEquals(
                WaterRoute.Reason.NO_WATER_ROUTE,
                ((WaterRoute.Refused)
                                WaterRoute.search(surface, new WaterRoute.Cell(0, 0), new WaterRoute.Cell(5, 5), 100))
                        .reason());
        assertEquals(
                WaterRoute.Reason.START_NOT_WATER,
                ((WaterRoute.Refused)
                                WaterRoute.search(surface, new WaterRoute.Cell(9, 9), new WaterRoute.Cell(1, 1), 100))
                        .reason());
        Set<String> line = new HashSet<>(Set.of("0,0", "1,0", "2,0", "3,0", "4,0"));
        var budget = assertInstanceOf(
                WaterRoute.Refused.class,
                WaterRoute.search(surface(line, Set.of()), new WaterRoute.Cell(0, 0), new WaterRoute.Cell(4, 0), 1));
        assertEquals(WaterRoute.Reason.BUDGET_EXHAUSTED, budget.reason());
        var openWater = assertInstanceOf(
                WaterRoute.Refused.class,
                WaterRoute.search(surface(line, Set.of()), new WaterRoute.Cell(0, 0), new WaterRoute.Cell(4, 0), 100));
        assertEquals(
                WaterRoute.Reason.NO_WATER_ROUTE, openWater.reason(), "a route with no bank has no launch or dock");
    }

    @Test
    void boatPlanAccountsForStockAndRetrieval() {
        assertEquals(new WaterRoute.BoatPlan(false, false), WaterRoute.BoatPlan.plan(true, false, false));
        assertEquals(new WaterRoute.BoatPlan(true, true), WaterRoute.BoatPlan.plan(false, true, true));
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class, () -> WaterRoute.BoatPlan.plan(false, false, true));
    }
}
