package dev.friendai.world.block;

import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;

/**
 * Takes down the scaffold blocks a cancelled task left in the world, highest first. Only a recorded position that
 * still holds the block expected there is broken, so a block a player put there is never touched.
 */
public final class ScaffoldCleanupTask implements Task {
    private final List<BlockPos> positions;
    private final Map<BlockPos, Block> expected;
    private Scaffold scaffold;
    private String summary = "";

    /** Cleans dirt or cobblestone scaffold placements; route placements should pass their recorded blocks. */
    public ScaffoldCleanupTask(List<BlockPos> positions) {
        this.positions = List.copyOf(positions);
        this.expected = Map.of();
    }

    /** Cleans route placements of any recorded block, leaving a position whose block changed alone. */
    public ScaffoldCleanupTask(Map<BlockPos, Block> expected) {
        this.positions = List.copyOf(expected.keySet());
        this.expected = Map.copyOf(expected);
    }

    @Override
    public String type() {
        return "scaffold_cleanup";
    }

    @Override
    public boolean hasTimeout() {
        return false;
    }

    @Override
    public boolean emitsEvents() {
        return false;
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (scaffold == null) {
            scaffold = new Scaffold(c.companion());
            if (expected.isEmpty()) {
                scaffold.adopt(positions);
            } else {
                scaffold.adopt(expected);
            }
        }
        return switch (scaffold.removeAll()) {
            case CLIMBING -> TaskStatus.RUNNING;
            case READY -> {
                summary = "removed " + scaffold.removed() + " scaffold blocks";
                yield TaskStatus.SUCCESS;
            }
            case FAILED -> {
                summary = "couldn't remove " + scaffold.left() + " scaffold blocks: " + scaffold.failure();
                yield TaskStatus.FAILED;
            }
        };
    }

    @Override
    public void stop(TaskContext c) {
        if (scaffold != null) {
            scaffold.stop();
        }
    }

    @Override
    public String describe() {
        return "taking down its scaffold";
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
