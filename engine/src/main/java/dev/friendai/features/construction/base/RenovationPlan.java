package dev.friendai.features.construction.base;

import dev.friendai.foundation.spatial.Pos;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure renovation scope for one occupied base facility: the old and proposed footprints, the cells that leave the
 * building, the approved container moves and the route that stays usable. The world adapter fills container positions
 * and counts; this value never touches blocks or inventories.
 */
public record RenovationPlan(
        long baseId,
        String baseName,
        long baseRevision,
        BasePlan.Facility before,
        BasePlan.Facility after,
        List<Pos> removals,
        List<Move> moves,
        Pos retainedEntrance,
        List<Pos> retainedRoute) {
    public static final int MAX_REMOVALS = 2048;
    public static final int MAX_ROUTE_CELLS = 2048;
    public static final int MAX_MOVES = 16;

    /** One container's contents moving from a source outside the new footprint to an eligible replacement inside it. */
    public record Move(Pos source, Pos destination, int itemCount) {
        public Move {
            if (source == null || destination == null) throw new IllegalArgumentException("a move needs both ends");
            if (source.equals(destination)) throw new IllegalArgumentException("the source and destination match");
            itemCount = Math.max(0, itemCount);
        }
    }

    public RenovationPlan {
        baseName = baseName == null ? "" : baseName;
        removals = removals == null ? List.of() : List.copyOf(removals);
        moves = moves == null ? List.of() : List.copyOf(moves);
        retainedRoute = retainedRoute == null ? List.of() : List.copyOf(retainedRoute);
    }

    /** Builds the geometry-only plan; the caller adds container moves discovered in the live world. */
    public static RenovationPlan of(
            BasePlan base, BasePlan.Facility before, BasePlan.Facility after, List<Move> moves) {
        if (base == null || before == null || after == null) {
            throw new IllegalArgumentException("base, before and after facilities are required");
        }
        List<Pos> removals = new ArrayList<>();
        for (int x = before.minX(); x <= before.maxX(); x++) {
            for (int y = before.minY(); y <= before.maxY(); y++) {
                for (int z = before.minZ(); z <= before.maxZ(); z++) {
                    Pos pos = new Pos(x, y, z);
                    if (inside(after, pos)) continue;
                    if (removals.size() >= MAX_REMOVALS) break;
                    removals.add(pos);
                }
            }
        }
        Set<Pos> removed = new HashSet<>(removals);
        List<Pos> route = new ArrayList<>();
        if (after != null && after.entranceApproach() != null) {
            for (BasePlan.Corridor corridor : base.corridors()) {
                for (Pos cell : corridor.cells()) {
                    if (removed.contains(cell)) continue;
                    if (route.size() >= MAX_ROUTE_CELLS) break;
                    if (!route.contains(cell)) route.add(cell);
                }
            }
        }
        return new RenovationPlan(
                base.id(),
                base.name(),
                base.revision(),
                before,
                after,
                removals,
                moves,
                after.entranceApproach(),
                route);
    }

    private static boolean inside(BasePlan.Facility facility, Pos pos) {
        return pos.x() >= facility.minX()
                && pos.x() <= facility.maxX()
                && pos.y() >= facility.minY()
                && pos.y() <= facility.maxY()
                && pos.z() >= facility.minZ()
                && pos.z() <= facility.maxZ();
    }
}
