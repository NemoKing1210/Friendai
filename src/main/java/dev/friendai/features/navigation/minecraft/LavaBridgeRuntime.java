package dev.friendai.features.navigation.minecraft;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.navigation.LavaBridgePolicy;
import dev.friendai.foundation.spatial.Cell;
import dev.friendai.foundation.spatial.CellView;
import dev.friendai.foundation.spatial.Move;
import dev.friendai.foundation.spatial.MoveGenerator;
import dev.friendai.foundation.spatial.Node;
import dev.friendai.foundation.spatial.PathStep;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.world.movement.LevelCellView;
import dev.friendai.world.movement.MaterialPicker;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

/**
 * Minecraft adapter for {@link LavaBridgePolicy}: reads the live gap, landing, support, protection and carried
 * material facts for one {@link Move#LAVA_BRIDGE} step, checks the plan before carrying it out and refuses stepping
 * onto a bridge cell that does not actually exist.
 */
public final class LavaBridgeRuntime {
    private final CompanionEntity companion;

    public LavaBridgeRuntime(CompanionEntity companion) {
        this.companion = companion;
    }

    /** Empty when the live step may be walked; otherwise a typed refusal reason for the log and replan. */
    public Optional<String> verify(PathStep step, boolean beforeMoving, MaterialPicker materials) {
        if (step == null || step.move() != Move.LAVA_BRIDGE) {
            return Optional.of("not_a_lava_bridge");
        }
        List<Pos> cells = step.places();
        if (cells.isEmpty()) {
            return Optional.of("no_bridge_plan");
        }
        ServerLevel level = (ServerLevel) companion.level();
        CellView live = Live.live(companion);
        Node landing = step.to();
        boolean landingLavaOrFire = hazardous(level, new BlockPos(landing.x(), landing.y(), landing.z()))
                || hazardous(level, new BlockPos(landing.x(), landing.y() - 1, landing.z()));
        boolean landingStandable = MoveGenerator.standable(live, landing) && !landingLavaOrFire;
        boolean supportBeside = supportBeside(live, cells, step.from().support(), landing.support());
        boolean anyProtected = false;
        boolean flowingLava = false;
        for (Pos pos : cells) {
            BlockPos block = new BlockPos(pos.x(), pos.y(), pos.z());
            if (!companion.hands().canInteract(block)) {
                anyProtected = true;
            }
            FluidState fluid = level.getFluidState(block);
            if (fluid.is(FluidTags.LAVA) && !fluid.isSource()) {
                flowingLava = true;
            }
            if (hazardous(level, block.above()) || hazardous(level, block.above(2))) {
                flowingLava = true;
            }
        }
        boolean hazardAboveLanding = hazardous(level, new BlockPos(landing.x(), landing.y() + 1, landing.z()))
                || hazardous(level, new BlockPos(landing.x(), landing.y() + 2, landing.z()));
        boolean bridgeExists = bridgeExists(live, cells);
        LavaBridgePolicy.Material material = beforeMoving
                ? new LavaBridgePolicy.Material("minecraft:cobblestone", true, false, cells.size())
                : carriedMaterial(materials);
        LavaBridgePolicy.Facts facts = new LavaBridgePolicy.Facts(
                cells.size(),
                landingStandable,
                landingLavaOrFire,
                supportBeside,
                anyProtected,
                flowingLava,
                hazardAboveLanding,
                false);
        LavaBridgePolicy.Result result = LavaBridgePolicy.plan(facts, material);
        if (result instanceof LavaBridgePolicy.Refused refused) {
            return Optional.of(refused.reason().name().toLowerCase(Locale.ROOT));
        }
        LavaBridgePolicy.Planned planned = (LavaBridgePolicy.Planned) result;
        if (beforeMoving) {
            if (!LavaBridgePolicy.canMoveOnto(planned, bridgeExists)) {
                return LavaBridgePolicy.stepRefusal(planned, bridgeExists);
            }
            return Optional.empty();
        }
        if (bridgeExists) {
            // A bridge that is already present is safe to step onto without spending another block.
            return Optional.empty();
        }
        return Optional.empty();
    }

    private LavaBridgePolicy.Material carriedMaterial(MaterialPicker materials) {
        var inventory = companion.inventory();
        int count = materials == null ? 0 : materials.count(inventory);
        String id = "";
        boolean fullSolid = false;
        boolean falling = false;
        if (materials != null) {
            for (int i = 0; i < inventory.getContainerSize(); i++) {
                ItemStack stack = inventory.getItem(i);
                if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem item) || !materials.qualifies(stack)) {
                    continue;
                }
                id = LevelCellView.idOf(item.getBlock());
                BlockState state = item.getBlock().defaultBlockState();
                fullSolid = Block.isShapeFullBlock(state.getCollisionShape(level(), BlockPos.ZERO));
                falling = state.getBlock() instanceof net.minecraft.world.level.block.FallingBlock;
                break;
            }
        }
        return new LavaBridgePolicy.Material(id, fullSolid, falling, count);
    }

    private ServerLevel level() {
        return (ServerLevel) companion.level();
    }

    private static boolean supportBeside(CellView live, List<Pos> cells, Pos sourceSupport, Pos landingSupport) {
        for (int i = 0; i < cells.size(); i++) {
            Pos cell = cells.get(i);
            boolean supported = false;
            for (int[] d : DIRECTIONS) {
                Pos neighbour = cell.offset(d[0], 0, d[1]);
                if (neighbour.equals(sourceSupport)
                        || neighbour.equals(landingSupport)
                        || cells.subList(0, i).contains(neighbour)) {
                    supported = true;
                    break;
                }
                Cell kind = live.at(neighbour.x(), neighbour.y(), neighbour.z());
                if (kind.kind() == Cell.Kind.SOLID || kind.kind() == Cell.Kind.PARTIAL) {
                    supported = true;
                    break;
                }
            }
            if (!supported) {
                return false;
            }
        }
        return true;
    }

    private static boolean bridgeExists(CellView live, List<Pos> cells) {
        for (Pos pos : cells) {
            Cell cell = live.at(pos.x(), pos.y(), pos.z());
            if (!cell.supports() || cell.hazard()) {
                return false;
            }
        }
        return true;
    }

    private static boolean hazardous(ServerLevel level, BlockPos pos) {
        if (!level.hasChunkAt(pos)) {
            return true;
        }
        BlockState state = level.getBlockState(pos);
        return LevelCellView.hazardous(state) || state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE);
    }

    private static final int[][] DIRECTIONS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /** Keeps the live terrain view cheap to read and free of per-call allocation. */
    private static final class Live {
        private Live() {}

        static CellView live(CompanionEntity companion) {
            return LevelCellView.liveTerrain(companion);
        }
    }
}
