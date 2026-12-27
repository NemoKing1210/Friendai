package dev.friendai.features.construction.minecraft.tool;

import com.google.gson.JsonObject;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.features.construction.minecraft.task.ClearAreaTask;
import dev.friendai.features.construction.minecraft.task.CobbleGenCheckpoints;
import dev.friendai.features.construction.minecraft.task.CobbleGenTask;
import dev.friendai.features.construction.minecraft.task.FillBlocksTask;
import dev.friendai.features.construction.minecraft.task.LightAreaTask;
import dev.friendai.features.construction.minecraft.task.PlaceBlockTask;
import dev.friendai.features.inventory.minecraft.tool.ToolContract;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.task.inventory.ItemMatcher;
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
                "furnish_room",
                "Furnish a verified enclosed room on a chosen floor of a remembered house with carried furniture: a "
                        + "bed, chests or a crafting table. It scans the loaded interior, resolves the requested floor "
                        + "and room, keeps doorways, stairs and a free access route, navigates inside and places each "
                        + "item through the normal block placement path. Ambiguous buildings or rooms, protected "
                        + "interiors, blocked stairs, changed geometry and missing furniture are refused before any "
                        + "placement with a truthful reason.",
                SchemaBuilder.object()
                        .string(
                                "furniture",
                                "Comma-separated furniture list: bed, chest, crafting_table (repeat an entry for a "
                                        + "second copy, at most 8)")
                        .string("room", "Optional room choice: upstairs, downstairs, basement, this or auto")
                        .string("place", "Optional remembered house place name")
                        .integer("x", "Optional building interior X coordinate")
                        .integer("y", "Optional building interior Y coordinate")
                        .integer("z", "Optional building interior Z coordinate")
                        .required("furniture")
                        .build(),
                (c, a) -> {
                    List<dev.friendai.features.interaction.InteriorFurnishing.Kind> furniture =
                            new java.util.ArrayList<>();
                    for (String part : a.get("furniture").getAsString().split(",")) {
                        String token = part.strip();
                        if (token.isEmpty()) continue;
                        furniture.add(dev.friendai.features.interaction.InteriorFurnishing.Kind.parse(token)
                                .orElseThrow(() -> new IllegalArgumentException("unknown furniture: " + token)));
                        if (furniture.size() > 8) throw new IllegalArgumentException("too many furniture items");
                    }
                    if (furniture.isEmpty()) throw new IllegalArgumentException("name at least one furniture item");
                    String room = a.has("room") && !a.get("room").isJsonNull()
                            ? a.get("room").getAsString()
                            : "";
                    String place = a.has("place") && !a.get("place").isJsonNull()
                            ? a.get("place").getAsString()
                            : null;
                    return new dev.friendai.features.construction.minecraft.task.FurnishRoomTask(
                            furniture, room, place, optionalPos(a).orElse(null));
                },
                true);
        ConstructionToolSupport.registerTask(
                registry,
                ToolGroup.BUILDING,
                "light_area",
                "Place torches from the inventory only where it is dark around the companion; in daylight or a lit "
                        + "area it places none. To put a torch where the owner asks regardless of light, use place_block "
                        + "with minecraft:torch.",
                ToolContract.targetSchema(SchemaBuilder.object())
                        .integer("radius", "How far around the target to light up, in blocks", 1, 16)
                        .string("block", "Placeable light block from the inventory (default minecraft:torch)")
                        .integer("max", "Maximum lights in one job (default 16, max 64)", 1, 64)
                        .build(),
                (c, a) -> {
                    JsonObject normalized = ToolContract.normalizeTarget(a);
                    BlockPos center = null;
                    if (normalized.has("x") && normalized.has("y") && normalized.has("z")) {
                        center = new BlockPos(
                                normalized.get("x").getAsInt(),
                                normalized.get("y").getAsInt(),
                                normalized.get("z").getAsInt());
                    }
                    String block =
                            normalized.has("block") ? normalized.get("block").getAsString() : "minecraft:torch";
                    ItemMatcher light = ItemMatcher.parse(block)
                            .orElseThrow(() -> new IllegalArgumentException("unknown light block: " + block));
                    return new LightAreaTask(
                            normalized.has("radius") ? normalized.get("radius").getAsInt() : 8,
                            center,
                            light,
                            normalized.has("max") ? normalized.get("max").getAsInt() : 16);
                },
                true);
        ConstructionToolSupport.registerTask(
                registry,
                ToolGroup.BUILDING,
                "fill_blocks",
                "Fill, outline, hollow out or replace an inclusive box with one carried block, one cell at a time "
                        + "through normal placement, protection and material checks. Up to 4096 cells in one job; "
                        + "use place_block for one deliberate block and build_structure for generated buildings.",
                ToolContract.boxSchema(SchemaBuilder.object())
                        .string("block", "Carried block item id like minecraft:stone_bricks")
                        .enumeration("mode", "Fill, outline, hollow or replace", "fill", "hollow", "outline", "replace")
                        .array("exclude", "Block ids to leave untouched in replace mode", blockItemSchema(), 0, 8)
                        .integer("radius", "When box is absent: radius around the companion or target", 0, 32)
                        .required("block")
                        .build(),
                (c, a) -> {
                    String text = a.get("block").getAsString();
                    Identifier id = Identifier.tryParse(text);
                    if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
                        throw new IllegalArgumentException("unknown block: " + text);
                    }
                    if (!(BuiltInRegistries.ITEM.getValue(id) instanceof BlockItem blockItem)) {
                        throw new IllegalArgumentException(id + " is not a placeable block");
                    }
                    ToolContract.Box box = ToolContract.parseBox(a);
                    JsonObject normalized = ToolContract.normalizeTarget(a);
                    int radius = a.has("radius") ? a.get("radius").getAsInt() : 0;
                    if (box == null) {
                        int r = Math.max(1, radius);
                        BlockPos center = (normalized.has("x") && normalized.has("y") && normalized.has("z"))
                                ? new BlockPos(
                                        normalized.get("x").getAsInt(),
                                        normalized.get("y").getAsInt(),
                                        normalized.get("z").getAsInt())
                                : c.blockPosition();
                        box = new ToolContract.Box(
                                center.getX() - r,
                                center.getY(),
                                center.getZ() - r,
                                center.getX() + r,
                                center.getY(),
                                center.getZ() + r);
                    }
                    FillBlocksTask.Mode mode =
                            switch (a.has("mode") ? a.get("mode").getAsString() : "fill") {
                                case "fill" -> FillBlocksTask.Mode.FILL;
                                case "hollow" -> FillBlocksTask.Mode.HOLLOW;
                                case "outline" -> FillBlocksTask.Mode.OUTLINE;
                                case "replace" -> FillBlocksTask.Mode.REPLACE;
                                default ->
                                    throw new IllegalArgumentException("mode must be fill, hollow, outline or replace");
                            };
                    List<BlockItem> exclude = new java.util.ArrayList<>();
                    if (a.has("exclude")) {
                        for (var entry : a.getAsJsonArray("exclude")) {
                            Identifier ex = Identifier.tryParse(entry.getAsString());
                            if (ex == null || !(BuiltInRegistries.ITEM.getValue(ex) instanceof BlockItem b)) {
                                throw new IllegalArgumentException("unknown exclude block: " + entry.getAsString());
                            }
                            exclude.add(b);
                        }
                    }
                    return new FillBlocksTask(box, blockItem, mode, exclude);
                },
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

    private static JsonObject blockItemSchema() {
        JsonObject item = new JsonObject();
        item.addProperty("type", "string");
        item.addProperty("description", "Block item id");
        return item;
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
