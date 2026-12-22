package dev.friendai.features.navigation.minecraft.tool;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.features.navigation.minecraft.task.FlyToTask;
import dev.friendai.features.navigation.minecraft.task.GlideCheckpoints;
import dev.friendai.features.navigation.minecraft.task.GlideToTask;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import java.util.List;
import net.minecraft.world.phys.Vec3;

/** Collision-aware creative flight to a target in the current dimension. */
public final class FlightTools implements FeatureToolContributor {
    public FlightTools() {}

    @Override
    public void register(FeatureToolRegistry registry) {
        registry.registerTask(new TaskToolDefinition(
                        "fly_to",
                        "Fly to coordinates in the current dimension using a bounded route that respects collisions, world bounds, and loaded chunks.",
                        SchemaBuilder.object()
                                .number("x", "Target X coordinate")
                                .number("y", "Target Y coordinate")
                                .number("z", "Target Z coordinate")
                                .required("x", "y", "z")
                                .build(),
                        FlightTools::flyTask,
                        FlightTools::flyTask,
                        false,
                        AccessLevel.OWNER,
                        TaskToolDefinition.QueueTraits.DEFAULT,
                        true,
                        true,
                        metadata("fly_to"))
                // Flying moves the companion and nothing else, so a repeat re-resolves the route from its position.
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.REPEATABLE));
        registry.registerTask(new TaskToolDefinition(
                        "glide_to",
                        "Equip a durable elytra, launch with carried firework rockets and glide to the given safe landing coordinates in Survival. Optional via waypoints (x,y,z;x,y,z) chain a multi-leg route and rockets (1-8) bounds the boosts spent.",
                        SchemaBuilder.object()
                                .number("x", "Destination X coordinate")
                                .number("y", "Destination Y coordinate")
                                .number("z", "Destination Z coordinate")
                                .string("via", "Optional semicolon-separated intermediate waypoints x,y,z;x,y,z")
                                .integer("rockets", "Maximum firework rockets to spend", 1, 8)
                                .required("x", "y", "z")
                                .build(),
                        FlightTools::glideTask,
                        FlightTools::glideTask,
                        true,
                        AccessLevel.TRUSTED,
                        TaskToolDefinition.QueueTraits.DEFAULT,
                        true,
                        true,
                        metadata("glide_to"))
                .withCheckpoint("glide_to", GlideCheckpoints::glide)
                // A committed rocket boost must never be paid again automatically after a reload.
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS));
    }

    private static GlideToTask glideTask(CompanionEntity companion, Caller caller, JsonObject args) {
        double x = coordinate(args, "x");
        double y = coordinate(args, "y");
        double z = coordinate(args, "z");
        if (y < companion.level().getMinY() || y > companion.level().getMaxY()) {
            throw new IllegalArgumentException("target y must be within the current dimension height");
        }
        List<Vec3> waypoints = new java.util.ArrayList<>();
        if (args.has("via") && !args.get("via").isJsonNull()) {
            String via = args.get("via").getAsString();
            if (via.length() > 512) throw new IllegalArgumentException("via is too long");
            for (String part : via.split(";")) {
                if (part.isBlank()) continue;
                String[] fields = part.split(",");
                if (fields.length != 3) throw new IllegalArgumentException("each waypoint must be x,y,z");
                double px = Double.parseDouble(fields[0].strip());
                double py = Double.parseDouble(fields[1].strip());
                double pz = Double.parseDouble(fields[2].strip());
                if (!Double.isFinite(px) || !Double.isFinite(py) || !Double.isFinite(pz)) {
                    throw new IllegalArgumentException("waypoint coordinates must be finite");
                }
                if (py < companion.level().getMinY() || py > companion.level().getMaxY()) {
                    throw new IllegalArgumentException("waypoint y must be within the current dimension height");
                }
                waypoints.add(new Vec3(px, py, pz));
                if (waypoints.size() > 15) throw new IllegalArgumentException("too many waypoints");
            }
        }
        waypoints.add(new Vec3(x, y, z));
        int rockets = args.has("rockets") && !args.get("rockets").isJsonNull()
                ? args.get("rockets").getAsInt()
                : Math.min(8, Math.max(1, waypoints.size()));
        return waypoints.size() == 1 ? new GlideToTask(waypoints.getFirst()) : new GlideToTask(waypoints, rockets);
    }

    private static GlideToTask glideTask(CompanionEntity companion, JsonObject args) {
        return glideTask(companion, null, args);
    }

    private static FlyToTask flyTask(CompanionEntity companion, Caller caller, JsonObject args) {
        if (!companion.creativeMode()) {
            throw new IllegalArgumentException("creative mode must be active to fly");
        }
        double x = coordinate(args, "x");
        double y = coordinate(args, "y");
        double z = coordinate(args, "z");
        if (y < companion.level().getMinY() || y > companion.level().getMaxY()) {
            throw new IllegalArgumentException("target y must be within the current dimension height");
        }
        return new FlyToTask(new Vec3(x, y, z));
    }

    private static FlyToTask flyTask(CompanionEntity companion, JsonObject args) {
        return flyTask(companion, null, args);
    }

    private static double coordinate(JsonObject args, String field) {
        JsonElement value = args.get(field);
        if (value == null
                || !value.isJsonPrimitive()
                || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(field + " must be a finite number");
        }
        double number = value.getAsDouble();
        if (!Double.isFinite(number)) throw new IllegalArgumentException(field + " must be a finite number");
        return number;
    }

    private static ToolMeta metadata(String name) {
        return new ToolMeta(
                name,
                ToolGroup.CONTROL,
                false,
                "- In creative mode, use fly_to for an inaccessible target or a gap the ground route cannot cross. It reports failure when no collision-safe route through loaded chunks exists.",
                List.of(),
                Cost.LOW);
    }
}
