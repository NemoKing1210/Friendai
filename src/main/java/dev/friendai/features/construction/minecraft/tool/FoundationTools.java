package dev.friendai.features.construction.minecraft.tool;

import com.google.gson.JsonObject;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.features.construction.foundation.FoundationMaterial;
import dev.friendai.features.construction.foundation.FoundationSpec;
import dev.friendai.features.construction.minecraft.task.BuildTask;
import dev.friendai.features.construction.minecraft.task.FoundationCheckpoints;
import dev.friendai.features.construction.minecraft.task.FoundationTask;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import java.util.List;

/** The explicit foundation grading order: a bounded dirt or cobblestone rectangle. */
final class FoundationTools {
    private FoundationTools() {}

    static void register(FeatureToolRegistry registry, BuildTask.ObtainFactory obtainFactory) {
        ConstructionToolSupport.registerTask(
                registry,
                ToolGroup.BUILDING,
                "prepare_foundation",
                "Prepare a bounded flat dirt or cobblestone foundation (2-35 blocks per side): clears natural cover, "
                        + "grades shallow dips up to the grade limit, fills small holes or shallow water from an "
                        + "accessible edge and reports the prepared surface once. Refuses steep slopes, water above, "
                        + "foreign or protected blocks. Missing material is taken from storage or gathered with "
                        + "obtain_item when gather=true.",
                SchemaBuilder.object()
                        .enumeration("material", "Foundation block", "dirt", "cobblestone")
                        .integer("width", "Width in blocks (2-35)", 2, 35)
                        .integer("depth", "Depth in blocks (2-35)", 2, 35)
                        .integer("x", "Minimum corner X; give all of x, y, z or none for around the companion")
                        .integer("y", "Target top-surface Y")
                        .integer("z", "Minimum corner Z")
                        .integer("max_grade_depth", "How many blocks deep a dip may be filled (default 4)", 1, 4)
                        .bool("gather", "Obtain missing material with obtain_item instead of failing (default true)")
                        .build(),
                (c, a) -> task(c, a, obtainFactory),
                true,
                FoundationTask.TYPE,
                (state, context) -> FoundationCheckpoints.build(state, context, obtainFactory));
    }

    private static FoundationTask task(
            CompanionEntity companion, JsonObject args, BuildTask.ObtainFactory obtainFactory) {
        int width = intArg(args, "width", 3);
        int depth = intArg(args, "depth", 3);
        FoundationMaterial material = FoundationMaterial.parse(
                args.has("material") && !args.get("material").isJsonNull()
                        ? args.get("material").getAsString()
                        : "cobblestone");
        int maxGrade = intArg(args, "max_grade_depth", FoundationSpec.DEFAULT_GRADE_DEPTH);
        Pos origin = origin(args, companion, width, depth);
        boolean gather = !args.has("gather") || args.get("gather").getAsBoolean();
        return new FoundationTask(new FoundationSpec(origin, width, depth, material, maxGrade), gather, obtainFactory);
    }

    private static Pos origin(JsonObject args, CompanionEntity companion, int width, int depth) {
        int present = 0;
        for (String name : List.of("x", "y", "z")) {
            if (args.has(name) && !args.get(name).isJsonNull()) present++;
        }
        if (present == 3) {
            return new Pos(
                    args.get("x").getAsInt(),
                    args.get("y").getAsInt(),
                    args.get("z").getAsInt());
        }
        if (present != 0) {
            throw new IllegalArgumentException("give all of x, y, z or none");
        }
        var anchor = companion
                .owner()
                .filter(player -> player.level() == companion.level())
                .map(player -> player.blockPosition())
                .orElseGet(companion::blockPosition);
        return new Pos(anchor.getX() - width / 2, anchor.getY() - 1, anchor.getZ() - depth / 2);
    }

    private static int intArg(JsonObject args, String name, int fallback) {
        return args.has(name) && !args.get(name).isJsonNull() ? args.get(name).getAsInt() : fallback;
    }
}
