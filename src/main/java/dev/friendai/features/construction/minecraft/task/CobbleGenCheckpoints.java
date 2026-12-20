package dev.friendai.features.construction.minecraft.task;

import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskState;
import java.util.Optional;
import net.minecraft.core.BlockPos;

/** Checkpoint decoding for the cobblestone generator order; the task re-reads its cells from the world. */
public final class CobbleGenCheckpoints {
    private CobbleGenCheckpoints() {}

    public static Optional<Task> build(TaskState state, TaskContext context) {
        if (state == null || state.data() == null || state.data().isBlank()) return Optional.empty();
        try {
            String[] parts = state.data().split("\\|", -1);
            if (parts.length != 6) return Optional.empty();
            int x = Integer.parseInt(parts[0]);
            int y = Integer.parseInt(parts[1]);
            int z = Integer.parseInt(parts[2]);
            int target = Integer.parseInt(parts[3]);
            int collected = Integer.parseInt(parts[4]);
            if (target < 1 || target > 16 || collected < 0) return Optional.empty();
            String dimension = parts[5];
            if (dimension.isBlank()) return Optional.empty();
            CobbleGenTask resumed = CobbleGenTask.resume(new BlockPos(x, y, z), target, collected, dimension, context);
            return Optional.ofNullable(resumed);
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }
}
