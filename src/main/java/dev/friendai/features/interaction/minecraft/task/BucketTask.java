package dev.friendai.features.interaction.minecraft.task;

import dev.friendai.debug.DebugAction;
import dev.friendai.debug.DebugTarget;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.ProtectionText;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.Approach;
import java.util.List;
import java.util.Objects;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.SimpleWaterloggedBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;

/**
 * Fills an empty bucket from one verified water source, or pours a carried water bucket into one prepared field
 * cell. Both actions are the fake player's own vanilla item use, so fluid rules, reach and protection apply; the
 * task re-reads the world and the inventory and reports the exact exchange it observed.
 */
public final class BucketTask implements Task {
    public enum Action {
        FILL,
        EMPTY
    }

    private static final ItemMatcher WATER_BUCKET =
            ItemMatcher.parse("minecraft:water_bucket").orElseThrow();
    private static final ItemMatcher EMPTY_BUCKET =
            ItemMatcher.parse("minecraft:bucket").orElseThrow();
    private static final Direction[] SIDES = {Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST};

    private final BlockPos cell;
    private final Action action;
    private Approach approach;
    private String summary = "";

    public BucketTask(BlockPos cell, Action action) {
        this.cell = Objects.requireNonNull(cell, "cell");
        this.action = Objects.requireNonNull(action, "action");
    }

    @Override
    public String type() {
        return "use_bucket";
    }

    @Override
    public List<DebugTarget> debugTargets() {
        return List.of(new DebugTarget(
                cell.getX(),
                cell.getY(),
                cell.getZ(),
                action == Action.FILL ? DebugAction.USE : DebugAction.PLACE,
                action == Action.FILL ? "fill bucket" : "pour water"));
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        return action == Action.FILL ? fill(c) : empty(c);
    }

    /** Takes the water source at the cell into one empty bucket and confirms the source is gone. */
    private TaskStatus fill(TaskContext c) {
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (!source(level, cell)) {
            summary = sourceProblem(level);
            return TaskStatus.FAILED;
        }
        if (!companion.hands().canInteract(cell)) {
            summary = coords() + " is " + ProtectionText.describe(c, cell);
            return TaskStatus.FAILED;
        }
        if (InventoryOps.count(companion.inventory(), EMPTY_BUCKET) == 0) {
            summary = "I don't have an empty bucket";
            return TaskStatus.FAILED;
        }
        TaskStatus reached = reach(c);
        if (reached != null) {
            return reached;
        }
        // The walk may have taken time: the source has to be re-read before the click.
        if (!source(level, cell)) {
            summary = "the water source at " + coords() + " is gone";
            return TaskStatus.FAILED;
        }
        int waterBefore = InventoryOps.count(companion.inventory(), WATER_BUCKET);
        List<ItemStack> taken = InventoryOps.remove(companion.inventory(), EMPTY_BUCKET, 1);
        if (taken.isEmpty()) {
            summary = "I don't have an empty bucket";
            return TaskStatus.FAILED;
        }
        companion.hands().useItem(taken.getFirst(), Vec3.atCenterOf(cell));
        int gained = InventoryOps.count(companion.inventory(), WATER_BUCKET) - waterBefore;
        boolean stillSource = source(level, cell);
        if (gained == 1 && !stillSource) {
            summary = "filled 1 minecraft:water_bucket from the source at " + coords();
            return TaskStatus.SUCCESS;
        }
        if (gained == 1) {
            summary = "filled a bucket but the source at " + coords() + " is still there";
            return TaskStatus.FAILED;
        }
        if (!stillSource) {
            summary = "the source at " + coords() + " vanished before the bucket filled";
            return TaskStatus.FAILED;
        }
        summary = "the water source at " + coords() + " could not be collected";
        return TaskStatus.FAILED;
    }

    /** Pours one carried water bucket into a contained field cell and confirms the exact item exchange. */
    private TaskStatus empty(TaskContext c) {
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (source(level, cell)) {
            summary = "the cell at " + coords() + " already holds water";
            return TaskStatus.SUCCESS;
        }
        TaskStatus refusal = emptyRefusal(c);
        if (refusal != null) {
            return refusal;
        }
        TaskStatus reached = reach(c);
        if (reached != null) {
            return reached;
        }
        // Re-read the cell after the walk; the field may have changed under the companion.
        if (source(level, cell)) {
            summary = "the cell at " + coords() + " already holds water";
            return TaskStatus.SUCCESS;
        }
        refusal = emptyRefusal(c);
        if (refusal != null) {
            return refusal;
        }
        int waterBefore = InventoryOps.count(companion.inventory(), WATER_BUCKET);
        int emptyBefore = InventoryOps.count(companion.inventory(), EMPTY_BUCKET);
        List<ItemStack> taken = InventoryOps.remove(companion.inventory(), WATER_BUCKET, 1);
        if (taken.isEmpty()) {
            summary = "I don't have a water bucket";
            return TaskStatus.FAILED;
        }
        companion.hands().useItem(taken.getFirst(), Vec3.atCenterOf(cell));
        boolean placed = source(level, cell);
        int water = InventoryOps.count(companion.inventory(), WATER_BUCKET);
        int empty = InventoryOps.count(companion.inventory(), EMPTY_BUCKET);
        if (placed && water == waterBefore - 1 && empty == emptyBefore + 1) {
            summary = "poured 1 minecraft:water_bucket into " + coords();
            return TaskStatus.SUCCESS;
        }
        if (!placed) {
            summary = "the water did not stay at " + coords() + " (it evaporated or flowed away)";
            return TaskStatus.FAILED;
        }
        summary = "the water at " + coords() + " was placed but the items did not settle exactly";
        return TaskStatus.FAILED;
    }

    /** The checks a safe irrigation cell must pass before a bucket is spent. Null when it may be poured. */
    private TaskStatus emptyRefusal(TaskContext c) {
        ServerLevel level = c.level();
        CompanionEntity companion = c.companion();
        if (!canHoldWater(level)) {
            summary = "the cell at " + coords() + " cannot hold water";
            return TaskStatus.FAILED;
        }
        String flood = floodRisk(level);
        if (flood != null) {
            summary = flood;
            return TaskStatus.FAILED;
        }
        if (!companion.hands().canInteract(cell)) {
            summary = coords() + " is " + ProtectionText.describe(c, cell);
            return TaskStatus.FAILED;
        }
        if (InventoryOps.count(companion.inventory(), WATER_BUCKET) == 0) {
            summary = "I don't have a water bucket";
            return TaskStatus.FAILED;
        }
        return null;
    }

    /** Walks within reach of the cell; null means the body may act now. */
    private TaskStatus reach(TaskContext c) {
        if (approach == null) {
            approach = new Approach(cell);
        }
        switch (approach.tick(c)) {
            case UNREACHABLE -> {
                summary = "can't reach " + coords();
                return TaskStatus.FAILED;
            }
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case IN_REACH -> approach = null;
        }
        return null;
    }

    private boolean source(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof SimpleWaterloggedBlock) {
            return false;
        }
        FluidState fluid = level.getFluidState(pos);
        return fluid.getType().isSame(Fluids.WATER) && fluid.isSource();
    }

    private String sourceProblem(ServerLevel level) {
        if (level.getBlockState(cell).getBlock() instanceof SimpleWaterloggedBlock) {
            return "the water at " + coords() + " is held inside a block and cannot be collected";
        }
        FluidState fluid = level.getFluidState(cell);
        if (fluid.isEmpty() || !fluid.getType().isSame(Fluids.WATER)) {
            return "there is no water source at " + coords();
        }
        return "the water at " + coords() + " is not a source";
    }

    private boolean canHoldWater(ServerLevel level) {
        BlockState state = level.getBlockState(cell);
        if (state.getBlock() instanceof SimpleWaterloggedBlock) {
            return false;
        }
        return state.isAir() || (state.canBeReplaced(Fluids.WATER) && !state.liquid());
    }

    /** A poured source must stay in the requested cell: a solid floor and four solid, dry sides. */
    private String floodRisk(ServerLevel level) {
        BlockPos below = cell.below();
        if (!level.getBlockState(below).isFaceSturdy(level, below, Direction.UP)) {
            return "the cell at " + coords() + " has no floor, so the water would fall";
        }
        for (Direction side : SIDES) {
            BlockState neighbour = level.getBlockState(cell.relative(side));
            if (neighbour.isAir() || !neighbour.getFluidState().isEmpty() || neighbour.canBeReplaced(Fluids.WATER)) {
                return "the water at " + coords() + " would flow " + side.getName() + " out of the field cell";
            }
        }
        return null;
    }

    @Override
    public void stop(TaskContext c) {
        stopApproach(c);
    }

    @Override
    public void onTerminal(TaskContext c) {
        stopApproach(c);
    }

    private void stopApproach(TaskContext c) {
        if (approach != null) {
            approach.stop(c);
            approach = null;
        }
    }

    @Override
    public String describe() {
        return action == Action.FILL ? "filling a bucket at " + coords() : "pouring water into " + coords();
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    private String coords() {
        return cell.getX() + " " + cell.getY() + " " + cell.getZ();
    }
}
