package dev.friendai.agent.autonomy;

import com.google.gson.JsonObject;
import dev.friendai.foundation.item.Tier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** Fixed step lists for routine needs, so the companion handles them without asking the model. */
public final class ReflexPlans {
    // A 5x5 floor and roof, plus two layers of perimeter walls with a two-block doorway.
    static final int SHELTER_BLOCKS = 80;
    /** The largest count one queued obtain_item request accepts. */
    static final int MAX_OBTAIN_COUNT = 64;
    /** Scaffold dirt to gather before a felling, enough for an ordinary tall trunk in a pinch. */
    static final int FELL_SCAFFOLD_BLOCKS = 8;

    private ReflexPlans() {}

    /** The template for a reflex need, or empty when the need has none or nowhere to go. */
    public static Optional<List<ReflexStep>> plan(Need need, AutonomyFacts f, AutonomySettings s) {
        return switch (need.kind()) {
            case HUNGER -> Optional.of(f.foodPoints() > 0 ? List.of(step("eat")) : List.of(step("get_food")));
            case SLEEP -> f.homeHere().map(home -> List.of(step("go_to_place", "name", home.name()), step("sleep")));
            case FARM_CREATE ->
                f.homeHere().map(home -> List.of(step("go_to_place", "name", home.name()), farmStep(f)));
            case UNLOAD ->
                f.storageHere()
                        .or(f::homeHere)
                        .map(place -> List.of(
                                step("go_to_place", "name", place.name()),
                                step("deposit_items", "place", place.name())));
            case SHELTER ->
                f.homeHere()
                        .map(home -> List.of(step("go_to_place", "name", home.name()), step("stay")))
                        .or(() -> {
                            if (canLightInterior(f)) return Optional.of(List.of(step("light_area")));
                            if (!s.allowBuilding() || !f.self().unlitAndExposed()) return Optional.empty();
                            return shelterMaterial(f).map(material -> List.of(buildShelterStep(material)));
                        });
            case SURVIVE -> Optional.of(survivePlan(f));
            case COLLECT ->
                f.homeHere().map(home -> List.of(step("go_to_place", "name", home.name()), step("collect_smelted")));
            case LIGHT -> maintenanceLightPlan(f);
            case MAINTAIN_STORAGE -> maintenanceStoragePlan(f);
            case MAINTAIN_FARM -> maintenanceFarmPlan(f);
            case MAINTAIN_FUEL -> maintenanceFuelPlan(f);
            default -> Optional.empty();
        };
    }

    /** What to do without the model when the budget is spent, or empty when the need has no template. */
    public static Optional<List<ReflexStep>> fallback(Need need, AutonomyFacts f) {
        return switch (need.kind()) {
            case STOCK -> stockSteps(f);
            case GEAR -> gearSteps(f);
            case PROCESS -> Optional.of(List.of(step("smelt_items")));
            case FOOD -> Optional.of(List.of(step("get_food")));
            case LIGHT -> Optional.of(List.of(step("obtain_item", "item", "minecraft:torch", "count", 16)));
            case MAINTAIN_STORAGE -> maintenanceStoragePlan(f);
            case MAINTAIN_FARM -> maintenanceFarmPlan(f);
            case MAINTAIN_FUEL -> maintenanceFuelPlan(f);
            case BUILD -> buildSteps(f);
            case STORAGE -> storageSteps(f);
            case FARM ->
                f.farms().stream()
                        .filter(FarmRef::sameDimension)
                        .max(Comparator.comparingLong(FarmRef::millisSinceVisit))
                        .map(farm -> List.of(step("tend_farm", "place", farm.name())));
            default -> Optional.empty();
        };
    }

    /** The template for a need kind, for callers that only have the stored shift's kind. */
    public static Optional<List<ReflexStep>> fallback(NeedKind kind, AutonomyFacts f) {
        return fallback(new Need(kind, 50, Executor.DIRECTOR, ""), f);
    }

    private static Optional<List<ReflexStep>> maintenanceStoragePlan(AutonomyFacts f) {
        var site = f.maintenance().firstStorageSite();
        if (site == null || site.item().isBlank() || site.count() <= 0) return Optional.empty();
        JsonObject move = new JsonObject();
        move.addProperty("item", site.item());
        move.addProperty("count", site.count());
        move.addProperty("from_x", site.x());
        move.addProperty("from_y", site.y());
        move.addProperty("from_z", site.z());
        move.addProperty("to_x", site.targetX());
        move.addProperty("to_y", site.targetY());
        move.addProperty("to_z", site.targetZ());
        return Optional.of(List.of(new ReflexStep("move_items", move)));
    }

    private static Optional<List<ReflexStep>> maintenanceFarmPlan(AutonomyFacts f) {
        var site = f.maintenance().firstFarmSite();
        if (site == null || site.item().isBlank() || site.count() <= 0) return Optional.empty();
        List<ReflexStep> steps = new ArrayList<>();
        steps.add(step("obtain_item", "item", site.item(), "count", Math.min(64, site.count())));
        if (!site.place().isBlank()) steps.add(step("go_to_place", "name", site.place()));
        JsonObject farm = new JsonObject();
        farm.addProperty("radius", 4);
        farm.addProperty("till", true);
        farm.addProperty("crop", site.item());
        if (!site.place().isBlank()) farm.addProperty("place", site.place());
        steps.add(new ReflexStep("farm", farm));
        return Optional.of(List.copyOf(steps));
    }

    private static Optional<List<ReflexStep>> maintenanceFuelPlan(AutonomyFacts f) {
        var site = f.maintenance().firstFuelSite();
        if (site == null || site.item().isBlank()) return Optional.empty();
        List<ReflexStep> steps = new ArrayList<>();
        steps.add(step("obtain_item", "item", site.item(), "count", 1));
        JsonObject use = new JsonObject();
        use.addProperty("x", site.x());
        use.addProperty("y", site.y());
        use.addProperty("z", site.z());
        use.addProperty("fuel", site.item());
        steps.add(new ReflexStep("use_block", use));
        return Optional.of(List.copyOf(steps));
    }

    /** One known dark maintenance site at home: approach and place the carried torch at the exact cell. */
    private static Optional<List<ReflexStep>> maintenanceLightPlan(AutonomyFacts f) {
        var site = f.maintenance().firstDarkSite();
        if (site == null || f.count(StockKind.TORCHES) <= 0) return Optional.empty();
        JsonObject place = new JsonObject();
        place.addProperty("block", "minecraft:torch");
        place.addProperty("x", site.x());
        place.addProperty("y", site.y());
        place.addProperty("z", site.z());
        List<ReflexStep> steps = new ArrayList<>();
        f.homeHere().ifPresent(home -> steps.add(step("go_to_place", "name", home.name())));
        steps.add(new ReflexStep("place_block", place));
        return Optional.of(List.copyOf(steps));
    }

    private static List<ReflexStep> survivePlan(AutonomyFacts f) {
        List<ReflexStep> steps = new ArrayList<>();
        f.homeHere().ifPresent(home -> steps.add(step("go_to_place", "name", home.name())));
        if (f.foodPoints() > 0) {
            steps.add(step("eat"));
        }
        if (f.homeHere().isEmpty() && canLightInterior(f)) {
            steps.add(step("light_area"));
        }
        steps.add(step("stay"));
        return steps;
    }

    static ReflexStep farmStep() {
        return farmStep("minecraft:wheat_seeds");
    }

    /** A farm pass that sows the seed the companion actually carries, not a hard-coded wheat seed. */
    static ReflexStep farmStep(AutonomyFacts f) {
        return farmStep(f.self().seedItem());
    }

    private static ReflexStep farmStep(String crop) {
        JsonObject args = new JsonObject();
        args.addProperty("radius", 4);
        args.addProperty("till", true);
        args.addProperty("crop", crop);
        return new ReflexStep("farm", args);
    }

    static boolean canShelterWithoutHome(AutonomyFacts f, AutonomySettings settings) {
        return canLightInterior(f)
                || (f.self().unlitAndExposed()
                        && settings.allowBuilding()
                        && shelterMaterial(f).isPresent());
    }

    private static boolean canLightInterior(AutonomyFacts f) {
        return f.self().unlitInterior() && f.count(StockKind.TORCHES) > 0;
    }

    private static Optional<String> shelterMaterial(AutonomyFacts f) {
        if (f.self().cobblestone() >= SHELTER_BLOCKS) return Optional.of("minecraft:cobblestone");
        // One blueprint uses one family: forty oak and forty birch is not the eighty blocks a shelter needs.
        if (f.self().plankFamilyBlocks() >= SHELTER_BLOCKS)
            return Optional.of(f.self().plankBlock());
        return Optional.empty();
    }

    /** A simple house built from one material; BuildTask remembers it as a home. */
    static ReflexStep buildShelterStep(String material) {
        return buildShelterStep(material, false);
    }

    private static ReflexStep buildShelterStep(String material, boolean gather) {
        JsonObject args = new JsonObject();
        args.addProperty("blueprint", """
                {"name":"shelter","palette":{"B":"%s","A":"minecraft:air"},"ops":[
                  {"op":"box","from":[0,0,0],"to":[4,0,4],"block":"B"},
                  {"op":"walls","from":[0,1,0],"to":[4,2,4],"block":"B"},
                  {"op":"box","from":[2,1,4],"to":[2,2,4],"block":"A"},
                  {"op":"box","from":[0,3,0],"to":[4,3,4],"block":"B"}
                ]}
                """.formatted(material));
        if (gather) args.addProperty("gather", true);
        return new ReflexStep("build_structure", args);
    }

    /**
     * A shelter when the bag can already pay for it; otherwise gather the missing material first, choosing cobblestone
     * with a pickaxe and oak planks by hand. One queued obtain stays within the schema's 64-item maximum, and the build
     * gathers whatever stock remains past that chunk so a spent budget still leaves progress in the bag.
     */
    private static Optional<List<ReflexStep>> buildSteps(AutonomyFacts f) {
        Optional<String> material = shelterMaterial(f);
        if (material.isPresent()) {
            return Optional.of(List.of(buildShelterStep(material.get())));
        }
        boolean cobble = f.pickaxe().ordinal() >= Tier.WOOD.ordinal();
        String chosen = cobble ? "minecraft:cobblestone" : f.self().plankBlock();
        // The selected family's own count decides: mixed families summing past the threshold still leave this
        // blueprint short, so the gather must cover what the chosen material is actually missing.
        int carried = cobble ? f.self().cobblestone() : f.self().plankFamilyBlocks();
        int chunkTarget = Math.min(SHELTER_BLOCKS, MAX_OBTAIN_COUNT);
        List<ReflexStep> steps = new ArrayList<>();
        if (carried < chunkTarget) {
            JsonObject args = new JsonObject();
            args.addProperty("item", chosen);
            args.addProperty("count", chunkTarget);
            steps.add(new ReflexStep("obtain_item", args));
        }
        steps.add(buildShelterStep(chosen, true));
        return Optional.of(List.copyOf(steps));
    }

    /** A chest brought to the home place, or placed beside the companion when no home is known yet. */
    private static Optional<List<ReflexStep>> storageSteps(AutonomyFacts f) {
        ReflexStep obtain = step("obtain_item", "item", "minecraft:chest", "count", 1);
        ReflexStep place = step("place_block", "block", "minecraft:chest");
        return Optional.of(f.homeHere()
                .map(home -> List.of(step("go_to_place", "name", home.name()), obtain, place))
                .orElseGet(() -> List.of(obtain, place)));
    }

    /** Gets the item the stage is short of, one step per kind, so a spent budget still moves the ladder. */
    private static Optional<List<ReflexStep>> stockSteps(AutonomyFacts f) {
        List<ReflexStep> steps = new ArrayList<>();
        ProgressionLadder.missingStock(f).forEach((kind, missing) -> {
            if (kind == StockKind.LOGS) {
                // A tall trunk needs dirt or cobblestone to climb; gathering it first keeps the felling from
                // refusing itself on an empty bag.
                int missingScaffold = FELL_SCAFFOLD_BLOCKS - f.self().scaffoldBlocks();
                if (missingScaffold > 0) {
                    steps.add(step("obtain_item", "item", "minecraft:dirt", "count", missingScaffold));
                }
                steps.add(step("fell_tree"));
                return;
            }
            kind.itemId().ifPresent(id -> {
                JsonObject args = new JsonObject();
                args.addProperty("item", id);
                args.addProperty("count", Math.max(1, Math.min(64, missing)));
                steps.add(new ReflexStep("obtain_item", args));
            });
        });
        return steps.isEmpty() ? Optional.empty() : Optional.of(List.copyOf(steps));
    }

    /** Asks for the missing tool, armor or station, so a spent budget still closes the ladder gap. */
    private static Optional<List<ReflexStep>> gearSteps(AutonomyFacts f) {
        List<ReflexStep> steps = new ArrayList<>();
        for (String item : ProgressionLadder.missingGearItemIds(f)) {
            steps.add(step("obtain_item", "item", item, "count", 1));
        }
        return steps.isEmpty() ? Optional.empty() : Optional.of(List.copyOf(steps));
    }

    private static ReflexStep step(String tool) {
        return new ReflexStep(tool, new JsonObject());
    }

    private static ReflexStep step(String tool, String key, String value) {
        JsonObject args = new JsonObject();
        args.addProperty(key, value);
        return new ReflexStep(tool, args);
    }

    private static ReflexStep step(String tool, String key, String value, String numberKey, int number) {
        JsonObject args = new JsonObject();
        args.addProperty(key, value);
        args.addProperty(numberKey, number);
        return new ReflexStep(tool, args);
    }
}
