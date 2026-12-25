package dev.friendai.foundation.spatial;

/**
 * Whether a body can walk in a straight line between two ground nodes, at any horizontal angle.
 *
 * <p>The search builds routes on an eight-connected grid, so an open field crossed at, say, 20 degrees is a
 * staircase of cardinal and diagonal steps. Walking that staircase is a stop-and-aim cycle at every block. This
 * check answers the question a shortcut needs: if the body kept its feet on one constant floor height, would its
 * whole width and height pass through the cells the straight segment covers?
 *
 * <p>It is deliberately stricter than the grid: the body is a box of half-width {@value #HALF_WIDTH}, so a wall,
 * fence or corner beside the line stops the shortcut even where the grid would step past it. Water, hazards and a
 * floor of a different height refuse it too; those are action boundaries the searched steps keep.
 */
public final class StraightWalk {
    /** The companion's horizontal half-width, from its entity box. */
    public static final double HALF_WIDTH = 0.3;
    /** How often the segment is sampled, in blocks. */
    private static final double SAMPLE = 0.25;
    /** How far a body box may overlap a neighbouring column before that column counts. */
    private static final double OVERLAP = 1.0e-4;
    /** How far two floor heights may differ and still count as the same surface. */
    private static final double LEVEL = 1.0e-6;
    /** The longest straight leg a shortcut may produce; longer runs are merged in pieces. */
    public static final int MAX_SHORTCUT_LENGTH = 24;

    private StraightWalk() {}

    /** Whether the body's box clears the straight segment between the centres of {@code from} and {@code to}. */
    public static boolean clear(CellView view, Node from, Node to) {
        return clear(view, from, to, HALF_WIDTH, true);
    }

    /** The same check with an explicit half-width, for tests of narrow spaces. */
    public static boolean clear(CellView view, Node from, Node to, double halfWidth) {
        return clear(view, from, to, halfWidth, true);
    }

    /** The same check, optionally preserving a farmland-avoiding search's detour across sensitive cells. */
    public static boolean clear(CellView view, Node from, Node to, boolean avoidFarmland) {
        return clear(view, from, to, HALF_WIDTH, avoidFarmland);
    }

    public static boolean clear(CellView view, Node from, Node to, double halfWidth, boolean avoidFarmland) {
        if (from.y() != to.y() || from.equals(to)) {
            return false;
        }
        if (!MoveGenerator.standable(view, from) || !MoveGenerator.standable(view, to)) {
            return false;
        }
        double level = MoveGenerator.feetHeight(view, from);
        double x0 = from.x() + 0.5;
        double z0 = from.z() + 0.5;
        double dx = to.x() - from.x();
        double dz = to.z() - from.z();
        double length = Math.hypot(dx, dz);
        int samples = Math.max(1, (int) Math.ceil(length / SAMPLE));
        for (int i = 0; i <= samples; i++) {
            double t = (double) i / samples;
            if (!columnClear(view, x0 + dx * t, z0 + dz * t, from.y(), level, halfWidth, avoidFarmland)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Every block column the body box overlaps at this point must let it through: foot and head free, no water at
     * the feet, a support under it, and the same floor height the whole leg keeps.
     *
     * <p>The box is widened by half a sample step, so a corner that lies between two samples and would clip the body
     * is still seen; the cost is that a passage the body only just fits is walked as searched steps instead.
     */
    private static boolean columnClear(
            CellView view, double x, double z, int feetY, double level, double halfWidth, boolean avoidFarmland) {
        double reach = halfWidth + SAMPLE / 2.0;
        int minX = (int) Math.floor(x - reach + OVERLAP);
        int maxX = (int) Math.floor(x + reach - OVERLAP);
        int minZ = (int) Math.floor(z - reach + OVERLAP);
        int maxZ = (int) Math.floor(z + reach - OVERLAP);
        for (int cx = minX; cx <= maxX; cx++) {
            for (int cz = minZ; cz <= maxZ; cz++) {
                Cell foot = view.at(cx, feetY, cz);
                if (!foot.free() || foot.kind() == Cell.Kind.WATER) {
                    return false;
                }
                if (view.penalty(cx, feetY, cz) > 0.0) {
                    return false;
                }
                if (!view.at(cx, feetY + 1, cz).free()) {
                    return false;
                }
                Cell support = view.at(cx, feetY - 1, cz);
                if (!support.supports() || Math.abs(feetY - 1 + support.top() - level) > LEVEL) {
                    return false;
                }
                if (avoidFarmland
                        && (foot.sensitive()
                                || support.sensitive()
                                || view.at(cx, feetY + 1, cz).sensitive())) {
                    return false;
                }
            }
        }
        return true;
    }
}
