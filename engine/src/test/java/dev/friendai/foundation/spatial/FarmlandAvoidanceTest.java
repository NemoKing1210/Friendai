package dev.friendai.foundation.spatial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.testutil.GridCellView;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A normal route prefers a short detour around farmland and crops; a farming goal or an on-plot target does not. */
class FarmlandAvoidanceTest {
    private static PathStep stepTo(List<PathStep> steps, Node to) {
        return steps.stream().filter(step -> step.to().equals(to)).findFirst().orElseThrow();
    }

    @Test
    void steppingOntoASensitiveCellCostsMore() {
        // Layer 0 is the floor; the node row is y=1. A sensitive floor at x=1 makes that step costly.
        GridCellView view = new GridCellView("#####", ".....", ".....")
                .put(new Pos(1, 0, 0), new Cell(Cell.Kind.SOLID, 30, false, false, 1.0, true));
        List<PathStep> steps = new ArrayList<>();
        new MoveGenerator(view, CostModel.DEFAULTS, new GoalPoint(99, 99, 99, 0, 0))
                .neighbours(new Node(0, 1, 0), 0, 0, 0, steps::add);
        double walk = CostModel.DEFAULTS.walk();
        assertEquals(
                walk + MoveGenerator.FARM_PENALTY,
                stepTo(steps, new Node(1, 1, 0)).cost(),
                1e-9);
    }

    @Test
    void theGoalCellIsNotPenalized() {
        GridCellView view = new GridCellView("#####", ".....", ".....")
                .put(new Pos(1, 0, 0), new Cell(Cell.Kind.SOLID, 30, false, false, 1.0, true));
        List<PathStep> steps = new ArrayList<>();
        // Goal point at the sensitive cell itself: standing there is the objective, so it is not avoided.
        new MoveGenerator(view, CostModel.DEFAULTS, new GoalPoint(1.5, 1, 0.5, 0.0, 0.0))
                .neighbours(new Node(0, 1, 0), 0, 0, 0, steps::add);
        PathStep toGoal = stepTo(steps, new Node(1, 1, 0));
        assertEquals(CostModel.DEFAULTS.walk(), toGoal.cost(), 1e-9);
    }

    @Test
    void aFarmlandGoalOptsOutOfThePenalty() {
        GridCellView view = new GridCellView("#####", ".....", ".....")
                .put(new Pos(1, 0, 0), new Cell(Cell.Kind.SOLID, 30, false, false, 1.0, true));
        // A GoalReach that opted out (a farming route) pays normal cost over the sensitive cell.
        PathGoal goal = new GoalReach(List.of(new Pos(99, 99, 99)), 2, 1.6, true, false);
        List<PathStep> steps = new ArrayList<>();
        new MoveGenerator(view, CostModel.DEFAULTS, goal).neighbours(new Node(0, 1, 0), 0, 0, 0, steps::add);
        assertEquals(CostModel.DEFAULTS.walk(), stepTo(steps, new Node(1, 1, 0)).cost(), 1e-9);
    }

    @Test
    void searchDetoursAroundAFarmlandStrip() {
        // Two parallel rows of floor (z=0 and z=1) joined at the ends; the z=0 floor at x=2 is farmland, so a route
        // from (0,1,0) to the far side detours through z=1 instead of crossing it.
        GridCellView view = new GridCellView("########/########", "......../........", "......../........");
        view.put(new Pos(2, 0, 0), new Cell(Cell.Kind.SOLID, 30, false, false, 1.0, true));
        // The same row also blocks? No: the strip is only x=2,z=0; the route can go via z=1.
        GoalPoint goal = new GoalPoint(5.5, 1, 0.5, 0.5, 0.5);
        var search =
                new PathSearch(view, CostModel.DEFAULTS, goal, new Node(0, 1, 0), new SearchOptions(20_000, 64, 0, 1));
        var result = search.step(Long.MAX_VALUE, System::nanoTime);
        assertEquals(SearchResult.Status.FOUND, result.status());
        assertTrue(
                result.path().steps().stream().noneMatch(step -> step.to().equals(new Node(2, 1, 0))),
                "the route detours around the farmland: " + result.path().steps());
    }
}
