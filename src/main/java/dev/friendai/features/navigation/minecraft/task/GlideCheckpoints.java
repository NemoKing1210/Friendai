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
            if (p.length >= 2 && "v2".equals(p[0])) {
                if (p.length != 3 || Boolean.parseBoolean(p[1])) return Optional.empty();
                String[] points = p[2].split(";", -1);
                if (points.length == 0 || points.length > 16) return Optional.empty();
                java.util.List<Vec3> waypoints = new java.util.ArrayList<>();
                for (String point : points) {
                    String[] c = point.split(",", -1);
                    if (c.length != 3) return Optional.empty();
                    double x = Double.parseDouble(c[0]);
                    double y = Double.parseDouble(c[1]);
                    double z = Double.parseDouble(c[2]);
                    if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return Optional.empty();
                    waypoints.add(new Vec3(x, y, z));
                }
                return Optional.of(new GlideToTask(waypoints, Math.min(8, waypoints.size() + 1)));
            }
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
