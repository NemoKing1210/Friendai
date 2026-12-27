package dev.friendai.features.crafting.minecraft.tool;

import com.google.gson.JsonObject;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.crafting.CraftPlan;
import dev.friendai.features.crafting.CraftPlanner;
import dev.friendai.features.crafting.CraftText;
import dev.friendai.features.crafting.Recipe;
import dev.friendai.features.crafting.Station;
import dev.friendai.features.crafting.StationPolicy;
import dev.friendai.features.crafting.minecraft.RecipeIndex;
import dev.friendai.features.crafting.minecraft.Stations;
import dev.friendai.features.crafting.minecraft.task.CraftTask;
import dev.friendai.features.crafting.minecraft.task.LoomPatternTask;
import dev.friendai.features.crafting.minecraft.task.MapOperationTask;
import dev.friendai.features.inventory.minecraft.tool.ItemSelectors;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;

/** Crafting: starting a craft and explaining a recipe before the companion commits to one. */
public final class CraftingTools implements FeatureToolContributor {
    /** How many alternative recipes {@code get_recipe} lists before summarising the rest. */
    private static final int RECIPES_SHOWN = 4;

    public CraftingTools() {}

    @Override
    public void register(FeatureToolRegistry registry) {
        registry.registerTask(new TaskToolDefinition(
                        "craft_item",
                        "Craft an item from the companion's inventory, crafting intermediate items (planks, sticks, a crafting table) as needed. Uses a nearby crafting table, stonecutter or smithing table, or places its own. The optional station argument is only the policy for a station it places itself (keep or take), never a station type; omit it to use the default. Call get_recipe first for anything complex. Example: {\"item\":\"minecraft:stone_pickaxe\",\"count\":1}.",
                        SchemaBuilder.object()
                                .string("item", "Item id like minecraft:stick or a #tag like #minecraft:planks")
                                .array(
                                        "alternatives",
                                        "Optional alternative item ids or #tags to choose from; carried stock wins",
                                        ItemSelectors.alternativeItemsSchema(),
                                        1,
                                        8)
                                .integer(
                                        "count",
                                        "How many to craft, up to 1024; ones already carried do not count",
                                        1,
                                        1024)
                                .string(
                                        "trim_template",
                                        "Optional smithing armor trim template item id; needs trim_material and an armor item")
                                .string(
                                        "trim_material",
                                        "Optional smithing trim material item id, like minecraft:iron_ingot; needs trim_template")
                                .enumeration(
                                        "station",
                                        "What to do with a station the companion places itself",
                                        "keep",
                                        "take")
                                .required("item", "count")
                                .build(),
                        (c, a) -> {
                            String item = ItemSelectors.resolve(c, a, "item", "alternatives");
                            int count = a.get("count").getAsInt();
                            String trimTemplate = a.has("trim_template")
                                            && !a.get("trim_template").isJsonNull()
                                    ? a.get("trim_template").getAsString()
                                    : "";
                            String trimMaterial = a.has("trim_material")
                                            && !a.get("trim_material").isJsonNull()
                                    ? a.get("trim_material").getAsString()
                                    : "";
                            if (trimTemplate.isBlank() != trimMaterial.isBlank()) {
                                throw new IllegalArgumentException(
                                        "give both trim_template and trim_material, or neither");
                            }
                            return new CraftTask(item, count, policy(a), trimTemplate, trimMaterial);
                        },
                        true,
                        TaskToolDefinition.QueueTraits.DEFAULT,
                        metadata("craft_item"))
                // Ingredients may already be consumed before the save, so a reload asks the owner.
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS));
        registry.registerTask(new TaskToolDefinition(
                        "apply_banner_pattern",
                        "Take a carried banner and dye to a reachable loom and apply one requested banner pattern in a chosen dye colour; existing banner layers are preserved and a required banner pattern item is carried and returned. A missing pattern item or inaccessible loom refuses without consuming anything.",
                        SchemaBuilder.object()
                                .string(
                                        "pattern",
                                        "Banner pattern name or id, like creeper, skull, stripes or minecraft:flower")
                                .string("dye", "Dye colour name or dye item id, like red or minecraft:blue_dye")
                                .string("color", "Alias for dye: colour name or dye item id")
                                .string("banner", "Optional carried banner item id or tag to pattern")
                                .integer("x", "Loom X coordinate; omit to find a nearby loom")
                                .integer("y", "Loom Y coordinate")
                                .integer("z", "Loom Z coordinate")
                                .required("pattern")
                                .build(),
                        (c, a) -> {
                            String pattern = a.get("pattern").getAsString();
                            String dye = a.has("dye") && !a.get("dye").isJsonNull()
                                    ? a.get("dye").getAsString()
                                    : a.has("color") && !a.get("color").isJsonNull()
                                            ? a.get("color").getAsString()
                                            : "";
                            if (dye.isBlank()) throw new IllegalArgumentException("give dye or color");
                            dev.friendai.task.inventory.ItemMatcher banner =
                                    a.has("banner") && !a.get("banner").isJsonNull()
                                            ? dev.friendai.task.inventory.ItemMatcher.parse(
                                                            a.get("banner").getAsString())
                                                    .orElseThrow(() -> new IllegalArgumentException("unknown banner: "
                                                            + a.get("banner").getAsString()))
                                            : null;
                            net.minecraft.core.BlockPos pos = a.has("x")
                                            && a.has("y")
                                            && a.has("z")
                                            && !a.get("x").isJsonNull()
                                    ? new net.minecraft.core.BlockPos(
                                            a.get("x").getAsInt(),
                                            a.get("y").getAsInt(),
                                            a.get("z").getAsInt())
                                    : null;
                            return new LoomPatternTask(pattern, dye, banner, pos);
                        },
                        true,
                        TaskToolDefinition.QueueTraits.DEFAULT,
                        metadata("apply_banner_pattern"))
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS));
        registry.registerTask(new TaskToolDefinition(
                        "map_operation",
                        "Take a selected carried filled map to a reachable cartography table and copy it (needs an empty map), expand its coverage (needs paper; refuses locked or maximum-scale maps), or lock it against further updates (needs a glass pane). The operation is verified from the resulting map data and invalid operations preserve the inputs.",
                        SchemaBuilder.object()
                                .enumeration("operation", "Map operation to perform", "copy", "expand", "lock")
                                .string("map", "Optional carried map item id or tag to select")
                                .integer("map_id", "Optional numeric map id to select among carried maps")
                                .integer("x", "Cartography table X coordinate; omit to find a nearby table")
                                .integer("y", "Cartography table Y coordinate")
                                .integer("z", "Cartography table Z coordinate")
                                .required("operation")
                                .build(),
                        (c, a) -> {
                            String op = a.get("operation").getAsString();
                            dev.friendai.task.inventory.ItemMatcher map =
                                    a.has("map") && !a.get("map").isJsonNull()
                                            ? dev.friendai.task.inventory.ItemMatcher.parse(
                                                            a.get("map").getAsString())
                                                    .orElseThrow(() -> new IllegalArgumentException("unknown map item: "
                                                            + a.get("map").getAsString()))
                                            : null;
                            Integer mapId = a.has("map_id") && !a.get("map_id").isJsonNull()
                                    ? a.get("map_id").getAsInt()
                                    : null;
                            net.minecraft.core.BlockPos pos = a.has("x")
                                            && a.has("y")
                                            && a.has("z")
                                            && !a.get("x").isJsonNull()
                                    ? new net.minecraft.core.BlockPos(
                                            a.get("x").getAsInt(),
                                            a.get("y").getAsInt(),
                                            a.get("z").getAsInt())
                                    : null;
                            return new MapOperationTask(op, map, mapId, pos);
                        },
                        true,
                        TaskToolDefinition.QueueTraits.DEFAULT,
                        metadata("map_operation"))
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS));
        registry.registerTool(
                new Tool<>() {
                    @Override
                    public String name() {
                        return "get_recipe";
                    }

                    @Override
                    public String description() {
                        return "Show how an item is crafted, which station it needs, and whether the companion can craft it now from its inventory.";
                    }

                    @Override
                    public JsonObject schema() {
                        return SchemaBuilder.object()
                                .string("item", "Item id like minecraft:stick; tags are not accepted")
                                .integer("count", "How many to plan for", 1, 64)
                                .required("item")
                                .build();
                    }

                    @Override
                    public ToolResult execute(CompanionEntity c, JsonObject a) {
                        String item = itemId(a.get("item").getAsString());
                        int count = a.has("count") && !a.get("count").isJsonNull()
                                ? a.get("count").getAsInt()
                                : 1;
                        return ToolResult.ok(recipeText(c, item, count));
                    }
                },
                metadata("get_recipe"));
    }

    private static ToolMeta metadata(String name) {
        return new ToolMeta(name, ToolGroup.CRAFTING, false, "", List.of(), Cost.MEDIUM);
    }

    private static StationPolicy policy(JsonObject args) {
        if (!args.has("station") || args.get("station").isJsonNull()) {
            return StationPolicy.AUTO;
        }
        return switch (args.get("station").getAsString()) {
            case "keep" -> StationPolicy.KEEP;
            case "take" -> StationPolicy.TAKE;
            default ->
                throw new IllegalArgumentException(
                        "station must be keep or take: " + args.get("station").getAsString());
        };
    }

    private static String recipeText(CompanionEntity companion, String item, int count) {
        ServerLevel level = (ServerLevel) companion.level();
        RecipeIndex index = RecipeIndex.of(level);
        List<Recipe> recipes = index.producing(item);
        if (recipes.isEmpty()) {
            return item + " has no crafting, stonecutter or smithing recipe (it has to be found, mined or smelted)";
        }
        StringBuilder text = new StringBuilder();
        Set<Station> shownCooking = EnumSet.noneOf(Station.class);
        int shown = 0;
        int cursor = 0;
        while (cursor < recipes.size() && shown < RECIPES_SHOWN) {
            Recipe recipe = recipes.get(cursor++);
            if (recipe.station().isCooking() && !shownCooking.add(recipe.station())) {
                continue;
            }
            if (shown > 0) {
                text.append('\n');
            }
            text.append(CraftText.recipeText(recipe));
            shown++;
        }
        if (recipes.size() > cursor) {
            text.append('\n').append("+ ").append(recipes.size() - cursor).append(" more recipes");
        }
        Map<String, Integer> items = inventoryMap(companion);
        CraftPlan plan = CraftPlanner.planNew(item, count, items, index, Stations.available(level, companion));
        text.append('\n').append(CraftText.planText(plan, item, count));
        int carried = items.getOrDefault(item, 0);
        if (carried > 0) {
            text.append('\n')
                    .append("already carries ")
                    .append(carried)
                    .append(" × ")
                    .append(item);
        }
        return text.toString();
    }

    private static String itemId(String text) {
        Identifier id = Identifier.tryParse(text.strip());
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
            throw new IllegalArgumentException("unknown item: " + text);
        }
        return id.toString();
    }

    private static Map<String, Integer> inventoryMap(CompanionEntity companion) {
        Map<String, Integer> items = new LinkedHashMap<>();
        SimpleContainer inventory = companion.inventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            account(items, inventory.getItem(slot));
        }
        account(items, companion.getMainHandItem());
        return items;
    }

    private static void account(Map<String, Integer> items, ItemStack stack) {
        if (!stack.isEmpty()) {
            items.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), Integer::sum);
        }
    }
}
