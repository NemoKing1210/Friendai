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
import dev.friendai.features.interaction.minecraft.task.BucketTask;
import dev.friendai.features.interaction.minecraft.task.InteractEntityTask;
import dev.friendai.features.interaction.minecraft.task.ConfigureBeaconTask;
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
                "Configure a built beacon at the given coordinates with a primary effect (speed, haste, resistance, jump_boost, strength, regeneration), paying one carried payment item.",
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
                "Fill an empty bucket from one water source, or pour a carried water bucket into one prepared "
                        + "field cell. Fill takes the source at the given cell. Empty needs a hole with a solid floor "
                        + "and solid, dry sides so the water cannot flood the field. "
                        + "The result names the exact item exchange.",
                SchemaBuilder.object()
                        .enumeration(
                                "action",
                                "fill takes a source into an empty bucket; empty pours a carried water bucket.",
                                "fill",
                                "empty")
                        .integer("x", "Cell X coordinate")
                        .integer("y", "Cell Y coordinate")
                        .integer("z", "Cell Z coordinate")
                        .required("action", "x", "y", "z")
                        .build(),
                InteractionTools::useBucket,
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
                new BlockPos(a.get("x").getAsInt(), a.get("y").getAsInt(), a.get("z").getAsInt()),
                a.get("effect").getAsString());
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
        return new UseBlockTask(
                new BlockPos(
                        a.get("x").getAsInt(), a.get("y").getAsInt(), a.get("z").getAsInt()),
                want,
                delay,
                mode);
    }

    private static Task useBucket(CompanionEntity companion, JsonObject a) {
        int y = a.get("y").getAsInt();
        int minY = companion.level().getMinY();
        int maxY = companion.level().getMaxY();
        if (y < minY || y > maxY) {
            throw new IllegalArgumentException("y is outside the world (" + minY + ".." + maxY + ")");
        }
        BucketTask.Action action = switch (a.get("action").getAsString()) {
            case "fill" -> BucketTask.Action.FILL;
            case "empty" -> BucketTask.Action.EMPTY;
            default -> throw new IllegalArgumentException("action must be fill or empty");
        };
        return new BucketTask(new BlockPos(a.get("x").getAsInt(), y, a.get("z").getAsInt()), action);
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
