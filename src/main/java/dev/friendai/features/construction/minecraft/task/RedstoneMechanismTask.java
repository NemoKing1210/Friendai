package dev.friendai.features.construction.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.construction.RedstoneMechanism;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.task.interact.ContainerAccess;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.world.movement.Approach;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;

/**
 * Builds one documented redstone mechanism with carried materials through vanilla placement and right-clicking, then
 * waits for its real effect: a lever-powered piston pushing a block, a lever-powered dispenser firing an item, or a
 * hopper moving an item into a chest below. Unsupported or blocked layouts, missing items and protected cells are
 * refused before anything is placed.
 */
public final class RedstoneMechanismTask implements Task {
    private final RedstoneMechanism.Kind kind;
    private final BlockPos anchor;
    private final Direction facing;
    private Approach approach;
    private int stage;
    private int ticks;
    private int waitTicks;
    private boolean done;
    private TaskStatus status = TaskStatus.RUNNING;
    private String summary = "";
    private ItemStack pushItem = ItemStack.EMPTY;
    private ItemStack cargo = ItemStack.EMPTY;
    private int cargoBefore;

    public RedstoneMechanismTask(RedstoneMechanism.Kind kind, BlockPos anchor, Direction facing) {
        if (kind == null) throw new IllegalArgumentException("mechanism kind must not be null");
        if (anchor == null) throw new IllegalArgumentException("anchor must not be null");
        this.kind = kind;
        this.anchor = anchor.immutable();
        Direction horizontal = facing == null || facing.getAxis() == Direction.Axis.Y ? Direction.EAST : facing;
        this.facing = horizontal;
    }

    @Override
    public String type() {
        return "redstone_mechanism";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) return status;
        if (++ticks > 1_200) return fail("I could not build the " + kind.name().toLowerCase() + " in time");
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (!level.hasChunkAt(anchor)) return fail("the mechanism site is not loaded");
        if (approach == null && stage == 0) {
            approach = new Approach(anchor);
        }
        if (approach != null) {
            switch (approach.tick(c)) {
                case MOVING -> {
                    return TaskStatus.RUNNING;
                }
                case UNREACHABLE -> {
                    return fail("I can't reach the mechanism site at " + coords(anchor));
                }
                case IN_REACH -> approach = null;
            }
        }
        return switch (stage) {
            case 0 -> preflight(c);
            case 1 -> placeMechanism(c);
            case 2 -> prepareInput(c);
            case 3 -> toggleAndWait(c);
            default -> observe(c);
        };
    }

    private TaskStatus preflight(TaskContext c) {
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        BlockPos front = anchor.relative(facing);
        BlockPos leverCell = anchor.relative(facing.getOpposite());
        if (kind == RedstoneMechanism.Kind.HOPPER) {
            BlockPos chestPos = anchor.below();
            BlockPos support = anchor.below(2);
            if (!clear(level, anchor) || !clear(level, chestPos) || !solid(level, support))
                return fail("a hopper needs two free cells above a solid support");
            if (protectedCell(c, anchor) || protectedCell(c, chestPos)) return fail("the hopper site is protected");
            if (count(companion, Items.HOPPER) < 1 || count(companion, Items.CHEST) < 1)
                return fail("I need a hopper and a chest to build the hopper transfer");
            cargo = findCargo(companion, stack -> !stack.is(Items.CHEST) && !stack.is(Items.HOPPER));
            if (cargo.isEmpty()) return fail("I have no item to move through the hopper");
        } else {
            if (!clear(level, anchor)
                    || !clear(level, front)
                    || !clear(level, leverCell)
                    || !solid(level, anchor.below()))
                return fail(kind.name().toLowerCase() + " needs a solid support and free block, front and lever cells");
            if (protectedCell(c, anchor)
                    || protectedCell(c, front)
                    || protectedCell(c, leverCell)
                    || protectedCell(c, anchor.below())) return fail("the mechanism site is protected");
            Item mechanism = kind == RedstoneMechanism.Kind.PISTON ? Items.PISTON : Items.DISPENSER;
            if (count(companion, mechanism) < 1 || count(companion, Items.LEVER) < 1)
                return fail("I need a " + (kind == RedstoneMechanism.Kind.PISTON ? "piston" : "dispenser")
                        + " and a lever");
            if (kind == RedstoneMechanism.Kind.PISTON) {
                pushItem = findCargo(
                        companion,
                        stack -> stack.getItem() instanceof BlockItem item
                                && item.getBlock() != Blocks.PISTON
                                && item.getBlock() != Blocks.LEVER
                                && item.getBlock() != Blocks.DISPENSER
                                && item.getBlock() != Blocks.HOPPER
                                && item.getBlock() != Blocks.CHEST);
                if (pushItem.isEmpty()) return fail("I have no solid block to push with the piston");
            } else {
                cargo = findCargo(companion, stack -> !stack.is(Items.DISPENSER) && !stack.is(Items.LEVER));
                if (cargo.isEmpty()) return fail("I have no item to dispense");
            }
        }
        stage = 1;
        return TaskStatus.RUNNING;
    }

    private TaskStatus placeMechanism(TaskContext c) {
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (kind == RedstoneMechanism.Kind.HOPPER) {
            ItemStack chest = takeOne(companion, Items.CHEST);
            if (chest.isEmpty()) return fail("I lost the chest before placing it");
            companion.hands().place(chest, anchor.below(2), Direction.UP);
            if (!level.getBlockState(anchor.below()).is(Blocks.CHEST))
                return fail("the chest did not place at " + coords(anchor.below()));
            ItemStack hopper = takeOne(companion, Items.HOPPER);
            if (hopper.isEmpty()) return fail("I lost the hopper before placing it");
            companion.hands().place(hopper, anchor.below(), Direction.UP);
            if (!level.getBlockState(anchor).is(Blocks.HOPPER)
                    || level.getBlockState(anchor).getValue(HopperBlock.FACING) != Direction.DOWN)
                return fail("the hopper did not place facing down at " + coords(anchor));
        } else {
            Item mechanism = kind == RedstoneMechanism.Kind.PISTON ? Items.PISTON : Items.DISPENSER;
            ItemStack stack = takeOne(companion, mechanism);
            if (stack.isEmpty()) return fail("I lost the mechanism item before placing it");
            float yaw = yawFor(facing);
            companion.hands().placeDirected(stack, anchor.below(), Direction.UP, yaw, 0.0F);
            var placed = level.getBlockState(anchor);
            var expected = kind == RedstoneMechanism.Kind.PISTON ? Blocks.PISTON : Blocks.DISPENSER;
            if (!placed.is(expected)) return fail("the " + kind.name().toLowerCase() + " did not place");
            Direction actual = kind == RedstoneMechanism.Kind.PISTON
                    ? placed.getValue(PistonBaseBlock.FACING)
                    : placed.getValue(DispenserBlock.FACING);
            if (actual != facing) {
                return fail("the " + kind.name().toLowerCase() + " faces " + actual + " instead of " + facing);
            }
        }
        stage = 2;
        return TaskStatus.RUNNING;
    }

    private TaskStatus prepareInput(TaskContext c) {
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (kind == RedstoneMechanism.Kind.PISTON) {
            ItemStack one = takeFromStack(companion, pushItem);
            if (one.isEmpty()) return fail("I lost the block to push");
            companion.hands().place(one, anchor.relative(facing).below(), Direction.UP);
            if (!level.getBlockState(anchor.relative(facing)).is(((BlockItem) pushItem.getItem()).getBlock()))
                return fail("the pushed block did not place in front of the piston");
        }
        if (kind == RedstoneMechanism.Kind.HOPPER) {
            Container hopper = ContainerAccess.at(level, anchor).orElse(null);
            if (hopper == null) return fail("the hopper has no inventory");
            ItemStack one = takeFromStack(companion, cargo);
            if (one.isEmpty()) return fail("I lost the item to move");
            if (!insert(hopper, one)) {
                InventoryOps.insertOrDrop(companion, one);
                return fail("the hopper refused the item");
            }
            cargoBefore = countContainer(hopper);
            stage = 4;
            return TaskStatus.RUNNING;
        }
        if (kind == RedstoneMechanism.Kind.DISPENSER) {
            Container dispenser = ContainerAccess.at(level, anchor).orElse(null);
            if (dispenser == null) return fail("the dispenser has no inventory");
            ItemStack one = takeFromStack(companion, cargo);
            if (one.isEmpty()) return fail("I lost the item to dispense");
            if (!insert(dispenser, one)) {
                InventoryOps.insertOrDrop(companion, one);
                return fail("the dispenser refused the item");
            }
            cargoBefore = countContainer(dispenser);
        }
        ItemStack lever = takeOne(companion, Items.LEVER);
        if (lever.isEmpty()) return fail("I lost the lever");
        companion.hands().place(lever, anchor, facing.getOpposite());
        if (!level.getBlockState(anchor.relative(facing.getOpposite())).is(Blocks.LEVER))
            return fail("the lever did not attach behind the mechanism");
        stage = 3;
        return TaskStatus.RUNNING;
    }

    private TaskStatus toggleAndWait(TaskContext c) {
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        BlockPos leverPos = anchor.relative(facing.getOpposite());
        if (!level.getBlockState(leverPos).is(Blocks.LEVER)) return fail("the lever is gone");
        if (!level.getBlockState(leverPos).getValue(LeverBlock.POWERED)) {
            companion.hands().use(leverPos);
            if (!level.getBlockState(leverPos).getValue(LeverBlock.POWERED)) {
                return fail("the lever did not switch on");
            }
        }
        stage = 4;
        waitTicks = 0;
        return TaskStatus.RUNNING;
    }

    private TaskStatus observe(TaskContext c) {
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (++waitTicks > RedstoneMechanism.EFFECT_WAIT_TICKS + 40) {
            return fail("the " + kind.name().toLowerCase() + " showed no effect");
        }
        switch (kind) {
            case PISTON -> {
                var state = level.getBlockState(anchor);
                if (state.is(Blocks.PISTON) && state.getValue(PistonBaseBlock.EXTENDED)) {
                    BlockPos moved = anchor.relative(facing, 2);
                    summary = "built a lever-driven piston at " + coords(anchor)
                            + "; it extended and pushed the block to " + coords(moved);
                    return finish(TaskStatus.SUCCESS);
                }
            }
            case DISPENSER -> {
                Container dispenser = ContainerAccess.at(level, anchor).orElse(null);
                if (dispenser == null) return fail("the dispenser inventory disappeared");
                if (countContainer(dispenser) < cargoBefore) {
                    summary = "built a lever-driven dispenser at " + coords(anchor) + "; it fired and used "
                            + (cargoBefore - countContainer(dispenser)) + " item(s)";
                    return finish(TaskStatus.SUCCESS);
                }
            }
            case HOPPER -> {
                Container hopper = ContainerAccess.at(level, anchor).orElse(null);
                Container chest = ContainerAccess.at(level, anchor.below()).orElse(null);
                if (hopper == null || chest == null) return fail("the hopper or chest inventory disappeared");
                if (countContainer(hopper) < cargoBefore && countContainer(chest) > 0) {
                    summary = "built a hopper at " + coords(anchor) + " and moved the item into the chest below";
                    return finish(TaskStatus.SUCCESS);
                }
            }
        }
        return TaskStatus.RUNNING;
    }

    private static ItemStack findCargo(CompanionEntity companion, Predicate<ItemStack> filter) {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty() && filter.test(stack)) return stack.copyWithCount(1);
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack takeOne(CompanionEntity companion, Item item) {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (stack.is(item)) {
                ItemStack one = stack.copyWithCount(1);
                stack.shrink(1);
                if (stack.isEmpty()) companion.inventory().setItem(slot, ItemStack.EMPTY);
                companion.inventory().setChanged();
                return one;
            }
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack takeFromStack(CompanionEntity companion, ItemStack wanted) {
        return takeOne(companion, wanted.getItem());
    }

    private static int count(CompanionEntity companion, Item item) {
        int count = 0;
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (stack.is(item)) count += stack.getCount();
        }
        return count;
    }

    private static boolean insert(Container container, ItemStack one) {
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack existing = container.getItem(slot);
            if (existing.isEmpty() || existing.is(one.getItem()) && existing.getCount() < existing.getMaxStackSize()) {
                if (existing.isEmpty()) container.setItem(slot, one.copy());
                else existing.grow(one.getCount());
                container.setChanged();
                return true;
            }
        }
        return false;
    }

    private static int countContainer(Container container) {
        int count = 0;
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            count += container.getItem(slot).getCount();
        }
        return count;
    }

    private static boolean protectedCell(TaskContext c, BlockPos pos) {
        return PlaceGuard.protects(c, pos) || !c.companion().hands().canInteract(pos);
    }

    private static boolean clear(ServerLevel level, BlockPos pos) {
        return level.hasChunkAt(pos) && level.getBlockState(pos).canBeReplaced();
    }

    private static boolean solid(ServerLevel level, BlockPos pos) {
        return level.hasChunkAt(pos)
                && !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
    }

    private static float yawFor(Direction facing) {
        return (float) Math.toDegrees(Math.atan2(facing.getStepX(), -facing.getStepZ()));
    }

    private TaskStatus fail(String reason) {
        summary = reason;
        return finish(TaskStatus.FAILED);
    }

    private TaskStatus finish(TaskStatus next) {
        status = next;
        done = true;
        return next;
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    @Override
    public void stop(TaskContext c) {
        if (approach != null) {
            approach.stop(c);
            approach = null;
        }
    }

    @Override
    public String describe() {
        return "building a " + kind.name().toLowerCase() + " at " + coords(anchor);
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
