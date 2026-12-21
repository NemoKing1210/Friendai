package dev.friendai.execution.queue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Closed, serializable tree of conditions used by queued jobs and conditional plans. */
public sealed interface Guard
        permits Guard.HasItem,
                Guard.InventorySpace,
                Guard.HealthAtLeast,
                Guard.OwnerWithin,
                Guard.BlockWithin,
                Guard.InDimension,
                Guard.AllOf,
                Guard.AnyOf,
                Guard.Not,
                Guard.BlockInFront,
                Guard.InBiome,
                Guard.FluidAhead,
                Guard.DistanceTravelled,
                Guard.TimeElapsed,
                Guard.OwnerHasAtLeast,
                Guard.HandedOver,
                Guard.PickedUp,
                Guard.Possesses,
                Guard.BlockAt,
                Guard.OwnerOnline,
                Guard.OwnerOffline,
                Guard.Daytime,
                Guard.Nighttime,
                Guard.WeatherIs,
                Guard.FoodAtLeast,
                Guard.XpAtLeast,
                Guard.StationWithin,
                Guard.ToolAtLeast,
                Guard.PlanDone,
                Guard.GoalMet,
                Guard.Committed {
    int MAX_CHILDREN = 8;
    int MAX_DEPTH = 8;

    /**
     * What a guard can say about the world: confirmed true, confirmed false, or not knowable yet because the evidence
     * it needs is unavailable (an unloaded position, an absent owner record, an unreadable clock). Composition follows
     * three-valued (Kleene) logic, so {@code not} of unknown stays unknown and a group never decides from missing data.
     */
    enum Truth {
        TRUE,
        FALSE,
        UNKNOWN;

        public Truth negate() {
            return this == TRUE ? FALSE : this == FALSE ? TRUE : UNKNOWN;
        }

        public static Truth all(List<Truth> values) {
            boolean unknown = false;
            for (Truth value : values) {
                if (value == FALSE) return FALSE;
                if (value == UNKNOWN) unknown = true;
            }
            return unknown ? UNKNOWN : TRUE;
        }

        public static Truth any(List<Truth> values) {
            boolean unknown = false;
            for (Truth value : values) {
                if (value == TRUE) return TRUE;
                if (value == UNKNOWN) unknown = true;
            }
            return unknown ? UNKNOWN : FALSE;
        }
    }

    /** Confirmed true only. A caller that must not act on missing evidence asks {@link #evaluate} instead. */
    boolean holds(GuardFacts facts);

    /**
     * The three-valued answer. The default keeps every guard that cannot tell the difference, and every stored guard
     * JSON, exactly as it was: a fact is unknown only where its own type can say so.
     */
    default Truth evaluate(GuardFacts facts) {
        return holds(facts) ? Truth.TRUE : Truth.FALSE;
    }

    /**
     * Evaluation within one work item's progress frame: {@code startTick} and {@code startDistance} are its baseline
     * (both in the units the facts report). A negative tick or distance means the baseline is not known, so a progress
     * guard answers {@code UNKNOWN} instead of measuring from the world clock.
     */
    default Truth evaluate(GuardFacts facts, long startTick, long startDistance) {
        return evaluate(facts);
    }

    default boolean holds(GuardFacts facts, long startTick, long startDistance) {
        return evaluate(facts, startTick, startDistance) == Truth.TRUE;
    }

    /**
     * Plan ids this guard asks about, so the queue keeps the archive that answers them for as long as the reference
     * exists. Empty for every guard that names no plan.
     */
    default Set<Long> referencedPlanIds() {
        return Set.of();
    }

    /** Goal ids this guard asks about, so the goal record that answers them outlives the work depending on it. */
    default Set<Long> referencedGoalIds() {
        return Set.of();
    }

    String describe();

    JsonObject toJson();

    static Optional<Guard> parse(JsonObject json) {
        return parse(json, 1);
    }

    /** Every guard type this parser accepts, with the exact fields each one may carry and its required ones. */
    public static List<GuardField> fieldVocabulary() {
        return VOCABULARY;
    }

    /** One guard type: the keys it reads, which are required strings, and which integers are mandatory. */
    public record GuardField(
            String type,
            Set<String> keys,
            Set<String> requiredStrings,
            Set<String> requiredIntegers,
            Set<String> optionalIntegers) {

        /** True when {@code key} is one of the fields a document of this type may carry. */
        public boolean allows(String key) {
            return keys.contains(key);
        }

        /** The fields that hold an integer; a non-integer value in one of them is a shape error. */
        public Set<String> integerKeys() {
            Set<String> all = new HashSet<>(requiredIntegers);
            all.addAll(optionalIntegers);
            return Set.copyOf(all);
        }
    }

    /**
     * The single source of truth for a guard's JSON shape, kept beside {@link #parse}. {@link QueueParser} validates
     * plan documents against it and the planner prompt lists the same vocabulary, so a guard the runtime evaluates can
     * never be refused by a stale hand-written whitelist.
     */
    List<GuardField> VOCABULARY = List.of(
            new GuardField("has_item", Set.of("type", "item", "count"), Set.of("item"), Set.of(), Set.of("count")),
            new GuardField("inventory_space", Set.of("type", "slots"), Set.of(), Set.of(), Set.of("slots")),
            new GuardField("health_at_least", Set.of("type", "percent"), Set.of(), Set.of(), Set.of("percent")),
            new GuardField("owner_within", Set.of("type", "blocks"), Set.of(), Set.of(), Set.of("blocks")),
            new GuardField(
                    "block_within",
                    Set.of("type", "block", "radius", "count"),
                    Set.of("block"),
                    Set.of(),
                    Set.of("radius", "count")),
            new GuardField("dimension", Set.of("type", "dimension"), Set.of("dimension"), Set.of(), Set.of()),
            new GuardField("all_of", Set.of("type", "conditions"), Set.of(), Set.of(), Set.of()),
            new GuardField("any_of", Set.of("type", "conditions"), Set.of(), Set.of(), Set.of()),
            new GuardField("not", Set.of("type", "condition"), Set.of(), Set.of(), Set.of()),
            new GuardField(
                    "block_in_front",
                    Set.of("type", "block", "distance"),
                    Set.of("block"),
                    Set.of(),
                    Set.of("distance")),
            new GuardField("biome", Set.of("type", "biome"), Set.of("biome"), Set.of(), Set.of()),
            new GuardField("fluid_ahead", Set.of("type"), Set.of(), Set.of(), Set.of()),
            new GuardField("distance_travelled", Set.of("type", "blocks"), Set.of(), Set.of("blocks"), Set.of()),
            new GuardField("time_elapsed", Set.of("type", "ticks"), Set.of(), Set.of("ticks"), Set.of()),
            new GuardField("delivered", Set.of("type", "item", "count"), Set.of("item"), Set.of("count"), Set.of()),
            new GuardField(
                    "handed_over",
                    Set.of("type", "item", "count", "after"),
                    Set.of("item"),
                    Set.of("count", "after"),
                    Set.of()),
            new GuardField(
                    "picked_up",
                    Set.of("type", "item", "count", "after"),
                    Set.of("item"),
                    Set.of("count", "after"),
                    Set.of()),
            new GuardField("possesses", Set.of("type", "item", "count"), Set.of("item"), Set.of("count"), Set.of()),
            new GuardField(
                    "block_at",
                    Set.of("type", "block", "x", "y", "z", "dimension"),
                    Set.of("block"),
                    Set.of("x", "y", "z"),
                    Set.of()),
            new GuardField("owner_online", Set.of("type"), Set.of(), Set.of(), Set.of()),
            new GuardField("owner_offline", Set.of("type"), Set.of(), Set.of(), Set.of()),
            new GuardField("daytime", Set.of("type"), Set.of(), Set.of(), Set.of()),
            new GuardField("nighttime", Set.of("type"), Set.of(), Set.of(), Set.of()),
            new GuardField("weather", Set.of("type", "weather"), Set.of("weather"), Set.of(), Set.of()),
            new GuardField("food_at_least", Set.of("type", "points"), Set.of(), Set.of("points"), Set.of()),
            new GuardField("xp_at_least", Set.of("type", "levels"), Set.of(), Set.of("levels"), Set.of()),
            new GuardField(
                    "station_within",
                    Set.of("type", "station", "radius"),
                    Set.of("station"),
                    Set.of("radius"),
                    Set.of()),
            new GuardField("tool_at_least", Set.of("type", "block"), Set.of("block"), Set.of(), Set.of()),
            new GuardField("plan_done", Set.of("type", "plan"), Set.of(), Set.of("plan"), Set.of()),
            new GuardField("goal_met", Set.of("type", "goal"), Set.of(), Set.of("goal"), Set.of()),
            new GuardField(
                    "committed",
                    Set.of("type", "kind", "dimension", "x", "y", "z"),
                    Set.of("kind", "dimension"),
                    Set.of(),
                    Set.of("x", "y", "z")));

    /** The field shape of a guard type, or empty for an unknown type. */
    public static Optional<GuardField> field(String type) {
        for (GuardField field : VOCABULARY) {
            if (field.type().equals(type)) return Optional.of(field);
        }
        return Optional.empty();
    }

    private static Optional<Guard> parse(JsonObject json, int depth) {
        if (json == null
                || depth > MAX_DEPTH
                || !json.has("type")
                || !json.get("type").isJsonPrimitive()
                || !json.getAsJsonPrimitive("type").isString()) {
            return Optional.empty();
        }
        try {
            String type = json.get("type").getAsString();
            return switch (type) {
                case "has_item" -> Optional.of(new HasItem(string(json, "item"), integer(json, "count", 1)));
                case "inventory_space" -> Optional.of(new InventorySpace(integer(json, "slots", 1)));
                case "health_at_least" -> Optional.of(new HealthAtLeast(integer(json, "percent", 50)));
                case "owner_within" -> Optional.of(new OwnerWithin(integer(json, "blocks", 16)));
                case "block_within" ->
                    Optional.of(new BlockWithin(
                            string(json, "block"), integer(json, "radius", 16), integer(json, "count", 1)));
                case "dimension" -> Optional.of(new InDimension(string(json, "dimension")));
                case "all_of" -> parseGroup(json, depth, true);
                case "any_of" -> parseGroup(json, depth, false);
                case "not" -> parseNot(json, depth);
                case "block_in_front" -> {
                    if (!onlyKeys(json, "type", "block", "distance")) yield Optional.empty();
                    yield Optional.of(
                            new BlockInFront(strictString(json, "block"), strictInteger(json, "distance", 1)));
                }
                case "biome" -> {
                    if (!onlyKeys(json, "type", "biome")) yield Optional.empty();
                    yield Optional.of(new InBiome(strictString(json, "biome")));
                }
                case "fluid_ahead" -> onlyKeys(json, "type") ? Optional.of(new FluidAhead()) : Optional.empty();
                case "distance_travelled" -> {
                    if (!onlyKeys(json, "type", "blocks")) yield Optional.empty();
                    yield Optional.of(new DistanceTravelled(strictInteger(json, "blocks")));
                }
                case "time_elapsed" -> {
                    if (!onlyKeys(json, "type", "ticks")) yield Optional.empty();
                    yield Optional.of(new TimeElapsed(strictLong(json, "ticks")));
                }
                case "delivered" ->
                    Optional.of(new OwnerHasAtLeast(strictString(json, "item"), strictInteger(json, "count")));
                case "handed_over" -> {
                    if (!onlyKeys(json, "type", "item", "count", "after")) yield Optional.empty();
                    yield Optional.of(new HandedOver(
                            strictString(json, "item"), strictInteger(json, "count"), strictLong(json, "after")));
                }
                case "picked_up" -> {
                    if (!onlyKeys(json, "type", "item", "count", "after")) yield Optional.empty();
                    yield Optional.of(new PickedUp(
                            strictString(json, "item"), strictInteger(json, "count"), strictLong(json, "after")));
                }
                case "possesses" -> {
                    if (!onlyKeys(json, "type", "item", "count")) yield Optional.empty();
                    yield Optional.of(new Possesses(strictString(json, "item"), strictInteger(json, "count")));
                }
                case "block_at" -> {
                    // The world is optional so every document written before it existed still parses.
                    if (!onlyKeys(json, "type", "block", "x", "y", "z")
                            && !onlyKeys(json, "type", "block", "x", "y", "z", "dimension")) yield Optional.empty();
                    yield Optional.of(
                            json.has("dimension")
                                    ? new BlockAt(
                                            strictString(json, "block"),
                                            strictInteger(json, "x"),
                                            strictInteger(json, "y"),
                                            strictInteger(json, "z"),
                                            strictString(json, "dimension"))
                                    : new BlockAt(
                                            strictString(json, "block"),
                                            strictInteger(json, "x"),
                                            strictInteger(json, "y"),
                                            strictInteger(json, "z")));
                }
                case "owner_online" -> onlyKeys(json, "type") ? Optional.of(new OwnerOnline()) : Optional.empty();
                case "owner_offline" -> onlyKeys(json, "type") ? Optional.of(new OwnerOffline()) : Optional.empty();
                case "daytime" -> onlyKeys(json, "type") ? Optional.of(new Daytime()) : Optional.empty();
                case "nighttime" -> onlyKeys(json, "type") ? Optional.of(new Nighttime()) : Optional.empty();
                case "weather" ->
                    onlyKeys(json, "type", "weather")
                            ? Optional.of(new WeatherIs(strictString(json, "weather")))
                            : Optional.empty();
                case "food_at_least" ->
                    onlyKeys(json, "type", "points")
                            ? Optional.of(new FoodAtLeast(strictInteger(json, "points")))
                            : Optional.empty();
                case "xp_at_least" ->
                    onlyKeys(json, "type", "levels")
                            ? Optional.of(new XpAtLeast(strictInteger(json, "levels")))
                            : Optional.empty();
                case "station_within" ->
                    onlyKeys(json, "type", "station", "radius")
                            ? Optional.of(
                                    new StationWithin(strictString(json, "station"), strictInteger(json, "radius")))
                            : Optional.empty();
                case "tool_at_least" ->
                    onlyKeys(json, "type", "block")
                            ? Optional.of(new ToolAtLeast(strictString(json, "block")))
                            : Optional.empty();
                case "plan_done" ->
                    onlyKeys(json, "type", "plan")
                            ? Optional.of(new PlanDone(strictLong(json, "plan")))
                            : Optional.empty();
                case "goal_met" ->
                    onlyKeys(json, "type", "goal")
                            ? Optional.of(new GoalMet(strictLong(json, "goal")))
                            : Optional.empty();
                case "committed" ->
                    onlyKeys(json, "type", "kind", "dimension", "x", "y", "z")
                            ? Optional.of(new Committed(
                                    CommittedEvent.Kind.valueOf(
                                            strictString(json, "kind").toUpperCase(java.util.Locale.ROOT)),
                                    strictString(json, "dimension"),
                                    strictInteger(json, "x", 0),
                                    strictInteger(json, "y", 0),
                                    strictInteger(json, "z", 0)))
                            : Optional.empty();
                default -> Optional.empty();
            };
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    private static Optional<Guard> parseGroup(JsonObject json, int depth, boolean all) {
        if (!onlyKeys(json, "type", "conditions")
                || !json.has("conditions")
                || !json.get("conditions").isJsonArray()) {
            return Optional.empty();
        }
        JsonArray rows = json.getAsJsonArray("conditions");
        if (rows.isEmpty() || rows.size() > MAX_CHILDREN) return Optional.empty();
        List<Guard> children = new ArrayList<>(rows.size());
        for (JsonElement row : rows) {
            if (!row.isJsonObject()) return Optional.empty();
            Optional<Guard> child = parse(row.getAsJsonObject(), depth + 1);
            if (child.isEmpty()) return Optional.empty();
            children.add(child.get());
        }
        return Optional.of(all ? new AllOf(children) : new AnyOf(children));
    }

    private static Optional<Guard> parseNot(JsonObject json, int depth) {
        if (!onlyKeys(json, "type", "condition")
                || !json.has("condition")
                || !json.get("condition").isJsonObject()) {
            return Optional.empty();
        }
        return parse(json.getAsJsonObject("condition"), depth + 1).map(Not::new);
    }

    private static boolean onlyKeys(JsonObject json, String... keys) {
        if (json.size() != keys.length) return false;
        for (String key : keys) if (!json.has(key)) return false;
        return true;
    }

    private static int depth(Guard guard) {
        if (guard instanceof AllOf group)
            return 1 + group.conditions().stream().mapToInt(Guard::depth).max().orElse(0);
        if (guard instanceof AnyOf group)
            return 1 + group.conditions().stream().mapToInt(Guard::depth).max().orElse(0);
        if (guard instanceof Not not) return 1 + depth(not.condition());
        return 1;
    }

    private static List<Guard> children(List<Guard> source) {
        List<Guard> copy = source == null ? List.of() : List.copyOf(source);
        if (copy.isEmpty()
                || copy.size() > MAX_CHILDREN
                || 1 + copy.stream().mapToInt(Guard::depth).max().orElse(0) > MAX_DEPTH) {
            throw new IllegalArgumentException("condition depth or child count");
        }
        return copy;
    }

    private static int integer(JsonObject json, String name, int fallback) {
        return !json.has(name) || json.get(name).isJsonNull()
                ? fallback
                : json.get(name).getAsInt();
    }

    private static String string(JsonObject json, String name) {
        if (!json.has(name) || json.get(name).isJsonNull()) throw new IllegalArgumentException("missing " + name);
        return json.get(name).getAsString();
    }

    private static String strictString(JsonObject json, String name) {
        JsonElement value = json.get(name);
        if (value == null
                || !value.isJsonPrimitive()
                || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("invalid " + name);
        }
        String result = value.getAsString();
        if (result.isBlank()) throw new IllegalArgumentException("blank " + name);
        return result;
    }

    private static int strictInteger(JsonObject json, String name) {
        return strictInteger(json, name, Integer.MIN_VALUE);
    }

    private static int strictInteger(JsonObject json, String name, int fallback) {
        if (!json.has(name)) {
            if (fallback != Integer.MIN_VALUE) return fallback;
            throw new IllegalArgumentException("missing " + name);
        }
        JsonElement value = json.get(name);
        if (value == null
                || !value.isJsonPrimitive()
                || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("invalid " + name);
        }
        double number = value.getAsDouble();
        if (number != Math.rint(number) || number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("invalid " + name);
        }
        return (int) number;
    }

    private static long strictLong(JsonObject json, String name) {
        JsonElement value = json.get(name);
        if (value == null
                || !value.isJsonPrimitive()
                || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("invalid " + name);
        }
        double number = value.getAsDouble();
        if (number != Math.rint(number) || number < Long.MIN_VALUE || number > Long.MAX_VALUE) {
            throw new IllegalArgumentException("invalid " + name);
        }
        return (long) number;
    }

    private static String id(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("blank id");
        return value;
    }

    private static JsonObject json(String type) {
        JsonObject json = new JsonObject();
        json.addProperty("type", type);
        return json;
    }

    record HasItem(String item, int count) implements Guard {
        public HasItem {
            item = id(item);
            if (count < 1) throw new IllegalArgumentException("count");
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return facts.countItems(item) >= count;
        }

        @Override
        public String describe() {
            return count + " " + item;
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("has_item");
            j.addProperty("item", item);
            j.addProperty("count", count);
            return j;
        }
    }

    record InventorySpace(int slots) implements Guard {
        public InventorySpace {
            if (slots < 1) throw new IllegalArgumentException("slots");
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return facts.emptySlots() >= slots;
        }

        @Override
        public String describe() {
            return slots + " empty slots";
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("inventory_space");
            j.addProperty("slots", slots);
            return j;
        }
    }

    record HealthAtLeast(int percent) implements Guard {
        public HealthAtLeast {
            if (percent < 1 || percent > 100) throw new IllegalArgumentException("percent");
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return facts.healthFraction() * 100 >= percent;
        }

        @Override
        public String describe() {
            return "health at least " + percent + "%";
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("health_at_least");
            j.addProperty("percent", percent);
            return j;
        }
    }

    record OwnerWithin(int blocks) implements Guard {
        public OwnerWithin {
            if (blocks < 1 || blocks > 256) throw new IllegalArgumentException("blocks");
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return facts.ownerDistance() >= 0 && facts.ownerDistance() <= blocks;
        }

        @Override
        public String describe() {
            return "owner within " + blocks + " blocks";
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("owner_within");
            j.addProperty("blocks", blocks);
            return j;
        }
    }

    record BlockWithin(String block, int radius, int count) implements Guard {
        public BlockWithin {
            block = id(block);
            if (radius < 1 || radius > 32 || count < 1 || count > 256)
                throw new IllegalArgumentException("block range");
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return Truth.TRUE == evaluate(facts);
        }

        @Override
        public Truth evaluate(GuardFacts facts) {
            Boolean found = facts.hasBlocksOrNull(block, radius, count);
            return found == null ? Truth.UNKNOWN : found ? Truth.TRUE : Truth.FALSE;
        }

        @Override
        public String describe() {
            return count + " " + block + " within " + radius + " blocks";
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("block_within");
            j.addProperty("block", block);
            j.addProperty("radius", radius);
            j.addProperty("count", count);
            return j;
        }
    }

    record InDimension(String dimension) implements Guard {
        public InDimension {
            dimension = id(dimension);
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return dimension.equals(facts.dimension());
        }

        @Override
        public Truth evaluate(GuardFacts facts) {
            String observed = facts.dimension();
            if (observed == null || observed.isBlank()) return Truth.UNKNOWN;
            return dimension.equals(observed) ? Truth.TRUE : Truth.FALSE;
        }

        @Override
        public String describe() {
            return "in " + dimension;
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("dimension");
            j.addProperty("dimension", dimension);
            return j;
        }
    }

    record AllOf(List<Guard> conditions) implements Guard {
        public AllOf {
            conditions = children(conditions);
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return conditions.stream().allMatch(g -> g.holds(facts));
        }

        @Override
        public Truth evaluate(GuardFacts facts) {
            return Truth.all(conditions.stream().map(g -> g.evaluate(facts)).toList());
        }

        @Override
        public Truth evaluate(GuardFacts facts, long startTick, long startDistance) {
            return Truth.all(conditions.stream()
                    .map(g -> g.evaluate(facts, startTick, startDistance))
                    .toList());
        }

        @Override
        public Set<Long> referencedPlanIds() {
            Set<Long> ids = new HashSet<>();
            conditions.forEach(g -> ids.addAll(g.referencedPlanIds()));
            return Set.copyOf(ids);
        }

        @Override
        public Set<Long> referencedGoalIds() {
            Set<Long> ids = new HashSet<>();
            conditions.forEach(g -> ids.addAll(g.referencedGoalIds()));
            return Set.copyOf(ids);
        }

        @Override
        public String describe() {
            return "all of " + conditions.stream().map(Guard::describe).toList();
        }

        @Override
        public JsonObject toJson() {
            return groupJson("all_of", conditions);
        }
    }

    record AnyOf(List<Guard> conditions) implements Guard {
        public AnyOf {
            conditions = children(conditions);
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return conditions.stream().anyMatch(g -> g.holds(facts));
        }

        @Override
        public Truth evaluate(GuardFacts facts) {
            return Truth.any(conditions.stream().map(g -> g.evaluate(facts)).toList());
        }

        @Override
        public Truth evaluate(GuardFacts facts, long startTick, long startDistance) {
            return Truth.any(conditions.stream()
                    .map(g -> g.evaluate(facts, startTick, startDistance))
                    .toList());
        }

        @Override
        public Set<Long> referencedPlanIds() {
            Set<Long> ids = new HashSet<>();
            conditions.forEach(g -> ids.addAll(g.referencedPlanIds()));
            return Set.copyOf(ids);
        }

        @Override
        public Set<Long> referencedGoalIds() {
            Set<Long> ids = new HashSet<>();
            conditions.forEach(g -> ids.addAll(g.referencedGoalIds()));
            return Set.copyOf(ids);
        }

        @Override
        public String describe() {
            return "any of " + conditions.stream().map(Guard::describe).toList();
        }

        @Override
        public JsonObject toJson() {
            return groupJson("any_of", conditions);
        }
    }

    record Not(Guard condition) implements Guard {
        public Not {
            if (condition == null || 1 + depth(condition) > MAX_DEPTH)
                throw new IllegalArgumentException("condition depth");
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return condition.evaluate(facts) == Truth.FALSE;
        }

        @Override
        public Truth evaluate(GuardFacts facts) {
            return condition.evaluate(facts).negate();
        }

        @Override
        public Truth evaluate(GuardFacts facts, long startTick, long startDistance) {
            return condition.evaluate(facts, startTick, startDistance).negate();
        }

        @Override
        public Set<Long> referencedPlanIds() {
            return condition.referencedPlanIds();
        }

        @Override
        public Set<Long> referencedGoalIds() {
            return condition.referencedGoalIds();
        }

        @Override
        public String describe() {
            return "not (" + condition.describe() + ")";
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("not");
            j.add("condition", condition.toJson());
            return j;
        }
    }

    record BlockInFront(String block, int distance) implements Guard {
        public BlockInFront {
            block = id(block);
            if (distance < 1 || distance > 8) throw new IllegalArgumentException("distance");
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return facts.blockInFront(block, distance);
        }

        @Override
        public String describe() {
            return block + " in front within " + distance + " blocks";
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("block_in_front");
            j.addProperty("block", block);
            j.addProperty("distance", distance);
            return j;
        }
    }

    record InBiome(String biome) implements Guard {
        public InBiome {
            biome = id(biome);
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return biome.equals(facts.biome());
        }

        @Override
        public Truth evaluate(GuardFacts facts) {
            String observed = facts.biome();
            if (observed == null || observed.isBlank()) return Truth.UNKNOWN;
            return biome.equals(observed) ? Truth.TRUE : Truth.FALSE;
        }

        @Override
        public String describe() {
            return "in biome " + biome;
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("biome");
            j.addProperty("biome", biome);
            return j;
        }
    }

    record FluidAhead() implements Guard {
        @Override
        public boolean holds(GuardFacts facts) {
            return facts.fluidAhead();
        }

        @Override
        public String describe() {
            return "fluid ahead";
        }

        @Override
        public JsonObject toJson() {
            return json("fluid_ahead");
        }
    }

    record DistanceTravelled(int blocks) implements Guard {
        public DistanceTravelled {
            if (blocks < 1 || blocks > 16384) throw new IllegalArgumentException("blocks");
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return facts.distanceTravelled() >= blocks;
        }

        @Override
        public Truth evaluate(GuardFacts facts, long startTick, long startDistance) {
            long odometer = facts.travelledMilliBlocks();
            if (startDistance < 0 || odometer < 0 || odometer < startDistance) return Truth.UNKNOWN;
            return (odometer - startDistance) / 1000 >= blocks ? Truth.TRUE : Truth.FALSE;
        }

        @Override
        public String describe() {
            return "travelled at least " + blocks + " blocks";
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("distance_travelled");
            j.addProperty("blocks", blocks);
            return j;
        }
    }

    record TimeElapsed(long ticks) implements Guard {
        public TimeElapsed {
            if (ticks < 1 || ticks > 24000) throw new IllegalArgumentException("ticks");
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return facts.timeElapsed() >= ticks;
        }

        @Override
        public Truth evaluate(GuardFacts facts, long startTick, long startDistance) {
            long now = facts.simulationTick();
            // A baseline the clock has not reached yet means the reading was lost, not that no time has passed.
            if (startTick < 0 || now < startTick) return Truth.UNKNOWN;
            return now - startTick >= ticks ? Truth.TRUE : Truth.FALSE;
        }

        @Override
        public String describe() {
            return "at least " + ticks + " ticks elapsed";
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("time_elapsed");
            j.addProperty("ticks", ticks);
            return j;
        }
    }

    record OwnerHasAtLeast(String item, int count) implements Guard {
        public OwnerHasAtLeast {
            item = id(item);
            if (count < 1) throw new IllegalArgumentException("count");
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return facts.ownerCountItems(item) >= count;
        }

        @Override
        public String describe() {
            return "deliver " + count + " " + item + " to the owner";
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("delivered");
            j.addProperty("item", item);
            j.addProperty("count", count);
            return j;
        }
    }

    /**
     * A hand-over the companion itself recorded after the goal was created. Pre-existing owner stock and drops from
     * before the order prove nothing, so the owner's inventory is never consulted.
     */
    record HandedOver(String item, int count, long afterTick) implements Guard {
        public HandedOver {
            item = id(item);
            if (count < 1) throw new IllegalArgumentException("count");
            if (afterTick < -1) throw new IllegalArgumentException("after");
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return facts.handedOverItems(item, afterTick) >= count;
        }

        @Override
        public String describe() {
            return "hand over " + count + " " + item + " to the owner";
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("handed_over");
            j.addProperty("item", item);
            j.addProperty("count", count);
            j.addProperty("after", afterTick);
            return j;
        }
    }

    /** A hand-over the owner actually picked up: the drop is gone and the matching count is in their inventory. */
    record PickedUp(String item, int count, long afterTick) implements Guard {
        public PickedUp {
            item = id(item);
            if (count < 1) throw new IllegalArgumentException("count");
            if (afterTick < -1) throw new IllegalArgumentException("after");
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return facts.pickedUpItems(item, afterTick) >= count;
        }

        @Override
        public String describe() {
            return "the owner picks up " + count + " " + item;
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("picked_up");
            j.addProperty("item", item);
            j.addProperty("count", count);
            j.addProperty("after", afterTick);
            return j;
        }
    }

    /** An explicit "do I have X" question: the owner's own inventory, with no delivery credit. */
    record Possesses(String item, int count) implements Guard {
        public Possesses {
            item = id(item);
            if (count < 1) throw new IllegalArgumentException("count");
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return facts.ownerOwnedItems(item) >= count;
        }

        @Override
        public String describe() {
            return "the owner holds " + count + " " + item;
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("possesses");
            j.addProperty("item", item);
            j.addProperty("count", count);
            return j;
        }
    }

    /**
     * One exact position. The optional {@code dimension} names the world the block must be in: the same coordinates
     * in another dimension are a different place, so a guard that names a world can never be proved from outside it.
     * A guard without a dimension keeps the older meaning — the place in whatever world the companion is in.
     */
    record BlockAt(String block, int x, int y, int z, String dimension) implements Guard {
        public BlockAt {
            block = id(block);
            coordinates(x, y, z);
            // Empty means no world was ever named; a non-empty name is normalized like every other id.
            dimension = dimension == null || dimension.isBlank() ? "" : id(dimension.strip());
        }

        /** A position with no world attached; every document written before the dimension existed reads this way. */
        public BlockAt(String block, int x, int y, int z) {
            this(block, x, y, z, "");
        }

        /** Whether this guard names the world it checks, so a caller can require that the worlds match. */
        public boolean bindsDimension() {
            return !dimension.isBlank();
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return bindsDimension() && !worldMatches(facts) ? false : facts.blockAt(block, x, y, z);
        }

        @Override
        public Truth evaluate(GuardFacts facts) {
            // A block in another world is not visible from here: unknown, never a confirmed absence.
            if (bindsDimension() && !worldMatches(facts)) return Truth.UNKNOWN;
            Boolean known = facts.blockAtOrNull(block, x, y, z);
            return known == null ? Truth.UNKNOWN : known ? Truth.TRUE : Truth.FALSE;
        }

        private boolean worldMatches(GuardFacts facts) {
            return dimension.equals(facts.dimension());
        }

        @Override
        public String describe() {
            return block + " at " + x + " " + y + " " + z + (bindsDimension() ? " in " + dimension : "");
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("block_at");
            j.addProperty("block", block);
            j.addProperty("x", x);
            j.addProperty("y", y);
            j.addProperty("z", z);
            if (bindsDimension()) j.addProperty("dimension", dimension);
            return j;
        }
    }

    record OwnerOnline() implements Guard {
        @Override
        public boolean holds(GuardFacts facts) {
            return Boolean.TRUE.equals(facts.ownerOnline());
        }

        @Override
        public Truth evaluate(GuardFacts facts) {
            Boolean online = facts.ownerOnline();
            return online == null ? Truth.UNKNOWN : online ? Truth.TRUE : Truth.FALSE;
        }

        @Override
        public String describe() {
            return "owner online";
        }

        @Override
        public JsonObject toJson() {
            return json("owner_online");
        }
    }

    record OwnerOffline() implements Guard {
        @Override
        public boolean holds(GuardFacts facts) {
            // Unknown is not offline: only an explicit false satisfies the guard.
            return Boolean.FALSE.equals(facts.ownerOnline());
        }

        @Override
        public Truth evaluate(GuardFacts facts) {
            Boolean online = facts.ownerOnline();
            return online == null ? Truth.UNKNOWN : online ? Truth.FALSE : Truth.TRUE;
        }

        @Override
        public String describe() {
            return "owner offline";
        }

        @Override
        public JsonObject toJson() {
            return json("owner_offline");
        }
    }

    record Daytime() implements Guard {
        @Override
        public boolean holds(GuardFacts facts) {
            return Boolean.TRUE.equals(facts.daytime());
        }

        @Override
        public Truth evaluate(GuardFacts facts) {
            Boolean day = facts.daytime();
            return day == null ? Truth.UNKNOWN : day ? Truth.TRUE : Truth.FALSE;
        }

        @Override
        public String describe() {
            return "daytime";
        }

        @Override
        public JsonObject toJson() {
            return json("daytime");
        }
    }

    record Nighttime() implements Guard {
        @Override
        public boolean holds(GuardFacts facts) {
            return Boolean.FALSE.equals(facts.daytime());
        }

        @Override
        public Truth evaluate(GuardFacts facts) {
            Boolean day = facts.daytime();
            return day == null ? Truth.UNKNOWN : day ? Truth.FALSE : Truth.TRUE;
        }

        @Override
        public String describe() {
            return "nighttime";
        }

        @Override
        public JsonObject toJson() {
            return json("nighttime");
        }
    }

    record WeatherIs(String weather) implements Guard {
        /** The bounded weather vocabulary; an unknown value is a parse error, not a silent false. */
        public static final List<String> WEATHER = List.of("clear", "rain", "thunder");

        public WeatherIs {
            weather = id(weather);
            if (!WEATHER.contains(weather)) throw new IllegalArgumentException("weather");
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return weather.equals(facts.weather());
        }

        @Override
        public Truth evaluate(GuardFacts facts) {
            String observed = facts.weather();
            if (observed == null || observed.isBlank()) return Truth.UNKNOWN;
            return weather.equals(observed) ? Truth.TRUE : Truth.FALSE;
        }

        @Override
        public String describe() {
            return "weather " + weather;
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("weather");
            j.addProperty("weather", weather);
            return j;
        }
    }

    record FoodAtLeast(int points) implements Guard {
        public FoodAtLeast {
            if (points < 0 || points > 20) throw new IllegalArgumentException("points");
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return facts.foodLevel() >= points;
        }

        @Override
        public Truth evaluate(GuardFacts facts) {
            int level = facts.foodLevel();
            if (level < 0) return Truth.UNKNOWN;
            return level >= points ? Truth.TRUE : Truth.FALSE;
        }

        @Override
        public String describe() {
            return "food at least " + points;
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("food_at_least");
            j.addProperty("points", points);
            return j;
        }
    }

    record XpAtLeast(int levels) implements Guard {
        public XpAtLeast {
            if (levels < 0 || levels > 10_000) throw new IllegalArgumentException("levels");
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return facts.xpLevel() >= levels;
        }

        @Override
        public Truth evaluate(GuardFacts facts) {
            int level = facts.xpLevel();
            if (level < 0) return Truth.UNKNOWN;
            return level >= levels ? Truth.TRUE : Truth.FALSE;
        }

        @Override
        public String describe() {
            return "xp at least " + levels;
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("xp_at_least");
            j.addProperty("levels", levels);
            return j;
        }
    }

    record StationWithin(String station, int radius) implements Guard {
        public StationWithin {
            station = id(station);
            if (radius < 1 || radius > 32) throw new IllegalArgumentException("radius");
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return Boolean.TRUE.equals(facts.stationWithin(station, radius));
        }

        @Override
        public Truth evaluate(GuardFacts facts) {
            Boolean found = facts.stationWithin(station, radius);
            return found == null ? Truth.UNKNOWN : found ? Truth.TRUE : Truth.FALSE;
        }

        @Override
        public String describe() {
            return station + " within " + radius + " blocks";
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("station_within");
            j.addProperty("station", station);
            j.addProperty("radius", radius);
            return j;
        }
    }

    record ToolAtLeast(String block) implements Guard {
        public ToolAtLeast {
            block = id(block);
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return Boolean.TRUE.equals(facts.canHarvest(block));
        }

        @Override
        public Truth evaluate(GuardFacts facts) {
            Boolean able = facts.canHarvest(block);
            return able == null ? Truth.UNKNOWN : able ? Truth.TRUE : Truth.FALSE;
        }

        @Override
        public String describe() {
            return "tool able to harvest " + block;
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("tool_at_least");
            j.addProperty("block", block);
            return j;
        }
    }

    record PlanDone(long planId) implements Guard {
        public PlanDone {
            if (planId < 1) throw new IllegalArgumentException("plan");
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return Boolean.TRUE.equals(facts.planDone(planId));
        }

        @Override
        public Truth evaluate(GuardFacts facts) {
            Boolean done = facts.planDone(planId);
            return done == null ? Truth.UNKNOWN : done ? Truth.TRUE : Truth.FALSE;
        }

        @Override
        public Set<Long> referencedPlanIds() {
            return Set.of(planId);
        }

        @Override
        public String describe() {
            return "plan #" + planId + " done";
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("plan_done");
            j.addProperty("plan", planId);
            return j;
        }
    }

    record GoalMet(long goalId) implements Guard {
        public GoalMet {
            if (goalId < 1) throw new IllegalArgumentException("goal");
        }

        @Override
        public Set<Long> referencedGoalIds() {
            return Set.of(goalId);
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return Boolean.TRUE.equals(facts.goalMet(goalId));
        }

        @Override
        public Truth evaluate(GuardFacts facts) {
            Boolean met = facts.goalMet(goalId);
            return met == null ? Truth.UNKNOWN : met ? Truth.TRUE : Truth.FALSE;
        }

        @Override
        public String describe() {
            return "goal #" + goalId + " met";
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("goal_met");
            j.addProperty("goal", goalId);
            return j;
        }
    }

    record Committed(CommittedEvent.Kind kind, String dimension, int x, int y, int z) implements Guard {
        public Committed {
            if (kind == null) throw new IllegalArgumentException("event kind");
            dimension = dimension == null ? "" : dimension.strip().toLowerCase(java.util.Locale.ROOT);
            if (dimension.isBlank() || dimension.length() > CommittedEvent.MAX_DIMENSION) {
                throw new IllegalArgumentException("event dimension");
            }
            coordinates(x, y, z);
        }

        @Override
        public boolean holds(GuardFacts facts) {
            return facts.committedEvent(kind.name(), dimension, x, y, z);
        }

        @Override
        public String describe() {
            return "committed " + kind.name().toLowerCase(java.util.Locale.ROOT) + " in " + dimension + " at " + x + " "
                    + y + " " + z;
        }

        @Override
        public JsonObject toJson() {
            JsonObject j = json("committed");
            j.addProperty("kind", kind.name());
            j.addProperty("dimension", dimension);
            j.addProperty("x", x);
            j.addProperty("y", y);
            j.addProperty("z", z);
            return j;
        }
    }

    private static void coordinates(int x, int y, int z) {
        for (int value : new int[] {x, y, z}) {
            if (value < -30_000_000 || value > 30_000_000) throw new IllegalArgumentException("position");
        }
    }

    private static JsonObject groupJson(String type, List<Guard> conditions) {
        JsonObject j = json(type);
        JsonArray rows = new JsonArray();
        conditions.forEach(g -> rows.add(g.toJson()));
        j.add("conditions", rows);
        return j;
    }
    /** Whether this guard or any nested condition needs the owner's presence in the world. */
    static boolean needsOwnerPresence(Guard guard) {
        if (guard == null) return false;
        return switch (guard) {
            case OwnerWithin ignored -> true;
            case OwnerOnline ignored -> true;
            case OwnerOffline ignored -> true;
            case AllOf group -> group.conditions().stream().anyMatch(Guard::needsOwnerPresence);
            case AnyOf group -> group.conditions().stream().anyMatch(Guard::needsOwnerPresence);
            case Not negated -> needsOwnerPresence(negated.condition());
            default -> false;
        };
    }
}
