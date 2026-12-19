package dev.friendai.features.construction.minecraft.build;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.construction.blueprint.Blueprint;
import dev.friendai.features.construction.blueprint.SiteSearch;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Picks the build site used by both {@code preview_structure} and {@code build_structure}. With an explicit origin
 * the legacy placement is returned unchanged; without one the site in front of the owner is tried first, and only
 * when its preflight refuses does the finder try nearby origins and a base height that keeps the foundation within
 * the cap. The search is deterministic for the same anchor and world, so preview and build agree.
 */
public final class SiteFinder {
    /** No search is attempted for a footprint bigger than this; the first candidate's report speaks for itself. */
    private static final int SEARCH_CELL_LIMIT = 2048;

    private SiteFinder() {}

    /** The chosen placement and the preflight report for it. */
    public record Result(Placement.PlacedBlueprint placed, Site.SiteReport report, boolean searched) {
        public Result {
            if (placed == null || report == null) {
                throw new IllegalArgumentException("a site result needs a placement and a report");
            }
        }
    }

    /** The ownership predicate for one candidate placement. */
    @FunctionalInterface
    public interface Owned {
        Predicate<BlockPos> forPlacement(Placement.PlacedBlueprint placed);

        Owned NONE = placed -> pos -> false;
    }

    public static Result choose(
            Blueprint blueprint, BlockPos requested, Direction facing, CompanionEntity companion, boolean clearSite) {
        return choose(blueprint, requested, facing, companion, clearSite, Owned.NONE);
    }

    public static Result choose(
            Blueprint blueprint,
            BlockPos requested,
            Direction facing,
            CompanionEntity companion,
            boolean clearSite,
            Owned owned) {
        return choose(blueprint, requested, facing, companion, clearSite, owned, pos -> false);
    }

    /**
     * The same choice, treating {@code unavailable} cells (another companion's live claims) as a reason to move to
     * the next candidate when the origin is not pinned.
     */
    public static Result choose(
            Blueprint blueprint,
            BlockPos requested,
            Direction facing,
            CompanionEntity companion,
            boolean clearSite,
            Owned owned,
            Predicate<BlockPos> unavailable) {
        ServerLevel level = (ServerLevel) companion.level();
        Placement.PlacedBlueprint first = Placement.of(blueprint, requested, facing, companion);
        Site.SiteReport firstReport = Site.check(level, first, companion, clearSite, owned.forPlacement(first));
        boolean firstClaimed = contains(first.specs(), unavailable);
        if (requested != null
                || (!firstClaimed && firstReport.refusals().isEmpty())
                || blueprint.blocks().size() > SEARCH_CELL_LIMIT) {
            return new Result(first, firstReport, false);
        }
        Rotation rotation = first.rotation();
        int width = Placement.rotatedWidth(blueprint, rotation);
        int depth = Placement.rotatedDepth(blueprint, rotation);
        int step = Math.max(4, Math.min(width, depth) + 2);
        int maxCandidates = blueprint.blocks().size() > 1024 ? 3 : SiteSearch.DEFAULT_MAX_CANDIDATES;
        for (SiteSearch.Offset offset : SiteSearch.candidates(step, maxCandidates)) {
            if (offset.dx() == 0 && offset.dz() == 0) {
                continue;
            }
            int x = first.origin().getX() + offset.dx();
            int z = first.origin().getZ() + offset.dz();
            if (!level.hasChunkAt(new BlockPos(x + width / 2, first.origin().getY(), z + depth / 2))) {
                continue;
            }
            int y = baseY(
                    level,
                    blueprint,
                    x,
                    z,
                    width,
                    depth,
                    rotation,
                    first.origin().getY());
            Placement.PlacedBlueprint candidate =
                    Placement.at(blueprint, new BlockPos(x, y, z), rotation, new Placement.StateCache());
            if (contains(candidate.specs(), unavailable)) {
                continue;
            }
            Site.SiteReport report = Site.check(level, candidate, companion, clearSite, owned.forPlacement(candidate));
            if (report.refusals().isEmpty()) {
                return new Result(candidate, report, true);
            }
        }
        return new Result(first, firstReport, true);
    }

    private static boolean contains(List<Placement.PlacedSpec> specs, Predicate<BlockPos> unavailable) {
        for (Placement.PlacedSpec spec : specs) {
            if (unavailable.test(spec.pos())) {
                return true;
            }
        }
        return false;
    }

    /**
     * The base height for a candidate footprint: sample the ground height at the centre and the footprint's corners
     * and edge midpoints, then lower the centre height only as far as needed to keep the foundation within
     * {@link Site#MAX_FOUNDATION}.
     */
    private static int baseY(
            ServerLevel level,
            Blueprint blueprint,
            int x,
            int z,
            int width,
            int depth,
            Rotation rotation,
            int fallback) {
        // The heightmap reads the world column directly; sample the footprint in blueprint-rotated bounds.
        int[] xs = {x, x + width - 1, x + width / 2};
        int[] zs = {z, z + depth - 1, z + depth / 2};
        int centre = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x + width / 2, z + depth / 2);
        int[] heights = new int[xs.length * zs.length];
        int index = 0;
        for (int sx : xs) {
            for (int sz : zs) {
                heights[index++] = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, sx, sz);
            }
        }
        int chosen = SiteSearch.baseY(centre, heights, Site.MAX_FOUNDATION);
        // Keep the caller's fallback when it is already below the chosen level only if that would make the site
        // unreachable; otherwise the chosen level is the authoritative base.
        return chosen > 0 ? chosen : fallback;
    }
}
