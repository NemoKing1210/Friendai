package dev.friendai.features.construction.minecraft.build;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.construction.blueprint.ClearCell;
import dev.friendai.features.construction.blueprint.ClearKind;
import dev.friendai.features.construction.clear.ClearSkip;
import dev.friendai.foundation.spatial.BlockList;
import dev.friendai.world.movement.LevelCellView;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * Reads a box of the world and says what a clear-area task may empty and what it must leave alone. The rules are the
 * deliberate ones from the spec: protection and the break blacklist first, a block entity never (its contents cannot
 * be put back), the companion's own body never, and then the kind — vegetation and snow by default, water sources only
 * with a bucket, solid blocks only when the caller asked for them. Lava and flowing water are never candidates.
 */
public final class ClearScan {
    /** @param solidBlocksLeft ordinary solid cells the caller did not ask to break */
    public record Result(List<ClearCell> candidates, Map<ClearSkip, Integer> skipped, int solidBlocksLeft) {
        public Result {
            candidates = List.copyOf(candidates);
            skipped = Map.copyOf(skipped);
        }
    }

    private ClearScan() {}

    /** Cells one server tick may inspect, so a near-limit box never stalls the tick. */
    public static final int CELLS_PER_TICK = 512;

    public static Result scan(
            ServerLevel level,
            CompanionEntity companion,
            BlockPos min,
            BlockPos max,
            boolean water,
            boolean blocks,
            BlockList breakList) {
        Sliced staged = sliced(level, companion, min, max, water, blocks, breakList);
        while (!staged.done()) staged.step(Integer.MAX_VALUE);
        return staged.result();
    }

    /** A bounded, resumable scan of the same box: each {@link Sliced#step(int)} reads at most that many cells. */
    public static Sliced sliced(
            ServerLevel level,
            CompanionEntity companion,
            BlockPos min,
            BlockPos max,
            boolean water,
            boolean blocks,
            BlockList breakList) {
        return new Sliced(level, companion, min, max, water, blocks, breakList);
    }

    public static final class Sliced {
        private final ServerLevel level;
        private final CompanionEntity companion;
        private final int minX, minY, minZ;
        private final int maxX, maxY, maxZ;
        private final boolean water;
        private final boolean blocks;
        private final BlockList breakList;
        private final Set<Long> loaded;
        private final Map<Block, Set<String>> tagsByBlock = new HashMap<>();
        private final List<ClearCell> candidates = new ArrayList<>();
        private final EnumMap<ClearSkip, Integer> skipped = new EnumMap<>(ClearSkip.class);
        private int x, y, z;
        private int solids;
        private boolean finished;

        private Sliced(
                ServerLevel level,
                CompanionEntity companion,
                BlockPos min,
                BlockPos max,
                boolean water,
                boolean blocks,
                BlockList breakList) {
            this.level = level;
            this.companion = companion;
            this.minX = min.getX();
            this.minY = min.getY();
            this.minZ = min.getZ();
            this.maxX = max.getX();
            this.maxY = max.getY();
            this.maxZ = max.getZ();
            this.water = water;
            this.blocks = blocks;
            this.breakList = breakList;
            this.loaded = loadedChunks(level, min, max);
            this.x = minX;
            this.y = minY;
            this.z = minZ;
            finished = minX > maxX || minY > maxY || minZ > maxZ;
        }

        public boolean done() {
            return finished;
        }

        /** Reads up to {@code budget} cells; a budget of zero still advances one cell so progress never stalls. */
        public void step(int budget) {
            int left = Math.max(1, budget);
            while (left > 0 && !finished) {
                inspect(new BlockPos(x, y, z));
                advance();
                left--;
            }
        }

        /** The result of the cells read so far; call it after {@link #done()}. */
        public Result result() {
            return new Result(candidates, skipped, solids);
        }

        private void advance() {
            if (++z > maxZ) {
                z = minZ;
                if (++y > maxY) {
                    y = minY;
                    if (++x > maxX) {
                        finished = true;
                    }
                }
            }
        }

        private void inspect(BlockPos pos) {
            if (level.isOutsideBuildHeight(pos)) {
                return;
            }
            // Reading a block of an unloaded chunk generates the chunk, so the part that is not loaded is counted as
            // skipped before the first world read.
            if (!loaded.contains(ChunkPos.pack(x >> 4, z >> 4))) {
                skipped.merge(ClearSkip.NOT_LOADED, 1, Integer::sum);
                return;
            }
            BlockState state = level.getBlockState(pos);
            if (state.isAir()) {
                return;
            }
            if (!companion.hands().canInteract(pos)) {
                skipped.merge(ClearSkip.PROTECTED, 1, Integer::sum);
                return;
            }
            if (!breakList.isEmpty()
                    && breakList.matches(
                            LevelCellView.idOf(state.getBlock()),
                            tagsByBlock.computeIfAbsent(
                                    state.getBlock(), block -> LevelCellView.tagsOf(block.defaultBlockState())))) {
                skipped.merge(ClearSkip.BLACKLISTED, 1, Integer::sum);
                return;
            }
            if (pos.equals(companion.blockPosition().below())
                    || companion.getBoundingBox().intersects(new AABB(pos))) {
                skipped.merge(ClearSkip.UNDER_FEET, 1, Integer::sum);
                return;
            }
            if (state.hasBlockEntity()) {
                skipped.merge(ClearSkip.HAS_CONTENTS, 1, Integer::sum);
                return;
            }
            if (state.getDestroySpeed(level, pos) < 0) {
                skipped.merge(ClearSkip.UNBREAKABLE, 1, Integer::sum);
                return;
            }
            if (state.is(Blocks.LAVA)) {
                skipped.merge(ClearSkip.LAVA, 1, Integer::sum);
                return;
            }
            if (state.is(Blocks.WATER)) {
                if (!state.getFluidState().isSource()) {
                    skipped.merge(ClearSkip.FLOWING, 1, Integer::sum);
                } else if (!water) {
                    skipped.merge(ClearSkip.NOT_WANTED, 1, Integer::sum);
                } else {
                    candidates.add(new ClearCell(x, y, z, ClearKind.WATER));
                }
                return;
            }
            if (NaturalBlocks.isSnowOrIce(state)) {
                candidates.add(new ClearCell(x, y, z, ClearKind.SNOW));
                return;
            }
            if (NaturalBlocks.isVegetation(state)) {
                candidates.add(new ClearCell(x, y, z, ClearKind.VEGETATION));
                return;
            }
            if (blocks) {
                candidates.add(new ClearCell(x, y, z, ClearKind.BLOCK));
            } else {
                solids++;
            }
        }
    }

    /**
     * The chunks of the box that are already loaded, in chunk coordinates. A query never generates a chunk, so the
     * grid is at most a handful of entries for the largest area the task accepts.
     */
    private static Set<Long> loadedChunks(ServerLevel level, BlockPos min, BlockPos max) {
        ServerChunkCache chunks = level.getChunkSource();
        Set<Long> loaded = new HashSet<>();
        for (int cx = min.getX() >> 4; cx <= max.getX() >> 4; cx++) {
            for (int cz = min.getZ() >> 4; cz <= max.getZ() >> 4; cz++) {
                if (chunks.hasChunk(cx, cz)) {
                    loaded.add(ChunkPos.pack(cx, cz));
                }
            }
        }
        return loaded;
    }
}
