package dev.friendai.features.construction.blueprint;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Parametric structures the LLM can ask for by name instead of writing a blueprint by hand. Each generator builds
 * the same op list the {@link BlueprintParser} understands, so the output goes through the same validation.
 */
public final class Generators {
    private static final String DEFAULT_WINDOW = "minecraft:glass_pane";
    private static final String DEFAULT_DOOR = "minecraft:oak_door";
    /** A house's windows or door given as "none": solid walls, or an open doorway. */
    private static final String NONE = "none";

    private static final String DEFAULT_GATE = "minecraft:oak_fence_gate";
    /** A torch on the west wall, pointing east into the room. */
    private static final String TORCH_EAST = "minecraft:wall_torch[facing=east]";
    /** A torch on the east wall, pointing west into the room. */
    private static final String TORCH_WEST = "minecraft:wall_torch[facing=west]";
    /** A torch on the north wall, pointing south into the room. */
    private static final String TORCH_SOUTH = "minecraft:wall_torch[facing=south]";

    private static final Set<String> SIDES = Set.of("north", "east", "south", "west");

    private Generators() {}

    /** @param knownState whether a block state string exists; the Minecraft layer implements it */
    public static ParseResult generate(JsonObject spec, Predicate<String> knownState) {
        List<String> errors = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        String type = required(spec, "type", errors);
        if (type == null) {
            return ParseResult.failed(errors);
        }
        JsonArray ops = new JsonArray();
        ConstructionPalette.Choice palette = palette(spec, knownState);
        switch (type) {
            case "house" -> house(spec, ops, errors, notes, knownState, palette);
            case "tower" -> tower(spec, ops, errors, palette);
            case "wall" -> wall(spec, ops, errors);
            case "fence" -> fence(spec, ops, errors, palette);
            case "platform" -> platform(spec, ops, errors);
            case "bridge" -> bridge(spec, ops, errors);
            case "farm" -> farm(spec, ops, errors);
            case "mine_entrance" -> mineEntrance(spec, ops, errors, palette);
            default -> errors.add("unknown type '" + type + "'");
        }
        if (!errors.isEmpty()) {
            return ParseResult.failed(errors);
        }
        JsonObject root = new JsonObject();
        root.addProperty("name", spec.has("name") ? spec.get("name").getAsString() : type);
        root.add("ops", ops);
        ParseResult parsed = BlueprintParser.parse(root.toString(), knownState);
        if (parsed.blueprint().isEmpty() || notes.isEmpty()) {
            return parsed;
        }
        List<String> allNotes = new ArrayList<>(notes);
        allNotes.addAll(parsed.notes());
        return ParseResult.ok(parsed.blueprint().get(), allNotes);
    }

    /** The palette requested by the generator spec; world-derived defaults are injected by the command adapter. */
    private static ConstructionPalette.Choice palette(JsonObject spec, Predicate<String> knownState) {
        String wood = text(spec, "wood");
        if (wood.equalsIgnoreCase("auto")) {
            wood = "";
        }
        return ConstructionPalette.choose(
                new ConstructionPalette.Input(
                        "", null, null, null, wood, text(spec, "floor"), text(spec, "roof"), text(spec, "windows")),
                knownState);
    }

    private static String text(JsonObject spec, String name) {
        return spec.has(name) && spec.get(name).isJsonPrimitive()
                ? spec.get(name).getAsString()
                : "";
    }

    private static void house(
            JsonObject spec,
            JsonArray ops,
            List<String> errors,
            List<String> notes,
            Predicate<String> knownState,
            ConstructionPalette.Choice palette) {
        int width = range(spec, "width", 5, 15, errors);
        int depth = range(spec, "depth", 5, 15, errors);
        int floors = spec.has("floors") ? range(spec, "floors", 1, 3, errors) : 1;
        boolean paletteRequested = spec.has("wood") && spec.get("wood").isJsonPrimitive();
        String walls = text(spec, "walls");
        if (walls.isBlank() && paletteRequested) {
            walls = palette.wood().planks();
            notes.add(
                    "walls omitted; using " + walls + " from " + palette.wood().family());
        }
        if (walls.isBlank()) {
            errors.add("walls is required");
        }
        String floor = text(spec, "floor");
        if (floor.isBlank() && paletteRequested) {
            floor = palette.floor();
            notes.add("floor omitted; using " + floor);
        }
        if (floor.isBlank()) {
            errors.add("floor is required");
        }
        String roof = text(spec, "roof");
        if (roof.isBlank()) {
            roof = null;
        }
        String style = spec.has("roof_style") ? spec.get("roof_style").getAsString() : "gable";
        String window = palette.windows();
        String side = spec.has("door_side") ? spec.get("door_side").getAsString() : "south";
        if (!SIDES.contains(side)) {
            errors.add("door side '" + side + "' is not north, east, south or west");
        }
        boolean furnish = spec.has("furnish") && spec.get("furnish").getAsBoolean();
        if (furnish && (width < 5 || depth < 5)) {
            errors.add("furnish needs width and depth at least 5");
        }
        if (walls.isBlank() || floor.isBlank()) {
            return;
        }
        if (roof == null) {
            roof = paletteRequested && !walls.endsWith("_planks")
                    ? palette.wood().stairs()
                    : walls;
            notes.add("roof omitted; using " + roof
                    + (roof.equals(walls)
                            ? " from the walls"
                            : " from " + palette.wood().family()));
        }
        if (style.equals("gable") || style.equals("pyramid")) {
            String requested = roof;
            Optional<String> stairs = RoofStairs.stairsFor(requested, knownState);
            if (stairs.isEmpty()) {
                errors.add("roof " + requested + " has no stairs; use roof_style flat or a stairs block");
                return;
            }
            roof = stairs.get();
            if (!roof.equals(RoofStairs.base(requested))) {
                notes.add("roof " + requested + " has no stairs of its own; using " + roof);
            }
        }
        String door = spec.has("door")
                ? spec.get("door").getAsString()
                : deriveDoor(walls, paletteRequested ? palette.wood().door() : null);
        String frame = spec.has("frame") ? spec.get("frame").getAsString() : null;
        int wallHeight = 3 * floors;

        box(ops, 0, 0, 0, width - 1, 0, depth - 1, floor);
        walls(ops, 0, 1, 0, width - 1, wallHeight, depth - 1, walls, frame);
        if (frame != null) {
            line(ops, 0, 0, 0, width - 1, 0, 0, frame);
            line(ops, 0, 0, depth - 1, width - 1, 0, depth - 1, frame);
            line(ops, 0, 0, 0, 0, 0, depth - 1, frame);
            line(ops, width - 1, 0, 0, width - 1, 0, depth - 1, frame);
        }

        int doorX;
        int doorZ;
        switch (side) {
            case "north" -> {
                doorX = width / 2;
                doorZ = 0;
            }
            case "west" -> {
                doorX = 0;
                doorZ = depth / 2;
            }
            case "east" -> {
                doorX = width - 1;
                doorZ = depth / 2;
            }
            default -> {
                doorX = width / 2;
                doorZ = depth - 1;
            }
        }
        if (NONE.equals(door)) {
            // No door to hang: the doorway stays an open gap, the way a first shelter is built from planks alone.
            box(ops, doorX, 1, doorZ, doorX, 2, doorZ, "minecraft:air");
            notes.add("door none: the doorway is left open");
        } else {
            door(ops, doorX, 1, doorZ, side, door);
        }

        List<Integer> alongX = spread(width);
        List<Integer> alongZ = spread(depth);
        for (int floorIndex = 0; floorIndex < floors; floorIndex++) {
            int y = 2 + 3 * floorIndex;
            if (NONE.equals(window)) {
                // Solid walls: no glass is needed, and the wall block already stands where a window would go.
                alongX = List.of();
                alongZ = List.of();
            }
            for (int x : alongX) {
                if (!(side.equals("north") && x == doorX)) {
                    box(ops, x, y, 0, x, y, 0, window);
                }
                if (!(side.equals("south") && x == doorX)) {
                    box(ops, x, y, depth - 1, x, y, depth - 1, window);
                }
            }
            for (int z : alongZ) {
                if (!(side.equals("west") && z == doorZ)) {
                    box(ops, 0, y, z, 0, y, z, window);
                }
                if (!(side.equals("east") && z == doorZ)) {
                    box(ops, width - 1, y, z, width - 1, y, z, window);
                }
            }
            if (spec.has("torches") && spec.get("torches").getAsBoolean()) {
                // Wall torches, not standing ones: interior cells have no floor to stand a torch on above the first.
                if (furnish && floorIndex == 0) {
                    box(ops, width - 2, 1, depth - 2, width - 2, 1, depth - 2, TORCH_WEST);
                    box(ops, 1, 1, 1, 1, 1, 1, TORCH_EAST);
                } else {
                    box(ops, 1, 1 + 3 * floorIndex, 1, 1, 1 + 3 * floorIndex, 1, TORCH_EAST);
                    box(
                            ops,
                            width - 2,
                            1 + 3 * floorIndex,
                            depth - 2,
                            width - 2,
                            1 + 3 * floorIndex,
                            depth - 2,
                            TORCH_WEST);
                }
            }
        }

        if (furnish) {
            box(ops, width / 2, 1, 1, width / 2, 1, 1, "minecraft:red_bed[facing=south,part=foot]");
            box(ops, width / 2, 1, 2, width / 2, 1, 2, "minecraft:red_bed[facing=south,part=head]");
            box(ops, width - 2, 1, 1, width - 2, 1, 1, "minecraft:chest");
            box(ops, 1, 1, depth - 2, 1, 1, depth - 2, "minecraft:crafting_table");
            notes.add("furnished with a bed, chest, crafting table and lighting");
        }
        String axis = width >= depth ? "x" : "z";
        JsonObject roofOp = op("roof");
        roofOp.add("from", vec(0, wallHeight + 1, 0));
        roofOp.add("to", vec(width - 1, wallHeight + 1, depth - 1));
        roofOp.addProperty("style", style);
        roofOp.addProperty("block", roof);
        roofOp.addProperty("axis", axis);
        ops.add(roofOp);
    }

    private static void tower(JsonObject spec, JsonArray ops, List<String> errors, ConstructionPalette.Choice palette) {
        int size = range(spec, "size", 3, 9, errors);
        int height = range(spec, "height", 4, 24, errors);
        String walls = text(spec, "walls");
        if (walls.isBlank() && spec.has("wood") && spec.get("wood").isJsonPrimitive()) {
            walls = palette.wood().planks();
        }
        if (walls.isBlank()) {
            errors.add("walls is required");
            return;
        }
        box(ops, 0, 0, 0, size - 1, 0, size - 1, walls);
        walls(ops, 0, 1, 0, size - 1, height - 1, size - 1, walls, null);
        if (spec.has("ladder") && spec.get("ladder").getAsBoolean()) {
            line(ops, size / 2, 1, 1, size / 2, height - 1, 1, "minecraft:ladder[facing=south]");
        }
        for (int x = 0; x < size; x++) {
            for (int z = 0; z < size; z++) {
                boolean edge = x == 0 || x == size - 1 || z == 0 || z == size - 1;
                if (edge && (x + z) % 2 == 0) {
                    box(ops, x, height, z, x, height, z, walls);
                }
            }
        }
    }

    private static void wall(JsonObject spec, JsonArray ops, List<String> errors) {
        int length = range(spec, "length", 1, 32, errors);
        int height = range(spec, "height", 1, 8, errors);
        String block = required(spec, "block", errors);
        String axis = spec.has("axis") ? spec.get("axis").getAsString() : "x";
        if (!axis.equals("x") && !axis.equals("z")) {
            errors.add("axis must be x or z");
        }
        if (block == null) {
            return;
        }
        if (axis.equals("z")) {
            box(ops, 0, 0, 0, 0, height - 1, length - 1, block);
        } else {
            box(ops, 0, 0, 0, length - 1, height - 1, 0, block);
        }
    }

    private static void fence(JsonObject spec, JsonArray ops, List<String> errors, ConstructionPalette.Choice palette) {
        int width = range(spec, "width", 3, 32, errors);
        int depth = range(spec, "depth", 3, 32, errors);
        String block = text(spec, "block");
        if (block.isBlank() && spec.has("wood") && spec.get("wood").isJsonPrimitive()) {
            block = palette.wood().fence();
        }
        if (block.isBlank()) {
            errors.add("block is required");
            return;
        }
        String side = spec.has("gate_side") ? spec.get("gate_side").getAsString() : "south";
        if (!SIDES.contains(side)) {
            errors.add("gate side '" + side + "' is not north, east, south or west");
        }
        String gate = spec.has("gate")
                ? spec.get("gate").getAsString()
                : deriveGate(
                        block,
                        spec.has("wood") && spec.get("wood").isJsonPrimitive()
                                ? palette.wood().fenceGate()
                                : null);
        walls(ops, 0, 0, 0, width - 1, 0, depth - 1, block, null);
        int gateX;
        int gateZ;
        String facing;
        switch (side) {
            case "north" -> {
                gateX = width / 2;
                gateZ = 0;
                facing = "south";
            }
            case "west" -> {
                gateX = 0;
                gateZ = depth / 2;
                facing = "east";
            }
            case "east" -> {
                gateX = width - 1;
                gateZ = depth / 2;
                facing = "west";
            }
            default -> {
                gateX = width / 2;
                gateZ = depth - 1;
                facing = "north";
            }
        }
        box(ops, gateX, 0, gateZ, gateX, 0, gateZ, gate + "[facing=" + facing + "]");
    }

    private static void platform(JsonObject spec, JsonArray ops, List<String> errors) {
        int width = range(spec, "width", 1, 32, errors);
        int depth = range(spec, "depth", 1, 32, errors);
        String block = required(spec, "block", errors);
        if (block == null) {
            return;
        }
        box(ops, 0, 0, 0, width - 1, 0, depth - 1, block);
    }

    private static void bridge(JsonObject spec, JsonArray ops, List<String> errors) {
        int length = range(spec, "length", 3, 32, errors);
        int width = range(spec, "width", 1, 5, errors);
        String block = required(spec, "block", errors);
        if (block == null) {
            return;
        }
        box(ops, 0, 0, 0, length - 1, 0, width - 1, block);
        if (spec.has("railing") && width > 1) {
            String railing = spec.get("railing").getAsString();
            line(ops, 0, 1, 0, length - 1, 1, 0, railing);
            line(ops, 0, 1, width - 1, length - 1, 1, width - 1, railing);
        }
    }

    private static void farm(JsonObject spec, JsonArray ops, List<String> errors) {
        int width = range(spec, "width", 3, 15, errors);
        int depth = range(spec, "depth", 3, 15, errors);
        String crop = text(spec, "crop");
        if (crop.isBlank()) crop = "wheat";
        String cropId = crop.contains(":") ? crop : "minecraft:" + crop;
        String cropBlock = switch (cropId) {
            case "minecraft:wheat" -> "minecraft:wheat[age=7]";
            case "minecraft:carrots" -> "minecraft:carrots[age=7]";
            case "minecraft:potatoes" -> "minecraft:potatoes[age=7]";
            case "minecraft:beetroots" -> "minecraft:beetroots[age=3]";
            default -> cropId;
        };
        boolean water = !spec.has("water") || spec.get("water").getAsBoolean();
        int channel = width / 2;
        for (int x = 0; x < width; x++) {
            for (int z = 0; z < depth; z++) {
                if (water && x == channel) {
                    box(ops, x, 0, z, x, 0, z, "minecraft:water[level=0]");
                } else {
                    box(ops, x, 0, z, x, 0, z, "minecraft:farmland[moisture=7]");
                    box(ops, x, 1, z, x, 1, z, cropBlock);
                }
            }
        }
    }

    private static void mineEntrance(
            JsonObject spec, JsonArray ops, List<String> errors, ConstructionPalette.Choice palette) {
        int width = range(spec, "width", 3, 7, errors);
        int depth = range(spec, "depth", 3, 7, errors);
        String wood = text(spec, "wood");
        if (wood.isBlank()) wood = "oak";
        String planks = wood.contains(":") ? wood : "minecraft:" + wood + "_planks";
        String log = wood.contains(":") ? wood : "minecraft:" + wood + "_log";
        String side = spec.has("door_side") ? spec.get("door_side").getAsString() : "south";
        if (!SIDES.contains(side)) {
            errors.add("door side '" + side + "' is not north, east, south or west");
        }
        box(ops, 0, 0, 0, width - 1, 0, depth - 1, "minecraft:cobblestone");
        walls(ops, 0, 1, 0, width - 1, 2, depth - 1, planks, log);
        box(ops, 0, 3, 0, width - 1, 3, depth - 1, planks);
        int doorX;
        int doorZ;
        switch (side) {
            case "north" -> {
                doorX = width / 2;
                doorZ = 0;
            }
            case "west" -> {
                doorX = 0;
                doorZ = depth / 2;
            }
            case "east" -> {
                doorX = width - 1;
                doorZ = depth / 2;
            }
            default -> {
                doorX = width / 2;
                doorZ = depth - 1;
            }
        }
        box(ops, doorX, 1, doorZ, doorX, 2, doorZ, "minecraft:air");
        box(ops, 1, 2, 1, 1, 2, 1, TORCH_EAST);
        box(ops, width - 2, 2, depth - 2, width - 2, 2, depth - 2, TORCH_WEST);
    }

    /** The wall cells that get a window: one per three interior blocks, one block in from either corner. */
    private static List<Integer> spread(int length) {
        List<Integer> positions = new ArrayList<>();
        int count = (length - 2) / 3;
        for (int i = 0; i < count; i++) {
            positions.add(2 + 3 * i);
        }
        return positions;
    }

    private static String deriveDoor(String walls, String fallback) {
        if (walls.endsWith("_planks")) {
            return walls.substring(0, walls.length() - "_planks".length()) + "_door";
        }
        return fallback == null || fallback.isBlank() ? DEFAULT_DOOR : fallback;
    }

    private static String deriveGate(String fence, String fallback) {
        if (fence.endsWith("_fence")) {
            return fence.substring(0, fence.length() - "_fence".length()) + "_fence_gate";
        }
        return fallback == null || fallback.isBlank() ? DEFAULT_GATE : fallback;
    }

    private static int range(JsonObject spec, String name, int min, int max, List<String> errors) {
        if (!spec.has(name)
                || !spec.get(name).isJsonPrimitive()
                || !spec.get(name).getAsJsonPrimitive().isNumber()) {
            errors.add(name + " must be a number");
            return min;
        }
        int value = spec.get(name).getAsInt();
        if (value < min) {
            errors.add(name + " " + value + " is below " + min);
        } else if (value > max) {
            errors.add(name + " " + value + " is above " + max);
        }
        return value;
    }

    private static String required(JsonObject spec, String name, List<String> errors) {
        if (!spec.has(name) || !spec.get(name).isJsonPrimitive()) {
            errors.add(name + " is required");
            return null;
        }
        return spec.get(name).getAsString();
    }

    private static JsonObject op(String kind) {
        JsonObject op = new JsonObject();
        op.addProperty("op", kind);
        return op;
    }

    private static JsonArray vec(int x, int y, int z) {
        JsonArray array = new JsonArray();
        array.add(x);
        array.add(y);
        array.add(z);
        return array;
    }

    private static void box(JsonArray ops, int x1, int y1, int z1, int x2, int y2, int z2, String block) {
        JsonObject op = op("box");
        op.add("from", vec(x1, y1, z1));
        op.add("to", vec(x2, y2, z2));
        op.addProperty("block", block);
        ops.add(op);
    }

    private static void walls(
            JsonArray ops, int x1, int y1, int z1, int x2, int y2, int z2, String block, String corners) {
        JsonObject op = op("walls");
        op.add("from", vec(x1, y1, z1));
        op.add("to", vec(x2, y2, z2));
        op.addProperty("block", block);
        if (corners != null) {
            op.addProperty("corners", corners);
        }
        ops.add(op);
    }

    private static void line(JsonArray ops, int x1, int y1, int z1, int x2, int y2, int z2, String block) {
        JsonObject op = op("line");
        op.add("from", vec(x1, y1, z1));
        op.add("to", vec(x2, y2, z2));
        op.addProperty("block", block);
        ops.add(op);
    }

    private static void door(JsonArray ops, int x, int y, int z, String facing, String block) {
        JsonObject op = op("door");
        op.add("at", vec(x, y, z));
        op.addProperty("facing", facing);
        op.addProperty("block", block);
        ops.add(op);
    }
}
