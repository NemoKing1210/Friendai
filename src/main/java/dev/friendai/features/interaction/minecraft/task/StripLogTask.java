package dev.friendai.features.interaction.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.interaction.ChoreRules;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.task.inventory.DropCollector;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.block.BlockBreaker;
import dev.friendai.world.movement.Approach;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Places one carried log of its own on a safe free cell, strips it with a real carried axe through the vanilla
 * transform, then breaks and picks up the stripped log. On cancel an unbroken placed or stripped log that is still
 * ours, reachable and unprotected is removed and returned to the bag, or dropped at the companion's feet when the bag
 * is full.
 */
public final class StripLogTask implements Task {
    private enum Phase {
        PLACE,
        STRIP,
        BREAK,
        COLLECT,
        DONE
    }

    private static final int SPOT_RADIUS = 3;
    private static final int COLLECT_RADIUS = 2;

    private final @Nullable BlockPos requested;
    private BlockPos cell;
    private Approach approach;
    private BlockBreaker breaker;
    private DropCollector collector;
    private Phase phase = Phase.PLACE;
    private boolean placed;
    private boolean stripped;
    private boolean done;
    private String placedItemId = "";
    private String strippedItemId = "";
    private @Nullable Block placedBlock;
    private @Nullable Block strippedBlock;
    private int strippedBefore;
    private String summary = "";
    private TaskStatus status = TaskStatus.RUNNING;

    public StripLogTask(@Nullable BlockPos cell) {
        this.requested = cell;
    }

    @Override
    public boolean ownsDropCollection() {
        return true;
    }

    @Override
    public String type() {
        return "strip_log";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (phase == Phase.DONE) {
            return status;
        }
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (cell == null) {
            // A requested cell is honoured as given; only an order without one scans for a safe spot.
            cell = requested != null ? requested.immutable() : findSpot(c, level);
            if (cell == null) {
                return finish(TaskStatus.FAILED, "there is no free safe spot to place a log near me");
            }
        }
        return switch (phase) {
            case PLACE -> place(c, companion, level);
            case STRIP -> strip(c, companion, level);
            case BREAK -> breakLog(c, level);
            case COLLECT -> collect(c, companion);
            case DONE -> status;
        };
    }

    private TaskStatus place(TaskContext c, CompanionEntity companion, ServerLevel level) {
        if (!level.hasChunkAt(cell)
                || !safeSpot(level, cell)
                || !companion.hands().canInteract(cell)) {
            return finish(TaskStatus.FAILED, "the log spot at " + coords(cell) + " is not a safe free cell");
        }
        boolean ownsLog = countMatching(companion, ItemTags.LOGS) > 0;
        boolean hasAxe = hasAxe(companion);
        boolean freeSlot = hasEmptySlot(companion) || hasSingleLogSlot(companion);
        boolean protectedSpot = !companion.hands().canInteract(cell)
                || !companion.hands().canInteract(cell.below())
                || PlaceGuard.protects(c, cell)
                || PlaceGuard.protects(c, cell.below())
                || PlaceGuard.insideAnyPlace(c, cell);
        ChoreRules.StripPlan plan =
                ChoreRules.stripPlan(ownsLog, hasAxe, freeSlot, protectedSpot).orElse(null);
        if (plan == null) {
            ChoreRules.Refusal refusal = !ownsLog || !hasAxe
                    ? ChoreRules.Refusal.NO_ITEM
                    : protectedSpot ? ChoreRules.Refusal.PROTECTED : ChoreRules.Refusal.NO_ROOM;
            return finish(
                    TaskStatus.FAILED,
                    "can't strip a log at " + coords(cell) + ": "
                            + refusal.name().toLowerCase(Locale.ROOT));
        }
        if (approach == null) {
            approach = new Approach(cell);
        }
        switch (approach.tick(c)) {
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case UNREACHABLE -> {
                return finish(TaskStatus.FAILED, "can't reach the log spot at " + coords(cell));
            }
            case IN_REACH -> approach = null;
        }
        if (!safeSpot(level, cell) || !companion.hands().canInteract(cell) || PlaceGuard.protects(c, cell)) {
            return finish(TaskStatus.FAILED, "the log spot changed while approaching");
        }
        ItemStack log = takeOne(companion, ItemTags.LOGS);
        if (log.isEmpty()) {
            return finish(TaskStatus.FAILED, "I don't carry a log to strip");
        }
        placedItemId = BuiltInRegistries.ITEM.getKey(log.getItem()).toString();
        companion.hands().place(log, cell.below(), Direction.UP);
        BlockState state = level.getBlockState(cell);
        if (state.isAir() || !state.is(BlockTags.LOGS)) {
            return finish(TaskStatus.FAILED, "the log could not be placed at " + coords(cell));
        }
        placed = true;
        placedBlock = state.getBlock();
        phase = Phase.STRIP;
        return TaskStatus.RUNNING;
    }

    private TaskStatus strip(TaskContext c, CompanionEntity companion, ServerLevel level) {
        if (!level.getBlockState(cell).is(BlockTags.LOGS)) {
            return finish(TaskStatus.FAILED, "the placed log at " + coords(cell) + " disappeared");
        }
        if (companion.getEyePosition().distanceToSqr(Vec3.atCenterOf(cell)) > Approach.REACH * Approach.REACH) {
            return finish(TaskStatus.FAILED, "I moved out of reach of the placed log");
        }
        ItemStack axe = takeOne(companion, ItemTags.AXES);
        if (axe.isEmpty()) {
            return finish(TaskStatus.FAILED, "I have no axe to strip the log");
        }
        BlockState before = level.getBlockState(cell);
        String beforeId = BuiltInRegistries.BLOCK.getKey(before.getBlock()).toString();
        companion.hands().place(axe, cell, Direction.UP);
        BlockState after = level.getBlockState(cell);
        String afterId = BuiltInRegistries.BLOCK.getKey(after.getBlock()).toString();
        if (afterId.equals(beforeId) || !after.is(BlockTags.LOGS)) {
            return finish(TaskStatus.FAILED, "the axe did not strip the log at " + coords(cell));
        }
        stripped = true;
        strippedItemId = afterId;
        strippedBlock = after.getBlock();
        strippedBefore = countItemId(companion, strippedItemId);
        phase = Phase.BREAK;
        return TaskStatus.RUNNING;
    }

    private TaskStatus breakLog(TaskContext c, ServerLevel level) {
        if (level.getBlockState(cell).isAir()) {
            phase = Phase.COLLECT;
            startCollector(companion(c));
            return TaskStatus.RUNNING;
        }
        if (breaker == null) {
            Block expected = strippedBlock;
            // Break only the exact stripped log this task placed: a block someone else put in its cell is not ours.
            breaker = new BlockBreaker(cell, state -> expected != null && state.is(expected), false);
        }
        switch (breaker.tick(c)) {
            case WORKING -> {
                return TaskStatus.RUNNING;
            }
            case BROKEN, GONE -> {
                breaker = null;
                phase = Phase.COLLECT;
                startCollector(c.companion());
                return TaskStatus.RUNNING;
            }
            default -> {
                return finish(TaskStatus.FAILED, "can't break the stripped log at " + coords(cell));
            }
        }
    }

    private void startCollector(CompanionEntity companion) {
        if (collector != null || strippedItemId.isEmpty()) {
            return;
        }
        ItemMatcher matcher = ItemMatcher.parse(strippedItemId).orElse(null);
        if (matcher == null) {
            return;
        }
        collector = new DropCollector(Vec3.atCenterOf(cell), COLLECT_RADIUS, matcher);
    }

    private TaskStatus collect(TaskContext c, CompanionEntity companion) {
        if (collector == null) {
            return finish(TaskStatus.FAILED, "there is no stripped item to collect");
        }
        if (collector.tick(c) == DropCollector.State.COLLECTING) {
            return TaskStatus.RUNNING;
        }
        int gained = countItemId(companion, strippedItemId) - strippedBefore;
        if (gained <= 0) {
            return finish(TaskStatus.FAILED, "the stripped log was not picked up");
        }
        return finish(
                TaskStatus.SUCCESS, "stripped and picked up " + gained + " " + strippedItemId + " at " + coords(cell));
    }

    /** Called on a normal finish; cancel-only rollback lives in {@link #stop}. */
    private TaskStatus finish(TaskStatus result, String text) {
        summary = text;
        status = result;
        done = true;
        phase = Phase.DONE;
        return result;
    }

    @Override
    public void stop(TaskContext c) {
        stopMovers(c);
        if (!done) {
            rollback(c);
        }
    }

    @Override
    public void onTerminal(TaskContext c) {
        stopMovers(c);
    }

    private void stopMovers(TaskContext c) {
        if (approach != null) {
            approach.stop(c);
            approach = null;
        }
        if (breaker != null) {
            breaker.stop(c);
            breaker = null;
        }
        if (collector != null) {
            collector.stop(c);
            collector = null;
        }
    }

    private void rollback(TaskContext c) {
        if (!placed || cell == null) {
            return;
        }
        ServerLevel level = c.level();
        BlockState state = level.getBlockState(cell);
        Block expected = stripped && strippedBlock != null ? strippedBlock : placedBlock;
        boolean ours = expected != null && state.is(expected);
        // A protected spot or a cell out of reach is left as it is: rollback never overrides protection.
        if (ours && c.companion().hands().canInteract(cell) && !PlaceGuard.protects(c, cell)) {
            level.removeBlock(cell, false);
            String itemId = stripped && !strippedItemId.isEmpty() ? strippedItemId : placedItemId;
            returnItem(c.companion(), itemId);
        }
        placed = false;
    }

    private static void returnItem(CompanionEntity companion, String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return;
        }
        Identifier id = Identifier.tryParse(itemId);
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
            return;
        }
        Item item = BuiltInRegistries.ITEM.getValue(id);
        // A full bag drops the returned log at the companion's feet instead of losing it.
        InventoryOps.insertOrDrop(companion, new ItemStack(item));
    }

    private static @Nullable BlockPos findSpot(TaskContext c, ServerLevel level) {
        CompanionEntity companion = c.companion();
        BlockPos center = companion.blockPosition();
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        Vec3 origin = companion.position();
        for (int dx = -SPOT_RADIUS; dx <= SPOT_RADIUS; dx++) {
            for (int dz = -SPOT_RADIUS; dz <= SPOT_RADIUS; dz++) {
                for (int dy = -1; dy <= 1; dy++) {
                    BlockPos pos = center.offset(dx, dy, dz);
                    if (pos.equals(center) || pos.equals(center.above())) {
                        continue;
                    }
                    if (!level.hasChunkAt(pos)
                            || !safeSpot(level, pos)
                            || !companion.hands().canInteract(pos)
                            || !companion.hands().canInteract(pos.below())
                            || PlaceGuard.protects(c, pos)
                            || PlaceGuard.insideAnyPlace(c, pos)) {
                        continue;
                    }
                    double distance = Vec3.atCenterOf(pos).distanceToSqr(origin);
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = pos.immutable();
                    }
                }
            }
        }
        return best;
    }

    private static boolean safeSpot(ServerLevel level, BlockPos cell) {
        if (!level.hasChunkAt(cell)) {
            return false;
        }
        BlockState at = level.getBlockState(cell);
        if (!at.isAir() && !at.canBeReplaced()) {
            return false;
        }
        BlockPos below = cell.below();
        if (!level.hasChunkAt(below)) {
            return false;
        }
        BlockState support = level.getBlockState(below);
        return support.isFaceSturdy(level, below, Direction.UP)
                && support.getFluidState().isEmpty()
                && !support.is(Blocks.FIRE)
                && !support.is(Blocks.SOUL_FIRE);
    }

    private static boolean hasAxe(CompanionEntity companion) {
        return countMatching(companion, ItemTags.AXES) > 0;
    }

    private static boolean hasEmptySlot(CompanionEntity companion) {
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            if (companion.inventory().getItem(i).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasSingleLogSlot(CompanionEntity companion) {
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (!stack.isEmpty() && stack.is(ItemTags.LOGS) && stack.getCount() == 1) {
                return true;
            }
        }
        return false;
    }

    private static int countMatching(CompanionEntity companion, net.minecraft.tags.TagKey<Item> tag) {
        int total = 0;
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (!stack.isEmpty() && stack.is(tag)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static int countItemId(CompanionEntity companion, String itemId) {
        Identifier id = Identifier.tryParse(itemId);
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
            return 0;
        }
        Item item = BuiltInRegistries.ITEM.getValue(id);
        return companion.inventory().countItem(item);
    }

    private static ItemStack takeOne(CompanionEntity companion, net.minecraft.tags.TagKey<Item> tag) {
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (stack.isEmpty() || !stack.is(tag)) {
                continue;
            }
            ItemStack one = stack.copyWithCount(1);
            stack.shrink(1);
            if (stack.isEmpty()) {
                companion.inventory().setItem(i, ItemStack.EMPTY);
            }
            companion.inventory().setChanged();
            return one;
        }
        return ItemStack.EMPTY;
    }

    private static CompanionEntity companion(TaskContext c) {
        return c.companion();
    }

    @Override
    public String describe() {
        return cell == null ? "stripping a carried log" : "stripping a carried log at " + coords(cell);
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }
}
