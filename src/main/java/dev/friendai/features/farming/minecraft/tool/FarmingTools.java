package dev.friendai.features.farming.minecraft.tool;

import com.google.gson.JsonObject;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.farming.FarmGoal;
import dev.friendai.features.farming.FarmPlan;
import dev.friendai.features.farming.FarmPlanner;
import dev.friendai.features.farming.minecraft.CropIndex;
import dev.friendai.features.farming.minecraft.Crops;
import dev.friendai.features.farming.minecraft.FarmSnapshotBuilder;
import dev.friendai.features.farming.minecraft.FarmWorkHint;
import dev.friendai.features.farming.minecraft.task.BonemealTask;
import dev.friendai.features.farming.minecraft.task.EstablishFarmTask;
import dev.friendai.features.farming.minecraft.task.FarmCheckpoints;
import dev.friendai.features.farming.minecraft.task.FarmSequenceTask;
import dev.friendai.features.farming.minecraft.task.FarmTask;
import dev.friendai.features.farming.minecraft.task.TendFarmTask;
import dev.friendai.features.places.minecraft.PlaceService;
import dev.friendai.foundation.places.Place;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import dev.friendai.task.TaskContext;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

/** Farming: one pass, farmer mode and bone meal. */
public final class FarmingTools implements FeatureToolContributor {
    private final PlaceService places;
    private final EstablishFarmTask.ObtainFactory farmObtainFactory;

    public FarmingTools() {
        this(PlaceService.unavailable(), EstablishFarmTask.ObtainFactory.unavailable());
    }

    public FarmingTools(PlaceService places) {
        this(places, EstablishFarmTask.ObtainFactory.unavailable());
    }

    public FarmingTools(PlaceService places, EstablishFarmTask.ObtainFactory farmObtainFactory) {
        this.places = java.util.Objects.requireNonNull(places);
        this.farmObtainFactory = java.util.Objects.requireNonNull(farmObtainFactory);
    }

    @Override
    public void register(FeatureToolRegistry registry) {
        registry.registerTask(new TaskToolDefinition(
                        "farm",
                        "Harvest ripe crops around the companion, a point or a remembered place, replant them and sow "
                                + "empty farmland. One pass covers the whole radius (up to 16 blocks, so a 9x9 field is one "
                                + "call); give the centre and radius instead of harvesting block by block. Seeds grow only on "
                                + "farmland: with till (on by default when a crop is named) it also hoes grass or dirt next to "
                                + "water first. Leave the centre out to farm around the companion. For a new farm from "
                                + "unprepared ground without seeds or a hoe, use establish_farm instead.",
                        SchemaBuilder.object()
                                .integer("radius", "Farm radius in blocks", 1, 16)
                                .integer("x", "Farm X coordinate")
                                .integer("y", "Farm Y coordinate")
                                .integer("z", "Farm Z coordinate")
                                .string(
                                        "place",
                                        "Remembered place to farm around; used only when x, y and z are absent")
                                .string(
                                        "crop",
                                        "Seed or crop to sow on empty farmland, like minecraft:wheat_seeds, "
                                                + "minecraft:carrot or wheat")
                                .array(
                                        "crops",
                                        "Several crops to sow over the same area, one pass each in order (up to 8)",
                                        cropItemSchema(),
                                        1,
                                        8)
                                .bool("till", "Also till soil next to water; defaults to true when a crop is named")
                                .bool(
                                        "bonemeal",
                                        "Use bone meal from the inventory on growing crops after the pass's other work")
                                .build(),
                        (c, a) -> {
                            Optional<Place> place = place(places, c, a);
                            ServerLevel level = (ServerLevel) c.level();
                            BlockPos center = center(c, a, place);
                            int radius = radius(a, place, 8);
                            boolean till = till(a);
                            boolean bonemeal = flag(a, "bonemeal");
                            boolean moving = place.isEmpty() && optionalPos(a).isEmpty();
                            if (a.has("crops") && !a.get("crops").isJsonNull()) {
                                List<FarmTask> passes = new java.util.ArrayList<>();
                                for (var entry : a.getAsJsonArray("crops")) {
                                    JsonObject one = a.deepCopy();
                                    one.remove("crops");
                                    one.addProperty("crop", entry.getAsString());
                                    FarmTask pass = new FarmTask(center, radius, crop(one, level), till, bonemeal);
                                    if (moving) pass.movingToNearestWork();
                                    passes.add(pass);
                                }
                                return new FarmSequenceTask(passes);
                            }
                            FarmTask task = new FarmTask(center, radius, crop(a, level), till, bonemeal);
                            // Explicit coordinates and remembered places bound the work. Only an unspecified centre may
                            // follow nearby work beyond its initial radius.
                            return moving ? task.movingToNearestWork() : task;
                        },
                        true,
                        TaskToolDefinition.QueueTraits.DEFAULT.building(),
                        metadata("farm"))
                // A pass re-reads every crop and replants what is missing, so a repeat cannot harvest twice.
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.REPEATABLE));
        registry.registerTask(new TaskToolDefinition(
                        "establish_farm",
                        "Create a new food farm from unprepared ground: obtain the named crop's seeds and a hoe if "
                                + "missing, find a viable irrigated plot, till it and plant real crops, then verify the plot. "
                                + "Use this when asked to start or make a farm rather than to work an existing one.",
                        SchemaBuilder.object()
                                .string("crop", "Crop or seed to establish, such as wheat or minecraft:wheat_seeds")
                                .integer("radius", "Plot radius in blocks", 1, 16)
                                .integer("x", "Plot centre X")
                                .integer("y", "Plot centre Y")
                                .integer("z", "Plot centre Z")
                                .required("crop")
                                .build(),
                        (c, a) -> {
                            ServerLevel level = (ServerLevel) c.level();
                            Optional<Place> place = place(places, c, a);
                            Item seed = crop(a, level);
                            if (seed == null) {
                                throw new IllegalArgumentException("crop is required for establishing a farm");
                            }
                            boolean search = place.isEmpty() && optionalPos(a).isEmpty();
                            return new EstablishFarmTask(
                                    center(c, a, place), radius(a, place, 8), seed, search, farmObtainFactory);
                        },
                        true,
                        TaskToolDefinition.QueueTraits.DEFAULT.building(),
                        metadata("establish_farm"))
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.REPEATABLE));
        registry.registerTool(
                new Tool<>() {
                    @Override
                    public String name() {
                        return "plan_farm";
                    }

                    @Override
                    public String description() {
                        return "Show what a farm pass would do here (harvest, replant, sow, till, bone meal, missing seeds) without doing it.";
                    }

                    @Override
                    public JsonObject schema() {
                        return SchemaBuilder.object()
                                .integer("radius", "Farm radius in blocks", 1, 16)
                                .integer("x", "Farm X coordinate")
                                .integer("y", "Farm Y coordinate")
                                .integer("z", "Farm Z coordinate")
                                .string(
                                        "crop",
                                        "Seed or crop to sow on empty farmland, like minecraft:wheat_seeds, "
                                                + "minecraft:carrot or wheat")
                                .bool(
                                        "till",
                                        "Also plan tilling soil next to water; defaults to true when a crop is named")
                                .bool("bonemeal", "Also plan bone meal on growing crops")
                                .build();
                    }

                    @Override
                    public ToolResult execute(CompanionEntity c, JsonObject a) {
                        return planFarm(c, a);
                    }
                },
                metadata("plan_farm"));
        registry.registerTask(new TaskToolDefinition(
                        "tend_farm",
                        "Stay at a farm, or at a remembered place, and keep it: harvest and replant every minute and put "
                                + "the harvest into a nearby chest, until told otherwise.",
                        SchemaBuilder.object()
                                .integer("radius", "Farm radius in blocks", 1, 16)
                                .integer("x", "Farm X coordinate")
                                .integer("y", "Farm Y coordinate")
                                .integer("z", "Farm Z coordinate")
                                .string("place", "Remembered place to tend; used only when x, y and z are absent")
                                .build(),
                        (c, a) -> {
                            Optional<Place> place = place(places, c, a);
                            return new TendFarmTask(center(c, a, place), radius(a, place, 8));
                        },
                        false,
                        TaskToolDefinition.QueueTraits.DEFAULT,
                        metadata("tend_farm"))
                .withCheckpoint("tend_farm", FarmCheckpoints::tendFarm)
                // A pass re-examines each crop before acting, so the same farm may be tended again from scratch.
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.REPEATABLE));
        registry.registerTask(new TaskToolDefinition(
                        "use_bonemeal",
                        "Use bone meal from the inventory on growing crops at a point or around the companion.",
                        SchemaBuilder.object()
                                .integer("x", "Crop X coordinate")
                                .integer("y", "Crop Y coordinate")
                                .integer("z", "Crop Z coordinate")
                                .integer("radius", "Search radius in blocks", 1, 8)
                                .integer("count", "How many bone meal to use", 1, 64)
                                .build(),
                        FarmingTools::bonemeal,
                        true,
                        TaskToolDefinition.QueueTraits.DEFAULT,
                        metadata("use_bonemeal"))
                // Each sprinkle consumes a bone meal before the attempt records it.
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS));
    }

    private static BlockPos center(CompanionEntity c, JsonObject args) {
        return optionalPos(args).orElse(c.blockPosition());
    }

    /** The place a farm call names, or empty; a place is ignored when x, y and z are given. */
    private static Optional<Place> place(PlaceService places, CompanionEntity c, JsonObject args) {
        if (optionalPos(args).isPresent()
                || !args.has("place")
                || args.get("place").isJsonNull()) {
            return Optional.empty();
        }
        String name = args.get("place").getAsString();
        if (name.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(places.requireReachable(c, name, "farming"));
    }

    /** The centre of a pass: explicit coordinates, then a named place's anchor, then the companion. */
    private static BlockPos center(CompanionEntity c, JsonObject args, Optional<Place> place) {
        if (place.isPresent()) {
            var anchor = place.get().anchor();
            return new BlockPos(anchor.x(), anchor.y(), anchor.z());
        }
        return center(c, args);
    }

    /** A pass covers the named place's own radius, capped at the schema's largest farm. */
    private static int radius(JsonObject args, Optional<Place> place, int fallback) {
        if (args.has("radius") && !args.get("radius").isJsonNull()) {
            return args.get("radius").getAsInt();
        }
        return place.map(p -> Math.min(p.radius(), 16)).orElse(fallback);
    }

    private static int radius(JsonObject args, int fallback) {
        return args.has("radius") && !args.get("radius").isJsonNull()
                ? args.get("radius").getAsInt()
                : fallback;
    }

    /**
     * Whether a pass tills soil next to water. Seeds only grow on farmland, so a pass that names a crop tills unless
     * told not to: "plant wheat" with a hoe on grass beside water used to answer "nothing to do".
     */
    private static boolean till(JsonObject args) {
        if (args.has("till") && !args.get("till").isJsonNull())
            return args.get("till").getAsBoolean();
        return (args.has("crop") && !args.get("crop").isJsonNull())
                || (args.has("crops") && !args.get("crops").isJsonNull());
    }

    private static boolean flag(JsonObject args, String name) {
        return args.has(name) && !args.get(name).isJsonNull() && args.get(name).getAsBoolean();
    }

    /** The plan a pass would follow, without touching the world. */
    private static ToolResult planFarm(CompanionEntity c, JsonObject args) {
        TaskContext context = new TaskContext(c, (ServerLevel) c.level());
        Item crop = crop(args, context.level());
        int radius = Math.max(1, Math.min(16, radius(args, 8)));
        BlockPos centre = center(c, args);
        FarmPlan plan = FarmPlanner.plan(
                FarmSnapshotBuilder.build(context, centre, radius, Set.of()),
                new FarmGoal(
                        crop == null
                                ? null
                                : BuiltInRegistries.ITEM.getKey(crop).toString(),
                        till(args),
                        flag(args, "bonemeal"),
                        0,
                        FarmGoal.DEFAULT_MAX_STEPS),
                CropIndex.of(context.level()));
        String described = plan.describe();
        // A preview that finds nothing names the nearest work, as the pass itself does, so "nothing to do" around a
        // guessed radius does not read as "there is no soil here".
        if (described.equals("nothing to do")) described += FarmWorkHint.nearest(context, centre, radius, till(args));
        return ToolResult.ok(described);
    }

    private static JsonObject cropItemSchema() {
        JsonObject item = new JsonObject();
        item.addProperty("type", "string");
        item.addProperty("description", "Seed or crop like minecraft:wheat_seeds or wheat");
        return item;
    }

    private static @Nullable Item crop(JsonObject args, ServerLevel level) {
        if (!args.has("crop") || args.get("crop").isJsonNull()) {
            return null;
        }
        String text = args.get("crop").getAsString().strip();
        return Crops.resolveSeed(text, level)
                .orElseThrow(() -> new IllegalArgumentException(
                        text + " is not something I can plant; give a seed item id such as minecraft:wheat_seeds"));
    }

    private static BonemealTask bonemeal(CompanionEntity c, JsonObject args) {
        Optional<BlockPos> target = optionalPos(args);
        int radius = radius(args, 4);
        int count = args.has("count") && !args.get("count").isJsonNull()
                ? args.get("count").getAsInt()
                : Math.max(1, Math.min(64, c.inventory().countItem(Items.BONE_MEAL)));
        return new BonemealTask(target.orElse(null), radius, count);
    }

    private static Item item(String text) {
        Identifier id = Identifier.tryParse(text);
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
            throw new IllegalArgumentException("unknown item: " + text);
        }
        return BuiltInRegistries.ITEM.getValue(id);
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

    private static ToolMeta metadata(String name) {
        return new ToolMeta(name, ToolGroup.FARMING, false, "", List.of(), Cost.HIGH);
    }
}
