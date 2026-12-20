package dev.friendai.features.construction.minecraft.tool;

import com.google.gson.JsonObject;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.features.construction.minecraft.task.ClearAreaTask;
import dev.friendai.features.construction.minecraft.task.CobbleGenCheckpoints;
import dev.friendai.features.construction.minecraft.task.CobbleGenTask;
import dev.friendai.features.construction.minecraft.task.LightAreaTask;
import dev.friendai.features.construction.minecraft.task.PlaceBlockTask;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;

/** Building: placing blocks and preparing a site. */
final class BuildingTools {
    private BuildingTools() {}

    static void register(FeatureToolRegistry registry) {
        ConstructionToolSupport.registerTask(
                registry,
                ToolGroup.BUILDING,
                "place_block",
                "Place a block from the companion's inventory at the given coordinates, or at a free spot nearby when no coordinates are given.",
                SchemaBuilder.object()
                        .string("block", "Block item id like minecraft:crafting_table")
                        .integer("x", "Block X coordinate")
                        .integer("y", "Block Y coordinate")
                        .integer("z", "Block Z coordinate")
                        .required("block")
                        .build(),
                (c, a) -> {
                    String text = a.get("block").getAsString();
                    Identifier id = Identifier.tryParse(text);
                    if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
                        throw new IllegalArgumentException("unknown item: " + text);
                    }
                    Item item = BuiltInRegistries.ITEM.getValue(id);
                    if (!(item instanceof BlockItem blockItem)) {
                        throw new IllegalArgumentException(id + " is not a block");
                    }
                    return new PlaceBlockTask(blockItem, optionalPos(a).orElse(null));
                },
                true);
        ConstructionToolSupport.registerTask(
                registry,
                ToolGroup.BUILDING,
                "light_area",
                "Place torches from the inventory only where it is dark around the companion; in daylight or a lit "
                        + "area it places none. To put a torch where the owner asks regardless of light, use place_block "
                        + "with minecraft:torch.",
                SchemaBuilder.object()
                        .integer("radius", "How far around the companion to light up, in blocks", 1, 16)
                        .build(),
                (c, a) -> new LightAreaTask(a.has("radius") ? a.get("radius").getAsInt() : 8),
                true);
        ConstructionToolSupport.registerTask(
                registry,
                ToolGroup.BUILDING,
                "clear_area",
                "Clear vegetation, snow, water sources and optionally stray blocks around a point, leaving chests, lava and protected places alone. "
                        + "One call clears up to 256 cells of the radius, depth and height volume — call it again for the rest; "
                        + "for a 5x5 floor follow it with build_structure rather than one place_block per block.",
                SchemaBuilder.object()
                        .integer("radius", "How far around the centre to clear, in blocks (default 6)", 1, 16)
                        .integer("x", "Centre X; give all of x, y, z or none for the companion")
                        .integer("y", "Centre Y")
                        .integer("z", "Centre Z")
                        .integer("depth", "How far below the centre to clear (default 1)", 0, 8)
                        .integer("height", "How far above the centre to clear (default 4)", 1, 16)
                        .bool("water", "Take water sources with an empty bucket (default true)")
                        .bool("blocks", "Also break solid blocks, not only vegetation and snow (default false)")
                        .build(),
                (c, a) -> new ClearAreaTask(
                        optionalPos(a).orElse(c.blockPosition()),
                        intArg(a, "radius", 6),
                        intArg(a, "depth", 1),
                        intArg(a, "height", 4),
                        boolArg(a, "water", true),
                        boolArg(a, "blocks", false)),
                true);
    }

    static void registerCobbleGenerator(FeatureToolRegistry registry) {
        ConstructionToolSupport.registerTask(
                registry,
                ToolGroup.BUILDING,
                "build_cobblestone_generator",
                "Build a compact cobblestone generator on flat natural ground near the owner or at the given "
                        + "surface corner, using a carried lava bucket, water bucket or ice, four solid carried "
                        + "blocks as walls and a pickaxe. It digs the channel and water hole, places the walls, "
                        + "pours the fluids, mines generated cobblestone until the requested count is collected, "
                        + "returns both empty buckets and leaves you on safe ground. Refuses the Nether, slopes, "
                        + "water at the site, protected or foreign blocks and missing materials or a pickaxe.",
                SchemaBuilder.object()
                        .integer("x", "Generator ground-corner X")
                        .integer("y", "Generator ground-corner Y (the surface block)")
                        .integer("z", "Generator ground-corner Z")
                        .integer("count", "How many cobblestone to collect (default 1)", 1, 16)
                        .build(),
                (c, a) -> {
                    int target = a.has("count") && !a.get("count").isJsonNull()
                            ? a.get("count").getAsInt()
                            : CobbleGenTask.DEFAULT_TARGET;
                    return optionalPos(a)
                            .map(pos -> new CobbleGenTask(pos, target))
                            .orElseGet(CobbleGenTask::new);
                },
                true,
                CobbleGenTask.TYPE,
                CobbleGenCheckpoints::build);
    }

    private static Optional<BlockPos> optionalPos(JsonObject args) {
        int present = 0;
        for (String name : List.of("x", "y", "z")) {
            if (args.has(name) && !args.get(name).isJsonNull()) present++;
        }
        if (present == 0) return Optional.empty();
        if (present != 3) throw new IllegalArgumentException("give all of x, y, z or none");
        return Optional.of(new BlockPos(
                args.get("x").getAsInt(),
                args.get("y").getAsInt(),
                args.get("z").getAsInt()));
    }

    private static int intArg(JsonObject args, String name, int fallback) {
        return args.has(name) && !args.get(name).isJsonNull() ? args.get(name).getAsInt() : fallback;
    }

    private static boolean boolArg(JsonObject args, String name, boolean fallback) {
        return args.has(name) && !args.get(name).isJsonNull() ? args.get(name).getAsBoolean() : fallback;
    }
}
