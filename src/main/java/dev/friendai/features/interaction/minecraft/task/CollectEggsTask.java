package dev.friendai.features.interaction.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.interaction.ChoreRules;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.DropCollector;
import dev.friendai.task.inventory.ItemMatcher;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;

/**
 * Collects real laid egg item entities around the companion, bounded by the free bag space and the
 * {@link ChoreRules#collectEggs} limit. The walking and pickup is the ordinary drop collector, so pickup delay and
 * vanilla collection rules still apply.
 */
public final class CollectEggsTask implements Task {
    private static final ItemMatcher EGG = ItemMatcher.parse("minecraft:egg").orElseThrow();

    private final int radius;
    private DropCollector collector;
    private int planned;
    private int before;
    private String summary = "";
    private boolean done;
    private TaskStatus status = TaskStatus.RUNNING;

    public CollectEggsTask(int radius) {
        this.radius = Math.max(1, Math.min(16, radius));
    }

    @Override
    public boolean ownsDropCollection() {
        return true;
    }

    @Override
    public String type() {
        return "collect_eggs";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) {
            return status;
        }
        CompanionEntity companion = c.companion();
        if (collector == null) {
            AABB box = new AABB(companion.position(), companion.position()).inflate(radius);
            int eggs = (int) c.level()
                    .getEntitiesOfClass(
                            ItemEntity.class,
                            box,
                            entity -> !entity.isRemoved()
                                    && entity.isAlive()
                                    && companion.canCollect(entity)
                                    && entity.getItem().is(Items.EGG))
                    .size();
            planned = ChoreRules.collectEggs(eggs, freeEggSlots(companion));
            if (planned == 0) {
                return finish(
                        TaskStatus.FAILED,
                        eggs == 0
                                ? "there are no laid eggs within " + radius + " blocks"
                                : "my bag has no room for eggs");
            }
            before = companion.inventory().countItem(Items.EGG);
            collector = new DropCollector(companion.position(), radius, EGG);
            return TaskStatus.RUNNING;
        }
        if (collector.tick(c) == DropCollector.State.COLLECTING) {
            return TaskStatus.RUNNING;
        }
        int gained = companion.inventory().countItem(Items.EGG) - before;
        if (gained <= 0) {
            return finish(TaskStatus.FAILED, "no eggs were collected");
        }
        return finish(TaskStatus.SUCCESS, "collected " + gained + " minecraft:egg from " + planned + " found");
    }

    private static int freeEggSlots(CompanionEntity companion) {
        int slots = 0;
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (stack.isEmpty() || (stack.is(Items.EGG) && stack.getCount() < stack.getMaxStackSize())) {
                slots++;
            }
        }
        return slots;
    }

    private TaskStatus finish(TaskStatus result, String text) {
        summary = text;
        status = result;
        done = true;
        return result;
    }

    @Override
    public void stop(TaskContext c) {
        if (collector != null) {
            collector.stop(c);
            collector = null;
        }
    }

    @Override
    public String describe() {
        return "collecting laid eggs within " + radius + " blocks";
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
