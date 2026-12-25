package dev.friendai.features.interaction.minecraft.tool;

import com.google.gson.JsonObject;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.interaction.minecraft.task.ActivateEndPortalTask;
import dev.friendai.features.interaction.minecraft.task.BucketChoreTask;
import dev.friendai.features.interaction.minecraft.task.BucketTask;
import dev.friendai.features.interaction.minecraft.task.ConfigureBeaconTask;
import dev.friendai.features.interaction.minecraft.task.EditSignTask;
import dev.friendai.features.interaction.minecraft.task.EnterRoomTask;
import dev.friendai.features.interaction.minecraft.task.InteractEntityTask;
import dev.friendai.features.interaction.minecraft.task.MountTask;
import dev.friendai.features.interaction.minecraft.task.OpenVaultTask;
import dev.friendai.features.interaction.minecraft.task.UseBlockTask;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import dev.friendai.task.Task;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.EntityTargets;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.properties.ComparatorMode;

/** Simple contact with animals, vehicles, and blocks. */
public final class InteractionTools implements FeatureToolContributor {
    public InteractionTools() {}

    @Override
    public void register(FeatureToolRegistry registry) {
        registerTask(
                registry,
                "activate_end_portal",
                "Fill the missing eyes of a real End portal ring around the given portal center (the middle of the 3x3 portal) using carried Eyes of Ender and vanilla frame interactions.",
                SchemaBuilder.object()
                        .integer("x", "Portal center X coordinate")
                        .integer("y", "Portal center Y coordinate")
                        .integer("z", "Portal center Z coordinate")
                        .required("x", "y", "z")
                        .build(),
                InteractionTools::activateEndPortal,
                false,
                TaskToolDefinition.RestartPolicy.REPEATABLE);
        registerTask(
                registry,
                "open_vault",
                "Open an active trial-chamber vault at the given coordinates with the matching carried trial key.",
                SchemaBuilder.object()
                        .integer("x", "Vault X coordinate")
                        .integer("y", "Vault Y coordinate")
                        .integer("z", "Vault Z coordinate")
                        .required("x", "y", "z")
                        .build(),
                InteractionTools::openVault,
                false,
                TaskToolDefinition.RestartPolicy.REPEATABLE);
        registerTask(
                registry,
                "configure_beacon",
                "Configure a built beacon at the given coordinates with a primary effect (speed, haste, resistance, jump_boost, strength, regeneration), paying one carried payment item. A four-level pyramid can also take a different secondary effect.",
                SchemaBuilder.object()
                        .integer("x", "Beacon X coordinate")
                        .integer("y", "Beacon Y coordinate")
                        .integer("z", "Beacon Z coordinate")
                        .enumeration(
                                "effect",
                                "Primary beacon effect",
                                "speed",
                                "haste",
                                "resistance",
                                "jump_boost",
                                "strength",
                                "regeneration")
                        .enumeration(
                                "secondary",
                                "Optional secondary beacon effect (needs a four-level pyramid)",
                                "speed",
                                "haste",
                                "resistance",
                                "jump_boost",
                                "strength",
                                "regeneration")
                        .required("x", "y", "z", "effect")
                        .build(),
                InteractionTools::configureBeacon,
                false,
                TaskToolDefinition.RestartPolicy.REPEATABLE);
        registerTask(
                registry,
                "interact_entity",
                "Walk up to an animal and use your hand or an item on it: pet it, feed it, put a name tag on it. "
                        + "Only animals that are free to touch, never someone's pet.",
                SchemaBuilder.object()
                        .string("target", "The animal type, such as cow, horse or minecraft:sheep (the nearest one)")
                        .string(
                                "item",
                                "An item from your inventory to use on it, such as wheat; empty hand when omitted")
                        .required("target")
                        .build(),
                InteractionTools::interactEntity,
                true);
        registerTask(
                registry,
                "mount",
                "Walk up to a boat, minecart or rideable animal and get on it.",
                SchemaBuilder.object()
                        .string(
                                "target",
                                "The vehicle or mount type, such as boat, horse or minecart (the nearest one)")
                        .required("target")
                        .build(),
                (c, a) -> new MountTask(named(c, a.get("target").getAsString())),
                true,
                TaskToolDefinition.RestartPolicy.REPEATABLE);
        registerInstant(registry, "dismount", "Get off whatever you are riding.", (c, a) -> {
            if (!c.isPassenger()) {
                return ToolResult.error("I'm not riding anything");
            }
            String vehicle = EntityTargets.label(c.getVehicle());
            c.stopRiding();
            return ToolResult.ok("got off the " + vehicle);
        });
        registerTask(
                registry,
                "use_bucket",
                "Fill an empty bucket from one water or lava source, scoop powder snow or a fish with the vanilla "
                        + "bucket interaction, or pour a carried water bucket into one prepared field cell. Fill and "
                        + "fill_lava take the source at the given cell; scoop_powder_snow takes the snow block; "
                        + "scoop_fish finds a bucketable fish near x, y, z. Empty needs a hole with a solid floor "
                        + "and solid, dry sides so the water cannot flood the field. The result names the exact item "
                        + "exchange.",
                SchemaBuilder.object()
                        .enumeration(
                                "action",
                                "fill water, empty pours water, fill_lava takes lava, scoop_powder_snow takes snow, "
                                        + "scoop_fish buckets a fish.",
                                "fill",
                                "empty",
                                "fill_lava",
                                "scoop_powder_snow",
                                "scoop_fish")
                        .integer("x", "Cell X coordinate")
                        .integer("y", "Cell Y coordinate")
                        .integer("z", "Cell Z coordinate")
                        .required("action", "x", "y", "z")
                        .build(),
                InteractionTools::useBucket,
                true);
        registerTask(
                registry,
                "enter_room",
                "Enter the owner's enclosed room through a real wooden door, close only the door you opened behind "
                        + "you once the doorway is clear, and stay inside while the owner remains there. Threats "
                        + "outside the room are ignored; inside ones are defended. Leave when the owner leaves, on "
                        + "a new order, or when the door or route is gone.",
                SchemaBuilder.object().build(),
                (c, a) -> new EnterRoomTask(),
                true);
        registerTask(
                registry,
                "edit_sign",
                "Write up to four lines on the chosen side of a reachable, editable, unprotected sign; the opposite "
                        + "side and the sign's colour and glow are preserved. Waxed, unreachable and protected signs "
                        + "refuse without changing their text.",
                SchemaBuilder.object()
                        .integer("x", "Sign X coordinate")
                        .integer("y", "Sign Y coordinate")
                        .integer("z", "Sign Z coordinate")
                        .enumeration("side", "Which side to write on", "front", "back")
                        .array(
                                "lines",
                                "Up to four lines, each at most 15 characters",
                                com.google.gson.JsonParser.parseString("{\"type\":\"string\",\"maxLength\":15}")
                                        .getAsJsonObject(),
                                1,
                                4)
                        .required("x", "y", "z", "lines")
                        .build(),
                (c, a) -> {
                    java.util.List<String> lines = new java.util.ArrayList<>();
                    for (var element : a.getAsJsonArray("lines")) {
                        lines.add(element.getAsString());
                    }
                    String side = a.has("side") && !a.get("side").isJsonNull()
                            ? a.get("side").getAsString()
                            : "front";
                    return new EditSignTask(
                            new BlockPos(
                                    a.get("x").getAsInt(),
                                    a.get("y").getAsInt(),
                                    a.get("z").getAsInt()),
                            side,
                            lines);
                },
                true);
        registerTask(
                registry,
                "use_block",
                "Use a door, trapdoor, fence gate, lever or button at the given coordinates. "
                        + "With want, leave the block alone if it already matches. "
                        + "Set a repeater's delay (1 to 4) or a comparator's mode (compare or subtract) through the "
                        + "same hand click; the result names the achieved state and the signal it emits now. "
                        + "Buttons pulse briefly when pressed. "
                        + "For a powered button, off waits up to two seconds for its natural release.",
                SchemaBuilder.object()
                        .integer("x", "Block X coordinate")
                        .integer("y", "Block Y coordinate")
                        .integer("z", "Block Z coordinate")
                        .enumeration(
                                "want",
                                "Open or closed for doors, trapdoors and gates. On or off for levers and buttons.",
                                "open",
                                "closed",
                                "on",
                                "off")
                        .integer(
                                "delay",
                                "Repeater delay to set, from 1 to 4. The block is left alone when it already has it.",
                                1,
                                4)
                        .string("fuel", "Carried fuel item id to load into a furnace at x, y, z")
                        .enumeration(
                                "mode",
                                "Comparator mode to set: compare keeps the rear signal, subtract takes the side signal "
                                        + "off it.",
                                "compare",
                                "subtract")
                        .required("x", "y", "z")
                        .build(),
                InteractionTools::useBlock,
                true);
    }

    private static Task activateEndPortal(CompanionEntity companion, JsonObject a) {
        return new ActivateEndPortalTask(new BlockPos(
                a.get("x").getAsInt(), a.get("y").getAsInt(), a.get("z").getAsInt()));
    }

    private static Task configureBeacon(CompanionEntity companion, JsonObject a) {
        return new ConfigureBeaconTask(
                new BlockPos(
                        a.get("x").getAsInt(), a.get("y").getAsInt(), a.get("z").getAsInt()),
                a.get("effect").getAsString(),
                a.has("secondary") && !a.get("secondary").isJsonNull()
                        ? a.get("secondary").getAsString()
                        : null);
    }

    private static Task openVault(CompanionEntity companion, JsonObject a) {
        return new OpenVaultTask(new BlockPos(
                a.get("x").getAsInt(), a.get("y").getAsInt(), a.get("z").getAsInt()));
    }

    private static Task useBlock(CompanionEntity companion, JsonObject a) {
        String want =
                a.has("want") && !a.get("want").isJsonNull() ? a.get("want").getAsString() : null;
        int delay =
                a.has("delay") && !a.get("delay").isJsonNull() ? a.get("delay").getAsInt() : 0;
        ComparatorMode mode = null;
        if (a.has("mode") && !a.get("mode").isJsonNull()) {
            mode = switch (a.get("mode").getAsString()) {
                case "compare" -> ComparatorMode.COMPARE;
                case "subtract" -> ComparatorMode.SUBTRACT;
                default -> throw new IllegalArgumentException("mode must be compare or subtract");
            };
        }
        String fuel = a.has("fuel") && a.get("fuel").isJsonNull() == false
                ? a.get("fuel").getAsString().strip()
                : "";
        return new UseBlockTask(
                new BlockPos(
                        a.get("x").getAsInt(), a.get("y").getAsInt(), a.get("z").getAsInt()),
                want,
                delay,
                mode,
                fuel);
    }

    private static Task useBucket(CompanionEntity companion, JsonObject a) {
        int y = a.get("y").getAsInt();
        int minY = companion.level().getMinY();
        int maxY = companion.level().getMaxY();
        if (y < minY || y > maxY) {
            throw new IllegalArgumentException("y is outside the world (" + minY + ".." + maxY + ")");
        }
        String action = a.get("action").getAsString();
        BlockPos cell = new BlockPos(a.get("x").getAsInt(), y, a.get("z").getAsInt());
        return switch (action) {
            case "fill" -> new BucketTask(cell, BucketTask.Action.FILL);
            case "empty" -> new BucketTask(cell, BucketTask.Action.EMPTY);
            case "fill_lava" -> new BucketChoreTask(cell, BucketChoreTask.Action.FILL_LAVA);
            case "scoop_powder_snow" -> new BucketChoreTask(cell, BucketChoreTask.Action.SCOOP_POWDER_SNOW);
            case "scoop_fish" -> new BucketChoreTask(cell, BucketChoreTask.Action.SCOOP_FISH);
            default ->
                throw new IllegalArgumentException(
                        "action must be fill, empty, fill_lava, scoop_powder_snow or scoop_fish");
        };
    }

    private static Task interactEntity(CompanionEntity c, JsonObject a) {
        Entity target = named(c, a.get("target").getAsString());
        var item = a.has("item") ? parseItemMatcher(a.get("item").getAsString()) : null;
        if (target instanceof Piglin && item != null && item.test(new ItemStack(Items.GOLD_INGOT))) {
            throw new IllegalArgumentException(
                    "generic tools cannot initiate piglin barter; a dedicated explicit bounded barter order is required");
        }
        return new InteractEntityTask(target, item, c);
    }

    private static Entity named(CompanionEntity c, String name) {
        return EntityTargets.find(c, name).orElseThrow(() -> new IllegalArgumentException("I can't see any " + name));
    }

    private static ItemMatcher parseItemMatcher(String idOrTag) {
        return ItemMatcher.parse(idOrTag)
                .orElseThrow(() -> new IllegalArgumentException("unknown item or tag: " + idOrTag));
    }

    private static void registerTask(
            FeatureToolRegistry registry,
            String name,
            String description,
            JsonObject schema,
            TaskToolDefinition.Factory factory,
            boolean plannable) {
        registerTask(
                registry,
                name,
                description,
                schema,
                factory,
                plannable,
                TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS);
    }

    private static void registerTask(
            FeatureToolRegistry registry,
            String name,
            String description,
            JsonObject schema,
            TaskToolDefinition.Factory factory,
            boolean plannable,
            TaskToolDefinition.RestartPolicy policy) {
        // An interaction that toggles or consumes what it touches asks after an unreadable save instead of repeating.
        registry.registerTask(new TaskToolDefinition(
                        name,
                        description,
                        schema,
                        factory,
                        plannable,
                        TaskToolDefinition.QueueTraits.DEFAULT,
                        metadata(name))
                .withRestartPolicy(policy));
    }

    private static void registerInstant(FeatureToolRegistry registry, String name, String description, Action action) {
        registry.registerTool(
                new Tool<>() {
                    @Override
                    public String name() {
                        return name;
                    }

                    @Override
                    public String description() {
                        return description;
                    }

                    @Override
                    public JsonObject schema() {
                        return SchemaBuilder.object().build();
                    }

                    @Override
                    public ToolResult execute(CompanionEntity companion, JsonObject args) {
                        return action.run(companion, args);
                    }
                },
                metadata(name));
    }

    private static ToolMeta metadata(String name) {
        ToolGroup group = name.equals("use_block") ? ToolGroup.BUILDING : ToolGroup.INTERACTION;
        return new ToolMeta(name, group, false, "", List.of(), Cost.MEDIUM);
    }

    @FunctionalInterface
    private interface Action {
        ToolResult run(CompanionEntity companion, JsonObject args);
    }
}
