package dev.friendai.features.construction.minecraft.task;

import dev.friendai.features.construction.foundation.FoundationMaterial;
import dev.friendai.features.construction.foundation.FoundationSpec;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskState;
import java.util.Optional;

/** Checkpoint decoding for a foundation order; the task revalidates the site before touching any block. */
public final class FoundationCheckpoints {
    private FoundationCheckpoints() {}

    public static Optional<Task> build(TaskState state, TaskContext context, BuildTask.ObtainFactory obtainFactory) {
        if (state == null || state.data() == null) return Optional.empty();
        try {
            String[] p = state.data().split(",", -1);
            if (p.length != 7 && p.length != 8) return Optional.empty();
            Pos origin = new Pos(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
            int width = Integer.parseInt(p[3]);
            int depth = Integer.parseInt(p[4]);
            FoundationMaterial material = FoundationMaterial.parse(p[5]);
            if (!(p[6].equals("true") || p[6].equals("false"))) return Optional.empty();
            FoundationSpec spec = p.length == 8
                    ? new FoundationSpec(origin, width, depth, material, Integer.parseInt(p[7]))
                    : new FoundationSpec(origin, width, depth, material);
            return Optional.of(new FoundationTask(spec, Boolean.parseBoolean(p[6]), obtainFactory));
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }
}
