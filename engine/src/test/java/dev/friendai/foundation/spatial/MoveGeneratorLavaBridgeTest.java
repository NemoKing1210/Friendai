package dev.friendai.foundation.spatial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.testutil.GridCellView;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class MoveGeneratorLavaBridgeTest {
    private static final CostModel COSTS = CostModel.DEFAULTS;
    private static final PathGoal FAR = new GoalPoint(99, 99, 99, 0, 0);

    private static Cell lava(boolean placeable) {
        return new Cell(Cell.Kind.LAVA, -1, false, placeable, 0);
    }

    private static GridCellView oneWide(boolean placeable) {
        GridCellView view = new GridCellView("#L#", "...", "...", "...");
        return view.put(new Pos(1, 0, 0), lava(placeable));
    }

    private static GridCellView twoWide(boolean placeable) {
        GridCellView view = new GridCellView("#LL#", "....", "....", "....");
        view.put(new Pos(1, 0, 0), lava(placeable));
        view.put(new Pos(2, 0, 0), lava(placeable));
        return view;
    }

    private static List<PathStep> stepsFrom(GridCellView view, Node from, int placeable) {
        List<PathStep> steps = new ArrayList<>();
        new MoveGenerator(view, COSTS, FAR).neighbours(from, 0, placeable, 0, steps::add);
        return steps;
    }

    private static PathStep lavaStepTo(List<PathStep> steps, int x, int y, int z) {
        for (PathStep step : steps) {
            if (step.move() == Move.LAVA_BRIDGE
                    && step.to().x() == x
                    && step.to().y() == y
                    && step.to().z() == z) {
                return step;
            }
        }
        return null;
    }

    @Test
    void bridgesOneAndTwoCellLavaChannelsWithRealCellCost() {
        PathStep one = lavaStepTo(stepsFrom(oneWide(true), new Node(0, 1, 0), 1), 2, 1, 0);
        assertNotNull(one);
        assertEquals(List.of(new Pos(1, 0, 0)), one.places());
        PathStep two = lavaStepTo(stepsFrom(twoWide(true), new Node(0, 1, 0), 2), 3, 1, 0);
        assertNotNull(two);
        assertEquals(List.of(new Pos(1, 0, 0), new Pos(2, 0, 0)), two.places());
        assertTrue(two.cost() > COSTS.walk() * 3);
    }

    @Test
    void refusesProtectedWideAndUnaffordableChannels() {
        assertNull(
                lavaStepTo(stepsFrom(oneWide(false), new Node(0, 1, 0), 8), 2, 1, 0),
                "a protected or flowing lava cell is not placeable");
        assertNull(
                lavaStepTo(stepsFrom(twoWide(true), new Node(0, 1, 0), 1), 3, 1, 0),
                "two cells cost two carried blocks");
        GridCellView wide = new GridCellView("#LLL#", ".....", ".....", ".....");
        wide.put(new Pos(1, 0, 0), lava(true));
        wide.put(new Pos(2, 0, 0), lava(true));
        wide.put(new Pos(3, 0, 0), lava(true));
        for (PathStep step : stepsFrom(wide, new Node(0, 1, 0), 8)) {
            if (step.move() == Move.LAVA_BRIDGE) {
                throw new AssertionError("a three-cell channel must not be bridged: " + step);
            }
        }
    }

    @Test
    void refusesUnsafeLandingAndHazardAboveLanding() {
        GridCellView unsupported = new GridCellView("#L", ".", ".", ".");
        unsupported.put(new Pos(1, 0, 0), lava(true));
        unsupported.put(new Pos(2, 0, 0), Cell.AIR);
        assertNull(lavaStepTo(stepsFrom(unsupported, new Node(0, 1, 0), 4), 2, 1, 0));
        GridCellView hazardAbove = new GridCellView("#L#", "...", "...", "..^");
        hazardAbove.put(new Pos(1, 0, 0), lava(true));
        assertNull(
                lavaStepTo(stepsFrom(hazardAbove, new Node(0, 1, 0), 4), 2, 1, 0),
                "a hazard directly above the landing refuses the crossing");
    }
}
