package dev.friendai.features.interaction.minecraft.task;

import dev.friendai.agent.autonomy.SpendingFloors;
import dev.friendai.debug.DebugAction;
import dev.friendai.debug.DebugTarget;
import dev.friendai.features.cooking.minecraft.FuelPolicy;
import dev.friendai.features.cooking.minecraft.FurnaceSlots;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.task.autonomy.ProtectionText;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.Approach;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.ComparatorBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.ComparatorMode;

/**
 * Uses a door, trapdoor, fence gate, lever or button and verifies any requested state, or commissions a repeater's
 * delay and a comparator's mode through the same permission-checked vanilla clicks.
 */
public final class UseBlockTask implements Task {
    // Vanilla buttons normally release in 20 or 30 ticks. An arrow can hold a wooden button longer.
    private static final int BUTTON_RELEASE_LIMIT_TICKS = 40;
    // A repeater reaches any other delay in at most three clicks; one spare click keeps the bound honest.
    private static final int MAX_DELAY_USES = 4;

    private final BlockPos pos;
    private final String want;
    private final int delay;
    private final ComparatorMode mode;
    private final String fuelItem;

    private Approach approach;
    private Block buttonAwaitingRelease;
    private int buttonWaitTicks;
    private int delayUses;
    private String summary = "";

    public UseBlockTask(BlockPos pos, String want) {
        this(pos, want, 0, null, null);
    }

    /** Sets a repeater's delay (1..4) or a comparator's mode; exactly one requested state is accepted. */
    public UseBlockTask(BlockPos pos, String want, int delay, ComparatorMode mode) {
        this(pos, want, delay, mode, null);
    }

    /** Loads carried fuel into a furnace at {@code pos}; exactly one action shape is accepted. */
    public UseBlockTask(BlockPos pos, String want, int delay, ComparatorMode mode, String fuelItem) {
        if (delay != 0 && (delay < 1 || delay > 4)) throw new IllegalArgumentException("repeater delay must be 1 to 4");
        if (delay != 0 && mode != null)
            throw new IllegalArgumentException("use_block takes a repeater delay or a comparator mode, not both");
        if (want != null && (delay != 0 || mode != null))
            throw new IllegalArgumentException("use_block takes want or a redstone setting, not both");
        String fuel = fuelItem == null ? "" : fuelItem.strip();
        if (!fuel.isEmpty() && (want != null || delay != 0 || mode != null))
            throw new IllegalArgumentException("use_block takes fuel instead of want or a redstone setting");
        this.pos = pos;
        this.want = want;
        this.delay = delay;
        this.mode = mode;
        this.fuelItem = fuel;
    }

    @Override
    public String type() {
        return "use_block";
    }

    @Override
    public List<DebugTarget> debugTargets() {
        return List.of(new DebugTarget(pos.getX(), pos.getY(), pos.getZ(), DebugAction.USE, settingLabel()));
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        BlockState state = c.level().getBlockState(pos);
        if (buttonAwaitingRelease != null) {
            return awaitButtonRelease(state);
        }
        if (delay != 0) {
            return tickDelay(c, state);
        }
        if (mode != null) {
            return tickMode(c, state);
        }
        if (!fuelItem.isEmpty()) {
            return tickFuel(c);
        }
        if (!whitelisted(state)) {
            summary = "I can only use doors, trapdoors, fence gates, levers and buttons; " + coords() + " is "
                    + blockId(state);
            return TaskStatus.FAILED;
        }
        BooleanProperty requested = null;
        if (want != null) {
            requested = property(state, want);
            if (requested == null) {
                summary = blockId(state) + " can't be " + want;
                return TaskStatus.FAILED;
            }
            if (state.getValue(requested) == wantedValue(want)) {
                summary = blockId(state) + " at " + coords() + " is already " + want;
                return TaskStatus.SUCCESS;
            }
        }
        if (!c.companion().hands().canInteract(pos)) {
            summary = coords() + " is " + ProtectionText.describe(c, pos);
            return TaskStatus.FAILED;
        }
        if ("off".equals(want) && state.is(BlockTags.BUTTONS)) {
            stopApproach(c);
            buttonAwaitingRelease = state.getBlock();
            return TaskStatus.RUNNING;
        }
        if (approach == null) {
            approach = new Approach(pos);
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

        BlockState before = c.level().getBlockState(pos);
        if (!before.is(state.getBlock())) {
            summary = "the block at " + coords() + " changed while approaching";
            return TaskStatus.FAILED;
        }
        String id = blockId(before);
        if (requested != null && before.getValue(requested) == wantedValue(want)) {
            summary = id + " at " + coords() + " is already " + want;
            return TaskStatus.SUCCESS;
        }
        // Protection and occupancy can change while the body walks to the block, so the guard is re-read at the action
        // rather than trusted from the approach.
        if (!c.companion().hands().canInteract(pos) || PlaceGuard.protects(c, pos)) {
            summary = coords() + " is " + ProtectionText.describe(c, pos);
            return TaskStatus.FAILED;
        }
        c.companion().hands().use(pos);
        BlockState after = c.level().getBlockState(pos);
        if (!after.is(before.getBlock())) {
            summary = "the block at " + coords() + " changed during use";
            return TaskStatus.FAILED;
        }
        BooleanProperty changed = changedProperty(before, after);
        if (changed == null) {
            summary = id + " at " + coords() + " can't be used by hand";
            return TaskStatus.FAILED;
        }
        if (requested != null && (changed != requested || after.getValue(requested) != wantedValue(want))) {
            summary = id + " at " + coords() + " did not reach " + want;
            return TaskStatus.FAILED;
        }
        if (changed == BlockStateProperties.POWERED && before.is(BlockTags.BUTTONS)) {
            summary = "used " + id + " at " + coords() + ": pressed";
        } else {
            String observed = changed == BlockStateProperties.OPEN
                    ? (after.getValue(changed) ? "open" : "closed")
                    : (after.getValue(changed) ? "on" : "off");
            summary = "used " + id + " at " + coords() + ": now " + observed;
        }
        return TaskStatus.SUCCESS;
    }

    /** Loads carried fuel into a furnace through the same bounded station rule as cooking. */
    private TaskStatus tickFuel(TaskContext c) {
        ServerLevel level = c.level();
        if (!(level.getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity furnace)) {
            summary = "the block at " + coords() + " is not a furnace";
            return TaskStatus.FAILED;
        }
        if (approach == null) {
            approach = new Approach(pos);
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
        if (!c.companion().hands().canInteract(pos) || PlaceGuard.protects(c, pos)) {
            summary = coords() + " is " + ProtectionText.describe(c, pos);
            return TaskStatus.FAILED;
        }
        ItemMatcher matcher = ItemMatcher.parse(fuelItem).orElse(null);
        if (matcher == null) {
            summary = "unknown fuel " + fuelItem;
            return TaskStatus.FAILED;
        }
        ItemStack prototype = ItemStack.EMPTY;
        boolean carriedFuel = false;
        for (int slot = 0; slot < c.companion().inventory().getContainerSize(); slot++) {
            ItemStack stack = c.companion().inventory().getItem(slot);
            if (!stack.isEmpty() && matcher.test(stack) && FuelPolicy.isFuel(stack)) {
                carriedFuel = true;
                prototype = stack.copyWithCount(1);
                break;
            }
        }
        if (!carriedFuel || prototype.isEmpty()) {
            summary = "I don't carry usable fuel " + fuelItem;
            return TaskStatus.FAILED;
        }
        Map<String, Integer> floors = c.autonomous()
                ? SpendingFloors.of(c.companion().serverSettings().autonomy())
                : Map.of();
        int perItem = FuelPolicy.burnTicks(level, pos, prototype);
        long wantedTicks = (long) prototype.getMaxStackSize() * Math.max(1, perItem);
        FuelPolicy.FuelPick pick = FuelPolicy.pick(
                c.companion(),
                level,
                pos,
                (int) Math.min(Integer.MAX_VALUE / 4L, wantedTicks),
                matcher,
                List.of(),
                floors);
        if (pick.stacks().isEmpty()) {
            if (!floors.isEmpty()) {
                summary = "the owner's spending floor protects the carried " + fuelItem + " from being loaded";
            } else {
                summary = "I don't carry usable fuel " + fuelItem;
            }
            return TaskStatus.FAILED;
        }
        int picked = 0;
        for (ItemStack stack : pick.stacks()) {
            picked += stack.getCount();
        }
        ItemStack fuel = prototype.copyWithCount(picked);
        ItemStack beforeSlot = furnace.getItem(1).copy();
        int placed = FurnaceSlots.loadFuel(furnace, fuel);
        if (placed <= 0) {
            summary = "the furnace at " + coords() + " has no free fuel slot for " + fuelItem;
            return TaskStatus.FAILED;
        }
        InventoryOps.remove(c.companion().inventory(), matcher, placed);
        c.companion().inventory().setChanged();
        int after = furnace.getItem(1).isEmpty() ? 0 : furnace.getItem(1).getCount();
        int before = beforeSlot.isEmpty() ? 0 : beforeSlot.getCount();
        if (after <= before) {
            summary = "the furnace fuel slot did not accept " + fuelItem;
            return TaskStatus.FAILED;
        }
        summary =
                "loaded " + placed + " " + fuelItem + " into the furnace at " + coords() + " (fuel slot " + after + ")";
        return TaskStatus.SUCCESS;
    }

    /** Uses the repeater until its delay reaches the requested value; vanilla cycles 1..4 on every click. */
    private TaskStatus tickDelay(TaskContext c, BlockState state) {
        if (!state.is(Blocks.REPEATER)) {
            summary = blockId(state) + " at " + coords() + " is not a repeater";
            return TaskStatus.FAILED;
        }
        if (state.getValue(BlockStateProperties.DELAY) == delay) {
            summary = blockId(state) + " at " + coords() + " already has delay " + delay + signal(c, state);
            return TaskStatus.SUCCESS;
        }
        TaskStatus waiting = prepareUse(c, state);
        if (waiting != null) {
            return waiting;
        }
        BlockState before = c.level().getBlockState(pos);
        if (!before.is(state.getBlock())) {
            summary = "the block at " + coords() + " changed while approaching";
            return TaskStatus.FAILED;
        }
        c.companion().hands().use(pos);
        BlockState after = c.level().getBlockState(pos);
        if (!after.is(before.getBlock())) {
            summary = "the block at " + coords() + " changed during use";
            return TaskStatus.FAILED;
        }
        int now = after.getValue(BlockStateProperties.DELAY);
        if (now == delay) {
            summary = "set " + blockId(after) + " at " + coords() + " to delay " + delay + signal(c, after);
            return TaskStatus.SUCCESS;
        }
        if (now == before.getValue(BlockStateProperties.DELAY)) {
            summary = blockId(after) + " at " + coords() + " did not change its delay";
            return TaskStatus.FAILED;
        }
        if (++delayUses >= MAX_DELAY_USES) {
            summary = blockId(after) + " at " + coords() + " stopped at delay " + now + " instead of " + delay;
            return TaskStatus.FAILED;
        }
        return TaskStatus.RUNNING;
    }

    /** Toggles a comparator between compare and subtract; vanilla switches on one click. */
    private TaskStatus tickMode(TaskContext c, BlockState state) {
        if (!state.is(Blocks.COMPARATOR)) {
            summary = blockId(state) + " at " + coords() + " is not a comparator";
            return TaskStatus.FAILED;
        }
        if (state.getValue(ComparatorBlock.MODE) == mode) {
            summary = blockId(state) + " at " + coords() + " already set to " + modeName() + " mode" + signal(c, state);
            return TaskStatus.SUCCESS;
        }
        TaskStatus waiting = prepareUse(c, state);
        if (waiting != null) {
            return waiting;
        }
        BlockState before = c.level().getBlockState(pos);
        if (!before.is(state.getBlock())) {
            summary = "the block at " + coords() + " changed while approaching";
            return TaskStatus.FAILED;
        }
        c.companion().hands().use(pos);
        BlockState after = c.level().getBlockState(pos);
        if (!after.is(before.getBlock())) {
            summary = "the block at " + coords() + " changed during use";
            return TaskStatus.FAILED;
        }
        if (after.getValue(ComparatorBlock.MODE) != mode) {
            summary = blockId(after) + " at " + coords() + " did not reach " + modeName() + " mode";
            return TaskStatus.FAILED;
        }
        summary = "set " + blockId(after) + " at " + coords() + " to " + modeName() + " mode" + signal(c, after);
        return TaskStatus.SUCCESS;
    }

    /**
     * Checks protection, walks within reach and re-reads the block on arrival. Null means the body may use it now.
     */
    private TaskStatus prepareUse(TaskContext c, BlockState state) {
        if (!c.companion().hands().canInteract(pos)) {
            summary = coords() + " is " + ProtectionText.describe(c, pos);
            return TaskStatus.FAILED;
        }
        if (approach == null) {
            approach = new Approach(pos);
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
        BlockState reached = c.level().getBlockState(pos);
        if (!reached.is(state.getBlock())) {
            summary = "the block at " + coords() + " changed while approaching";
            return TaskStatus.FAILED;
        }
        return null;
    }

    /** The signal the commissioned component emits now, as evidence for the model. */
    private String signal(TaskContext c, BlockState state) {
        return " (output " + outputSignal(c.level(), state) + ")";
    }

    private int outputSignal(ServerLevel level, BlockState state) {
        if (state.getBlock() instanceof ComparatorBlock
                && level.getBlockEntity(pos) instanceof ComparatorBlockEntity comparator) {
            return comparator.getOutputSignal();
        }
        return state.getValue(BlockStateProperties.POWERED) ? 15 : 0;
    }

    private String modeName() {
        return mode == ComparatorMode.SUBTRACT ? "subtract" : "compare";
    }

    private String settingLabel() {
        if (delay != 0) return "delay " + delay;
        if (mode != null) return modeName() + " mode";
        return want == null ? "" : want;
    }

    private TaskStatus awaitButtonRelease(BlockState state) {
        if (!state.is(buttonAwaitingRelease)) {
            summary = "the button at " + coords() + " was replaced while waiting for release";
            return TaskStatus.FAILED;
        }
        if (!state.getValue(BlockStateProperties.POWERED)) {
            summary = blockId(state) + " at " + coords() + " released and is now off";
            return TaskStatus.SUCCESS;
        }
        if (++buttonWaitTicks >= BUTTON_RELEASE_LIMIT_TICKS) {
            summary = blockId(state) + " at " + coords() + " stayed on while waiting for release";
            return TaskStatus.FAILED;
        }
        return TaskStatus.RUNNING;
    }

    @Override
    public int waitingTicks() {
        return buttonAwaitingRelease == null ? -1 : buttonWaitTicks;
    }

    @Override
    public int waitingLimitTicks() {
        return buttonAwaitingRelease == null ? 0 : BUTTON_RELEASE_LIMIT_TICKS;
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
        return "using the block at " + coords();
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    private String coords() {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    private static String blockId(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }

    private static boolean whitelisted(BlockState state) {
        return state.is(BlockTags.DOORS)
                || state.is(BlockTags.TRAPDOORS)
                || state.is(BlockTags.FENCE_GATES)
                || state.is(BlockTags.BUTTONS)
                || state.is(Blocks.LEVER);
    }

    private static BooleanProperty property(BlockState state, String want) {
        if (want.equals("open") || want.equals("closed")) {
            return state.hasProperty(BlockStateProperties.OPEN) ? BlockStateProperties.OPEN : null;
        }
        if (want.equals("on") || want.equals("off")) {
            return state.hasProperty(BlockStateProperties.POWERED)
                            && (state.is(Blocks.LEVER) || state.is(BlockTags.BUTTONS))
                    ? BlockStateProperties.POWERED
                    : null;
        }
        return null;
    }

    private static boolean wantedValue(String want) {
        return want.equals("open") || want.equals("on");
    }

    private static BooleanProperty changedProperty(BlockState before, BlockState after) {
        if (before.hasProperty(BlockStateProperties.OPEN)
                && before.getValue(BlockStateProperties.OPEN) != after.getValue(BlockStateProperties.OPEN)) {
            return BlockStateProperties.OPEN;
        }
        if (before.hasProperty(BlockStateProperties.POWERED)
                && before.getValue(BlockStateProperties.POWERED) != after.getValue(BlockStateProperties.POWERED)) {
            return BlockStateProperties.POWERED;
        }
        return null;
    }
}
