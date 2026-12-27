package dev.friendai.features.mining.minecraft.task;

import dev.friendai.features.inventory.minecraft.tool.ToolContract;
import dev.friendai.features.mining.minecraft.mining.TreeFinder;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.block.BlockMatcher;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Scans a bounded inclusive box in loaded chunks for standing trees and fells them one by one through
 * {@link FellTreeTask}, preserving drops, protection and restart safety.
 */
public final class FellTreesTask implements Task {
    public static final int MAX_CELLS = 32768;

    private final ToolContract.Box box;
    private final BlockMatcher logs;
    private final boolean collect;
    private final int limit;
    private final Map<BlockPos, String> observedLogs = new LinkedHashMap<>();
    private final java.util.Set<BlockPos> observedLeaves = new java.util.LinkedHashSet<>();
    private List<TreeFinder.TreeInfo> trees;
    private int index;
    private FellTreeTask child;
    private int felled;
    private int skipped;
    private boolean scanned;
    private String summary = "";

    public FellTreesTask(ToolContract.Box box, BlockMatcher logs, boolean collect, int limit) {
        if (box.volume() > MAX_CELLS) {
            throw new IllegalArgumentException(
                    "the area has " + box.volume() + " cells; the maximum per fell_trees job is " + MAX_CELLS);
        }
        this.box = box;
        this.logs = logs == null ? BlockMatcher.parse("#minecraft:logs").orElseThrow() : logs;
        this.collect = collect;
        this.limit = limit;
    }

    @Override
    public String type() {
        return "fell_trees";
    }

    @Override
    public void start(TaskContext c) {}

    private void scan(ServerLevel level) {
        BlockMatcher leaves = BlockMatcher.parse("#minecraft:leaves").orElseThrow();
        for (int y = box.minY(); y <= box.maxY(); y++) {
            for (int z = box.minZ(); z <= box.maxZ(); z++) {
                for (int x = box.minX(); x <= box.maxX(); x++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!level.hasChunkAt(pos)) {
                        skipped++;
                        continue;
                    }
                    BlockState state = level.getBlockState(pos);
                    if (state.isAir()) continue;
                    Identifier id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
                    String key = id.toString();
                    if (logs.test(state)) observedLogs.put(pos, key);
                    else if (leaves.test(state)) observedLeaves.add(pos);
                }
            }
        }
        BlockPos center = new BlockPos(
                (box.minX() + box.maxX()) / 2, (box.minY() + box.maxY()) / 2, (box.minZ() + box.maxZ()) / 2);
        trees = new ArrayList<>(
                TreeFinder.findObserved(level, center, observedLogs, observedLeaves, TreeFinder.MAX_SCANNED_LOGS, true)
                        .stream()
                        .filter(tree -> inside(tree.base()))
                        .toList());
    }

    private boolean inside(BlockPos base) {
        return base != null && box.contains(base.getX(), base.getY(), base.getZ());
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (!scanned) {
            scanned = true;
            if (!(c.level() instanceof ServerLevel level)) {
                summary = "tree clearing needs a loaded server level";
                return TaskStatus.FAILED;
            }
            scan(level);
            if (trees.isEmpty()) {
                summary = "no eligible trees found in the loaded area"
                        + (skipped > 0 ? " (some cells were unloaded and skipped)" : "");
                return TaskStatus.SUCCESS;
            }
        }
        if (child != null) {
            TaskStatus status = child.tick(c);
            if (status == TaskStatus.RUNNING) return TaskStatus.RUNNING;
            if (status == TaskStatus.SUCCESS) felled++;
            else skipped++;
            child = null;
        }
        while (index < trees.size()) {
            TreeFinder.TreeInfo tree = trees.get(index++);
            child = new FellTreeTask(tree, logs, limit, collect);
            child.start(c);
            return TaskStatus.RUNNING;
        }
        summary = "cleared " + felled + " trees in the area, skipped " + skipped
                + (skipped > 0 ? " (protected, unreachable or unloaded)" : "");
        return felled > 0 ? TaskStatus.SUCCESS : TaskStatus.FAILED;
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
        return "clearing trees in a " + (box.maxX() - box.minX() + 1) + "x" + (box.maxY() - box.minY() + 1) + "x"
                + (box.maxZ() - box.minZ() + 1) + " area";
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
