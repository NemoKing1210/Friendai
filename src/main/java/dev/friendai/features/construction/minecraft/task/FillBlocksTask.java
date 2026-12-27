package dev.friendai.features.construction.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.inventory.minecraft.tool.ToolContract;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.PlaceGuard;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;

/**
 * Fills an inclusive box with one carried block, one cell at a time through {@link PlaceBlockTask}. Supports
 * fill, hollow, outline and replace modes, exclusions, protection checks and honest counts.
 */
public final class FillBlocksTask implements Task {
    public static final int MAX_CELLS = 4096;

    public enum Mode {
        FILL,
        HOLLOW,
        OUTLINE,
        REPLACE
    }

    private final ToolContract.Box box;
    private final BlockItem item;
    private final Mode mode;
    private final List<BlockItem> exclude;
    private List<BlockPos> remaining;
    private int index;
    private PlaceBlockTask child;
    private int placed;
    private int skippedExisting;
    private int skippedProtected;
    private int skippedExcluded;
    private String summary = "";

    public FillBlocksTask(ToolContract.Box box, BlockItem item, Mode mode, List<BlockItem> exclude) {
        if (box.volume() > MAX_CELLS) {
            throw new IllegalArgumentException(
                    "the box has " + box.volume() + " cells; the maximum per fill job is " + MAX_CELLS);
        }
        this.box = box;
        this.item = item;
        this.mode = mode;
        this.exclude = List.copyOf(exclude);
        this.remaining = cells(box, mode);
    }

    /** Cells a mode touches, deterministic in x/y/z order. */
    public static List<BlockPos> cells(ToolContract.Box box, Mode mode) {
        List<BlockPos> cells = new ArrayList<>();
        for (int y = box.minY(); y <= box.maxY(); y++) {
            for (int z = box.minZ(); z <= box.maxZ(); z++) {
                for (int x = box.minX(); x <= box.maxX(); x++) {
                    boolean edge = x == box.minX()
                            || x == box.maxX()
                            || y == box.minY()
                            || y == box.maxY()
                            || z == box.minZ()
                            || z == box.maxZ();
                    if ((mode == Mode.HOLLOW || mode == Mode.OUTLINE) && !edge) continue;
                    cells.add(new BlockPos(x, y, z));
                }
            }
        }
        return List.copyOf(cells);
    }

    @Override
    public String type() {
        return "fill_blocks";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (child != null) {
            TaskStatus status = child.tick(c);
            if (status == TaskStatus.RUNNING) return TaskStatus.RUNNING;
            if (status == TaskStatus.FAILED) {
                summary = "fill stopped after " + placed + " blocks: " + child.resultSummary();
                return TaskStatus.FAILED;
            }
            child = null;
            placed++;
        }
        while (index < remaining.size()) {
            BlockPos pos = remaining.get(index++);
            if (PlaceGuard.protects(c, pos)) {
                skippedProtected++;
                continue;
            }
            var state = c.level().getBlockState(pos);
            Identifier wanted = BuiltInRegistries.ITEM.getKey(item);
            if (state.is(item.getBlock())) {
                skippedExisting++;
                continue;
            }
            if (!state.isAir() && !exclude.isEmpty()) {
                boolean excluded = exclude.stream().anyMatch(ex -> state.is(ex.getBlock()));
                if (excluded) {
                    skippedExcluded++;
                    continue;
                }
            }
            if (mode != Mode.REPLACE && !state.isAir()) {
                // Fill/hollow/outline leave existing non-air cells alone; replace overwrites them.
                skippedExisting++;
                continue;
            }
            ItemStack carried = carried(c.companion(), item);
            if (carried.isEmpty()) {
                summary = "fill placed " + placed + " blocks, then ran out of " + wanted + "; remaining cells: "
                        + (remaining.size() - index);
                return placed == 0 ? TaskStatus.FAILED : TaskStatus.SUCCESS;
            }
            child = new PlaceBlockTask(item, pos);
            child.start(c);
            return TaskStatus.RUNNING;
        }
        summary = "fill placed " + placed + " blocks in " + mode.name().toLowerCase(java.util.Locale.ROOT)
                + " mode (" + skippedExisting + " already present, " + skippedProtected + " protected, "
                + skippedExcluded + " excluded)";
        return placed == 0 && skippedProtected > 0 ? TaskStatus.FAILED : TaskStatus.SUCCESS;
    }

    private static ItemStack carried(CompanionEntity companion, BlockItem item) {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty() && stack.is(item)) return stack;
        }
        if (companion.creativeMode()) return new ItemStack(item, 1);
        return ItemStack.EMPTY;
    }

    @Override
    public void stop(TaskContext c) {
        if (child != null) {
            child.stop(c);
            child = null;
        }
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public String describe() {
        return "filling a " + (box.maxX() - box.minX() + 1) + "x" + (box.maxY() - box.minY() + 1) + "x"
                + (box.maxZ() - box.minZ() + 1) + " box with "
                + BuiltInRegistries.ITEM.getKey(item).getPath();
    }
}
