package dev.friendai.features.inventory.minecraft.task;

import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.interact.ContainerSession;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;

/**
 * Puts the exact stacks a cancelled or interrupted sort withdrew back into their source container through the
 * ordinary walk/open/insert path. Anything the source cannot take remains in the companion's inventory instead of
 * being lost.
 */
public final class ReturnSortLeftoversTask implements Task {
    private static final int MAX_TICKS = 200;

    private final BlockPos source;
    private final List<ItemStack> leftovers = new ArrayList<>();
    private ContainerSession session;
    private int ticks;
    private String summary = "";
    private boolean finished;
    private boolean success;

    ReturnSortLeftoversTask(BlockPos source, List<ItemStack> leftovers) {
        this.source = source;
        for (ItemStack stack : leftovers == null ? List.<ItemStack>of() : leftovers) {
            if (stack != null && !stack.isEmpty()) this.leftovers.add(stack.copy());
        }
    }

    @Override
    public String type() {
        return "return_sort_leftovers";
    }

    @Override
    public boolean emitsEvents() {
        return false;
    }

    @Override
    public boolean affectsMood() {
        return false;
    }

    @Override
    public void start(TaskContext c) {
        ticks = 0;
        finished = false;
        success = false;
        summary = "";
        session = null;
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (finished) return success ? TaskStatus.SUCCESS : TaskStatus.FAILED;
        if (leftovers.isEmpty()) {
            return done(true, "no sort leftovers to return");
        }
        if (source == null) {
            return done(false, "the sort source container is unknown; leftovers stay in my inventory");
        }
        if (++ticks > MAX_TICKS) {
            stop(c);
            return done(false, "could not return the sort leftovers in time; they stay in my inventory");
        }
        if (session == null) {
            session = new ContainerSession(
                    source,
                    null,
                    false,
                    () -> "no storage container to return sort leftovers to",
                    pos -> "there is no storage container at " + pos.getX() + " " + pos.getY() + " " + pos.getZ());
        }
        TaskStatus status = session.tick(c, (context, at, container) -> {
            SortTransfers.Result result = SortTransfers.storeHeld(context.companion(), container, leftovers);
            update(result.remaining());
            return TaskStatus.SUCCESS;
        });
        if (status == TaskStatus.RUNNING) return TaskStatus.RUNNING;
        String failure = status == TaskStatus.FAILED ? session.failureSummary() : "";
        session = null;
        if (status == TaskStatus.FAILED) {
            return done(
                    false,
                    failure == null || failure.isBlank()
                            ? "could not reach the sort source; leftovers stay in my inventory"
                            : failure);
        }
        if (leftovers.isEmpty()) return done(true, "returned the sort leftovers");
        return done(false, "the sort source is full; some leftovers stay in my inventory");
    }

    private void update(List<ItemStack> remaining) {
        leftovers.clear();
        leftovers.addAll(remaining);
    }

    private TaskStatus done(boolean ok, String text) {
        finished = true;
        success = ok;
        summary = text == null ? "" : text;
        return ok ? TaskStatus.SUCCESS : TaskStatus.FAILED;
    }

    @Override
    public void stop(TaskContext c) {
        if (session != null) {
            session.stop(c);
            session = null;
        }
    }

    @Override
    public void onTerminal(TaskContext c) {
        if (session != null) {
            try {
                session.stop(c);
            } finally {
                session = null;
            }
        }
    }

    @Override
    public String describe() {
        return "returning " + leftovers.size() + " leftover stacks to the sorted chest";
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
