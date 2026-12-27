package dev.friendai.server.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.autonomy.AutonomyBounds;
import dev.friendai.agent.autonomy.NeedKind;
import dev.friendai.agent.autonomy.ReflexStep;
import dev.friendai.agent.autonomy.Shift;
import dev.friendai.agent.autonomy.SpendingFloors;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.acquisition.ObtainPlan;
import dev.friendai.features.acquisition.ObtainPlanner;
import dev.friendai.features.acquisition.ObtainStep;
import dev.friendai.features.acquisition.Source;
import dev.friendai.features.acquisition.WorkAllowance;
import dev.friendai.features.acquisition.WorldFacts;
import dev.friendai.features.acquisition.minecraft.search.DropIndex;
import dev.friendai.features.acquisition.minecraft.search.WorldScan;
import dev.friendai.features.acquisition.minecraft.task.SearchResourceTask;
import dev.friendai.features.crafting.Recipe;
import dev.friendai.features.crafting.RecipeBook;
import dev.friendai.features.crafting.Station;
import dev.friendai.features.crafting.minecraft.RecipeIndex;
import dev.friendai.features.crafting.minecraft.Stations;
import dev.friendai.features.knowledge.search.ExpeditionKitPolicy;
import dev.friendai.features.survival.minecraft.task.GetFoodTask;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.task.TaskContext;
import dev.friendai.world.food.Food;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * Admission gate for a free-time plan before its shift starts. It keeps exploratory gathering on for autonomous
 * obtain steps (the planner sometimes writes {@code explore:false}, which turns every unseen resource into a
 * tick-one missing item), and it runs one bounded feasibility pass for the first obtain step so an impossible
 * activity is refused with a concrete reason instead of failing on its first active tick.
 */
final class FreeTimePlanGate {
    /** The bounded neighbourhood one feasibility pass reads; the same radius the session-level scan uses. */
    static final int FEASIBILITY_RADIUS = 24;

    private static final java.util.Set<String> OBTAIN_TOOLS = java.util.Set.of("obtain_item", "obtain_items");

    private static final String NIGHT_SEARCH_REASON =
            "it is night and there is no shelter: shelter or wait for daylight before searching";

    /** Whether a plan tree carries any explicit scout/search step, including inside nested branches. */
    static boolean hasSearchAction(JsonArray nodes) {
        List<JsonObject> actions = new ArrayList<>();
        collectActions(nodes, actions);
        return actions.stream().anyMatch(FreeTimePlanGate::isSearchNode);
    }

    private static boolean isSearchNode(JsonObject node) {
        String tool = toolOf(node);
        return tool != null && SCOUT_TOOLS.contains(tool);
    }

    /** Whether a planned acquisition would have to explore to find its source. */
    static boolean planSearches(ObtainPlan plan) {
        return plan != null && plan.steps().stream().anyMatch(step -> step instanceof ObtainStep.Explore);
    }

    /** Actions that can change world evidence before a later acquisition is evaluated at run time. */
    private static final java.util.Set<String> SCOUT_TOOLS = java.util.Set.of(
            "search_resource",
            "find_target",
            "find_structure",
            "search_structure",
            "survey_area",
            "look_around",
            "find_blocks",
            "find_trees",
            "explore");

    /** Cooked or ready foods tried when the chosen food cannot be obtained here. */
    static final List<String> FOOD_FALLBACKS = List.of(
            "minecraft:bread",
            "minecraft:apple",
            "minecraft:carrot",
            "minecraft:baked_potato",
            "minecraft:cooked_beef",
            "minecraft:cooked_porkchop",
            "minecraft:cooked_chicken",
            "minecraft:cooked_mutton",
            "minecraft:cooked_rabbit",
            "minecraft:cooked_cod",
            "minecraft:cooked_salmon",
            "minecraft:beef",
            "minecraft:porkchop",
            "minecraft:chicken",
            "minecraft:mutton",
            "minecraft:rabbit",
            "minecraft:cod",
            "minecraft:salmon",
            "minecraft:potato",
            "minecraft:sweet_berries");

    private FreeTimePlanGate() {}

    /** The reviewed plan and, when refused, the typed code and human-readable reason for the shift record. */
    record Outcome(JsonArray steps, String code, String reason) {
        boolean allowed() {
            return code == null || code.isBlank();
        }

        static Outcome allow(JsonArray steps) {
            return new Outcome(steps, "", "");
        }

        static Outcome refuse(String code, String reason) {
            return new Outcome(null, code == null ? "" : code, reason == null ? "" : reason);
        }
    }

    private record KitReview(JsonArray steps, String code, String reason) {
        boolean refused() {
            return !code.isBlank();
        }

        static KitReview allow(JsonArray steps) {
            return new KitReview(steps, "", "");
        }

        static KitReview refuse(String code, String reason) {
            return new KitReview(null, code == null ? "" : code, reason == null ? "" : reason);
        }
    }

    /**
     * Checks each search_resource action against the expedition kit policy before the plan is queued. Missing food
     * and a pickaxe durability gap are prepared as ordinary leading steps when they are required; missing torches at
     * dusk are added only when a torch obtain plan is feasible locally. A requirement this gate cannot make safe
     * (full bag, potion effect, unresolved target, cave search without an entrance) refuses the plan instead.
     */
    private static KitReview prepareSearchKit(
            ServerConfig config,
            CompanionEntity companion,
            ServerLevel level,
            JsonArray steps,
            List<JsonObject> actions) {
        JsonObject pickaxeStep = null;
        JsonObject torchStep = null;
        JsonObject foodStep = null;
        boolean addedPickaxe = false;
        boolean addedTorch = false;
        boolean addedFood = false;
        for (JsonObject node : actions) {
            if (!"search_resource".equals(toolOf(node))) continue;
            JsonObject args = args(node);
            if (args == null) continue;
            String resource = optionalString(args, "resource");
            if (resource.isBlank()) continue;
            String strategy = optionalString(args, "strategy");
            String scope = optionalString(args, "scope");
            if ("expedition".equalsIgnoreCase(scope) && !config.tasks.resources.allowExpeditions) {
                return KitReview.refuse(
                        "explore-disabled", "explore is disabled: expedition searches are turned off in the settings");
            }
            SearchResourceTask.KitPreflight preflight =
                    SearchResourceTask.preflightKit(new TaskContext(companion, level), resource, strategy, scope);
            if (preflight.hasBlocker()) {
                return KitReview.refuse("search-blocked", preflight.blocker());
            }
            List<String> unhandled = new ArrayList<>();
            for (String problem : preflight.problems()) {
                if (problem.startsWith("need food:")) {
                    if (!addedFood && !hasGetFood(actions)) {
                        JsonObject foodArgs = new JsonObject();
                        foodArgs.addProperty("count", 4);
                        foodStep = actionNode("get_food", foodArgs);
                        addedFood = true;
                    }
                } else if (preflight.pickaxe() != null && problem.startsWith("need a suitable")) {
                    if (!addedPickaxe && pickaxeStep == null) {
                        String item = targetPickaxeItem(level, preflight.targetBlocks());
                        int additional = pickaxeCount(item, preflight.pickaxe());
                        int total = Math.min(64, carriedCount(companion, item) + additional);
                        if (!hasObtain(actions, item)) {
                            JsonObject pickArgs = new JsonObject();
                            pickArgs.addProperty("item", item);
                            pickArgs.addProperty("count", Math.max(1, total));
                            pickArgs.addProperty("explore", false);
                            pickaxeStep = actionNode("obtain_item", pickArgs);
                        }
                        addedPickaxe = true;
                    }
                } else {
                    unhandled.add(problem);
                }
            }
            if (!unhandled.isEmpty()) {
                return KitReview.refuse(
                        "kit-not-ready", "not ready for resource search: " + ExpeditionKitPolicy.refusal(unhandled));
            }
            if (!addedTorch
                    && torchStep == null
                    && level.isDarkOutside()
                    && carriedCount(companion, "minecraft:torch") <= 0
                    && !hasObtain(actions, "minecraft:torch")
                    && obtainFeasible(companion, level, "minecraft:torch", 8)) {
                JsonObject torchArgs = new JsonObject();
                torchArgs.addProperty("item", "minecraft:torch");
                torchArgs.addProperty("count", 8);
                torchArgs.addProperty("explore", false);
                torchStep = actionNode("obtain_item", torchArgs);
                addedTorch = true;
            }
        }
        if (pickaxeStep == null && torchStep == null && foodStep == null) {
            return KitReview.allow(steps);
        }
        JsonArray withPrep = new JsonArray();
        if (pickaxeStep != null) withPrep.add(pickaxeStep);
        if (torchStep != null) withPrep.add(torchStep);
        if (foodStep != null) withPrep.add(foodStep);
        for (JsonElement element : steps) withPrep.add(element.deepCopy());
        return KitReview.allow(withPrep);
    }

    private static JsonObject actionNode(String tool, JsonObject args) {
        JsonObject node = new JsonObject();
        node.addProperty("tool", tool);
        node.add("args", args);
        return node;
    }

    private static boolean hasGetFood(List<JsonObject> actions) {
        return actions.stream().anyMatch(node -> "get_food".equals(toolOf(node)));
    }

    private static boolean hasObtain(List<JsonObject> actions, String item) {
        for (JsonObject node : actions) {
            String tool = toolOf(node);
            if (!"obtain_item".equals(tool) && !"obtain_items".equals(tool)) continue;
            JsonObject args = args(node);
            if (args == null) continue;
            if (item.equals(optionalString(args, "item"))) return true;
            if (args.has("items") && args.get("items").isJsonArray()) {
                for (JsonElement element : args.getAsJsonArray("items")) {
                    if (element.isJsonObject() && item.equals(optionalString(element.getAsJsonObject(), "item")))
                        return true;
                }
            }
        }
        return false;
    }

    private static String targetPickaxeItem(ServerLevel level, java.util.Set<String> targetBlocks) {
        if (targetBlocks == null || targetBlocks.isEmpty()) return "minecraft:stone_pickaxe";
        for (String candidate : List.of(
                "minecraft:stone_pickaxe",
                "minecraft:iron_pickaxe",
                "minecraft:diamond_pickaxe",
                "minecraft:netherite_pickaxe")) {
            Identifier key = Identifier.tryParse(candidate);
            if (key == null || !BuiltInRegistries.ITEM.containsKey(key)) continue;
            ItemStack stack = new ItemStack(BuiltInRegistries.ITEM.getValue(key));
            boolean harvests = true;
            for (String blockId : targetBlocks) {
                Identifier blockKey = Identifier.tryParse(blockId);
                if (blockKey == null || !BuiltInRegistries.BLOCK.containsKey(blockKey)) continue;
                if (!stack.isCorrectToolForDrops(
                        BuiltInRegistries.BLOCK.getValue(blockKey).defaultBlockState())) {
                    harvests = false;
                    break;
                }
            }
            if (harvests) return candidate;
        }
        return "minecraft:stone_pickaxe";
    }

    private static int carriedCount(CompanionEntity companion, String item) {
        int count = inventory(companion).getOrDefault(item, 0);
        if (item.equals(BuiltInRegistries.ITEM
                        .getKey(companion.getOffhandItem().getItem())
                        .toString())
                && !companion.getOffhandItem().isEmpty()) {
            count += companion.getOffhandItem().getCount();
        }
        return count;
    }

    private static int pickaxeCount(String item, ExpeditionKitPolicy.PickaxeShortfall shortfall) {
        Identifier key = Identifier.tryParse(item);
        ItemStack stack = key == null || !BuiltInRegistries.ITEM.containsKey(key)
                ? ItemStack.EMPTY
                : new ItemStack(BuiltInRegistries.ITEM.getValue(key));
        int durability = stack.isDamageableItem() ? stack.getMaxDamage() : 0;
        if (durability <= 0) return shortfall.additionalPickaxes();
        return Math.max(1, (shortfall.shortfall() + durability - 1) / durability);
    }

    private static boolean obtainFeasible(CompanionEntity companion, ServerLevel level, String item, int count) {
        WorldFacts facts = WorldScan.scan(new TaskContext(companion, level), FEASIBILITY_RADIUS, true, false);
        Map<String, Integer> inventory = autonomousInventory(companion, null);
        RecipeIndex book = RecipeIndex.of(level);
        DropIndex drops = DropIndex.of(level);
        WorkAllowance allowance = WorkAllowance.of(4_000, 8_000);
        ObtainPlan plan = ObtainPlanner.plan(item, count, inventory, book, drops, facts, null, allowance);
        return feasible(plan);
    }

    private record Target(String item, int count) {}

    static Outcome review(ServerConfig config, CompanionEntity companion, Shift shift, JsonArray steps) {
        return review(config, companion, shift == null ? null : shift.need(), steps);
    }

    /** Reviews deterministic template steps with the same admission rules as a planned proposal. */
    static Outcome reviewSteps(ServerConfig config, CompanionEntity companion, NeedKind need, List<ReflexStep> steps) {
        if (steps == null || steps.isEmpty()) return Outcome.allow(new JsonArray());
        JsonArray nodes = new JsonArray();
        for (ReflexStep step : steps) {
            if (step == null) continue;
            JsonObject node = new JsonObject();
            node.addProperty("tool", step.tool());
            node.add(
                    "args", step.args() == null ? new JsonObject() : step.args().deepCopy());
            nodes.add(node);
        }
        return review(config, companion, need, nodes);
    }

    /** Turns a reviewed plan tree back into the flat step list a deterministic template is queued from. */
    static List<ReflexStep> stepsOf(JsonArray nodes) {
        List<ReflexStep> out = new ArrayList<>();
        if (nodes == null) return out;
        for (JsonElement element : nodes) {
            if (!element.isJsonObject()) continue;
            JsonObject node = element.getAsJsonObject();
            if (!node.has("tool") || !node.get("tool").isJsonPrimitive()) continue;
            out.add(new ReflexStep(node.get("tool").getAsString(), args(node)));
        }
        return List.copyOf(out);
    }

    /** Refuses a drafted plan whose explicit targets or current position violate the owner's free-time bounds. */
    private static String boundsProblem(
            ServerConfig config, CompanionEntity companion, ServerLevel level, List<JsonObject> actions) {
        AutonomyBounds.Policy policy = AutonomyBounds.Policy.from(config.freeTime.toSettings());
        if (!policy.restricted()) return "";
        TaskContext context = new TaskContext(companion, level);
        String dimension = level.dimension().identifier().toString();
        List<dev.friendai.foundation.places.Place> places =
                context.placeService().book(companion).all();
        dev.friendai.foundation.spatial.Pos here = new dev.friendai.foundation.spatial.Pos(
                companion.blockPosition().getX(),
                companion.blockPosition().getY(),
                companion.blockPosition().getZ());
        String travel = AutonomyBounds.travelRefusal(policy, places, dimension, here);
        if (travel != null) return travel;
        for (JsonObject node : actions) {
            String tool = toolOf(node);
            if (tool == null) continue;
            JsonObject args = args(node);
            if (args == null) continue;
            if (!args.has("x") || !args.has("y") || !args.has("z")) continue;
            if (!args.get("x").isJsonPrimitive()
                    || !args.get("y").isJsonPrimitive()
                    || !args.get("z").isJsonPrimitive()) continue;
            try {
                dev.friendai.foundation.spatial.Pos target = new dev.friendai.foundation.spatial.Pos(
                        args.get("x").getAsInt(),
                        args.get("y").getAsInt(),
                        args.get("z").getAsInt());
                String refusal = AutonomyBounds.refusal(policy, places, dimension, target, tool);
                if (refusal != null) return refusal;
            } catch (RuntimeException ignoredCoordinates) {
                // Non-numeric coordinates are handled by the ordinary argument validation.
            }
        }
        return "";
    }

    /**
     * Refuses a plan whose explicit placement target is inside a protected place, unless the owner approved that place
     * for autonomous building. A targetless placement is judged at the companion's own position because that is where
     * the nearby spot search starts.
     */
    private static String placementProtectionProblem(
            ServerConfig config, CompanionEntity companion, ServerLevel level, List<JsonObject> actions) {
        if (!config.freeTime.protectPlaces) return "";
        AutonomyBounds.Policy policy = AutonomyBounds.Policy.from(config.freeTime.toSettings());
        TaskContext context = new TaskContext(companion, level);
        List<dev.friendai.foundation.places.Place> places =
                context.placeService().book(companion).all();
        String dimension = level.dimension().identifier().toString();
        for (JsonObject node : actions) {
            String tool = toolOf(node);
            if (!"place_block".equals(tool)) continue;
            JsonObject args = args(node);
            dev.friendai.foundation.spatial.Pos target = placementTarget(args, companion);
            if (target == null) continue;
            dev.friendai.foundation.places.Place blocker = dev.friendai.foundation.places.PlaceProtection.blocker(
                            places, dimension, target, tool, true)
                    .orElse(null);
            if (blocker == null || AutonomyBounds.approvedPlace(policy, blocker, tool)) continue;
            return "placing " + tool + " at " + target.x() + " " + target.y() + " " + target.z()
                    + " is inside the protected place \"" + blocker.name()
                    + "\"; choose a spot outside it or an approved build place";
        }
        return "";
    }

    private static dev.friendai.foundation.spatial.Pos placementTarget(JsonObject args, CompanionEntity companion) {
        if (args != null
                && args.has("x")
                && args.has("y")
                && args.has("z")
                && args.get("x").isJsonPrimitive()
                && args.get("y").isJsonPrimitive()
                && args.get("z").isJsonPrimitive()) {
            try {
                return new dev.friendai.foundation.spatial.Pos(
                        args.get("x").getAsInt(),
                        args.get("y").getAsInt(),
                        args.get("z").getAsInt());
            } catch (RuntimeException ignoredCoordinates) {
                // Non-numeric coordinates are handled by the ordinary argument validation.
                return null;
            }
        }
        BlockPos here = companion.blockPosition();
        return new dev.friendai.foundation.spatial.Pos(here.getX(), here.getY(), here.getZ());
    }

    private static Map<String, Integer> autonomousInventory(CompanionEntity companion, ServerConfig config) {
        var freeTime = config == null ? companion.serverSettings().freeTime() : config.freeTime.toSettings();
        return SpendingFloors.usableInventory(
                inventory(companion), companion.materialReserve().asMap(), SpendingFloors.of(freeTime));
    }

    private static String toolOf(JsonObject node) {
        return node != null && node.has("tool") && node.get("tool").isJsonPrimitive()
                ? node.get("tool").getAsString()
                : null;
    }

    private static Outcome review(ServerConfig config, CompanionEntity companion, NeedKind need, JsonArray steps) {
        if (steps == null || steps.isEmpty()) return Outcome.allow(steps);
        JsonArray normalized = steps.deepCopy();
        normalizeExplore(normalized, config);
        normalizeFelling(normalized, 0);
        if (!(companion.level() instanceof ServerLevel level)) return Outcome.allow(normalized);
        List<JsonObject> actions = new ArrayList<>();
        collectActions(normalized, actions);
        boolean nightUnsheltered = level.isDarkOutside() && level.canSeeSky(companion.blockPosition());
        if (nightUnsheltered && actions.stream().anyMatch(FreeTimePlanGate::isSearchNode)) {
            return Outcome.refuse("night-unsheltered", NIGHT_SEARCH_REASON);
        }
        String boundsProblem = boundsProblem(config, companion, level, actions);
        if (!boundsProblem.isEmpty()) {
            return Outcome.refuse("outside-bounds", boundsProblem);
        }
        String placementProblem = placementProtectionProblem(config, companion, level, actions);
        if (!placementProblem.isEmpty()) {
            return Outcome.refuse("place-protected", placementProblem);
        }
        String craftProblem = craftPreflight(
                normalized, inventory(companion), RecipeIndex.of(level), Stations.available(level, companion));
        if (!craftProblem.isEmpty()) {
            return Outcome.refuse("craft-missing", craftProblem);
        }
        KitReview kit = prepareSearchKit(config, companion, level, normalized, actions);
        if (kit.refused()) {
            return Outcome.refuse(kit.code(), kit.reason());
        }
        if (kit.steps() != normalized) {
            normalized = kit.steps();
            actions = new ArrayList<>();
            collectActions(normalized, actions);
        }
        boolean scouted = false;
        List<JsonObject> foodActions = new ArrayList<>();
        JsonObject action = null;
        for (JsonObject node : actions) {
            String tool = toolOf(node);
            if (tool == null) continue;
            if (SCOUT_TOOLS.contains(tool)) {
                scouted = true;
                continue;
            }
            // An acquisition that follows a bounded scout runs after the world evidence it depends on may have
            // changed, so admission must not judge it against the pre-scouting facts. It is checked again at use.
            if (scouted) continue;
            if ("get_food".equals(tool)) {
                foodActions.add(node);
            } else if (action == null && OBTAIN_TOOLS.contains(tool)) {
                action = node;
            }
        }
        if (!foodActions.isEmpty()) {
            TaskContext context = new TaskContext(companion, level);
            if (!GetFoodTask.localSourceAvailable(context)) {
                if (nightUnsheltered) {
                    return Outcome.refuse("night-unsheltered", NIGHT_SEARCH_REASON);
                }
                for (JsonObject food : foodActions) {
                    if (!rewriteGetFoodToSearch(companion, level, food)) {
                        return Outcome.refuse(
                                "no-food-source",
                                "no local food source (" + GetFoodTask.localScanSummary()
                                        + ") and no safe food can be obtained from here");
                    }
                }
            }
        }
        if (action == null) return Outcome.allow(normalized);
        JsonObject args = args(action);
        if (args == null) return Outcome.allow(normalized);
        boolean expedition = "expedition".equalsIgnoreCase(optionalString(args, "scope"));
        if (expedition && !config.tasks.resources.allowExpeditions) {
            return Outcome.refuse(
                    "explore-disabled", "explore is disabled: expedition searches are turned off in the settings");
        }
        List<Target> targets = targets(action.get("tool").getAsString(), args);
        if (targets.isEmpty()) return Outcome.allow(normalized);
        boolean containers = flag(args, "use_containers", true);
        boolean explore = flag(args, "explore", true);
        WorldFacts facts = WorldScan.scan(new TaskContext(companion, level), FEASIBILITY_RADIUS, containers, explore);
        Map<String, Integer> inventory = autonomousInventory(companion, config);
        RecipeIndex book = RecipeIndex.of(level);
        DropIndex drops = DropIndex.of(level);
        WorkAllowance allowance = WorkAllowance.of(4_000, 8_000);
        for (Target target : targets) {
            ObtainPlan plan =
                    ObtainPlanner.plan(target.item, target.count, inventory, book, drops, facts, null, allowance);
            if (nightUnsheltered && planSearches(plan)) {
                return Outcome.refuse("night-unsheltered", NIGHT_SEARCH_REASON);
            }
            if (feasible(plan)) continue;
            if (fallBackToFood(companion, need, action, args, target, inventory, book, drops, facts, allowance)) {
                return Outcome.allow(normalized);
            }
            // A batch whose only unmet row was the food this fallback can answer is not a refusal: the plan is
            // rewritten to obtain that food instead of failing on an alternate candidate that was never in the order.
            if ("obtain_items".equals(action.get("tool").getAsString())
                    && rewriteBatchFoodRow(companion, level, action, target)) {
                return Outcome.allow(normalized);
            }
            String reason = refusalReason(plan, target, facts, book, drops, !explore);
            return Outcome.refuse(codeFor(reason), reason);
        }
        return Outcome.allow(normalized);
    }

    /**
     * When no local option can run, turns {@code get_food} into a bounded obtain of a safe food alternative with
     * exploration on, so the shift searches for a source instead of failing on its first active tick. False when no
     * safe food can be planned from here; admission then refuses with the typed {@code no-food-source} reason.
     */
    private static boolean rewriteGetFoodToSearch(CompanionEntity companion, ServerLevel level, JsonObject action) {
        JsonObject oldArgs = args(action);
        int count = Math.max(1, Math.min(16, intValue(oldArgs, "count", 4)));
        WorldFacts facts = WorldScan.scan(new TaskContext(companion, level), FEASIBILITY_RADIUS, true, true);
        Map<String, Integer> inventory = autonomousInventory(companion, null);
        RecipeIndex book = RecipeIndex.of(level);
        DropIndex drops = DropIndex.of(level);
        WorkAllowance allowance = WorkAllowance.of(4_000, 8_000);
        boolean stringArgs = action.has("args")
                && action.get("args").isJsonPrimitive()
                && action.get("args").getAsJsonPrimitive().isString();
        String biome = dev.friendai.world.biome.BiomeLookup.idAt(level, companion.blockPosition());
        for (String candidate :
                foodFallbackOrder(FOOD_FALLBACKS, facts, id -> isSafeFood(companion, id), drops::sourcesOf, biome)) {
            ObtainPlan plan = ObtainPlanner.plan(candidate, count, inventory, book, drops, facts, null, allowance);
            if (!acceptableFoodPlan(plan, candidate, drops)) continue;
            JsonObject replacement = new JsonObject();
            replacement.addProperty("item", candidate);
            replacement.addProperty("count", count);
            replacement.addProperty("explore", true);
            action.addProperty("tool", "obtain_item");
            writeArgs(action, replacement, stringArgs);
            return true;
        }
        return false;
    }

    /**
     * Rewrites one food row of an {@code obtain_items} batch to a food obtainable right here, keeping the row shape
     * so a batch of food still runs as a batch. False when no safe food is immediately obtainable.
     */
    private static boolean rewriteBatchFoodRow(
            CompanionEntity companion, ServerLevel level, JsonObject action, Target target) {
        if (!isSafeFood(companion, target.item)) return false;
        JsonObject args = args(action);
        if (args == null || !args.has("items") || !args.get("items").isJsonArray()) {
            // A single-item obtain_items is the ordinary item path; only the batch shape needs a row rewrite.
            return false;
        }
        boolean stringArgs = action.has("args")
                && action.get("args").isJsonPrimitive()
                && action.get("args").getAsJsonPrimitive().isString();
        WorldFacts facts = WorldScan.scan(new TaskContext(companion, level), FEASIBILITY_RADIUS, true, true);
        Map<String, Integer> inventory = autonomousInventory(companion, null);
        RecipeIndex book = RecipeIndex.of(level);
        DropIndex drops = DropIndex.of(level);
        WorkAllowance allowance = WorkAllowance.of(4_000, 8_000);
        String biome = dev.friendai.world.biome.BiomeLookup.idAt(level, companion.blockPosition());
        for (String candidate :
                foodFallbackOrder(FOOD_FALLBACKS, facts, id -> isSafeFood(companion, id), drops::sourcesOf, biome)) {
            if (candidate.equals(target.item)) continue;
            ObtainPlan plan =
                    ObtainPlanner.plan(candidate, target.count, inventory, book, drops, facts, null, allowance);
            if (!acceptableFoodPlan(plan, candidate, drops)) continue;
            for (JsonElement element : args.getAsJsonArray("items")) {
                if (!element.isJsonObject()) continue;
                JsonObject entry = element.getAsJsonObject();
                if (!target.item.equals(optionalString(entry, "item"))) continue;
                entry.addProperty("item", candidate);
                // The caller reads the tree, not this copy: write the rewritten arguments back onto the node.
                writeArgs(action, args, stringArgs);
                return true;
            }
        }
        return false;
    }

    /** Both acquisition shapes may be rewritten to food; a batch food row is rewritten in place. */
    static boolean eligibleForFoodFallback(String tool) {
        return "obtain_item".equals(tool) || "obtain_items".equals(tool);
    }

    private static final int MAX_FOOD_SEARCH_STEPS = 8;

    /**
     * Simulates the plan's {@code craft_item} steps against the carried inventory; see {@link CraftPreflight}.
     */
    static String craftPreflight(
            JsonArray steps, Map<String, Integer> inventory, RecipeBook book, java.util.Set<Station> stationsNearby) {
        return dev.friendai.features.crafting.CraftPreflight.check(steps, inventory, book, stationsNearby);
    }

    static String craftPreflight(
            List<JsonObject> actions,
            Map<String, Integer> inventory,
            RecipeBook book,
            java.util.Set<Station> stationsNearby) {
        return dev.friendai.features.crafting.CraftPreflight.check(actions, inventory, book, stationsNearby);
    }

    private static boolean feasible(ObtainPlan plan) {
        return !plan.limited() && (plan.ok() || plan.actionable());
    }

    /**
     * Orders food candidates by local evidence so admission never sends a companion to look for a food source the
     * 24-block scan already shows it cannot find here. Candidates with a source block, crop, mob or loose item present
     * in {@code facts} come first, in their stable fallback order; candidates whose only source would need exploring
     * follow only when that source is locally plausible for {@code biomeId}, and are dropped otherwise.
     */
    static List<String> foodFallbackOrder(
            List<String> candidates,
            WorldFacts facts,
            java.util.function.Predicate<String> safe,
            java.util.function.Function<String, List<Source>> sourcesOf,
            String biomeId) {
        List<String> present = new ArrayList<>();
        List<String> plausible = new ArrayList<>();
        if (candidates == null || facts == null || sourcesOf == null) return List.of();
        for (String candidate : candidates) {
            if (candidate == null || (safe != null && !safe.test(candidate))) continue;
            List<Source> sources = sourcesOf.apply(candidate);
            if (sources == null) sources = List.of();
            if (foodSourcePresent(facts, candidate, sources)) {
                present.add(candidate);
            } else if (foodSourceLocallyPlausible(sources, biomeId)) {
                plausible.add(candidate);
            }
        }
        present.addAll(plausible);
        return List.copyOf(present);
    }

    /** Whether a candidate's source, or the candidate itself as a loose item, is in the scanned facts now. */
    static boolean foodSourcePresent(WorldFacts facts, String candidate, List<Source> sources) {
        if (facts.groundItems().getOrDefault(candidate, 0) > 0
                || facts.containerItems().getOrDefault(candidate, 0) > 0) {
            return true;
        }
        for (Source source : sources) {
            switch (source) {
                case Source.Mine mine -> {
                    if (nearbyBlock(facts, mine.block())) return true;
                }
                case Source.Harvest harvest -> {
                    if (nearbyBlock(facts, harvest.crop())) return true;
                }
                case Source.Hunt hunt -> {
                    if (facts.mobsNearby().getOrDefault(hunt.mob(), 0) > 0) return true;
                }
                case Source.Shear shear -> {
                    if (facts.mobsNearby().getOrDefault(shear.mob(), 0) > 0) return true;
                }
                case Source.Milk milk -> {
                    if (facts.mobsNearby().getOrDefault(milk.mob(), 0) > 0) return true;
                }
            }
        }
        return false;
    }

    private static boolean nearbyBlock(WorldFacts facts, String block) {
        return block != null
                && (facts.blocksNearby().getOrDefault(block, 0) > 0
                        || facts.matureCrops().getOrDefault(block, 0) > 0);
    }

    /**
     * Whether an explore search for any block source of this food fits the current biome. Resource affinity is a
     * hint, never a guarantee, so only a positive match for the block or its family admits the search; unknown biomes
     * get no hint and no search. Mob-only foods are already covered by {@link #foodSourcePresent} and do not start a
     * blind exploration.
     */
    private static boolean foodSourceLocallyPlausible(List<Source> sources, String biomeId) {
        if (biomeId == null || biomeId.isBlank()) return false;
        for (Source source : sources) {
            String block = switch (source) {
                case Source.Mine mine -> mine.block();
                case Source.Harvest harvest -> harvest.crop();
                default -> null;
            };
            if (block == null) continue;
            double direct = dev.friendai.features.knowledge.search.ResourcePlacePolicy.affinity(block, biomeId);
            double family = dev.friendai.features.knowledge.search.ResourceFamily.ofBlocks(java.util.Set.of(block))
                    .map(familyId ->
                            dev.friendai.features.knowledge.search.ResourcePlacePolicy.affinity(familyId, biomeId))
                    .orElse(0.0);
            if (Math.max(direct, family) > 0.0) return true;
        }
        return false;
    }

    /**
     * Whether a rewritten food candidate's plan is bounded and stays in food sources: it never crafts a tool,
     * station or other intermediate item, never explores or mines a block that does not yield the candidate, and
     * keeps within {@link #MAX_FOOD_SEARCH_STEPS}. A candidate whose only plan is a tool chain is not a food
     * fallback and is skipped in favour of the next safe food.
     */
    static boolean acceptableFoodPlan(
            ObtainPlan plan, String candidate, java.util.function.Predicate<String> blockYieldsCandidate) {
        if (plan == null || !feasible(plan) || plan.steps().size() > MAX_FOOD_SEARCH_STEPS) return false;
        for (ObtainStep step : plan.steps()) {
            switch (step) {
                case ObtainStep.Craft craft -> {
                    if (!craft.item().equals(candidate)) return false;
                }
                case ObtainStep.Explore explore -> {
                    if (!explore.block().equals(candidate) && !blockYieldsCandidate.test(explore.block())) return false;
                }
                case ObtainStep.Mine mine -> {
                    if (!mine.block().equals(candidate) && !blockYieldsCandidate.test(mine.block())) return false;
                    if (mine.tool().kind() != dev.friendai.features.acquisition.ToolKind.HAND) return false;
                }
                case ObtainStep.VisitResource visit -> {
                    if (!visit.block().equals(candidate) && !blockYieldsCandidate.test(visit.block())) return false;
                }
                default -> {}
            }
        }
        return true;
    }

    private static boolean acceptableFoodPlan(ObtainPlan plan, String candidate, DropIndex drops) {
        java.util.Set<String> yielding = new java.util.HashSet<>(drops.blocksYielding(candidate));
        return acceptableFoodPlan(plan, candidate, yielding::contains);
    }

    /** A normalized copy of a plan tree: acquisition steps in it leave exploration enabled. */
    static JsonArray normalizedExplore(JsonArray steps, ServerConfig config) {
        JsonArray copy = steps == null ? new JsonArray() : steps.deepCopy();
        normalizeExplore(copy, config);
        return copy;
    }

    /** A carried resource is already obtainable; a limited check is not evidence that it is absent. */
    private static void normalizeExplore(JsonArray nodes, ServerConfig config) {
        for (JsonElement element : nodes) {
            if (!element.isJsonObject()) continue;
            JsonObject node = element.getAsJsonObject();
            if (node.has("tool")
                    && node.get("tool").isJsonPrimitive()
                    && OBTAIN_TOOLS.contains(node.get("tool").getAsString())) {
                boolean stringArgs = node.has("args")
                        && node.get("args").isJsonPrimitive()
                        && node.get("args").getAsJsonPrimitive().isString();
                JsonObject args = args(node);
                if (args != null) {
                    boolean expedition = "expedition".equalsIgnoreCase(optionalString(args, "scope"));
                    if (!(expedition && !config.tasks.resources.allowExpeditions)
                            && (!args.has("explore")
                                    || args.get("explore").isJsonNull()
                                    || !args.get("explore").getAsBoolean())) {
                        args.addProperty("explore", true);
                        writeArgs(node, args, stringArgs);
                    }
                }
            }
            if (node.has("then") && node.get("then").isJsonArray()) {
                normalizeExplore(node.getAsJsonArray("then"), config);
            }
            if (node.has("else") && node.get("else").isJsonArray()) {
                normalizeExplore(node.getAsJsonArray("else"), config);
            }
            if (node.has("repeat") && node.get("repeat").isJsonObject()) {
                JsonObject repeat = node.getAsJsonObject("repeat");
                if (repeat.has("steps") && repeat.get("steps").isJsonArray()) {
                    normalizeExplore(repeat.getAsJsonArray("steps"), config);
                }
            }
        }
    }

    /**
     * Sizes free-time wood gathering by the logs that are actually needed: a {@code fell_tree} that is repeated (or
     * sits beside another felling step) never caps itself to a few logs, because every capped climb leaves the trunk
     * standing and forces another climb for one log. A repeat body that fells trees gets room for measured stock.
     */
    private static void normalizeFelling(JsonArray nodes, int total) {
        int count = total > 0 ? total : countFellTrees(nodes);
        boolean many = count > 1;
        for (JsonElement element : nodes) {
            if (!element.isJsonObject()) continue;
            JsonObject node = element.getAsJsonObject();
            if (toolOf(node) != null) {
                if ("fell_tree".equals(node.get("tool").getAsString()) && many) {
                    removeFellingLimit(node);
                }
                continue;
            }
            if (node.has("then") && node.get("then").isJsonArray()) {
                normalizeFelling(node.getAsJsonArray("then"), count);
            }
            if (node.has("else") && node.get("else").isJsonArray()) {
                normalizeFelling(node.getAsJsonArray("else"), count);
            }
            if (node.has("repeat") && node.get("repeat").isJsonObject()) {
                JsonObject repeat = node.getAsJsonObject("repeat");
                if (repeat.has("steps") && repeat.get("steps").isJsonArray()) {
                    JsonArray body = repeat.getAsJsonArray("steps");
                    int fells = Math.max(1, countFellTrees(body));
                    for (JsonElement inner : body) {
                        if (inner.isJsonObject()) {
                            JsonObject action = inner.getAsJsonObject();
                            if ("fell_tree".equals(toolOf(action))) {
                                removeFellingLimit(action);
                            }
                        }
                    }
                    normalizeFelling(body, count);
                    if (fells > 0
                            && repeat.has("max_iterations")
                            && repeat.get("max_iterations").isJsonPrimitive()) {
                        int cap = repeat.get("max_iterations").getAsInt();
                        if (cap < 8) repeat.addProperty("max_iterations", 8);
                    }
                }
            }
        }
    }

    private static int countFellTrees(JsonArray nodes) {
        int total = 0;
        for (JsonElement element : nodes) {
            if (!element.isJsonObject()) continue;
            JsonObject node = element.getAsJsonObject();
            if ("fell_tree".equals(toolOf(node))) total++;
            if (node.has("then") && node.get("then").isJsonArray()) {
                total += countFellTrees(node.getAsJsonArray("then"));
            }
            if (node.has("else") && node.get("else").isJsonArray()) {
                total += countFellTrees(node.getAsJsonArray("else"));
            }
            if (node.has("repeat") && node.get("repeat").isJsonObject()) {
                JsonObject repeat = node.getAsJsonObject("repeat");
                if (repeat.has("steps") && repeat.get("steps").isJsonArray()) {
                    total += countFellTrees(repeat.getAsJsonArray("steps"));
                }
            }
        }
        return total;
    }

    private static void removeFellingLimit(JsonObject node) {
        JsonObject args = args(node);
        if (args == null || !args.has("limit")) return;
        args.remove("limit");
        boolean stringArgs = node.has("args")
                && node.get("args").isJsonPrimitive()
                && node.get("args").getAsJsonPrimitive().isString();
        writeArgs(node, args, stringArgs);
    }

    private static void collectActions(JsonArray nodes, List<JsonObject> actions) {
        for (JsonElement element : nodes) {
            if (!element.isJsonObject()) continue;
            JsonObject node = element.getAsJsonObject();
            if (node.has("tool")) {
                actions.add(node);
                continue;
            }
            if (node.has("then") && node.get("then").isJsonArray()) {
                collectActions(node.getAsJsonArray("then"), actions);
            }
            if (node.has("else") && node.get("else").isJsonArray()) {
                collectActions(node.getAsJsonArray("else"), actions);
            }
            if (node.has("repeat") && node.get("repeat").isJsonObject()) {
                JsonObject repeat = node.getAsJsonObject("repeat");
                if (repeat.has("steps") && repeat.get("steps").isJsonArray()) {
                    collectActions(repeat.getAsJsonArray("steps"), actions);
                }
            }
        }
    }

    private static boolean fallBackToFood(
            CompanionEntity companion,
            NeedKind need,
            JsonObject action,
            JsonObject args,
            Target target,
            Map<String, Integer> inventory,
            RecipeIndex book,
            DropIndex drops,
            WorldFacts facts,
            WorkAllowance allowance) {
        if (!eligibleForFoodFallback(action.get("tool").getAsString())) return false;
        if (need != null && need != NeedKind.FOOD && need != NeedKind.HUNGER) {
            return false;
        }
        if (!isSafeFood(companion, target.item)) return false;
        for (String candidate : FOOD_FALLBACKS) {
            if (candidate.equals(target.item)) continue;
            if (!isSafeFood(companion, candidate)) continue;
            ObtainPlan plan =
                    ObtainPlanner.plan(candidate, target.count, inventory, book, drops, facts, null, allowance);
            // A fallback must be obtainable from what is already here: replacing one uncertain search for a meal
            // with another search is not a fallback and would still start with no visible source.
            boolean immediate = plan.ok()
                    && plan.steps().stream()
                            .noneMatch(step ->
                                    step instanceof ObtainStep.Explore || step instanceof ObtainStep.VisitResource);
            if (!immediate) continue;
            boolean stringArgs = action.has("args")
                    && action.get("args").isJsonPrimitive()
                    && action.get("args").getAsJsonPrimitive().isString();
            args.addProperty("item", candidate);
            writeArgs(action, args, stringArgs);
            return true;
        }
        return false;
    }

    private static boolean isSafeFood(CompanionEntity companion, String id) {
        if (id == null) return false;
        Identifier key = Identifier.tryParse(id);
        if (key == null || !BuiltInRegistries.ITEM.containsKey(key)) return false;
        Item item = BuiltInRegistries.ITEM.getValue(key);
        return Food.isSafe(companion, new ItemStack(item), false);
    }

    private static String refusalReason(
            ObtainPlan plan, Target target, WorldFacts facts, RecipeIndex book, DropIndex drops, boolean exploreOff) {
        List<Recipe> cooking = book.producing(target.item).stream()
                .filter(recipe -> recipe.station().isCooking())
                .toList();
        if (!cooking.isEmpty()) {
            Recipe recipe = cooking.getFirst();
            if (!recipe.ingredients().isEmpty()) {
                String mob = null;
                boolean huntNearby = false;
                for (String raw : recipe.ingredients().getFirst().items()) {
                    for (Source source : drops.sourcesOf(raw)) {
                        if (source instanceof Source.Hunt hunt) {
                            if (mob == null) mob = hunt.mob();
                            if (facts.mobsNearby().getOrDefault(hunt.mob(), 0) > 0) huntNearby = true;
                        }
                    }
                }
                if (mob != null && !huntNearby) {
                    return "needs a hunt for " + target.item + ": no " + mob + " nearby";
                }
                return "needs a furnace for " + target.item;
            }
        }
        if (exploreOff) return "exploring is off for " + target.item + " and no source is known here";
        return "no source for " + target.item + " within " + FEASIBILITY_RADIUS + " blocks";
    }

    private static String codeFor(String reason) {
        if (reason.startsWith("needs a hunt")) return "needs-hunt";
        if (reason.startsWith("needs a furnace")) return "needs-furnace";
        if (reason.startsWith("exploring is off")) return "explore-disabled";
        return "no-source";
    }

    private static List<Target> targets(String tool, JsonObject args) {
        List<Target> targets = new ArrayList<>();
        if ("obtain_item".equals(tool)) {
            String item = optionalString(args, "item");
            if (item.isBlank()) return List.of();
            int count = intValue(args, "count", 1);
            targets.add(new Target(item, Math.max(1, count)));
        } else if ("obtain_items".equals(tool)) {
            if (args.has("items") && args.get("items").isJsonArray()) {
                for (JsonElement element : args.getAsJsonArray("items")) {
                    if (!element.isJsonObject()) continue;
                    JsonObject entry = element.getAsJsonObject();
                    String item = optionalString(entry, "item");
                    if (item.isBlank()) continue;
                    targets.add(new Target(item, Math.max(1, intValue(entry, "count", 1))));
                    if (targets.size() >= 8) break;
                }
            } else {
                String item = optionalString(args, "item");
                if (!item.isBlank()) targets.add(new Target(item, Math.max(1, intValue(args, "count", 1))));
            }
        }
        return targets;
    }

    private static Map<String, Integer> inventory(CompanionEntity companion) {
        Map<String, Integer> items = new LinkedHashMap<>();
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            add(items, companion.inventory().getItem(slot));
        }
        add(items, companion.getMainHandItem());
        return items;
    }

    private static void add(Map<String, Integer> items, ItemStack stack) {
        if (stack.isEmpty()) return;
        items.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), Integer::sum);
    }

    private static JsonObject args(JsonObject node) {
        if (!node.has("args") || node.get("args").isJsonNull()) return null;
        JsonElement element = node.get("args");
        if (element.isJsonObject()) return element.getAsJsonObject().deepCopy();
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            String raw = element.getAsString();
            if (raw.isBlank()) return null;
            try {
                JsonElement parsed = JsonParser.parseString(raw);
                return parsed.isJsonObject() ? parsed.getAsJsonObject().deepCopy() : null;
            } catch (RuntimeException invalid) {
                return null;
            }
        }
        return null;
    }

    private static void writeArgs(JsonObject node, JsonObject args, boolean string) {
        if (string) node.addProperty("args", args.toString());
        else node.add("args", args);
    }

    private static boolean flag(JsonObject args, String name, boolean fallback) {
        if (args == null || !args.has(name) || args.get(name).isJsonNull()) return fallback;
        JsonElement value = args.get(name);
        return value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean() ? value.getAsBoolean() : fallback;
    }

    private static int intValue(JsonObject args, String name, int fallback) {
        if (args == null || !args.has(name) || args.get(name).isJsonNull()) return fallback;
        try {
            return args.get(name).getAsInt();
        } catch (RuntimeException invalid) {
            return fallback;
        }
    }

    private static String optionalString(JsonObject args, String name) {
        if (args == null || !args.has(name) || args.get(name).isJsonNull()) return "";
        JsonElement value = args.get(name);
        return value.isJsonPrimitive() ? value.getAsString() : "";
    }
}
