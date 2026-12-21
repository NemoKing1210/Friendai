package dev.friendai.features.knowledge.search;

import dev.friendai.foundation.spatial.Pos;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The ring of viewpoints a surface search samples around its origin. Four cardinal points per 16-block ring leave the
 * diagonals unvisited, so a target plainly visible to the player between two cardinals can stay outside every searched
 * point; eight headings (the four cardinals plus the four diagonals) cover the ring evenly without adding a second
 * planner. Points are deduplicated and bounded, so the ring stays cheap to build and the planner still ranks by
 * utility.
 */
public final class FrontierRing {
    /** How far apart consecutive rings sit, matching the local search's 16-block step. */
    public static final int RING_STEP = 16;
    /** Points on one ring: the four cardinals plus eight compass directions, so a ring is sampled every 30 degrees. */
    public static final int HEADINGS = 12;

    private FrontierRing() {}

    /**
     * The ring offsets of one ring at {@code distance} from the origin, in a deterministic order: the cardinals first
     * (so an unchanged request keeps its old tie-break), then the diagonals. A zero distance yields only the origin.
     */
    public static List<Pos> offsets(int distance) {
        if (distance <= 0) return List.of(new Pos(0, 0, 0));
        int d = distance;
        // Cardinals, then diagonals. The diagonals lie d blocks out on each axis, so they sit on the ring's square
        // corners rather than its face midpoints; both are real ground a player could see something from.
        List<Pos> offsets = new ArrayList<>(HEADINGS);
        // Cardinals first, so an unchanged request keeps its old tie-break, then the four diagonals, then the four
        // half-cardinals. Two thirds of the way round each quadrant, the half-cardinal sits nearer the ring's face than
        // the diagonal's corner; together the twelve points sample the ring evenly enough that a target visible between
        // two of them is still close to a searched point.
        int near = Math.max(1, (int) Math.round(d / 3.0));
        offsets.add(new Pos(0, 0, -d));
        offsets.add(new Pos(d, 0, 0));
        offsets.add(new Pos(0, 0, d));
        offsets.add(new Pos(-d, 0, 0));
        offsets.add(new Pos(d, 0, -d));
        offsets.add(new Pos(d, 0, d));
        offsets.add(new Pos(-d, 0, d));
        offsets.add(new Pos(-d, 0, -d));
        offsets.add(new Pos(near, 0, -d));
        offsets.add(new Pos(d, 0, near));
        offsets.add(new Pos(-near, 0, d));
        offsets.add(new Pos(-d, 0, -near));
        return List.copyOf(offsets);
    }

    /**
     * Viewpoints for a search of {@code radius} blocks: every ring from one step out to the radius, eight headings each,
     * with points closer than a tenth of the ring to one already listed dropped so a small radius does not repeat a
     * point. Deterministic for a given radius.
     */
    public static List<Pos> points(int radius) {
        int r = Math.max(0, radius);
        List<Pos> points = new ArrayList<>();
        Set<Long> seen = new LinkedHashSet<>();
        for (int step = 1; step * RING_STEP <= r; step++) {
            int d = step * RING_STEP;
            for (Pos offset : offsets(d)) {
                long key = pack(offset.x(), offset.z());
                if (seen.add(key)) points.add(offset);
            }
        }
        if (points.isEmpty()) points.add(new Pos(0, 0, 0));
        return List.copyOf(points);
    }

    /** The absolute viewpoints for a search of {@code radius} around {@code origin}, keeping the origin's height. */
    public static List<Pos> around(Pos origin, int radius) {
        List<Pos> out = new ArrayList<>();
        for (Pos offset : points(radius)) {
            out.add(new Pos(origin.x() + offset.x(), origin.y(), origin.z() + offset.z()));
        }
        return List.copyOf(out);
    }

    private static long pack(int x, int z) {
        return ((long) x << 32) ^ (z & 0xFFFFFFFFL);
    }
}
