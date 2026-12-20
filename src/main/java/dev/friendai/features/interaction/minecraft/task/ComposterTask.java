package dev.friendai.features.interaction.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.interaction.ChoreRules;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.DropCollector;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.Approach;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ComposterBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Feeds carried compostable plant items into a composter one vanilla click at a time, waits for the ready layer,
 * extracts the bone meal through the empty-hand composter interaction and collects the real drop. Layer and
 * bone-meal accounting and the accepted/refused move come from {@link ChoreRules#feedComposter}.
 */
public final class ComposterTask implements Task {
    private static final int MAX_FEEDS = 32;
    private static final int READY_WAIT_TICKS = 120;
    private static final int SEARCH_RADIUS = 6;
    private static final int COLLECT_RADIUS = 2;
    private static final ItemMatcher BONE_MEAL =
            ItemMatcher.parse("minecraft:bone_meal").orElseThrow();

    private final @Nullable BlockPos requested;
    private final int maxFeeds;

    private BlockPos composter;
    private Approach approach;
    private DropCollector collector;
    private int feeds;
    private int readyWait;
    private String summary = "";
    private boolean done;
    private TaskStatus status = TaskStatus.RUNNING;

    public ComposterTask(@Nullable BlockPos composter, int maxFeeds) {
        this.requested = composter;
        this.maxFeeds = Math.max(1, Math.min(MAX_FEEDS, maxFeeds));
    }

    @Override
    public String type() {
        return "feed_composter";
    }

    @Override
    public void start(TaskContext c) {
        composter = requested;
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) {
            return status;
        }
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (composter == null) {
            composter = findComposter(c, level);
            if (composter == null) {
                return finish(TaskStatus.FAILED, "there is no composter within " + SEARCH_RADIUS + " blocks");
            }
        }
        if (!level.hasChunkAt(composter) || !level.getBlockState(composter).is(Blocks.COMPOSTER)) {
            return finish(TaskStatus.FAILED, "the composter at " + coords(composter) + " is gone");
        }
        if (!companion.hands().canInteract(composter)) {
            return finish(TaskStatus.FAILED, "the composter at " + coords(composter) + " is protected");
        }
        if (approach == null) {
            approach = new Approach(composter);
        }
        switch (approach.tick(c)) {
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case UNREACHABLE -> {
                return finish(TaskStatus.FAILED, "can't reach the composter at " + coords(composter));
            }
            case IN_REACH -> approach = null;
        }
        BlockState state = level.getBlockState(composter);
        if (!state.is(Blocks.COMPOSTER)) {
            return finish(TaskStatus.FAILED, "the composter at " + coords(composter) + " changed");
        }
        int layer = state.getValue(ComposterBlock.LEVEL);
        if (layer >= 8) {
            return extract(c, companion, level);
        }
        if (layer >= 7) {
            if (++readyWait > READY_WAIT_TICKS) {
                return finish(TaskStatus.FAILED, "the composter did not finish maturing");
            }
            return TaskStatus.RUNNING;
        }
        if (feeds >= maxFeeds) {
            return finish(TaskStatus.SUCCESS, "fed " + feeds + " items; composter at layer " + layer);
        }
        boolean bagRoom = companion.inventory().canAddItem(new ItemStack(Items.BONE_MEAL));
        if (layer >= ChoreRules.COMPOSTER_LAYERS - 1 && !bagRoom) {
            return finish(
                    TaskStatus.FAILED,
                    ChoreRules.Refusal.NO_BONE_MEAL_ROOM.name().toLowerCase(Locale.ROOT));
        }
        int slot = compostableSlot(companion);
        if (slot < 0) {
            if (feeds == 0) {
                return finish(TaskStatus.FAILED, "I have no compostable plant items");
            }
            return finish(TaskStatus.SUCCESS, "fed " + feeds + " items; composter at layer " + layer);
        }
        ItemStack stack = companion.inventory().getItem(slot);
        Item item = stack.getItem();
        boolean accepted = ChoreRules.feedComposter(layer, stack.get(DataComponents.COMPOSTABLE) != null, bagRoom)
                .isPresent();
        if (!accepted) {
            return finish(
                    TaskStatus.FAILED,
                    ChoreRules.Refusal.NO_BONE_MEAL_ROOM.name().toLowerCase(Locale.ROOT));
        }
        int before = companion.inventory().countItem(item);
        ItemStack taken = stack.copyWithCount(1);
        stack.shrink(1);
        if (stack.isEmpty()) {
            companion.inventory().setItem(slot, ItemStack.EMPTY);
        }
        companion.inventory().setChanged();
        companion.hands().useOnBlock(composter, taken);
        BlockState after = level.getBlockState(composter);
        int nextLayer = after.is(Blocks.COMPOSTER) ? after.getValue(ComposterBlock.LEVEL) : -1;
        if (nextLayer < 0) {
            return finish(TaskStatus.FAILED, "the composter at " + coords(composter) + " was removed");
        }
        if (nextLayer == layer && companion.inventory().countItem(item) >= before) {
            // Vanilla returned the item unused: the composter refused this input.
            return finish(TaskStatus.FAILED, "the composter refused the item at " + coords(composter));
        }
        feeds++;
        return TaskStatus.RUNNING;
    }

    private TaskStatus extract(TaskContext c, CompanionEntity companion, ServerLevel level) {
        int mealBefore = companion.inventory().countItem(Items.BONE_MEAL);
        BlockPos pos = composter;
        companion.hands().use(pos);
        BlockState after = level.getBlockState(pos);
        if (after.is(Blocks.COMPOSTER) && after.getValue(ComposterBlock.LEVEL) != 0) {
            return finish(TaskStatus.FAILED, "the composter at " + coords(pos) + " did not release its bone meal");
        }
        if (collector == null) {
            collector = new DropCollector(Vec3.atCenterOf(pos), COLLECT_RADIUS, BONE_MEAL);
        }
        if (collector.tick(c) == DropCollector.State.COLLECTING) {
            return TaskStatus.RUNNING;
        }
        int gained = companion.inventory().countItem(Items.BONE_MEAL) - mealBefore;
        if (gained <= 0) {
            return finish(TaskStatus.FAILED, "the bone meal from the composter was not picked up");
        }
        return finish(
                TaskStatus.SUCCESS,
                "fed " + feeds + " items and collected " + gained + " minecraft:bone_meal from the composter");
    }

    private static int compostableSlot(CompanionEntity companion) {
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (!stack.isEmpty() && stack.get(DataComponents.COMPOSTABLE) != null) {
                return i;
            }
        }
        return -1;
    }

    private static @Nullable BlockPos findComposter(TaskContext c, ServerLevel level) {
        BlockPos center = c.companion().blockPosition();
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        Vec3 origin = c.companion().position();
        for (int dx = -SEARCH_RADIUS; dx <= SEARCH_RADIUS; dx++) {
            for (int dz = -SEARCH_RADIUS; dz <= SEARCH_RADIUS; dz++) {
                if (dx * dx + dz * dz > SEARCH_RADIUS * SEARCH_RADIUS) {
                    continue;
                }
                for (int dy = -2; dy <= 2; dy++) {
                    BlockPos pos = center.offset(dx, dy, dz);
                    if (!level.hasChunkAt(pos) || !level.getBlockState(pos).is(Blocks.COMPOSTER)) {
                        continue;
                    }
                    double distance = Vec3.atCenterOf(pos).distanceToSqr(origin);
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = pos;
                    }
                }
            }
        }
        return best;
    }

    private TaskStatus finish(TaskStatus result, String text) {
        summary = text;
        status = result;
        done = true;
        return result;
    }

    @Override
    public void stop(TaskContext c) {
        if (approach != null) {
            approach.stop(c);
            approach = null;
        }
        if (collector != null) {
            collector.stop(c);
            collector = null;
        }
    }

    @Override
    public String describe() {
        return "feeding a composter and collecting bone meal";
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }
}
