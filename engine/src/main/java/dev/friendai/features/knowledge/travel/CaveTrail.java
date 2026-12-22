package dev.friendai.features.knowledge.travel;

import java.util.ArrayList;
import java.util.List;

/**
 * Bounded record of a shared cave descent: samples the companion while the owner is nearby underground, collapses
 * detours when a sampled junction is revisited, keeps the newest descent under a node cap, routes back along the
 * trail, and plans a safe dry natural-block staircase when the normal path is blocked.
 */
public final class CaveTrail {
    public static final int MAX_NODES = 256;
    public static final int MAX_STAIRS = 32;

    public record Cell(int x, int y, int z) {
        public long key() {
            return ((long) x << 42) ^ ((long) (y & 0xFFFFF) << 22) ^ (z & 0x3FFFFFL);
        }
    }

    public enum RefusalReason {
        NO_TRAIL,
        NOT_UNDERGROUND,
        PLAYER_BUILT,
        FLUID,
        UNSAFE_DROP,
        NO_HEADROOM,
        TOO_FAR,
        NO_NATURAL_GROUND
    }

    public sealed interface StairResult permits StairPlan, StairRefused {}

    public record StairPlan(List<Cell> steps) implements StairResult {
        public StairPlan {
            steps = List.copyOf(steps);
        }
    }

    public record StairRefused(RefusalReason reason) implements StairResult {}

    /** World facts a staircase cut may consult; no chunk is loaded by the pure planner. */
    public interface BlockProbe {
        boolean naturalSolid(int x, int y, int z);

        boolean fluid(int x, int y, int z);

        boolean airOrPassable(int x, int y, int z);

        boolean playerPlaced(int x, int y, int z);
    }

    private final List<Cell> descent = new ArrayList<>();
    private final int surfaceY;
    private Cell lastSample;

    public CaveTrail(int surfaceY) {
        this.surfaceY = surfaceY;
    }

    /** Samples one position while underground; revisiting a junction removes the detour after it and keeps the loop. */
    public void sample(Cell cell, boolean underground, boolean ownerNearby) {
        if (cell == null || !underground || !ownerNearby) return;
        if (cell.y() >= surfaceY) return;
        if (cell.equals(lastSample)) return;
        lastSample = cell;
        int existing = descent.indexOf(cell);
        if (existing >= 0) {
            while (descent.size() > existing + 1) descent.removeLast();
            return;
        }
        descent.add(cell);
        while (descent.size() > MAX_NODES) descent.removeFirst();
    }

    public List<Cell> nodes() {
        return List.copyOf(descent);
    }

    /**
     * The walk back from the current position along the recorded descent to the earliest surviving cell. The current
     * position is already on the descent when it is the last cell walked, so it is only prepended when absent; adding
     * it again made the route step away from the exit and back before leaving.
     */
    public List<Cell> routeOut(Cell current) {
        if (descent.isEmpty()) return List.of();
        List<Cell> route = new ArrayList<>(descent.size() + 1);
        route.addAll(descent);
        java.util.Collections.reverse(route);
        if (current != null && !route.contains(current)) route.addFirst(current);
        return List.copyOf(route);
    }

    public void clear() {
        descent.clear();
        lastSample = null;
    }

    /**
     * Plans a bounded staircase ascending toward {@code targetY} from {@code start}; every cut cell must be natural
     * solid, dry, passable above and not player-placed. Any violation refuses the whole staircase before a block moves.
     */
    public static StairResult planStairs(BlockProbe probe, Cell start, int targetY, int maxSteps) {
        if (probe == null || start == null) throw new IllegalArgumentException("probe and start required");
        if (start.y() >= targetY) return new StairRefused(RefusalReason.NOT_UNDERGROUND);
        int limit = Math.max(1, Math.min(MAX_STAIRS, maxSteps));
        if (targetY - start.y() > limit) return new StairRefused(RefusalReason.TOO_FAR);
        List<Cell> steps = new ArrayList<>();
        int x = start.x();
        int z = start.z();
        for (int y = start.y(); y < targetY; y++) {
            if (steps.size() >= limit) return new StairRefused(RefusalReason.TOO_FAR);
            int step = steps.size();
            int nx = x + (step % 2 == 0 ? 1 : 0);
            int nz = z + (step % 2 == 0 ? 0 : 1);
            for (int cutY = y; cutY <= y + 1; cutY++) {
                if (probe.playerPlaced(nx, cutY, nz)) return new StairRefused(RefusalReason.PLAYER_BUILT);
                if (probe.fluid(nx, cutY, nz)) return new StairRefused(RefusalReason.FLUID);
                if (!probe.airOrPassable(nx, cutY, nz) && !probe.naturalSolid(nx, cutY, nz)) {
                    return new StairRefused(RefusalReason.NO_HEADROOM);
                }
            }
            if (!probe.naturalSolid(nx, y - 1, nz)) return new StairRefused(RefusalReason.NO_NATURAL_GROUND);
            if (!probe.airOrPassable(nx, y + 1, nz)) return new StairRefused(RefusalReason.NO_HEADROOM);
            steps.add(new Cell(nx, y, nz));
            x = nx;
            z = nz;
        }
        return new StairPlan(steps);
    }
}
