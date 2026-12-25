package dev.friendai.features.crafting;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Bounded static simulation of a plan's crafting and smelting steps against the carried inventory. It runs before
 * admission so a model-written craft chain that cannot fit the bag is refused or repaired before its first action,
 * instead of queueing a step that fails on its first active tick. The simulation stops predicting at the first step
 * that changes the inventory in a way it cannot know (an obtain, pickup, drop, trade or a smelt's output), so live
 * replanning still owns everything after unknown supply.
 */
public final class CraftPreflight {
    private CraftPreflight() {}

    /** Tools that neither add to nor take from the inventory, so a preflight can look past them. */
    private static final Set<String> NEUTRAL_TOOLS = Set.of(
            "go_to", "move_to", "look_around", "wait", "equip_item", "sleep", "set_home", "follow_player", "stay");

    /**
     * Simulates the plan's {@code craft_item} steps against the carried inventory, bounded to the actions before the
     * first step that can change the inventory in a way the gate cannot predict (an obtain, pickup, drop, smelt or
     * trade). Returns the reason a craft step cannot run, or empty when every checked craft fits carried stock and
     * earlier crafts in the same plan.
     */
    public static String check(
            JsonArray steps, Map<String, Integer> inventory, RecipeBook book, Set<Station> stationsNearby) {
        if (steps == null || steps.isEmpty() || book == null) return "";
        EnumSet<Station> stations = EnumSet.noneOf(Station.class);
        if (stationsNearby != null) stations.addAll(stationsNearby);
        Map<String, Integer> startInventory = new LinkedHashMap<>();
        if (inventory != null) {
            inventory.forEach((item, amount) -> {
                if (item != null && amount != null && amount > 0) startInventory.put(item, amount);
            });
        }
        PathState initial = new PathState(startInventory, stations, false);
        int[] budget = {512};
        List<PathState> states;
        try {
            states = simulateNodes(steps, List.of(initial), book, 0, budget);
        } catch (BudgetExhausted exhausted) {
            // A plan larger than the bounded path simulation is left to live replanning rather than refused.
            return "";
        }
        for (PathState state : states) {
            if (state.error != null) return state.error;
        }
        return "";
    }

    public static String check(
            List<JsonObject> actions, Map<String, Integer> inventory, RecipeBook book, Set<Station> stationsNearby) {
        if (actions == null || actions.isEmpty() || book == null) return "";
        JsonArray nodes = new JsonArray();
        for (JsonObject action : actions) {
            if (action != null) nodes.add(action);
        }
        return check(nodes, inventory, book, stationsNearby);
    }

    /**
     * How many crafting or smelting actions the plan tree carries, in all branches and repeat bodies. Admission uses
     * this to tell a single optional craft from a chain whose later steps depend on earlier materials.
     */
    public static int craftStepCount(JsonArray nodes) {
        return craftStepCount(nodes, 0);
    }

    private static int craftStepCount(JsonArray nodes, int depth) {
        if (nodes == null || depth > 8) return 0;
        int count = 0;
        for (JsonElement element : nodes) {
            if (!element.isJsonObject()) continue;
            JsonObject node = element.getAsJsonObject();
            if (node.has("tool") && node.get("tool").isJsonPrimitive()) {
                String tool = node.get("tool").getAsString();
                if ("craft_item".equals(tool) || "smelt_items".equals(tool)) count++;
            }
            if (node.has("then") && node.get("then").isJsonArray()) {
                count += craftStepCount(node.getAsJsonArray("then"), depth + 1);
            }
            if (node.has("else") && node.get("else").isJsonArray()) {
                count += craftStepCount(node.getAsJsonArray("else"), depth + 1);
            }
            if (node.has("repeat") && node.get("repeat").isJsonObject()) {
                JsonObject repeat = node.getAsJsonObject("repeat");
                if (repeat.has("steps") && repeat.get("steps").isJsonArray()) {
                    count += craftStepCount(repeat.getAsJsonArray("steps"), depth + 1);
                }
            }
        }
        return count;
    }

    private static final class BudgetExhausted extends RuntimeException {
        private BudgetExhausted() {
            super(null, null, false, false);
        }
    }

    private static final class PathState {
        final Map<String, Integer> inventory;
        final EnumSet<Station> stations;
        final boolean unknown;
        final String error;

        PathState(Map<String, Integer> inventory, EnumSet<Station> stations, boolean unknown) {
            this(inventory, stations, unknown, null);
        }

        private PathState(Map<String, Integer> inventory, EnumSet<Station> stations, boolean unknown, String error) {
            this.inventory = new LinkedHashMap<>(inventory);
            this.stations = stations.isEmpty() ? EnumSet.noneOf(Station.class) : EnumSet.copyOf(stations);
            this.unknown = unknown;
            this.error = error;
        }

        PathState withError(String failure) {
            return new PathState(inventory, stations, unknown, failure);
        }

        PathState copy() {
            return new PathState(inventory, stations, unknown);
        }

        PathState afterUnknown() {
            return new PathState(inventory, stations, true);
        }
    }

    private static List<PathState> simulateNodes(
            JsonArray nodes, List<PathState> inputs, RecipeBook book, int depth, int[] budget) {
        if (depth > 8) throw new BudgetExhausted();
        List<PathState> states = new ArrayList<>(inputs);
        for (JsonElement element : nodes) {
            if (!element.isJsonObject()) continue;
            JsonObject node = element.getAsJsonObject();
            List<PathState> next = new ArrayList<>();
            if (node.has("tool") && node.get("tool").isJsonPrimitive()) {
                for (PathState state : states) {
                    if (--budget[0] < 0) throw new BudgetExhausted();
                    next.add(applyAction(node, state, book));
                }
            } else if (node.has("then") || node.has("else")) {
                JsonArray thenNodes = node.has("then") && node.get("then").isJsonArray()
                        ? node.getAsJsonArray("then")
                        : new JsonArray();
                JsonArray elseNodes = node.has("else") && node.get("else").isJsonArray()
                        ? node.getAsJsonArray("else")
                        : new JsonArray();
                List<PathState> branches = new ArrayList<>();
                for (PathState state : states) {
                    branches.addAll(simulateNodes(thenNodes, List.of(state.copy()), book, depth + 1, budget));
                    branches.addAll(simulateNodes(elseNodes, List.of(state.copy()), book, depth + 1, budget));
                    if (branches.size() > 64) throw new BudgetExhausted();
                }
                next.addAll(branches);
            } else if (node.has("repeat") && node.get("repeat").isJsonObject()) {
                JsonObject repeat = node.getAsJsonObject("repeat");
                JsonArray body = repeat.has("steps") && repeat.get("steps").isJsonArray()
                        ? repeat.getAsJsonArray("steps")
                        : new JsonArray();
                JsonElement until = repeat.get("until");
                int iterations = Math.max(1, Math.min(64, intValue(repeat, "max_iterations", 1)));
                for (PathState state : states) {
                    Boolean held = guardHolds(until, state.inventory);
                    if (Boolean.TRUE.equals(held)) {
                        // The stop condition already holds in the simulated state: the body never runs.
                        next.add(state.copy());
                        continue;
                    }
                    if (held == null) {
                        // An unresolved guard may stop before any imaginary extra iteration: stop predicting.
                        next.add(state.afterUnknown());
                        continue;
                    }
                    List<PathState> current = List.of(state.copy());
                    List<PathState> finished = new ArrayList<>();
                    for (int run = 0; run < iterations && !current.isEmpty(); run++) {
                        if (--budget[0] < 0) throw new BudgetExhausted();
                        List<PathState> after = simulateNodes(body, current, book, depth + 1, budget);
                        List<PathState> more = new ArrayList<>();
                        for (PathState candidate : after) {
                            if (candidate.error != null || candidate.unknown) {
                                finished.add(candidate);
                                continue;
                            }
                            Boolean stopNow = guardHolds(until, candidate.inventory);
                            if (Boolean.TRUE.equals(stopNow)) finished.add(candidate);
                            else if (stopNow == null) finished.add(candidate.afterUnknown());
                            else more.add(candidate);
                        }
                        current = more;
                    }
                    finished.addAll(current);
                    next.addAll(finished);
                    if (next.size() > 64) throw new BudgetExhausted();
                }
            } else {
                next.addAll(states);
            }
            states = next;
        }
        return states;
    }

    /** Static guard evaluation from the simulated inventory: true, false, or null when it cannot be proven here. */
    private static Boolean guardHolds(JsonElement until, Map<String, Integer> inventory) {
        if (until == null || until.isJsonNull()) return Boolean.FALSE;
        if (!until.isJsonObject()) return null;
        JsonObject guard = until.getAsJsonObject();
        String type = optionalString(guard, "type");
        if ("has_item".equals(type)) {
            String item = optionalString(guard, "item");
            if (item.isBlank()) return null;
            int count = Math.max(1, intValue(guard, "count", 1));
            return inventory.getOrDefault(item, 0) >= count;
        }
        if ("all_of".equals(type) || "any_of".equals(type)) {
            if (!guard.has("conditions") || !guard.get("conditions").isJsonArray()) return null;
            boolean all = "all_of".equals(type);
            boolean unknown = false;
            for (JsonElement condition : guard.getAsJsonArray("conditions")) {
                Boolean value = guardHolds(condition, inventory);
                if (value == null) {
                    unknown = true;
                } else if (all && !value) {
                    return Boolean.FALSE;
                } else if (!all && value) {
                    return Boolean.TRUE;
                }
            }
            if (unknown) return null;
            return all;
        }
        if ("not".equals(type)) {
            Boolean inner = guardHolds(guard.get("condition"), inventory);
            return inner == null ? null : !inner;
        }
        return null;
    }

    private static PathState applyAction(JsonObject action, PathState state, RecipeBook book) {
        if (state.unknown || state.error != null) return state;
        String tool = toolOf(action);
        if (tool == null) return state;
        JsonObject args = args(action);
        if ("craft_item".equals(tool)) {
            String item = optionalString(args, "item");
            if (item.isBlank()) return state;
            int count = Math.max(1, intValue(args, "count", 1));
            CraftPlan plan = CraftPlanner.planNew(item, count, state.inventory, book, state.stations);
            if (!plan.ok()) {
                return state.withError("the plan's craft_item " + item + " ×" + count + " is missing "
                        + CraftText.missingText(plan.missing()));
            }
            applyCraftPlan(plan, state.inventory);
            return state;
        }
        if ("smelt_items".equals(tool)) {
            String item = optionalString(args, "item");
            int count = Math.max(1, intValue(args, "count", 1));
            if (!item.isBlank() && !item.startsWith("#")) {
                int have = state.inventory.getOrDefault(item, 0);
                if (have < count) {
                    return state.withError("the plan's smelt_items " + item + " ×" + count + " needs " + count
                            + " carried but has " + have);
                }
                consume(state.inventory, item, count);
            }
            // What the smelt produces is not predicted here; later crafts are left to live replanning.
            return state.afterUnknown();
        }
        if ("place_block".equals(tool)) {
            Station station = stationFor(optionalString(args, "block"), book);
            if (station != Station.INVENTORY) state.stations.add(station);
            return state;
        }
        if (NEUTRAL_TOOLS.contains(tool)) return state;
        return state.afterUnknown();
    }

    private static Station stationFor(String block, RecipeBook book) {
        if (block == null || block.isBlank()) return Station.INVENTORY;
        for (Station station : Station.values()) {
            if (station == Station.INVENTORY) continue;
            if (block.equals(book.stationItem(station))) return station;
        }
        return Station.INVENTORY;
    }

    private static void applyCraftPlan(CraftPlan plan, Map<String, Integer> sim) {
        for (CraftStep step : plan.steps()) {
            Recipe recipe = step.recipe();
            for (int run = 0; run < step.times(); run++) {
                List<String> chosen = new ArrayList<>();
                for (Ingredient ingredient : recipe.ingredients()) {
                    String pick = null;
                    for (String candidate : ingredient.items()) {
                        if (sim.getOrDefault(candidate, 0) > 0) {
                            pick = candidate;
                            break;
                        }
                    }
                    if (pick == null) return;
                    chosen.add(pick);
                }
                for (int i = 0; i < chosen.size(); i++) {
                    consume(sim, chosen.get(i), 1);
                    if (i < recipe.remainders().size()) {
                        String remainder = recipe.remainders().get(i);
                        if (remainder != null && !remainder.isEmpty()) {
                            sim.merge(remainder, 1, Integer::sum);
                        }
                    }
                }
                sim.merge(recipe.output(), recipe.outputCount(), Integer::sum);
            }
        }
    }

    private static void consume(Map<String, Integer> sim, String item, int count) {
        int left = sim.getOrDefault(item, 0) - count;
        if (left > 0) sim.put(item, left);
        else sim.remove(item);
    }

    private static String toolOf(JsonObject node) {
        return node != null && node.has("tool") && node.get("tool").isJsonPrimitive()
                ? node.get("tool").getAsString()
                : null;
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
