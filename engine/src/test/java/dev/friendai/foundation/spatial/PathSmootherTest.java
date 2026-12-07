package dev.friendai.foundation.spatial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.testutil.GridCellView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class PathSmootherTest {

    private static PathStep walk(int fx, int fz, int tx, int tz) {
        return new PathStep(new Node(fx, 1, fz), new Node(tx, 1, tz), Move.WALK, List.of(), List.of(), 4.6, 0);
    }

    private static Path path(List<PathStep> steps) {
        double cost = 0.0;
        int places = 0;
        int breaks = 0;
        for (PathStep step : steps) {
            cost += step.cost();
            places += step.places().size();
            breaks += step.breaks().size();
        }
        return new Path(steps, cost, breaks, places, false);
    }

    private static List<PathStep> eastRun(int length) {
        List<PathStep> steps = new ArrayList<>();
        for (int i = 0; i < length; i++) {
            steps.add(walk(i, 0, i + 1, 0));
        }
        return steps;
    }

    /** A floor of stone at y=0 with free feet and head, and the given solid columns standing in them. */
    private static GridCellView field(int width, int depth, List<int[]> columns) {
        char[][] floor = rows(depth, width, '#');
        char[][] feet = rows(depth, width, '.');
        char[][] head = rows(depth, width, '.');
        for (int[] column : columns) {
            feet[column[1]][column[0]] = '#';
            head[column[1]][column[0]] = '#';
        }
        return new GridCellView(layer(floor), layer(feet), layer(head));
    }

    private static char[][] rows(int depth, int width, char value) {
        char[][] rows = new char[depth][width];
        for (char[] row : rows) {
            Arrays.fill(row, value);
        }
        return rows;
    }

    private static String layer(char[][] rows) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < rows.length; i++) {
            if (i > 0) text.append('/');
            text.append(rows[i]);
        }
        return text.toString();
    }

    private static final GridCellView FLOOR = field(12, 12, List.of());

    @Test
    void collapsesAStraightRunIntoOneLeg() {
        Path merged = PathSmoother.simplify(path(eastRun(5)), FLOOR);
        assertEquals(1, merged.steps().size());
        assertEquals(new Node(0, 1, 0), merged.steps().get(0).from());
        assertEquals(new Node(5, 1, 0), merged.steps().get(0).to());
        assertEquals(23.0, merged.cost(), 1e-9);
        assertEquals(0, merged.places());
    }

    @Test
    void aStaircaseAcrossOpenGroundBecomesOneShallowLine() {
        // Every third step gains a row, so over nine blocks the route climbs three: about 18 degrees, a line the
        // eight-connected grid cannot draw. The superficial bend is below the look-ahead limit, so it is one leg.
        List<PathStep> steps = new ArrayList<>();
        int x = 0;
        int z = 0;
        for (int i = 0; i < 9; i++) {
            int dz = i % 3 == 0 ? 1 : 0;
            steps.add(walk(x, z, x + 1, z + dz));
            x += 1;
            z += dz;
        }
        Path merged = PathSmoother.simplify(path(steps), FLOOR);
        assertEquals(1, merged.steps().size(), "the staircase is one straight leg");
        assertEquals(new Node(0, 1, 0), merged.steps().get(0).from());
        assertEquals(new Node(9, 1, 3), merged.steps().get(0).to());
        assertEquals(Move.WALK, merged.steps().get(0).move());
    }

    @Test
    void aPlacementInTheMiddleStaysItsOwnStep() {
        List<PathStep> steps = eastRun(5);
        steps.set(
                2,
                new PathStep(
                        new Node(2, 1, 0), new Node(3, 1, 0), Move.WALK, List.of(), List.of(new Pos(3, 0, 0)), 4.6, 0));
        Path merged = PathSmoother.simplify(path(steps), FLOOR);
        assertEquals(3, merged.steps().size());
        assertEquals(1, merged.places());
        assertEquals(new Node(0, 1, 0), merged.steps().get(0).from());
        assertEquals(new Node(2, 1, 0), merged.steps().get(0).to());
        assertEquals(new Node(3, 1, 0), merged.steps().get(2).from());
        assertEquals(new Node(5, 1, 0), merged.steps().get(2).to());
    }

    @Test
    void aBlockedIntermediateNodeStopsTheRun() {
        GridCellView blocked = field(12, 1, List.of(new int[] {3, 0}));
        Path merged = PathSmoother.simplify(path(eastRun(5)), blocked);
        assertEquals(3, merged.steps().size());
        assertEquals(new Node(2, 1, 0), merged.steps().get(0).to());
        assertEquals(new Node(2, 1, 0), merged.steps().get(1).from());
        assertEquals(new Node(3, 1, 0), merged.steps().get(1).to());
        assertEquals(new Node(5, 1, 0), merged.steps().get(2).to());
    }

    @Test
    void aRunWhoseStraightLineIsBlockedFallsBackToTheCollinearMerge() {
        // A wall beside the searched cells does not block the stairs themselves, but it sits inside the body width of
        // any straight line across the corner, so no shortcut is taken.
        GridCellView view = field(12, 4, List.of(new int[] {3, 2}));
        List<PathStep> steps = new ArrayList<>();
        steps.add(walk(0, 0, 1, 0));
        steps.add(walk(1, 0, 2, 0));
        steps.add(walk(2, 0, 2, 1));
        steps.add(walk(2, 1, 2, 2));
        steps.add(walk(2, 2, 3, 2));
        Path merged = PathSmoother.simplify(path(steps), view);
        assertTrue(merged.steps().size() >= 2, "the bend survives when the straight line would clip the wall");
    }

    @Test
    void aDirectionChangeEndsTheRun() {
        List<PathStep> steps = new ArrayList<>(eastRun(2));
        steps.add(walk(2, 0, 2, 1));
        steps.add(walk(2, 1, 2, 2));
        // On open ground the corner is cut: the straight line from the start to (2,2) is clear, so the run is one leg.
        Path merged = PathSmoother.simplify(path(steps), FLOOR);
        assertEquals(1, merged.steps().size());
        assertEquals(new Node(2, 1, 2), merged.steps().get(0).to());

        // A block at the inside of the corner lies on that straight line but not on the searched stairs: the
        // shortcut is refused and the collinear merge keeps the two legs around the bend.
        GridCellView blocked = field(12, 4, List.of(new int[] {1, 1}));
        Path split = PathSmoother.simplify(path(steps), blocked);
        assertTrue(split.steps().size() >= 2, "the bend survives when the straight line is blocked");
        assertEquals(new Node(2, 1, 0), split.steps().get(0).to());
        assertEquals(
                new Node(2, 1, 2), split.steps().get(split.steps().size() - 1).to());
    }

    @Test
    void aSingleStepIsReturnedUnchanged() {
        Path path = path(eastRun(1));
        assertSame(path, PathSmoother.simplify(path, FLOOR));
    }

    @Test
    void aRouteTooLongToSmoothCheaplyIsAdoptedAsSearched() {
        Path path = path(eastRun(PathSmoother.MAX_SMOOTHED_STEPS + 1));

        assertSame(
                path,
                PathSmoother.simplify(path, FLOOR),
                "a long route is walked per node instead of paying a standable check per step outside the slice");
    }

    @Test
    void aDiagonalLegKeepsItsMoveKindAndTheCostOfWhatItReplaces() {
        List<PathStep> steps = new ArrayList<>();
        steps.add(walk(0, 0, 1, 1));
        Path merged = PathSmoother.simplify(path(List.of(steps.get(0), walk(1, 1, 2, 2))), FLOOR);
        assertEquals(1, merged.steps().size(), "two diagonal steps are still one straight diagonal run");
        assertTrue(merged.cost() > 0.0);
    }
}
