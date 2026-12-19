package dev.friendai.features.construction.blueprint;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Deterministic candidate offsets around a requested building anchor, nearest first. The Minecraft adapter supplies
 * the world facts for each candidate and picks the first one whose preflight passes; this class only owns the order,
 * so preview and build start from the same candidate list.
 */
public final class SiteSearch {
    /** One horizontal shift applied to the candidate origin. */
    public record Offset(int dx, int dz) {}

    /** Maximum candidates one search tries, so a blocked area never scans the world indefinitely. */
    public static final int DEFAULT_MAX_CANDIDATES = 9;

    private SiteSearch() {}

    /**
     * The zero offset followed by rings of offsets at {@code step} spacing, ordered by squared distance and then by
     * a fixed (dx, dz) order. At most {@code maxCandidates} offsets are returned.
     */
    public static List<Offset> candidates(int step, int maxCandidates) {
        int stride = Math.max(1, step);
        int limit = Math.max(1, maxCandidates);
        List<Offset> offsets = new ArrayList<>(limit);
        offsets.add(new Offset(0, 0));
        int ring = 1;
        while (offsets.size() < limit && ring <= 32) {
            int r = ring * stride;
            List<Offset> current = new ArrayList<>();
            for (int dx = -r; dx <= r; dx += stride) {
                for (int dz = -r; dz <= r; dz += stride) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) {
                        continue;
                    }
                    current.add(new Offset(dx, dz));
                }
            }
            current.sort(Comparator.comparingInt((Offset o) -> o.dx() * o.dx() + o.dz() * o.dz())
                    .thenComparingInt(Offset::dx)
                    .thenComparingInt(Offset::dz));
            for (Offset offset : current) {
                if (offsets.size() >= limit) {
                    break;
                }
                offsets.add(offset);
            }
            ring++;
        }
        return List.copyOf(offsets);
    }

    /**
     * The base Y for a footprint whose sampled ground heights are {@code heights}: the heightmap value at the centre
     * when it keeps the deepest foundation within the cap, otherwise lowered towards the lowest sampled ground so no
     * column needs more than {@code maxFoundation} fill blocks. A cut above the base is cleared by the site pass.
     */
    public static int baseY(int centreHeight, int[] heights, int maxFoundation) {
        int min = centreHeight;
        for (int height : heights) {
            min = Math.min(min, height);
        }
        int cap = Math.max(0, maxFoundation);
        return Math.min(centreHeight, min + cap);
    }
}
