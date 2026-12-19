package dev.friendai.features.construction.minecraft.build;

import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * One classification of the natural ground a build or a clearing task may remove without asking. The build preflight
 * and {@code clear_area} read the same rule, so a block one of them clears is never reported as a foreign obstruction
 * by the other.
 *
 * <p>Crops and block entities stay out on purpose: they are player property whose contents cannot be put back. Solid
 * liquids are never in the natural set (the fluid checks on the callers keep them out).
 */
public final class NaturalBlocks {
    private NaturalBlocks() {}

    /** Ground, rock, snow and ice, plants and replaceable blocks a build may clear on its site. */
    public static boolean isNatural(BlockState state) {
        if (state.isAir() || state.is(BlockTags.CROPS)) {
            return false;
        }
        return isSoil(state)
                || state.is(BlockTags.BASE_STONE_OVERWORLD)
                || state.is(BlockTags.SAND)
                || state.is(BlockTags.LEAVES)
                || state.is(BlockTags.LOGS)
                || state.is(Blocks.GRAVEL)
                || state.is(Blocks.CLAY)
                || isSnowOrIce(state)
                || state.is(BlockTags.FLOWERS)
                || state.is(BlockTags.SAPLINGS)
                || state.is(BlockTags.REPLACEABLE_BY_TREES)
                || (state.canBeReplaced() && state.getFluidState().isEmpty());
    }

    /** Snow layers and blocks, powder snow and every ice variant; clearing treats them as one kind. */
    public static boolean isSnowOrIce(BlockState state) {
        return state.is(BlockTags.SNOW) || state.is(Blocks.POWDER_SNOW) || state.is(BlockTags.ICE);
    }

    /** Plants and replaceable blocks the clearing task reports as vegetation (snow and ice have their own kind). */
    public static boolean isVegetation(BlockState state) {
        if (state.is(BlockTags.CROPS)) {
            return false;
        }
        return state.is(BlockTags.LEAVES)
                || state.is(BlockTags.LOGS)
                || state.is(BlockTags.FLOWERS)
                || state.is(BlockTags.SAPLINGS)
                || state.is(BlockTags.REPLACEABLE_BY_TREES)
                || state.canBeReplaced();
    }

    private static boolean isSoil(BlockState state) {
        return state.is(BlockTags.DIRT)
                || state.is(Blocks.GRASS_BLOCK)
                || state.is(Blocks.MYCELIUM)
                || state.is(Blocks.PODZOL)
                || state.is(Blocks.MUD);
    }
}
