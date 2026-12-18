package dev.friendai.features.inventory.minecraft.task;

import dev.friendai.execution.TaskWorkResult;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.List;
import java.util.Optional;
import java.util.function.BiPredicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;

/** Drops matching items from the inventory at the companion's feet. Finishes on its first tick. */
public final class DropItemsTask implements Task {
    private static final int PICKUP_DELAY_TICKS = 40;

    private final ItemMatcher matcher;
    private final int count;
    private final BiPredicate<ServerLevel, ItemEntity> insert;
    private String summary = "";
    private TaskWorkResult workResult;

    public DropItemsTask(ItemMatcher matcher, int count) {
        this(matcher, count, ServerLevel::addFreshEntity);
    }

    /** Test seam: the predicate performs the world insertion and reports whether the entity was accepted. */
    public DropItemsTask(ItemMatcher matcher, int count, BiPredicate<ServerLevel, ItemEntity> insert) {
        this.matcher = matcher;
        this.count = count;
        this.insert = insert;
    }

    @Override
    public String type() {
        return "drop_items";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        var companion = c.companion();
        int have = InventoryOps.count(companion.inventory(), matcher);
        if (have == 0) {
            summary = "I don't have " + matcher.label();
            return TaskStatus.FAILED;
        }
        int requested = Math.min(count, have);
        int dropped = 0;
        int returned = 0;
        for (ItemStack stack : InventoryOps.remove(companion.inventory(), matcher, requested)) {
            ItemEntity entity = new ItemEntity(c.level(), companion.getX(), companion.getY(), companion.getZ(), stack);
            entity.setThrower(companion);
            entity.setPickUpDelay(PICKUP_DELAY_TICKS);
            if (insert.test(c.level(), entity)) {
                dropped += stack.getCount();
            } else {
                InventoryOps.insertOrDrop(companion, stack);
                returned += stack.getCount();
            }
        }
        if (returned == 0) {
            summary = "dropped " + dropped + " " + matcher.label();
        } else if (dropped == 0) {
            summary = "could not drop " + matcher.label() + "; returned " + returned + " to inventory";
        } else {
            summary = "dropped " + dropped + " " + matcher.label() + "; could not drop " + returned
                    + "; returned to inventory";
        }
        String reason = returned == 0 ? "complete" : dropped == 0 ? "insertion_refused" : "partial";
        String blocker = returned == 0 ? "" : "world rejected " + returned + " " + matcher.label() + " drop(s)";
        String nextAction = returned == 0
                ? "continue with the next order step"
                : "retry dropping the remaining share when world insertion is available";
        workResult = new TaskWorkResult(
                List.of(new TaskWorkResult.Line(matcher.label(), requested, dropped, TaskWorkResult.Evidence.DROPPED)),
                reason,
                blocker,
                nextAction);
        return dropped > 0 ? TaskStatus.SUCCESS : TaskStatus.FAILED;
    }

    @Override
    public void stop(TaskContext c) {}

    @Override
    public String describe() {
        return "dropping " + count + " " + matcher.label();
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public Optional<TaskWorkResult> workResult() {
        return Optional.ofNullable(workResult);
    }
}
