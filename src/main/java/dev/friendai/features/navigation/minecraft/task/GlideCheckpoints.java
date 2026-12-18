package dev.friendai.features.navigation.minecraft.task;

import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskState;
import java.util.Optional;
import net.minecraft.world.phys.Vec3;

/** Restart safety for elytra glides: an unspent launch may resume; a committed paid boost is parked for a decision. */
public final class GlideCheckpoints {
    private GlideCheckpoints() {}

    public static Optional<Task> glide(TaskState state, TaskContext context) {
        if (state == null || state.data() == null || state.data().isBlank()) return Optional.empty();
        try {
            String[] p = state.data().split("\\|", -1);
            if (p.length != 5 || !"v1".equals(p[0])) return Optional.empty();
            boolean spent = Boolean.parseBoolean(p[4]);
            if (spent) return Optional.empty();
            double x = Double.parseDouble(p[1]);
            double y = Double.parseDouble(p[2]);
            double z = Double.parseDouble(p[3]);
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return Optional.empty();
            return Optional.of(new GlideToTask(new Vec3(x, y, z)));
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }
}
