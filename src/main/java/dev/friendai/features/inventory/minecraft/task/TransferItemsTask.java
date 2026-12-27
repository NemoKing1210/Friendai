package dev.friendai.features.inventory.minecraft.task;

import dev.friendai.features.inventory.minecraft.tool.ItemSelectors;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.interact.ContainerAccess;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;

/**
 * Transfers one or more item ids from a source container to a target container through {@link MoveItemsTask},
 * honouring an optional stock floor left in the source and reporting a truthful partial result. Preview mode
 * reports the plan without moving anything.
 */
public final class TransferItemsTask implements Task {
    private final List<String> itemIds;
    private final int count;
    private final int keep;
    private final boolean all;
    private final BlockPos from;
    private final BlockPos to;
    private final java.util.UUID fromEntity;
    private final java.util.UUID toEntity;
    private final boolean fromEnder;
    private final boolean toEnder;
    private final boolean preview;

    private int index;
    private MoveItemsTask child;
    private int moved;
    private int skipped;
    private int requested;
    private boolean started;
    private String summary = "";

    public TransferItemsTask(
            List<String> itemIds,
            int count,
            int keep,
            boolean all,
            BlockPos from,
            BlockPos to,
            java.util.UUID fromEntity,
            java.util.UUID toEntity,
            boolean fromEnder,
            boolean toEnder,
            boolean preview) {
        if (itemIds.isEmpty()) throw new IllegalArgumentException("give at least one item");
        if (count < 1) throw new IllegalArgumentException("count must be positive");
        if (keep < 0) throw new IllegalArgumentException("keep must not be negative");
        this.itemIds = List.copyOf(itemIds);
        this.count = count;
        this.keep = keep;
        this.all = all;
        this.from = from;
        this.to = to;
        this.fromEntity = fromEntity;
        this.toEntity = toEntity;
        this.fromEnder = fromEnder;
        this.toEnder = toEnder;
        this.preview = preview;
    }

    public static List<String> ids(ItemSelectors.Selection selection) {
        List<String> ids = new ArrayList<>(selection.candidates());
        return List.copyOf(ids);
    }

    @Override
    public String type() {
        return "transfer_items";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (!started) {
            started = true;
            if (from == null && fromEntity == null && !fromEnder) {
                summary = "give a source container position, entity or ender chest";
                return TaskStatus.FAILED;
            }
            if (to == null && toEntity == null && !toEnder) {
                summary = "give a target container position, entity or ender chest";
                return TaskStatus.FAILED;
            }
            if (sameEndpoints()) {
                summary = "the source and the target are the same container";
                return TaskStatus.FAILED;
            }
            if (preview) {
                StringBuilder plan = new StringBuilder("preview: would move ");
                for (int i = 0; i < itemIds.size(); i++) {
                    String id = itemIds.get(i);
                    int available = sourceStock(c, id);
                    int move = effectiveCount(available);
                    if (i > 0) plan.append(", ");
                    plan.append(id).append(" x").append(move);
                    if (available >= 0 && move < available)
                        plan.append(" (leaving ").append(available - move).append(")");
                    requested += move;
                }
                plan.append("; no changes made");
                summary = plan.toString();
                return TaskStatus.SUCCESS;
            }
        }
        if (child != null) {
            TaskStatus status = child.tick(c);
            if (status == TaskStatus.RUNNING) return TaskStatus.RUNNING;
            if (status == TaskStatus.FAILED) {
                summary = "transfer stopped after " + moved + " items: " + child.resultSummary();
                return TaskStatus.FAILED;
            }
            moved++;
            requested = Math.max(requested, 0);
            child = null;
        }
        while (index < itemIds.size()) {
            String id = itemIds.get(index++);
            ItemMatcher matcher =
                    ItemMatcher.parse(id).orElseThrow(() -> new IllegalArgumentException("unknown item: " + id));
            int available = sourceStock(c, id);
            int move = effectiveCount(available);
            if (move <= 0) {
                skipped++;
                continue;
            }
            child = new MoveItemsTask(matcher, move, from, to, fromEntity, toEntity, fromEnder, toEnder);
            child.start(c);
            return TaskStatus.RUNNING;
        }
        summary = "transfer finished: moved " + moved + " item kinds, skipped " + skipped
                + " with insufficient stock or the keep floor " + keep;
        return TaskStatus.SUCCESS;
    }

    private int effectiveCount(int available) {
        int wanted = all ? Integer.MAX_VALUE : count;
        if (available >= 0) {
            int movable = Math.max(0, available - keep);
            wanted = Math.min(wanted, movable);
        } else if (keep > 0) {
            wanted = Math.max(0, wanted - keep);
        }
        return Math.min(wanted, 2304);
    }

    private int sourceStock(TaskContext c, String id) {
        if (from == null || !c.level().hasChunkAt(from)) return -1;
        java.util.Optional<Container> container = ContainerAccess.at(c.level(), from);
        if (container.isEmpty()) return -1;
        ItemMatcher matcher = ItemMatcher.parse(id).orElse(null);
        if (matcher == null) return 0;
        int total = 0;
        Container box = container.get();
        for (int slot = 0; slot < box.getContainerSize(); slot++) {
            ItemStack stack = box.getItem(slot);
            if (!stack.isEmpty() && matcher.test(stack)) total += stack.getCount();
        }
        return total;
    }

    private boolean sameEndpoints() {
        if (from != null
                && to != null
                && from.equals(to)
                && fromEntity == null
                && toEntity == null
                && !fromEnder
                && !toEnder) return true;
        return fromEntity != null && fromEntity.equals(toEntity) || fromEnder && toEnder;
    }

    @Override
    public void stop(TaskContext c) {
        if (child != null) {
            child.stop(c);
            child = null;
        }
    }

    @Override
    public String describe() {
        return "transferring items between containers";
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
