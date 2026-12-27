package dev.friendai.features.interaction.minecraft.tool;

import com.google.gson.JsonObject;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.features.combat.minecraft.task.HandleSpawnerTask;
import dev.friendai.features.construction.RedstoneMechanism;
import dev.friendai.features.interaction.minecraft.task.BrushBlockTask;
import dev.friendai.features.interaction.minecraft.task.CauldronTask;
import dev.friendai.features.interaction.minecraft.task.CollectEggsTask;
import dev.friendai.features.interaction.minecraft.task.ComposterTask;
import dev.friendai.features.interaction.minecraft.task.EmptyDecoratedPotTask;
import dev.friendai.features.interaction.minecraft.task.FillBottleTask;
import dev.friendai.features.interaction.minecraft.task.PlaceEndCrystalTask;
import dev.friendai.features.interaction.minecraft.task.ReplantSaplingTask;
import dev.friendai.features.interaction.minecraft.task.StripLogTask;
import dev.friendai.features.survival.minecraft.task.ChargeRespawnAnchorTask;
import dev.friendai.features.trading.minecraft.task.CureVillagerTask;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import org.jetbrains.annotations.Nullable;

/** Small ordinary world chores: sapling replant, composter feeding, egg collection and own-log stripping. */
public final class ChoreTools implements FeatureToolContributor {
    @Override
    public void register(FeatureToolRegistry registry) {
        registry.registerTask(task(
                "replant_sapling",
                "Plant a carried sapling matching the named or carried wood on a dirt or grass block at x, y, z. "
                        + "Refuses protected spots, build sites, wrong surfaces and missing saplings; a giant "
                        + "sapling needs four matching saplings and a clear 2x2 patch.",
                SchemaBuilder.object()
                        .integer("x", "Soil block X coordinate")
                        .integer("y", "Soil block Y coordinate")
                        .integer("z", "Soil block Z coordinate")
                        .string("wood", "Optional wood id such as oak_log or dark_oak_log")
                        .required("x", "y", "z")
                        .build(),
                (c, a) -> new ReplantSaplingTask(
                        pos(a), a.has("wood") ? a.get("wood").getAsString() : null)));
        registry.registerTask(task(
                "feed_composter",
                "Feed carried compostable plant items into a composter at x, y, z or nearby, wait for it to mature, "
                        + "then extract and collect the bone meal. Leaves the composter as an ordinary block.",
                SchemaBuilder.object()
                        .integer("x", "Composter X coordinate")
                        .integer("y", "Composter Y coordinate")
                        .integer("z", "Composter Z coordinate")
                        .integer("count", "Maximum items to feed", 1, 256)
                        .build(),
                (c, a) -> new ComposterTask(
                        optionalPos(a), a.has("count") ? a.get("count").getAsInt() : 32)));
        registry.registerTask(task(
                "use_cauldron",
                "Use one carried item on a cauldron at x, y, z or the nearest one nearby through the real vanilla"
                        + " interaction: fill an empty cauldron with a bucket, fill glass bottles from water, wash"
                        + " banners or leather, or apply dye. Refuses protected cauldrons and missing items cleanly.",
                SchemaBuilder.object()
                        .integer("x", "Cauldron X coordinate")
                        .integer("y", "Cauldron Y coordinate")
                        .integer("z", "Cauldron Z coordinate")
                        .string(
                                "item",
                                "Item id to use on the cauldron, like minecraft:water_bucket or"
                                        + " minecraft:glass_bottle")
                        .required("item")
                        .build(),
                (c, a) -> new CauldronTask(optionalPos(a), a.get("item").getAsString())));
        registry.registerTask(task(
                "charge_respawn_anchor",
                "Charge a respawn anchor at x, y, z or the nearest one nearby with one carried glowstone through the"
                        + " real block interaction. In the Nether the anchor also becomes the companion respawn"
                        + " checkpoint; a full anchor or missing glowstone fails cleanly.",
                SchemaBuilder.object()
                        .integer("x", "Respawn anchor X coordinate")
                        .integer("y", "Respawn anchor Y coordinate")
                        .integer("z", "Respawn anchor Z coordinate")
                        .build(),
                (c, a) -> new ChargeRespawnAnchorTask(optionalPos(a))));
        registry.registerTask(task(
                "place_end_crystal",
                "Place a carried End crystal on an obsidian or bedrock support at x, y, z through the real item"
                        + " interaction. On the End exit portal four crystals let vanilla respawn the dragon; a refusal"
                        + " returns the crystal.",
                SchemaBuilder.object()
                        .integer("x", "Support block X coordinate")
                        .integer("y", "Support block Y coordinate")
                        .integer("z", "Support block Z coordinate")
                        .required("x", "y", "z")
                        .build(),
                (c, a) -> new PlaceEndCrystalTask(pos(a))));
        registry.registerTask(task(
                "cure_villager",
                "Cure the nearest zombie villager within 12 blocks: throw a carried splash potion of weakness at it,"
                        + " then feed it a carried golden apple through the real interaction. Finishes when the"
                        + " villager starts converting; missing potion or apple is refused cleanly.",
                SchemaBuilder.object().build(),
                (c, a) -> new CureVillagerTask()));
        registry.registerTask(task(
                "brush_block",
                "Brush a suspicious sand or gravel block at x, y, z or the nearest one nearby with a carried brush,"
                        + " advancing the real vanilla brushing state every ten ticks and collecting the drops.",
                SchemaBuilder.object()
                        .integer("x", "Suspicious block X coordinate")
                        .integer("y", "Suspicious block Y coordinate")
                        .integer("z", "Suspicious block Z coordinate")
                        .build(),
                (c, a) -> new BrushBlockTask(optionalPos(a))));
        registry.registerTask(task(
                "empty_decorated_pot",
                "Empty a decorated pot at x, y, z or the nearest one nearby the way a player does: walk to it, check"
                        + " protection and reach, break it through the ordinary break path and collect the pot and"
                        + " any stored item.",
                SchemaBuilder.object()
                        .integer("x", "Decorated pot X coordinate")
                        .integer("y", "Decorated pot Y coordinate")
                        .integer("z", "Decorated pot Z coordinate")
                        .build(),
                (c, a) -> new EmptyDecoratedPotTask(optionalPos(a))));
        registry.registerTask(task(
                "fill_bottle",
                "Fill one carried glass bottle from the water source at x, y, z through the vanilla bottle use.",
                SchemaBuilder.object()
                        .integer("x", "Water source X coordinate")
                        .integer("y", "Water source Y coordinate")
                        .integer("z", "Water source Z coordinate")
                        .required("x", "y", "z")
                        .build(),
                (c, a) -> new FillBottleTask(pos(a))));
        registry.registerTask(task(
                "handle_spawner",
                "Handle an ordinary monster spawner at x, y, z or the nearest one within 16 blocks. Action disable breaks"
                        + " it through the normal mining path (pickaxe, reach, protection and drops); action light places"
                        + " up to 8 carried torches on dark floor cells around its spawn volume and reports that vanilla"
                        + " light does not disable the spawner.",
                SchemaBuilder.object()
                        .enumeration("action", "What to do with the spawner", "disable", "light")
                        .integer("x", "Spawner X coordinate")
                        .integer("y", "Spawner Y coordinate")
                        .integer("z", "Spawner Z coordinate")
                        .required("action")
                        .build(),
                (c, a) -> new HandleSpawnerTask(
                        "light".equals(a.get("action").getAsString())
                                ? HandleSpawnerTask.Mode.LIGHT
                                : HandleSpawnerTask.Mode.DISABLE,
                        optionalPos(a))));
        registry.registerTask(task(
                "redstone_mechanism",
                "Build and operate one simple redstone mechanism at x, y, z with carried materials through vanilla placement: piston pushes a block when a lever is switched, dispenser fires a carried item when a lever is switched, hopper moves a carried item into a chest below, or sorter builds and self-tests a single-item sorting module that sends the named stackable item to one chest and other items to an overflow chest. Sorter needs item set to the sorted item id. Refuses blocked, unsupported, protected or under-supplied sites clearly.",
                SchemaBuilder.object()
                        .enumeration("kind", "Which mechanism to build", "piston", "dispenser", "hopper", "sorter")
                        .string("item", "Stackable item id to sort when kind is sorter, like minecraft:cobblestone")
                        .integer("x", "Mechanism X coordinate")
                        .integer("y", "Mechanism Y coordinate")
                        .integer("z", "Mechanism Z coordinate")
                        .enumeration(
                                "facing",
                                "Horizontal facing for piston/dispenser or sorter chain direction",
                                "north",
                                "south",
                                "east",
                                "west")
                        .required("kind", "x", "y", "z")
                        .build(),
                (c, a) -> {
                    RedstoneMechanism.Kind kind = RedstoneMechanism.Kind.parse(
                                    a.get("kind").getAsString())
                            .orElseThrow(() -> new IllegalArgumentException("unknown mechanism kind"));
                    return new dev.friendai.features.construction.minecraft.task.RedstoneMechanismTask(
                            kind,
                            new BlockPos(
                                    a.get("x").getAsInt(),
                                    a.get("y").getAsInt(),
                                    a.get("z").getAsInt()),
                            facing(a),
                            sortedItem(kind, a));
                }));
        registry.registerTask(task(
                "collect_eggs",
                "Collect real laid egg item entities around the companion, bounded by free inventory room.",
                SchemaBuilder.object()
                        .integer("radius", "Search radius in blocks", 1, 32)
                        .build(),
                (c, a) -> new CollectEggsTask(a.has("radius") ? a.get("radius").getAsInt() : 8)));
        registry.registerTask(task(
                "strip_log",
                "Place one of your own carried logs on a safe free spot (or at x, y, z), strip it with a carried axe "
                        + "through the vanilla transformation, then break and pick up the stripped log.",
                SchemaBuilder.object()
                        .integer("x", "Placement cell X coordinate")
                        .integer("y", "Placement cell Y coordinate")
                        .integer("z", "Placement cell Z coordinate")
                        .build(),
                (c, a) -> new StripLogTask(optionalPos(a))));
    }

    private static TaskToolDefinition task(
            String name, String description, JsonObject schema, TaskToolDefinition.Factory factory) {
        return new TaskToolDefinition(
                        name,
                        description,
                        schema,
                        factory,
                        true,
                        TaskToolDefinition.QueueTraits.DEFAULT,
                        new ToolMeta(name, ToolGroup.INTERACTION, false, "", List.of(), Cost.MEDIUM))
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS);
    }

    private static @Nullable Item sortedItem(RedstoneMechanism.Kind kind, JsonObject a) {
        if (kind != RedstoneMechanism.Kind.SORTER) {
            return null;
        }
        if (!a.has("item") || a.get("item").isJsonNull()) {
            throw new IllegalArgumentException("a sorter needs item set to a stackable item id");
        }
        String text = a.get("item").getAsString();
        Identifier id = Identifier.tryParse(text);
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
            throw new IllegalArgumentException("unknown item: " + text);
        }
        Item item = BuiltInRegistries.ITEM.getValue(id);
        if (new net.minecraft.world.item.ItemStack(item).getMaxStackSize() < 2) {
            throw new IllegalArgumentException(id + " cannot be sorted because it is not stackable");
        }
        return item;
    }

    private static BlockPos pos(JsonObject a) {
        return new BlockPos(
                a.get("x").getAsInt(), a.get("y").getAsInt(), a.get("z").getAsInt());
    }

    private static @Nullable BlockPos optionalPos(JsonObject a) {
        boolean hasX = a.has("x") && !a.get("x").isJsonNull();
        boolean hasY = a.has("y") && !a.get("y").isJsonNull();
        boolean hasZ = a.has("z") && !a.get("z").isJsonNull();
        if (!hasX && !hasY && !hasZ) {
            return null;
        }
        if (!hasX || !hasY || !hasZ) {
            throw new IllegalArgumentException("give x, y and z together");
        }
        return pos(a);
    }

    private static net.minecraft.core.Direction facing(JsonObject args) {
        String raw = args.has("facing") && !args.get("facing").isJsonNull()
                ? args.get("facing").getAsString().strip().toLowerCase()
                : "east";
        return switch (raw) {
            case "north" -> net.minecraft.core.Direction.NORTH;
            case "south" -> net.minecraft.core.Direction.SOUTH;
            case "west" -> net.minecraft.core.Direction.WEST;
            case "east" -> net.minecraft.core.Direction.EAST;
            default -> throw new IllegalArgumentException("facing must be north, south, east or west");
        };
    }
}
