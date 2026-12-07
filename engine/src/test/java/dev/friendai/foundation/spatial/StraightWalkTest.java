package dev.friendai.foundation.spatial;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.testutil.GridCellView;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class StraightWalkTest {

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

    @Test
    void aShallowLineAcrossAnOpenFieldIsClear() {
        GridCellView view = field(12, 4, List.of());
        // From (0,1,0) to (8,1,3): a 20-degree line the eight-connected grid cannot draw in one step.
        assertTrue(StraightWalk.clear(view, new Node(0, 1, 0), new Node(8, 1, 3)));
    }

    @Test
    void aWallInsideTheBodyWidthStopsTheLine() {
        GridCellView view = field(12, 4, List.of(new int[] {5, 2}));
        assertFalse(
                StraightWalk.clear(view, new Node(0, 1, 0), new Node(8, 1, 3)),
                "the line runs through the wall at x=5 z=2");
    }

    @Test
    void aLineThatNeverComesNearTheWallIsStillClear() {
        GridCellView view = field(12, 4, List.of(new int[] {5, 3}));
        assertTrue(StraightWalk.clear(view, new Node(0, 1, 0), new Node(3, 1, 0)));
    }

    @Test
    void aFenceAtTheCornerStopsAShortcutThatWouldClipIt() {
        char[][] floor = rows(4, 12, '#');
        char[][] feet = rows(4, 12, '.');
        char[][] head = rows(4, 12, '.');
        feet[2][5] = 'F';
        head[2][5] = 'F';
        GridCellView view = new GridCellView(layer(floor), layer(feet), layer(head));
        assertFalse(
                StraightWalk.clear(view, new Node(0, 1, 0), new Node(8, 1, 3)),
                "a corner inside the swept box is refused");
    }

    @Test
    void aSlabFloorAtOneConstantHeightIsWalked() {
        GridCellView view = new GridCellView(
                "____________/____________/____________/____________",
                "............/............/............/............",
                "............/............/............/............");
        assertTrue(
                StraightWalk.clear(view, new Node(0, 1, 0), new Node(8, 1, 3)),
                "a whole slab run keeps the feet at the same height");
    }

    @Test
    void aFloorThatChangesHeightIsNotAShortcut() {
        // Half the run is a slab, half is air: the feet would drop a block, which is a searched step.
        GridCellView view = new GridCellView("____......", "..........", "..........");
        assertFalse(StraightWalk.clear(view, new Node(0, 1, 0), new Node(8, 1, 0)));
    }

    @Test
    void waterAtTheFeetIsAnActionBoundary() {
        GridCellView view = new GridCellView("############", "....~~~~....", "....~~~~....");
        assertFalse(StraightWalk.clear(view, new Node(0, 1, 0), new Node(8, 1, 0)));
    }

    @Test
    void aShorterProbeAroundAnObstacleIsAllowed() {
        GridCellView view =
                field(12, 4, List.of(new int[] {5, 0}, new int[] {5, 1}, new int[] {5, 2}, new int[] {5, 3}));
        assertFalse(StraightWalk.clear(view, new Node(0, 1, 0), new Node(8, 1, 0)));
        assertFalse(StraightWalk.clear(view, new Node(0, 1, 0), new Node(7, 1, 0)));
        assertTrue(
                StraightWalk.clear(view, new Node(4, 1, 0), new Node(4, 1, 3)),
                "a leg that avoids the obstacle is still clear");
    }
}
