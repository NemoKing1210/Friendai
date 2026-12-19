package dev.friendai.foundation.spatial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.testutil.GridCellView;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CellPenaltyTest {

    private static CellView penalized(GridCellView base, Pos cell, double penalty) {
        return new CellView() {
            @Override
            public Cell at(int x, int y, int z) {
                return base.at(x, y, z);
            }

            @Override
            public double penalty(int x, int y, int z) {
                return x == cell.x() && y == cell.y() && z == cell.z() ? penalty : 0.0;
            }
        };
    }

    @Test
    void walkIntoPenalizedCellCostsThePenalty() {
        GridCellView flat = new GridCellView("###/###", ".../...", ".../...");
        CellView view = penalized(flat, new Pos(1, 1, 0), 100.0);
        List<PathStep> steps = new ArrayList<>();
        new MoveGenerator(view, CostModel.DEFAULTS, new GoalPoint(99, 99, 99, 0, 0))
                .neighbours(new Node(0, 1, 0), 0, 0, 0, steps::add);
        PathStep east = steps.stream()
                .filter(step -> step.to().equals(new Node(1, 1, 0)))
                .findFirst()
                .orElseThrow();
        assertEquals(CostModel.DEFAULTS.walk() + 100.0, east.cost(), 1e-9);
    }

    @Test
    void searchDetoursAroundPenalizedCell() {
        GridCellView flat = new GridCellView("#######/#######", "......./.......", "......./.......");
        CellView view = penalized(flat, new Pos(2, 1, 0), 100.0);
        GoalPoint goal = new GoalPoint(6.5, 1, 0.5, 0.5, 0.5);
        PathSearch search =
                new PathSearch(view, CostModel.DEFAULTS, goal, new Node(1, 1, 0), new SearchOptions(20_000, 64, 0, 1));
        SearchResult result = search.step(Long.MAX_VALUE, System::nanoTime);
        assertEquals(SearchResult.Status.FOUND, result.status());
        assertTrue(
                result.path().steps().stream().noneMatch(step -> step.to().equals(new Node(2, 1, 0))),
                "the route detours around the penalized cell");
    }

    @Test
    void straightShortcutRefusesPenalizedColumn() {
        GridCellView flat = new GridCellView("#####", ".....", ".....");
        Node from = new Node(0, 1, 0);
        Node to = new Node(4, 1, 0);
        assertTrue(StraightWalk.clear(flat, from, to));
        assertFalse(StraightWalk.clear(penalized(flat, new Pos(2, 1, 0), 100.0), from, to));
    }
}
