package dev.friendai.features.inventory.minecraft.task;

import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.interact.ContainerAccess;
import dev.friendai.task.interact.ContainerSession;
import dev.friendai.task.interact.ContainerTransfer;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;

/**
 * Bounded sweep of storage containers inside a structure's footprint (or a small radius around the companion). It
 * enumerates only loaded block containers, walks them in a deterministic nearest-first order, skips containers that
 * were already opened live, and opens each through {@link ContainerSession}, which owns protection, reach, locking and
 * live-content recording. With {@code loot} it moves every eligible stack with the receipt-based wildcard transfer,
 * stops honestly when the inventory is full and reports per-item moved/left counts and typed skip reasons.
 */
public final class SweepContainersTask implements Task {
    public static final int MAX_STRUCTURE_RADIUS = 64;
    public static final int MAX_NEAR_RADIUS = 16;
    public static final int MAX_ITEMS_PER_CONTAINER = 2304;
    private static final int MAX_REASONS = 8;
    private static final int MAX_KINDS = 8;
    private static final int MAX_TICKS = 12_000;

    private final BlockPos anchor;
    private final int radius;
    private final boolean loot;
    private final int maxContainers;

    private List<BlockPos> targets = List.of();
    private ContainerSession session;
    private int next;
    private int checked;
    private int skipped;
    private int liveSkipped;
    private int moved;
    private int ticks;
    private boolean started;
    private boolean done;
    private boolean full;
    private TaskStatus status = TaskStatus.RUNNING;
    private String summary = "";
    private final Map<String, Integer> looted = new LinkedHashMap<>();
    private final Map<String, Integer> skipReasons = new LinkedHashMap<>();

    public SweepContainersTask(BlockPos anchor, int radius, boolean loot, int maxContainers) {
        if (anchor == null) throw new IllegalArgumentException("anchor must not be null");
        if (radius < 1) throw new IllegalArgumentException("radius must be positive");
        this.anchor = anchor.immutable();
        this.radius = Math.min(MAX_STRUCTURE_RADIUS, radius);
        this.loot = loot;
        this.maxContainers = Math.max(1, Math.min(64, maxContainers));
    }

    public static SweepContainersTask structure(BlockPos anchor, int radius, boolean loot) {
        return new SweepContainersTask(anchor, Math.min(MAX_STRUCTURE_RADIUS, radius), loot, 32);
    }

    public static SweepContainersTask nearby(BlockPos anchor, int radius, boolean loot) {
        return new SweepContainersTask(anchor, Math.min(MAX_NEAR_RADIUS, radius), loot, 8);
    }

    @Override
    public String type() {
        return loot ? "sweep_structure_containers" : "inspect_structure_containers";
    }

    @Override
    public void start(TaskContext c) {
        targets = List.of();
        session = null;
        next = 0;
        checked = 0;
        skipped = 0;
        liveSkipped = 0;
        moved = 0;
        started = false;
        done = false;
        full = false;
        status = TaskStatus.RUNNING;
        summary = "";
        looted.clear();
        skipReasons.clear();
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) return status;
        if (!started) {
            started = true;
            gather(c);
            if (targets.isEmpty()) {
                return finish(
                        TaskStatus.FAILED,
                        "no containers found within " + radius + " blocks of " + coords(anchor)
                                + (liveSkipped > 0 ? " (" + liveSkipped + " already opened recently)" : ""));
            }
        }
        if (++ticks > MAX_TICKS) {
            return finish(TaskStatus.FAILED, partialText() + "; stopped when time ran out");
        }
        if (session == null) {
            if (next >= targets.size()) return finish(TaskStatus.SUCCESS, finishText());
            BlockPos target = targets.get(next);
            session = new ContainerSession(
                    target,
                    null,
                    true,
                    () -> "",
                    position -> "there is no container at " + coords(position) + " any more");
        }
        BlockPos position = session.position();
        TaskStatus sessionStatus = session.tick(c, (context, at, container) -> {
            if (!loot) return TaskStatus.SUCCESS;
            return loot(c, at, container);
        });
        if (sessionStatus == TaskStatus.RUNNING) return TaskStatus.RUNNING;
        ContainerSession active = session;
        session = null;
        ContainerSession.FailureKind failure = active.failureKind();
        String failureSummary = active.failureSummary();
        active.stop(c);
        next++;
        if (sessionStatus == TaskStatus.SUCCESS) {
            checked++;
        } else {
            skipped++;
            String reason = failure == ContainerSession.FailureKind.NONE
                    ? "refused"
                    : failure.name().toLowerCase(java.util.Locale.ROOT);
            skipReasons.merge(reason, 1, Integer::sum);
            if (failureSummary != null && !failureSummary.isBlank()) {
                c.debug("sweep container " + coords(position) + " skipped: " + failureSummary);
            }
        }
        if (full) {
            boolean some = moved > 0 || checked > 0;
            return finish(
                    some ? TaskStatus.SUCCESS : TaskStatus.FAILED,
                    partialText() + "; stopped because my inventory is full");
        }
        return TaskStatus.RUNNING;
    }

    private TaskStatus loot(TaskContext context, BlockPos at, Container container) {
        ContainerTransfer.Result result =
                ContainerTransfer.take(context, at, container, ItemMatcher.any(), MAX_ITEMS_PER_CONTAINER);
        if (result.moved() > 0) {
            moved += result.moved();
            for (ItemStack stack : result.withdrawn()) {
                String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                looted.merge(id, stack.getCount(), Integer::sum);
            }
        }
        if (result.summary() != null && result.summary().contains("my inventory is full")) {
            full = true;
        }
        // Opening an empty container is still a successful check; the full flag stops the sweep after this one.
        return TaskStatus.SUCCESS;
    }

    private void gather(TaskContext context) {
        ServerLevel level = context.level();
        BlockPos origin = context.companion().blockPosition();
        Set<BlockPos> unique = new LinkedHashSet<>();
        for (BlockPos pos : ContainerAccess.all(level, anchor, radius)) {
            unique.add(ContainerAccess.canonicalChest(level, pos));
        }
        List<BlockPos> candidates = new ArrayList<>();
        var book = context.companion().ownerUuid() == null ? null : context.ownerKnowledge();
        for (BlockPos pos : unique) {
            if (book != null && ContainerAccess.seenLive(book, level, pos)) {
                liveSkipped++;
                continue;
            }
            candidates.add(pos);
        }
        candidates.sort(Comparator.<BlockPos>comparingDouble(pos -> pos.distSqr(origin))
                .thenComparingInt(BlockPos::getX)
                .thenComparingInt(BlockPos::getY)
                .thenComparingInt(BlockPos::getZ));
        targets = candidates.size() <= maxContainers
                ? List.copyOf(candidates)
                : List.copyOf(candidates.subList(0, maxContainers));
    }

    private String partialText() {
        return "swept " + checked + " of " + targets.size() + " containers near " + coords(anchor) + " (" + skipped
                + " skipped, " + moved + " items moved" + lootText() + ")";
    }

    private String finishText() {
        StringBuilder text = new StringBuilder("swept ")
                .append(checked)
                .append(" of ")
                .append(targets.size())
                .append(" containers near ")
                .append(coords(anchor));
        if (liveSkipped > 0) text.append(" (").append(liveSkipped).append(" already opened recently)");
        if (skipped > 0) {
            text.append("; skipped ").append(skipped).append(": ");
            int shown = 0;
            for (Map.Entry<String, Integer> entry : skipReasons.entrySet()) {
                if (shown++ >= MAX_REASONS) break;
                if (shown > 1) text.append(", ");
                text.append(entry.getKey());
                if (entry.getValue() > 1) text.append(" x").append(entry.getValue());
            }
        }
        if (loot) {
            if (moved > 0) {
                text.append("; moved ").append(moved).append(" items").append(lootText());
            } else {
                text.append("; no items moved");
            }
        }
        return text.toString();
    }

    private String lootText() {
        if (looted.isEmpty()) return "";
        StringBuilder text = new StringBuilder(": ");
        int shown = 0;
        for (Map.Entry<String, Integer> entry : looted.entrySet()) {
            if (shown++ >= MAX_KINDS) break;
            if (shown > 1) text.append(", ");
            text.append(entry.getKey()).append(" x").append(entry.getValue());
        }
        if (looted.size() > MAX_KINDS)
            text.append(" and ").append(looted.size() - MAX_KINDS).append(" more");
        return text.toString();
    }

    private TaskStatus finish(TaskStatus next, String text) {
        status = next;
        summary = text;
        done = true;
        return next;
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    @Override
    public void stop(TaskContext c) {
        if (session != null) {
            session.stop(c);
            session = null;
        }
    }

    @Override
    public String describe() {
        return (loot ? "sweeping" : "inspecting") + " containers within " + radius + " blocks of " + coords(anchor);
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public long progressStamp() {
        return next;
    }
}
