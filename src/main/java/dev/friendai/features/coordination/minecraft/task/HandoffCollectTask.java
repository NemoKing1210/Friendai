package dev.friendai.features.coordination.minecraft.task;

import dev.friendai.agent.coordination.HandoffRun;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.DropCollector;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.Vec3;

/**
 * Follow-up collection for drops left behind by a settled handoff. It takes only the recorded drop identities, never
 * unrelated items, retries within one bounded round and refreshes the exact remaining leftovers so a later order can
 * try again. It never creates or duplicates a drop.
 */
public final class HandoffCollectTask implements Task {
    private static final int BUDGET_TICKS = 240;
    private static final int MAX_RADIUS = 48;

    private final List<HandoffRun> runs;
    private DropCollector collector;
    private int ticks;
    private int collected;
    private String summary = "";

    public HandoffCollectTask(List<HandoffRun> runs) {
        this.runs = runs == null ? List.of() : List.copyOf(runs);
    }

    @Override
    public boolean ownsDropCollection() {
        return true;
    }

    @Override
    public String type() {
        return "handoff_collect";
    }

    @Override
    public void start(TaskContext c) {
        ticks = 0;
        collected = 0;
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        ticks++;
        if (collector == null) {
            List<HandoffRun.Leftover> recorded = recorded().stream()
                    .filter(leftover -> observable(c, leftover))
                    .toList();
            if (recorded.isEmpty()) {
                summary = "the recorded leftovers are not reachable from this dimension or loaded chunk";
                return TaskStatus.FAILED;
            }
            Set<UUID> ids = new LinkedHashSet<>();
            double x = 0;
            double y = 0;
            double z = 0;
            double farthest = 0;
            Vec3 here = c.companion().position();
            for (HandoffRun.Leftover leftover : recorded) {
                ids.add(leftover.dropId());
                x += leftover.x();
                y += leftover.y();
                z += leftover.z();
                farthest = Math.max(farthest, here.distanceTo(new Vec3(leftover.x(), leftover.y(), leftover.z())));
            }
            Vec3 origin = new Vec3(x / recorded.size(), y / recorded.size(), z / recorded.size());
            int radius = (int) Math.max(6, Math.min(MAX_RADIUS, Math.ceil(farthest) + 4));
            collector = new DropCollector(origin, radius, null, ids, BUDGET_TICKS);
        }
        DropCollector.State state = collector.tick(c);
        collected = collector.collected();
        if (state == DropCollector.State.COLLECTING && ticks <= BUDGET_TICKS) return TaskStatus.RUNNING;
        return finish(c);
    }

    private TaskStatus finish(TaskContext c) {
        int totalLeft = 0;
        int leftDrops = 0;
        String here = c.level().dimension().identifier().toString();
        for (HandoffRun run : runs) {
            List<HandoffRun.Leftover> remaining = new ArrayList<>();
            for (HandoffRun.Leftover leftover : run.leftovers()) {
                if (!observable(c, leftover)) {
                    // Another dimension or an unloaded chunk cannot prove the drop gone: keep it recoverable.
                    remaining.add(leftover);
                    totalLeft += leftover.count();
                    leftDrops++;
                    continue;
                }
                if (c.level().getEntity(leftover.dropId()) instanceof ItemEntity drop
                        && !drop.isRemoved()
                        && !drop.getItem().isEmpty()) {
                    String item = BuiltInRegistries.ITEM
                            .getKey(drop.getItem().getItem())
                            .toString();
                    remaining.add(new HandoffRun.Leftover(
                            leftover.dropId(),
                            item,
                            drop.getItem().getCount(),
                            drop.getX(),
                            drop.getY(),
                            drop.getZ(),
                            here));
                    totalLeft += drop.getItem().getCount();
                    leftDrops++;
                }
            }
            run.replaceLeftovers(remaining);
        }
        if (totalLeft == 0) {
            if (collected > 0) {
                summary = "collected " + collected + " leftover items from the earlier handoff";
                return TaskStatus.SUCCESS;
            }
            summary = "the recorded leftovers are no longer on the ground";
            return TaskStatus.FAILED;
        }
        summary = "collected " + collected + " leftover items; " + totalLeft + " remain in " + leftDrops + " drops";
        return collected > 0 && leftDrops == 0 ? TaskStatus.SUCCESS : TaskStatus.FAILED;
    }

    private static boolean observable(TaskContext c, HandoffRun.Leftover leftover) {
        if (leftover == null) return false;
        String here = c.level().dimension().identifier().toString();
        if (!leftover.dimension().isEmpty() && !leftover.dimension().equals(here)) return false;
        return c.level().hasChunkAt(net.minecraft.core.BlockPos.containing(leftover.x(), leftover.y(), leftover.z()));
    }

    private List<HandoffRun.Leftover> recorded() {
        List<HandoffRun.Leftover> all = new ArrayList<>();
        for (HandoffRun run : runs) all.addAll(run.leftovers());
        return all;
    }

    @Override
    public void stop(TaskContext c) {
        if (collector != null) collector.stop(c);
    }

    @Override
    public void onTerminal(TaskContext c) {
        if (collector != null) {
            collector.stop(c);
            collector = null;
        }
    }

    @Override
    public boolean emitsEvents() {
        return false;
    }

    @Override
    public String describe() {
        return "collecting items left behind by an earlier handoff";
    }

    @Override
    public String debugStatus() {
        return "collector="
                + (collector == null ? "idle" : "running")
                + ", collected="
                + collected
                + ", elapsed="
                + ticks;
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
