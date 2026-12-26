package dev.friendai.features.inventory.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.DropCollector;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.Set;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** Walks to dropped items within a radius of where it started and collects them. */
public final class PickupItemsTask implements Task {
    /** How far from the companion a placed block may be when it becomes the pickup centre. */
    private static final int NEAR_PLACED_RADIUS = 64;
    /** The round budget floor in ticks; a wider radius gets more time to walk across it. */
    private static final int MIN_ROUND_TICKS = 120;

    private static final int TICKS_PER_RADIUS = 20;

    private final int radius;
    private final @Nullable ItemMatcher filter;
    /** When true, the round is centred on the nearest block the companion placed, not on the companion. */
    private final boolean nearPlaced;

    private DropCollector collector;
    private Vec3 origin;
    private int startCount;
    private String summary = "";
    private String failure = "";

    public PickupItemsTask(int radius) {
        this(radius, null);
    }

    /** @param filter when given, only item entities matching it are picked up; the rest stay on the ground */
    public PickupItemsTask(int radius, @Nullable ItemMatcher filter) {
        this(radius, filter, false);
    }

    public PickupItemsTask(int radius, @Nullable ItemMatcher filter, boolean nearPlaced) {
        this.radius = radius;
        this.filter = filter;
        this.nearPlaced = nearPlaced;
    }

    @Override
    public String type() {
        return "pickup_items";
    }

    @Override
    public boolean ownsDropCollection() {
        return true;
    }

    @Override
    public void start(TaskContext c) {
        origin = c.companion().position();
        if (nearPlaced) {
            var placed = c.placedService().nearestCenter(c.companion(), NEAR_PLACED_RADIUS);
            if (placed.isEmpty()) {
                failure = "you have not placed any block nearby";
                return;
            }
            origin = Vec3.atCenterOf(placed.get());
        }
        collector = new DropCollector(
                origin, radius, filter, Set.of(), Math.max(MIN_ROUND_TICKS, radius * TICKS_PER_RADIUS));
        startCount = collectedCount(c.companion());
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (!failure.isEmpty()) {
            summary = failure;
            return TaskStatus.FAILED;
        }
        if (collector.tick(c) == DropCollector.State.COLLECTING) {
            return TaskStatus.RUNNING;
        }
        boolean full = remainsBecauseFull(c);
        int picked = Math.max(collector.collected(), Math.max(0, collectedCount(c.companion()) - startCount));
        int left = collector.leftovers().size() + collector.delayedLeft();
        if (left > 0 && !full) {
            // Eligible drops are still on the ground and the bag has room: this round did not finish the job.
            summary = "picked up " + picked + " items; " + left
                    + " left on the ground where I could not reach them in time";
            return TaskStatus.FAILED;
        }
        if (picked == 0 && filter != null) {
            int carried = InventoryOps.count(c.companion().inventory(), filter);
            if (carried > 0) {
                summary = "already carrying " + carried + " " + filter.label();
                return TaskStatus.SUCCESS;
            }
            // A selected pickup step that promised this item and collected none changed nothing: report a failed
            // attempt so the acquisition replans to another source instead of repeating an empty pickup.
            summary = full
                    ? "inventory full; picked up 0 " + filter.label()
                    : "picked up 0 items; no " + filter.label() + " drop was left to collect";
            return TaskStatus.FAILED;
        }
        summary = (full ? "inventory full, picked up " : "picked up ") + picked + " items";
        return TaskStatus.SUCCESS;
    }

    /** What the bag gained while this task ran, counting contact pickups the task's collector did not make. */
    private int collectedCount(CompanionEntity companion) {
        if (filter != null) {
            return InventoryOps.count(companion.inventory(), filter);
        }
        int total = 0;
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            total += companion.inventory().getItem(i).getCount();
        }
        return total;
    }

    @Override
    public void stop(TaskContext c) {
        if (collector != null) {
            collector.stop(c);
        }
    }

    /** Whether something this task wanted is left on the ground only because there is no room for it. */
    private boolean remainsBecauseFull(TaskContext c) {
        CompanionEntity companion = c.companion();
        return c
                .level()
                .getEntitiesOfClass(
                        ItemEntity.class,
                        new AABB(origin, origin).inflate(radius),
                        e -> companion.canCollect(e) && (filter == null || filter.test(e.getItem())))
                .stream()
                .anyMatch(e -> !companion.inventory().canAddItem(e.getItem()));
    }

    @Override
    public String describe() {
        return nearPlaced
                ? "picking up items around the block I placed"
                : "picking up items within " + radius + " blocks";
    }

    @Override
    public String debugStatus() {
        return describe() + (collector != null ? ", collecting drops " + collector.debugStatus() : "");
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
