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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.RedstoneWallTorchBlock;
import net.minecraft.world.level.block.RepeaterBlock;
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
    private final Item sortedItem;
    private Item sorterFiller;
    private Item sorterOther;
    private BlockItem sorterSolid;
    private int sorterTargetCount;
    private int[] sorterFillerSlots;
    private int sorterWaitTicks;
    private int sorterTicks;
    private int sorterObserveCooldown;

    public RedstoneMechanismTask(RedstoneMechanism.Kind kind, BlockPos anchor, Direction facing) {
        this(kind, anchor, facing, null);
    }

    public RedstoneMechanismTask(RedstoneMechanism.Kind kind, BlockPos anchor, Direction facing, Item sortedItem) {
        if (kind == null) throw new IllegalArgumentException("mechanism kind must not be null");
        if (anchor == null) throw new IllegalArgumentException("anchor must not be null");
        this.kind = kind;
        this.anchor = anchor.immutable();
        Direction horizontal = facing == null || facing.getAxis() == Direction.Axis.Y ? Direction.EAST : facing;
        this.facing = horizontal;
        this.sortedItem = sortedItem;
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
        if (kind == RedstoneMechanism.Kind.SORTER) {
            return tickSorter(c, companion, level);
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

    private Direction sorterSide() {
        return facing.getCounterClockWise();
    }

    private BlockPos sorterSpot(int sideOffset, int forwardOffset, int yOffset) {
        Direction side = sorterSide();
        return anchor.above(yOffset)
                .offset(side.getStepX() * sideOffset, 0, side.getStepZ() * sideOffset)
                .offset(facing.getStepX() * forwardOffset, 0, facing.getStepZ() * forwardOffset);
    }

    private TaskStatus tickSorter(TaskContext c, CompanionEntity companion, ServerLevel level) {
        if (++sorterTicks > 2_000) {
            return fail("I could not build and verify the item sorter in time");
        }
        return switch (stage) {
            case 0 -> sorterPreflight(c, companion, level);
            case 1 -> sorterBuild(c, companion, level);
            case 2 -> sorterLoadFilter(c, companion, level);
            case 3 -> sorterSettleBaseline(c, level);
            case 4 -> sorterFeedTest(c, companion, level);
            case 5 -> sorterObserveTest(c, level);
            default -> TaskStatus.RUNNING;
        };
    }

    private TaskStatus sorterPreflight(TaskContext c, CompanionEntity companion, ServerLevel level) {
        if (sortedItem == null) {
            return fail("a sorting module needs an item to sort");
        }
        ItemStack targetPrototype = new ItemStack(sortedItem);
        int targetMax = targetPrototype.getMaxStackSize();
        if (targetMax < 2) {
            return fail("a sorting module needs a stackable item, not " + itemId(sortedItem));
        }
        List<BlockPos> placedCells = List.of(
                sorterSpot(0, 0, 0),
                sorterSpot(-1, 0, 0),
                sorterSpot(-2, 0, 0),
                sorterSpot(0, 1, 0),
                sorterSpot(0, 0, -1),
                sorterSpot(1, 0, -1),
                sorterSpot(0, 1, -1),
                sorterSpot(-1, -1, -1),
                sorterSpot(-2, -1, -1),
                sorterSpot(-2, 0, -1),
                sorterSpot(-1, 0, -1),
                sorterSpot(-3, 0, -1),
                sorterSpot(-3, -1, -1),
                sorterSpot(0, -1, -1),
                sorterSpot(0, 0, 1),
                sorterSpot(0, 1, 1),
                sorterSpot(0, 0, 2));
        List<BlockPos> floorCells = List.of(
                sorterSpot(-2, 0, -2),
                sorterSpot(-1, 0, -2),
                sorterSpot(-1, -1, -2),
                sorterSpot(0, 1, -2),
                sorterSpot(1, 0, -2),
                sorterSpot(-3, 0, -2),
                sorterSpot(-3, -1, -2),
                sorterSpot(-2, -1, -2));
        for (BlockPos cell : placedCells) {
            if (!level.hasChunkAt(cell)) return fail("the sorter site is not loaded");
            if (!clear(level, cell)) return fail("the sorter footprint is occupied at " + coords(cell));
            if (protectedCell(c, cell)) return fail("the sorter site is protected at " + coords(cell));
        }
        for (BlockPos cell : floorCells) {
            if (!solid(level, cell)) return fail("the sorter needs solid ground at " + coords(cell));
            if (protectedCell(c, cell)) return fail("the sorter site is protected at " + coords(cell));
        }
        List<Item> carried = carriedItemTypes(companion);
        Item filler = null;
        int[] fillerSlots = null;
        for (Item candidate : carried) {
            if (candidate == sortedItem) continue;
            if (new ItemStack(candidate).getMaxStackSize() < 2) continue;
            var filter = RedstoneMechanism.sorterFilter(targetMax, new ItemStack(candidate).getMaxStackSize());
            if (filter.isEmpty()) continue;
            int fillers = 0;
            for (int count : filter.get().fillerSlotsCopy()) fillers += count;
            if (count(companion, candidate) < fillers) continue;
            filler = candidate;
            fillerSlots = filter.get().fillerSlotsCopy();
            sorterTargetCount = filter.get().targetCount();
            break;
        }
        if (filler == null || fillerSlots == null) {
            return fail("I need enough stackable filler items to build the sorter filter around " + itemId(sortedItem));
        }
        Item other = null;
        for (Item candidate : carried) {
            if (candidate == sortedItem || candidate == filler) continue;
            if (count(companion, candidate) < 1) continue;
            other = candidate;
            break;
        }
        if (other == null) {
            return fail("I need a different carried item to test the sorter overflow");
        }
        BlockItem solidBlock = null;
        for (Item candidate : carried) {
            if (!(candidate instanceof BlockItem blockItem)) continue;
            if (count(companion, candidate) < 5) continue;
            if (!blockItem.getBlock().defaultBlockState().isRedstoneConductor(level, anchor)) continue;
            solidBlock = blockItem;
            break;
        }
        if (solidBlock == null) {
            return fail("I need 5 solid building blocks for the sorter supports");
        }
        Map<Item, Integer> needed = new HashMap<>();
        needed.merge(sortedItem, sorterTargetCount + 2, Integer::sum);
        int fillerTotal = 0;
        for (int count : fillerSlots) fillerTotal += count;
        needed.merge(filler, fillerTotal, Integer::sum);
        needed.merge(other, 1, Integer::sum);
        needed.merge(solidBlock.asItem(), 5, Integer::sum);
        for (var entry : needed.entrySet()) {
            int available = count(companion, entry.getKey());
            if (available < entry.getValue()) {
                return fail("I need " + entry.getValue() + " " + itemId(entry.getKey()) + " for the sorter but carry "
                        + available);
            }
        }
        int mechanisms = 3;
        if (count(companion, Items.HOPPER) < mechanisms) return fail("I need 3 hoppers for the sorter");
        if (count(companion, Items.CHEST) < 3) return fail("I need 3 chests for the sorter");
        if (count(companion, Items.COMPARATOR) < 1) return fail("I need a comparator for the sorter");
        if (count(companion, Items.REPEATER) < 1) return fail("I need a redstone repeater for the sorter");
        if (count(companion, Items.REDSTONE_TORCH) < 1) return fail("I need a redstone torch for the sorter");
        if (count(companion, Items.REDSTONE) < RedstoneMechanism.SORTER_DUSTS) {
            return fail("I need " + RedstoneMechanism.SORTER_DUSTS + " redstone dust for the sorter");
        }
        sorterFiller = filler;
        sorterFillerSlots = fillerSlots;
        sorterOther = other;
        sorterSolid = solidBlock;
        stage = 1;
        return TaskStatus.RUNNING;
    }

    private TaskStatus sorterBuild(TaskContext c, CompanionEntity companion, ServerLevel level) {
        Direction side = sorterSide();
        BlockPos supportP = sorterSpot(-2, 0, -1);
        BlockPos supportC = sorterSpot(-1, 0, -1);
        BlockPos supportB = sorterSpot(-1, -1, -1);
        BlockPos supportS1 = sorterSpot(0, 1, -1);
        BlockPos supportS2 = sorterSpot(0, 1, 0);
        BlockPos outputChest = sorterSpot(1, 0, -1);
        BlockPos overflowChest = sorterSpot(0, 1, 1);
        BlockPos outputHopper = sorterSpot(0, 0, -1);
        BlockPos filterHopper = sorterSpot(0, 0, 0);
        BlockPos transportHopper = sorterSpot(0, 0, 1);
        BlockPos inputChest = sorterSpot(0, 0, 2);
        BlockPos comparatorPos = sorterSpot(-1, 0, 0);
        BlockPos dust1 = sorterSpot(-2, 0, 0);
        BlockPos dust2 = sorterSpot(-3, 0, -1);
        BlockPos dust3 = sorterSpot(-3, -1, -1);
        BlockPos repeaterPos = sorterSpot(-2, -1, -1);
        BlockPos torchPos = sorterSpot(0, -1, -1);
        if (!placeSorterBlock(
                c, companion, sorterSolid, supportP, sorterSpot(-2, 0, -2), Direction.UP, "sorter support")) {
            return finish(TaskStatus.FAILED);
        }
        if (!placeSorterBlock(
                c, companion, sorterSolid, supportC, sorterSpot(-1, 0, -2), Direction.UP, "sorter support")) {
            return finish(TaskStatus.FAILED);
        }
        if (!placeSorterBlock(
                c, companion, sorterSolid, supportB, sorterSpot(-1, -1, -2), Direction.UP, "sorter support")) {
            return finish(TaskStatus.FAILED);
        }
        if (!placeSorterBlock(
                c, companion, sorterSolid, supportS1, sorterSpot(0, 1, -2), Direction.UP, "sorter support")) {
            return finish(TaskStatus.FAILED);
        }
        if (!placeSorterBlock(c, companion, sorterSolid, supportS2, supportS1, Direction.UP, "sorter support")) {
            return finish(TaskStatus.FAILED);
        }
        if (!placeSorterBlock(
                c, companion, Items.CHEST, outputChest, sorterSpot(1, 0, -2), Direction.UP, "output chest")) {
            return finish(TaskStatus.FAILED);
        }
        if (!placeSorterBlock(c, companion, Items.CHEST, overflowChest, supportS2, Direction.UP, "overflow chest")) {
            return finish(TaskStatus.FAILED);
        }
        if (!placeSorterHopper(c, companion, outputHopper, outputChest, side.getOpposite(), side, "output hopper")) {
            return finish(TaskStatus.FAILED);
        }
        if (!placeSorterHopper(c, companion, filterHopper, supportS2, facing.getOpposite(), facing, "filter hopper")) {
            return finish(TaskStatus.FAILED);
        }
        if (!placeSorterHopper(
                c, companion, transportHopper, overflowChest, facing.getOpposite(), facing, "transport hopper")) {
            return finish(TaskStatus.FAILED);
        }
        if (!placeSorterBlock(c, companion, Items.CHEST, inputChest, transportHopper, Direction.UP, "input chest")) {
            return finish(TaskStatus.FAILED);
        }
        if (!placeSorterDirected(
                c,
                companion,
                Items.COMPARATOR,
                comparatorPos,
                supportC,
                Direction.UP,
                side,
                Blocks.COMPARATOR,
                "comparator")) {
            return finish(TaskStatus.FAILED);
        }
        if (!placeSorterBlock(c, companion, Items.REDSTONE, dust1, supportP, Direction.UP, "redstone dust")) {
            return finish(TaskStatus.FAILED);
        }
        if (!placeSorterBlock(
                c, companion, Items.REDSTONE, dust2, sorterSpot(-3, 0, -2), Direction.UP, "redstone dust")) {
            return finish(TaskStatus.FAILED);
        }
        if (!placeSorterBlock(
                c, companion, Items.REDSTONE, dust3, sorterSpot(-3, -1, -2), Direction.UP, "redstone dust")) {
            return finish(TaskStatus.FAILED);
        }
        if (!placeSorterDirected(
                c,
                companion,
                Items.REPEATER,
                repeaterPos,
                sorterSpot(-2, -1, -2),
                Direction.UP,
                side.getOpposite(),
                Blocks.REPEATER,
                "repeater")) {
            return finish(TaskStatus.FAILED);
        }
        if (!placeSorterDirected(
                c,
                companion,
                Items.REDSTONE_TORCH,
                torchPos,
                supportB,
                side,
                side,
                Blocks.REDSTONE_WALL_TORCH,
                "redstone torch")) {
            return finish(TaskStatus.FAILED);
        }
        var comparatorState = level.getBlockState(comparatorPos);
        if (!(comparatorState.getBlock() instanceof ComparatorBlock)
                || comparatorState.getValue(ComparatorBlock.FACING) != side) {
            return fail("the comparator did not attach to the filter hopper");
        }
        var repeaterState = level.getBlockState(repeaterPos);
        if (!(repeaterState.getBlock() instanceof RepeaterBlock)
                || repeaterState.getValue(RepeaterBlock.FACING) != side.getOpposite()) {
            return fail("the repeater did not face the sorter circuit");
        }
        stage = 2;
        return TaskStatus.RUNNING;
    }

    private boolean placeSorterBlock(
            TaskContext c,
            CompanionEntity companion,
            Item item,
            BlockPos target,
            BlockPos against,
            Direction face,
            String label) {
        ItemStack stack = takeOne(companion, item);
        if (stack.isEmpty()) {
            fail("I lost the " + label + " before placing it");
            return false;
        }
        companion.hands().place(stack, against, face);
        if (!levelBlockMatches(c, target, item)) {
            fail("the " + label + " did not place at " + coords(target));
            return false;
        }
        return true;
    }

    private boolean placeSorterHopper(
            TaskContext c,
            CompanionEntity companion,
            BlockPos target,
            BlockPos against,
            Direction face,
            Direction expectedFacing,
            String label) {
        ItemStack stack = takeOne(companion, Items.HOPPER);
        if (stack.isEmpty()) {
            fail("I lost the " + label + " before placing it");
            return false;
        }
        companion.hands().place(stack, against, face);
        var state = c.level().getBlockState(target);
        if (!state.is(Blocks.HOPPER) || state.getValue(HopperBlock.FACING) != expectedFacing) {
            fail("the " + label + " did not face " + expectedFacing.name().toLowerCase());
            return false;
        }
        return true;
    }

    private boolean placeSorterDirected(
            TaskContext c,
            CompanionEntity companion,
            Item item,
            BlockPos target,
            BlockPos against,
            Direction face,
            Direction lookDirection,
            net.minecraft.world.level.block.Block expected,
            String label) {
        ItemStack stack = takeOne(companion, item);
        if (stack.isEmpty()) {
            fail("I lost the " + label + " before placing it");
            return false;
        }
        companion.hands().placeDirected(stack, against, face, yawFor(lookDirection), 0.0F);
        if (!c.level().getBlockState(target).is(expected)) {
            fail("the " + label + " did not place at " + coords(target));
            return false;
        }
        return true;
    }

    private boolean levelBlockMatches(TaskContext c, BlockPos target, Item item) {
        if (!(item instanceof BlockItem blockItem)) return false;
        return c.level().getBlockState(target).is(blockItem.getBlock());
    }

    private TaskStatus sorterLoadFilter(TaskContext c, CompanionEntity companion, ServerLevel level) {
        Container filter = ContainerAccess.at(level, sorterSpot(0, 0, 0)).orElse(null);
        if (filter == null) return fail("the filter hopper has no inventory");
        int fillerTotal = 0;
        for (int count : sorterFillerSlots) fillerTotal += count;
        if (!extract(companion, sortedItem, sorterTargetCount) || !extract(companion, sorterFiller, fillerTotal)) {
            return fail("I lost the filter items before loading the sorter");
        }
        filter.setItem(0, new ItemStack(sortedItem, sorterTargetCount));
        for (int slot = 0; slot < 4; slot++) {
            filter.setItem(slot + 1, new ItemStack(sorterFiller, sorterFillerSlots[slot]));
        }
        filter.setChanged();
        level.updateNeighbourForOutputSignal(sorterSpot(0, 0, 0), Blocks.HOPPER);
        stage = 3;
        sorterWaitTicks = 0;
        return TaskStatus.RUNNING;
    }

    private TaskStatus sorterSettleBaseline(TaskContext c, ServerLevel level) {
        if (++sorterWaitTicks < 12) return TaskStatus.RUNNING;
        Container filter = ContainerAccess.at(level, sorterSpot(0, 0, 0)).orElse(null);
        if (filter == null) return fail("the filter hopper inventory disappeared");
        if (countContainer(filter) != RedstoneMechanism.SORTER_BASELINE_COUNT) {
            return fail("the sorter filter did not keep its baseline load");
        }
        if (!torchLit(level) || outputHopperEnabled(level)) {
            return fail("the sorter output hopper did not stay locked before the test");
        }
        if (!containerEmpty(level, sorterSpot(1, 0, -1)) || !containerEmpty(level, sorterSpot(0, 1, 1))) {
            return fail("the sorter chests were not empty before the test");
        }
        stage = 4;
        return TaskStatus.RUNNING;
    }

    private TaskStatus sorterFeedTest(TaskContext c, CompanionEntity companion, ServerLevel level) {
        Container input = ContainerAccess.at(level, sorterSpot(0, 0, 2)).orElse(null);
        if (input == null) return fail("the sorter input chest has no inventory");
        if (count(companion, sortedItem) < 2 || count(companion, sorterOther) < 1) {
            return fail("I lost the carried test items before feeding the sorter");
        }
        if (!extract(companion, sortedItem, 2) || !extract(companion, sorterOther, 1)) {
            return fail("I lost the carried test items before feeding the sorter");
        }
        if (!insert(input, new ItemStack(sortedItem, 2)) || !insert(input, new ItemStack(sorterOther, 1))) {
            return fail("the sorter input chest refused the test items");
        }
        stage = 5;
        sorterWaitTicks = 0;
        sorterObserveCooldown = 0;
        return TaskStatus.RUNNING;
    }

    private TaskStatus sorterObserveTest(TaskContext c, ServerLevel level) {
        if (++sorterWaitTicks > RedstoneMechanism.SORTER_TEST_WAIT_TICKS) {
            return fail("the sorter did not route the matching and nonmatching test items to their chests");
        }
        if (sorterObserveCooldown > 0) {
            sorterObserveCooldown--;
            return TaskStatus.RUNNING;
        }
        // Hoppers transfer once every eight ticks; polling on that cadence avoids reacquiring and scanning every
        // container on every tick while still observing each routing step.
        sorterObserveCooldown = 7;
        Container output = ContainerAccess.at(level, sorterSpot(1, 0, -1)).orElse(null);
        Container overflow = ContainerAccess.at(level, sorterSpot(0, 1, 1)).orElse(null);
        Container filter = ContainerAccess.at(level, sorterSpot(0, 0, 0)).orElse(null);
        Container input = ContainerAccess.at(level, sorterSpot(0, 0, 2)).orElse(null);
        if (output == null || overflow == null || filter == null || input == null) {
            return fail("a sorter inventory disappeared");
        }
        if (countItem(output, sorterOther) > 0 || countItem(overflow, sortedItem) > 0) {
            return fail("the sorter sent the test items to the wrong chests");
        }
        int matched = countItem(output, sortedItem);
        int overflowed = countItem(overflow, sorterOther);
        if (matched > 1 || overflowed > 1) {
            return fail("the sorter moved more items than the test supplied");
        }
        Container outputHopper = ContainerAccess.at(level, sorterSpot(0, 0, -1)).orElse(null);
        if (outputHopper == null) return fail("the sorter output hopper disappeared");
        int buffered = countItem(outputHopper, sortedItem);
        if (buffered > 1 || countContainer(outputHopper) != buffered) {
            return fail("the sorter output hopper held unexpected items");
        }
        if (countContainer(input) != 0 || countContainer(output) != 1 || countContainer(overflow) != 1) {
            return TaskStatus.RUNNING;
        }
        if (matched != 1 || overflowed != 1 || buffered != 1) {
            return fail("the sorter routed the wrong test items");
        }
        if (countContainer(filter) != RedstoneMechanism.SORTER_BASELINE_COUNT
                || countItem(filter, sortedItem) != sorterTargetCount) {
            return fail("the sorter filter load changed after the test");
        }
        if (!torchLit(level) || outputHopperEnabled(level)) {
            return TaskStatus.RUNNING;
        }
        summary = "built an item sorter at " + coords(anchor) + "; routed " + itemId(sortedItem)
                + " to the matching chest and " + itemId(sorterOther) + " to the overflow chest";
        return finish(TaskStatus.SUCCESS);
    }

    private boolean torchLit(ServerLevel level) {
        var state = level.getBlockState(sorterSpot(0, -1, -1));
        return state.is(Blocks.REDSTONE_WALL_TORCH) && state.getValue(RedstoneWallTorchBlock.LIT);
    }

    private boolean outputHopperEnabled(ServerLevel level) {
        var state = level.getBlockState(sorterSpot(0, 0, -1));
        return state.is(Blocks.HOPPER) && state.getValue(HopperBlock.ENABLED);
    }

    private static boolean containerEmpty(ServerLevel level, BlockPos pos) {
        Container container = ContainerAccess.at(level, pos).orElse(null);
        return container != null && countContainer(container) == 0;
    }

    private static int countItem(Container container, Item item) {
        int count = 0;
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (stack.is(item)) count += stack.getCount();
        }
        return count;
    }

    private static boolean extract(CompanionEntity companion, Item item, int amount) {
        int remaining = amount;
        for (int slot = 0; slot < companion.inventory().getContainerSize() && remaining > 0; slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.is(item)) continue;
            int take = Math.min(remaining, stack.getCount());
            stack.shrink(take);
            remaining -= take;
            if (stack.isEmpty()) companion.inventory().setItem(slot, ItemStack.EMPTY);
        }
        if (remaining > 0) return false;
        companion.inventory().setChanged();
        return true;
    }

    private static List<Item> carriedItemTypes(CompanionEntity companion) {
        List<Item> types = new ArrayList<>();
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty() && !types.contains(stack.getItem())) {
                types.add(stack.getItem());
            }
        }
        return types;
    }

    private static String itemId(Item item) {
        return BuiltInRegistries.ITEM.getKey(item).toString();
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
