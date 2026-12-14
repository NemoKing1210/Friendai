package dev.friendai.features.acquisition.minecraft.search;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.knowledge.search.SearchPlanner;
import dev.friendai.features.knowledge.travel.TrailGraph;
import dev.friendai.foundation.spatial.Pos;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;

/** Samples the terrain facts a frontier score needs, bounded to a 3x3 column around the candidate. */
public final class SearchFrontierFacts {
    /** How far below a column's heightmap top the ground search may look for a standable cell. */
    private static final int GROUND_SEARCH_DEPTH = 24;
    /** How far above the candidate the non-overworld fallback may look, enough for a cavern floor below a low roof. */
    private static final int GROUND_ASCENT = 4;

    private SearchFrontierFacts() {}

    /**
     * The place in the candidate's column the companion can actually stand on and inspect from.
     *
     * <p>A frontier is built at the origin's own height, which is right only on flat ground: over a valley it names a
     * point in the air, beside a hill a point inside the rock, and the leg walks to a marker it cannot stand at and
     * inspects nothing. In the overworld the heightmap gives the walking surface of the column. Elsewhere (a Nether
     * cavern, an End island) the heightmap is a roof, so the nearest standable cell around the candidate's own height
     * wins instead. A column that offers neither keeps the candidate unchanged, so the search still has a direction.
     */
    public static Pos ground(CompanionEntity companion, Pos candidate) {
        ServerLevel level = (ServerLevel) companion.level();
        if (!level.hasChunkAt(new BlockPos(candidate.x(), candidate.y(), candidate.z()))) return candidate;
        int feetY = candidate.y();
        if ("minecraft:overworld".equals(level.dimension().identifier().toString())) {
            int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, candidate.x(), candidate.z());
            Pos topmost = landable(level, candidate.x(), candidate.z(), top, top - GROUND_SEARCH_DEPTH);
            if (topmost != null) return topmost;
        }
        Pos near = landable(level, candidate.x(), candidate.z(), feetY, feetY - GROUND_SEARCH_DEPTH);
        if (near != null) return near;
        Pos above = landable(level, candidate.x(), candidate.z(), feetY + GROUND_ASCENT, feetY + 1);
        return above != null ? above : candidate;
    }

    /** The standable feet positions in the column between these two heights, searching downward from the top. */
    private static Pos landable(ServerLevel level, int x, int z, int fromY, int toY) {
        for (int y = fromY, floor = Math.max(toY, level.getMinY() + 1); y >= floor; y--) {
            Pos feet = new Pos(x, y, z);
            if (SearchTargets.landAt(level, feet)) return feet;
        }
        return null;
    }

    public static SearchPlanner.Terrain sample(
            CompanionEntity companion, Pos origin, Pos candidate, TrailGraph trails) {
        ServerLevel level = (ServerLevel) companion.level();
        int water = 0, hazard = 0, columns = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                columns++;
                BlockPos feetPos = new BlockPos(candidate.x() + dx, candidate.y(), candidate.z() + dz);
                if (!level.hasChunkAt(feetPos)) {
                    hazard++;
                    continue;
                }
                BlockState feet = level.getBlockState(feetPos);
                BlockState below = level.getBlockState(feetPos.below());
                if (feet.getFluidState().getType() == Fluids.WATER) water++;
                if (feet.getFluidState().getType() == Fluids.LAVA
                        || feet.is(Blocks.FIRE)
                        || feet.is(Blocks.SOUL_FIRE)
                        || !below.isSolid()) hazard++;
            }
        }
        String originBiome = SearchTargets.biomeAt(level, origin);
        String biome = SearchTargets.biomeAt(level, candidate);
        boolean transition = !originBiome.isEmpty() && !originBiome.equals(biome);
        boolean onTrail = trails != null
                && trails.hasNodeNear(level.dimension().identifier().toString(), candidate, 12);
        return new SearchPlanner.Terrain(
                transition, water / (double) columns, hazard / (double) columns, onTrail, biome);
    }
}
