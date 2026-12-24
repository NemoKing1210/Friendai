package dev.friendai.world.block;

import dev.friendai.task.TaskContext;
import dev.friendai.task.autonomy.PlaceGuard;
import java.util.ArrayDeque;
import java.util.HashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * Conservative, bounded recognition of blocks that belong to a player's or companion's build rather than natural
 * terrain. Generic resource gathering asks this so it leaves houses and other builds intact; explicit demolition keeps
 * the older place and server protection rules only.
 */
final class PlayerBuilds {
    private static final int NEIGHBOR_LIMIT = 6;
    private static final int LOG_CLUSTER_LIMIT = 64;
    private static final int LEAF_REACH = 2;

    private PlayerBuilds() {}

    /** Why {@code pos} is a build block, or null when it may be gathered as a natural source. */
    static @Nullable String protectedBuild(TaskContext context, BlockPos pos) {
        if (context.companionPlaced(pos)) return "a block placed by a companion";
        if (PlaceGuard.insideAnyPlace(context, pos) && !PlaceGuard.workplaceAllows(context, pos)) {
            return "inside a named place";
        }
        var level = context.level();
        if (!level.hasChunkAt(pos)) return null;
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || state.canBeReplaced()) return null;
        if (generatorSource(level, pos, state)) return null;
        if (state.is(BlockTags.LOGS)) {
            if (treeLog(context, pos, state)) return null;
            if (touchesConstructed(level, pos)) return "a log structure";
            return null;
        }
        if (!naturalResource(state)) {
            return "a constructed block (" + id(state) + ")";
        }
        if (nearBuiltShell(level, pos)) return "next to a built structure";
        return null;
    }

    private static boolean generatorSource(
            net.minecraft.server.level.ServerLevel level, BlockPos pos, BlockState state) {
        if (!state.is(Blocks.COBBLESTONE) && !state.is(Blocks.STONE)) return false;
        boolean water = false;
        boolean lava = false;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    var fluid = level.getFluidState(pos.offset(dx, dy, dz));
                    if (fluid.is(FluidTags.WATER)) water = true;
                    if (fluid.is(FluidTags.LAVA)) lava = true;
                }
            }
        }
        return water && lava;
    }

    private static boolean treeLog(TaskContext context, BlockPos base, BlockState state) {
        var level = context.level();
        var seen = new HashSet<BlockPos>();
        var queue = new ArrayDeque<BlockPos>();
        queue.add(base);
        while (!queue.isEmpty() && seen.size() < LOG_CLUSTER_LIMIT) {
            BlockPos at = queue.poll();
            if (!seen.add(at)) continue;
            if (!level.hasChunkAt(at)) continue;
            if (hasLeavesNear(level, at)) return true;
            for (Direction direction : Direction.values()) {
                BlockPos next = at.relative(direction);
                if (seen.contains(next) || !level.hasChunkAt(next)) continue;
                BlockState neighbor = level.getBlockState(next);
                if (neighbor.is(state.getBlock()) || (neighbor.is(BlockTags.LOGS) && sameLogKind(state, neighbor))) {
                    queue.add(next);
                }
            }
        }
        return false;
    }

    private static boolean sameLogKind(BlockState first, BlockState second) {
        String a = id(first);
        String b = id(second);
        return a.equals(b);
    }

    private static boolean hasLeavesNear(net.minecraft.server.level.ServerLevel level, BlockPos at) {
        for (int dx = -LEAF_REACH; dx <= LEAF_REACH; dx++) {
            for (int dy = -LEAF_REACH; dy <= LEAF_REACH; dy++) {
                for (int dz = -LEAF_REACH; dz <= LEAF_REACH; dz++) {
                    BlockPos near = at.offset(dx, dy, dz);
                    if (level.hasChunkAt(near) && level.getBlockState(near).is(BlockTags.LEAVES)) return true;
                }
            }
        }
        return false;
    }

    private static boolean touchesConstructed(net.minecraft.server.level.ServerLevel level, BlockPos pos) {
        for (Direction direction : Direction.values()) {
            BlockPos near = pos.relative(direction);
            if (!level.hasChunkAt(near)) continue;
            BlockState state = level.getBlockState(near);
            if (!state.isAir() && !state.is(BlockTags.LOGS) && !state.is(BlockTags.LEAVES) && constructed(state)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Natural stone, dirt or sand beside at least two constructed shell blocks belongs to a build. One nearby
     * workstation or chest is not enough: a test platform with a chest stays natural ground.
     */
    private static boolean nearBuiltShell(net.minecraft.server.level.ServerLevel level, BlockPos pos) {
        int constructed = 0;
        for (Direction direction : Direction.values()) {
            BlockPos near = pos.relative(direction);
            if (!level.hasChunkAt(near)) continue;
            BlockState state = level.getBlockState(near);
            if (!state.isAir() && constructed(state)) {
                constructed++;
                if (constructed >= 2) return true;
            }
        }
        return false;
    }

    private static boolean naturalResource(BlockState state) {
        if (state.is(BlockTags.BASE_STONE_OVERWORLD)
                || state.is(BlockTags.DIRT)
                || state.is(BlockTags.SAND)
                || state.is(BlockTags.ORES)
                || state.is(BlockTags.LOGS)
                || state.is(BlockTags.LEAVES)
                || state.is(BlockTags.SAPLINGS)
                || state.is(BlockTags.FLOWERS)
                || state.is(BlockTags.CROPS)) {
            return true;
        }
        if (state.is(Blocks.GRAVEL)
                || state.is(Blocks.CLAY)
                || state.is(Blocks.TUFF)
                || state.is(Blocks.STONE)
                || state.is(Blocks.GRANITE)
                || state.is(Blocks.DIORITE)
                || state.is(Blocks.ANDESITE)
                || state.is(Blocks.DEEPSLATE)
                || state.is(Blocks.NETHERRACK)
                || state.is(Blocks.BASALT)
                || state.is(Blocks.BLACKSTONE)
                || state.is(Blocks.END_STONE)) {
            return true;
        }
        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        if (id.endsWith("_ore") || id.contains("_ore_")) return true;
        return dev.friendai.features.knowledge.search.ResourceFamily.isSurfaceVegetation(id);
    }

    private static boolean constructed(BlockState state) {
        if (state.isAir() || state.canBeReplaced()) return false;
        if (state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES) || state.is(BlockTags.SAPLINGS)) return false;
        if (state.is(BlockTags.FLOWERS) || state.is(BlockTags.CROPS)) return false;
        if (isCropLike(state)) return false;
        return !naturalResource(state);
    }

    private static boolean isCropLike(BlockState state) {
        String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
        return path.endsWith("_crop") || path.endsWith("_stem") || path.endsWith("_bush") || path.equals("cocoa");
    }

    private static String id(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }
}
