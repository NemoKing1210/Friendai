package dev.friendai.foundation.spatial;

/**
 * Whether the body's real box clears a cell it is about to jump into.
 *
 * <p>The grid admits a jump by the destinations of its cells, but the body is a box of half-width {@value
 * #HALF_WIDTH} and height {@value #HEIGHT}: an off-centre body under an overhang hits its head before it rises a
 * block, which is the loop the executor used to replay. This check samples the box as it would stand at its current
 * point, optionally lifted by a jump, and asks that every cell it overlaps is free.
 */
public final class BodyClearance {
    /** The companion's horizontal half-width, from its entity box. */
    public static final double HALF_WIDTH = StraightWalk.HALF_WIDTH;
    /** The companion's height, from its entity box. */
    public static final double HEIGHT = 1.8;
    /** How far a body box may overlap a neighbouring cell before that cell counts. */
    private static final double OVERLAP = 1.0e-4;
    /**
     * The same inset for the vertical faces. The feet rest exactly on the support's top, which touches the cell below
     * without entering it; a clipping test with only {@link #OVERLAP} would count that support as an obstruction.
     */
    private static final double VERTICAL_INSET = 0.01;

    private BodyClearance() {}

    /** Whether the body at these feet fits without moving. */
    public static boolean fits(CellView view, double x, double feetY, double z) {
        return rise(view, x, feetY, z, 0.0);
    }

    /**
     * Whether the body at these feet fits after rising {@code rise} blocks. A closed door is not free: a body that
     * rises into the door's panel collides with it until it is opened.
     */
    public static boolean rise(CellView view, double x, double feetY, double z, double rise) {
        double bottom = feetY;
        double top = feetY + Math.max(0.0, rise) + HEIGHT;
        int minY = (int) Math.floor(bottom + VERTICAL_INSET);
        int maxY = (int) Math.floor(top - VERTICAL_INSET);
        int minX = (int) Math.floor(x - HALF_WIDTH + OVERLAP);
        int maxX = (int) Math.floor(x + HALF_WIDTH - OVERLAP);
        int minZ = (int) Math.floor(z - HALF_WIDTH + OVERLAP);
        int maxZ = (int) Math.floor(z + HALF_WIDTH - OVERLAP);
        for (int cx = minX; cx <= maxX; cx++) {
            for (int cz = minZ; cz <= maxZ; cz++) {
                for (int cy = minY; cy <= maxY; cy++) {
                    if (!view.at(cx, cy, cz).free()) {
                        return false;
                    }
                }
            }
        }
        return true;
    }
}
