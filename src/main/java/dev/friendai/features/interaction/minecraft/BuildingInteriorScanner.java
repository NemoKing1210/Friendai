package dev.friendai.features.interaction.minecraft;

import dev.friendai.features.interaction.BuildingInterior;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/** Bounded, loaded-world scan of one building interior; no block or entity is changed. */
public final class BuildingInteriorScanner {
    public static final int RADIUS = 12;
    public static final int BELOW = 5;
    public static final int ABOVE = 8;
    public static final int MAX_CELLS = 512;
    public static final int ROOF_SEARCH = 6;

    private BuildingInteriorScanner() {}

    public static BuildingInterior.Result scan(ServerLevel level, BlockPos anchor) {
        if (anchor == null || !level.hasChunkAt(anchor)) {
            return BuildingInterior.Result.unknown(
                    anchor == null ? 0 : anchor.getY(), "the building site is not loaded");
        }
        BlockPos seed = findSeed(level, anchor);
        if (seed == null) {
            return BuildingInterior.Result.exterior(anchor.getY(), "no enclosed interior cell at the building site");
        }
        int minX = anchor.getX() - RADIUS;
        int maxX = anchor.getX() + RADIUS;
        int minY = anchor.getY() - BELOW;
        int maxY = anchor.getY() + ABOVE;
        int minZ = anchor.getZ() - RADIUS;
        int maxZ = anchor.getZ() + RADIUS;
        Set<BlockPos> visited = new HashSet<>();
        Set<BlockPos> doors = new LinkedHashSet<>();
        Set<BlockPos> openDoors = new LinkedHashSet<>();
        List<BuildingInterior.Cell> cells = new ArrayList<>();
        List<BuildingInterior.Cell> stairCells = new ArrayList<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        queue.add(seed.immutable());
        visited.add(seed.immutable());
        int scanned = 0;
        while (!queue.isEmpty()) {
            BlockPos cell = queue.poll();
            if (++scanned > MAX_CELLS) {
                return BuildingInterior.Result.unknown(anchor.getY(), "the interior scan exceeded its cell bound");
            }
            if (climbable(level, cell)) stairCells.add(toCell(cell));
            else cells.add(toCell(cell));
            for (int[] offset : NEIGHBOURS) {
                BlockPos next = cell.offset(offset[0], offset[1], offset[2]);
                if (!insideBox(next, minX, maxX, minY, maxY, minZ, maxZ)) {
                    return BuildingInterior.Result.unknown(anchor.getY(), "the interior extends past its scan bounds");
                }
                if (!level.hasChunkAt(next)) {
                    return BuildingInterior.Result.unknown(anchor.getY(), "the interior reaches an unloaded chunk");
                }
                BlockState state = level.getBlockState(next);
                if (isDoor(state)) {
                    if (offset[1] == 0) {
                        doors.add(next.immutable());
                        if (isOpenDoor(state)) openDoors.add(next.immutable());
                    }
                    continue;
                }
                if (!standable(level, next, state)) continue;
                if (offset[1] != 0 && !climbable(level, cell) && !climbable(level, next)) continue;
                if (visited.add(next)) queue.add(next.immutable());
            }
        }
        if (cells.isEmpty()) {
            return BuildingInterior.Result.exterior(anchor.getY(), "no enclosed interior cells");
        }
        for (BuildingInterior.Cell cell : cells) {
            BlockPos pos = new BlockPos(cell.x(), cell.y(), cell.z());
            if (!roofed(level, pos, maxX, maxZ, maxY)) {
                return BuildingInterior.Result.exterior(anchor.getY(), "the space is open to the sky");
            }
        }
        List<BuildingInterior.Cell> free = new ArrayList<>();
        for (BuildingInterior.Cell cell : cells) {
            BlockPos pos = new BlockPos(cell.x(), cell.y(), cell.z());
            BlockState state = level.getBlockState(pos);
            if (state.isAir()
                    && level.getBlockState(pos.above()).isAir()
                    && solid(level, pos.below())
                    && !climbable(level, pos.below())) {
                free.add(cell);
            }
        }
        List<BuildingInterior.Cell> doorCells =
                doors.stream().map(BuildingInteriorScanner::toCell).toList();
        List<BuildingInterior.Cell> openCells =
                openDoors.stream().map(BuildingInteriorScanner::toCell).toList();
        return BuildingInterior.assemble(anchor.getY(), cells, free, doorCells, stairCells, openCells);
    }

    private static final int[][] NEIGHBOURS = {
        {1, 0, 0},
        {-1, 0, 0},
        {0, 0, 1},
        {0, 0, -1},
        {0, 1, 0},
        {0, -1, 0},
        {1, 1, 0},
        {-1, 1, 0},
        {0, 1, 1},
        {0, 1, -1},
        {1, -1, 0},
        {-1, -1, 0},
        {0, -1, 1},
        {0, -1, -1}
    };

    private static boolean insideBox(BlockPos pos, int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
        return pos.getX() >= minX
                && pos.getX() <= maxX
                && pos.getY() >= minY
                && pos.getY() <= maxY
                && pos.getZ() >= minZ
                && pos.getZ() <= maxZ;
    }

    private static BlockPos findSeed(ServerLevel level, BlockPos anchor) {
        if (walkableCell(level, anchor)) return anchor.immutable();
        for (BlockPos pos : BlockPos.betweenClosed(anchor.offset(-2, -1, -2), anchor.offset(2, 2, 2))) {
            BlockPos candidate = pos.immutable();
            if (level.hasChunkAt(candidate) && walkableCell(level, candidate)) return candidate;
        }
        return null;
    }

    private static boolean walkableCell(ServerLevel level, BlockPos pos) {
        if (!level.hasChunkAt(pos)) return false;
        return standable(level, pos, level.getBlockState(pos));
    }

    private static boolean standable(ServerLevel level, BlockPos pos, BlockState state) {
        if (hazard(state) || isDoor(state)) return false;
        BlockState above = level.getBlockState(pos.above());
        if (hazard(above) || isDoor(above)) return false;
        if (!above.getCollisionShape(level, pos.above()).isEmpty()
                && !above.is(BlockTags.STAIRS)
                && !above.is(BlockTags.SLABS)) {
            return false;
        }
        if (climbable(level, pos)) return true;
        return state.getCollisionShape(level, pos).isEmpty()
                && solid(level, pos.below())
                && !climbable(level, pos.below());
    }

    private static boolean climbable(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.is(BlockTags.STAIRS)
                || state.is(BlockTags.SLABS)
                || state.is(net.minecraft.world.level.block.Blocks.LADDER);
    }

    private static boolean hazard(BlockState state) {
        return state.getFluidState().is(FluidTags.LAVA) || state.is(BlockTags.FIRE);
    }

    private static boolean isDoor(BlockState state) {
        return state.getBlock() instanceof DoorBlock || state.is(BlockTags.FENCE_GATES);
    }

    private static boolean isOpenDoor(BlockState state) {
        return state.hasProperty(BlockStateProperties.OPEN) && state.getValue(BlockStateProperties.OPEN);
    }

    private static boolean roofed(ServerLevel level, BlockPos pos, int maxX, int maxZ, int maxY) {
        for (int dy = 1; dy <= ROOF_SEARCH; dy++) {
            BlockPos above = pos.above(dy);
            if (above.getY() > maxY) return false;
            if (solid(level, above)) return true;
        }
        return false;
    }

    private static boolean solid(ServerLevel level, BlockPos pos) {
        if (!level.hasChunkAt(pos)) return false;
        BlockState state = level.getBlockState(pos);
        return !state.isAir() && !state.getCollisionShape(level, pos).isEmpty();
    }

    private static BuildingInterior.Cell toCell(BlockPos pos) {
        return new BuildingInterior.Cell(pos.getX(), pos.getY(), pos.getZ());
    }
}
