package dev.friendai.features.construction.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.construction.foundation.FoundationPlan;
import dev.friendai.features.construction.foundation.FoundationProbe;
import dev.friendai.features.construction.foundation.FoundationSpec;
import dev.friendai.features.construction.minecraft.build.NaturalBlocks;
import dev.friendai.features.placements.PlacedBlock;
import dev.friendai.features.placements.minecraft.PlacedService;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

/** Builds the pure foundation probes from a live server world; the pure plan owns every decision. */
final class FoundationSurvey {
    static final int COLUMNS_PER_TICK = 128;

    private FoundationSurvey() {}

    static FoundationPlan plan(
            ServerLevel level, FoundationSpec spec, CompanionEntity companion, PlacedService placed) {
        Survey survey = start(level, spec, companion, placed);
        survey.step(Integer.MAX_VALUE);
        return survey.finish();
    }

    static Survey start(ServerLevel level, FoundationSpec spec, CompanionEntity companion, PlacedService placed) {
        return new Survey(level, spec, companion, placed);
    }

    /** Resumable probe scan: each call reads at most a bounded number of columns on the server tick. */
    static final class Survey {
        private final ServerLevel level;
        private final FoundationSpec spec;
        private final CompanionEntity companion;
        private final BlockPos origin;
        private final BlockState wanted;
        private final Set<BlockPos> owned;
        private final int maxGrade;
        private final List<FoundationProbe> probes;
        private int nextColumn;

        private Survey(ServerLevel level, FoundationSpec spec, CompanionEntity companion, PlacedService placed) {
            this.level = level;
            this.spec = spec;
            this.companion = companion;
            this.origin = new BlockPos(
                    spec.origin().x(), spec.origin().y(), spec.origin().z());
            this.wanted = wantedState(spec);
            this.owned = ownedCells(level, companion, placed);
            this.maxGrade = spec.maxGradeDepth();
            this.probes = new ArrayList<>(spec.cellCount());
        }

        boolean done() {
            return nextColumn >= spec.cellCount();
        }

        void step(int budget) {
            int left = Math.max(1, budget);
            while (left > 0 && !done()) {
                int index = nextColumn++;
                int x = index % spec.width();
                int z = index / spec.width();
                probes.add(probe(x, z));
                left--;
            }
        }

        FoundationPlan finish() {
            if (!done()) throw new IllegalStateException("foundation survey is not finished");
            return FoundationPlan.plan(spec, probes);
        }

        private FoundationProbe probe(int x, int z) {
            int worldX = origin.getX() + x;
            int worldZ = origin.getZ() + z;
            int topY = origin.getY();
            BlockPos topPos = new BlockPos(worldX, topY, worldZ);
            if (!level.hasChunkAt(topPos)) {
                return FoundationProbe.unloaded(x, z);
            }
            BlockState top = level.getBlockState(topPos);
            if (top.equals(wanted)) {
                // A matching top layer still has to report water, foreign blocks or protection above it.
                if (!companion.hands().canInteract(topPos)) {
                    return FoundationProbe.protectedCell(x, z, topY);
                }
                int fluidTop = FoundationProbe.NO_FLUID;
                int terrainTop = topY;
                boolean foreign = false;
                boolean ownedBlock = false;
                String blockName = "";
                for (int y = topY + 1; y <= topY + maxGrade; y++) {
                    BlockPos at = new BlockPos(worldX, y, worldZ);
                    BlockState state = level.getBlockState(at);
                    if (!state.getFluidState().isEmpty()) {
                        fluidTop = Math.max(fluidTop, y);
                        continue;
                    }
                    if (state.isAir() || isNaturalCover(state)) {
                        continue;
                    }
                    if (isNaturalGround(state)) {
                        terrainTop = Math.max(terrainTop, y);
                    } else {
                        foreign = true;
                        ownedBlock = owned.contains(at);
                        blockName = blockId(state);
                    }
                }
                if (terrainTop > topY || fluidTop != FoundationProbe.NO_FLUID || foreign) {
                    return new FoundationProbe(
                            x, z, terrainTop, fluidTop, false, foreign, ownedBlock, false, false, blockName);
                }
                return FoundationProbe.satisfied(x, z, topY, blockId(top));
            }
            if (!companion.hands().canInteract(topPos)) {
                return FoundationProbe.protectedCell(x, z, topY);
            }
            int terrainTop = topY - maxGrade - 1;
            int fluidTop = FoundationProbe.NO_FLUID;
            boolean foreign = false;
            boolean ownedBlock = false;
            String blockName = "";
            // Terrain above the requested surface is either cover that the survey reports as a high slope or,
            // when non-natural, a foreign obstruction. Water above is reported separately.
            for (int y = topY + 1; y <= topY + maxGrade; y++) {
                BlockPos at = new BlockPos(worldX, y, worldZ);
                BlockState state = level.getBlockState(at);
                if (!state.getFluidState().isEmpty()) {
                    fluidTop = Math.max(fluidTop, y);
                    continue;
                }
                if (state.isAir() || isNaturalCover(state)) {
                    continue;
                }
                if (isNaturalGround(state)) {
                    terrainTop = Math.max(terrainTop, y);
                } else {
                    foreign = true;
                    ownedBlock = owned.contains(at);
                    blockName = blockId(state);
                }
            }
            boolean foundGround = false;
            for (int y = topY; y >= topY - maxGrade - 1; y--) {
                BlockPos at = new BlockPos(worldX, y, worldZ);
                BlockState state = level.getBlockState(at);
                if (!state.getFluidState().isEmpty()) {
                    fluidTop = Math.max(fluidTop, y);
                    continue;
                }
                if (state.isAir() || isNaturalCover(state)) {
                    continue;
                }
                if (isNaturalGround(state)) {
                    if (!foundGround) {
                        terrainTop = Math.max(terrainTop, y);
                        foundGround = true;
                    }
                    break;
                }
                if (!foundGround) {
                    if (owned.contains(at) && state.equals(wanted)) {
                        // A resumed foundation's own placed fill is graded ground, not a foreign obstruction.
                        terrainTop = Math.max(terrainTop, y);
                        foundGround = true;
                        break;
                    }
                    foreign = true;
                    ownedBlock = owned.contains(at);
                    blockName = blockId(state);
                }
                break;
            }
            if (!foundGround && terrainTop < topY) {
                terrainTop = topY - maxGrade - 1;
            }
            return new FoundationProbe(x, z, terrainTop, fluidTop, false, foreign, ownedBlock, false, false, blockName);
        }
    }

    static BlockState wantedState(FoundationSpec spec) {
        return switch (spec.material()) {
            case DIRT -> net.minecraft.world.level.block.Blocks.DIRT.defaultBlockState();
            case COBBLESTONE -> net.minecraft.world.level.block.Blocks.COBBLESTONE.defaultBlockState();
        };
    }

    /** Plants, snow and other replaceable cover are cleared rather than treated as solid slope terrain. */
    private static boolean isNaturalCover(BlockState state) {
        return NaturalBlocks.isVegetation(state) || NaturalBlocks.isSnowOrIce(state) || state.canBeReplaced();
    }

    private static boolean isNaturalGround(BlockState state) {
        return !state.isAir() && state.getFluidState().isEmpty() && NaturalBlocks.isNatural(state);
    }

    private static Set<BlockPos> ownedCells(ServerLevel level, CompanionEntity companion, PlacedService placed) {
        Set<BlockPos> owned = new HashSet<>();
        if (placed == null) {
            return owned;
        }
        String dimension = level.dimension().identifier().toString();
        for (PlacedBlock block : placed.book(companion).inDimension(dimension)) {
            owned.add(new BlockPos(block.pos().x(), block.pos().y(), block.pos().z()));
        }
        return owned;
    }

    private static String blockId(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }
}
