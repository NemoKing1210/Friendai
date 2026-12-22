package dev.friendai.features.brewing;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The deliberately bounded supported brewing catalog. Each target is data: the same awkward-potion base and one
 * vanilla ingredient. A target outside this map is unsupported and returns a typed refusal rather than guessing at
 * a recipe the world may not contain.
 *
 * <p>Ids are registry ids, not Java constants: the adapter resolves them with
 * {@code BuiltInRegistries.ITEM}/{@code Potion}. The catalog is static, immutable and small, so a lookup allocates
 * nothing.
 */
public final class BrewRecipes {
    /** Most targets the catalog may hold; the map itself is smaller and fixed. */
    public static final int MAX_TARGETS = 45;

    private static final String WATER = "minecraft:water";
    private static final String AWKWARD = "minecraft:awkward";

    private static final Map<String, BrewRecipe> RECIPES = build();

    private BrewRecipes() {}

    private static Map<String, BrewRecipe> build() {
        Map<String, BrewRecipe> recipes = new LinkedHashMap<>();
        add(recipes, "minecraft:strength", "minecraft:blaze_powder");
        add(recipes, "minecraft:healing", "minecraft:glistering_melon_slice");
        add(recipes, "minecraft:swiftness", "minecraft:sugar");
        add(recipes, "minecraft:fire_resistance", "minecraft:magma_cream");
        add(recipes, "minecraft:night_vision", "minecraft:golden_carrot");
        add(recipes, "minecraft:water_breathing", "minecraft:pufferfish");
        add(recipes, "minecraft:regeneration", "minecraft:ghast_tear");
        add(recipes, "minecraft:poison", "minecraft:spider_eye");
        add(recipes, "minecraft:leaping", "minecraft:rabbit_foot");
        add(recipes, "minecraft:slow_falling", "minecraft:phantom_membrane");
        add(recipes, "minecraft:turtle_master", "minecraft:turtle_helmet");
        recipes.put(
                "minecraft:weakness",
                new BrewRecipe(
                        "minecraft:weakness",
                        List.of(new BrewStep(WATER, "minecraft:fermented_spider_eye", "minecraft:weakness"))));
        recipes.put(
                "minecraft:invisibility",
                new BrewRecipe(
                        "minecraft:invisibility",
                        List.of(
                                new BrewStep(WATER, "minecraft:nether_wart", AWKWARD),
                                new BrewStep(AWKWARD, "minecraft:golden_carrot", "minecraft:night_vision"),
                                new BrewStep(
                                        "minecraft:night_vision",
                                        "minecraft:fermented_spider_eye",
                                        "minecraft:invisibility"))));
        recipes.put(
                "minecraft:harming",
                new BrewRecipe(
                        "minecraft:harming",
                        List.of(
                                new BrewStep(WATER, "minecraft:nether_wart", AWKWARD),
                                new BrewStep(AWKWARD, "minecraft:glistering_melon_slice", "minecraft:healing"),
                                new BrewStep(
                                        "minecraft:healing", "minecraft:fermented_spider_eye", "minecraft:harming"))));
        recipes.put(
                "minecraft:slowness",
                new BrewRecipe(
                        "minecraft:slowness",
                        List.of(
                                new BrewStep(WATER, "minecraft:nether_wart", AWKWARD),
                                new BrewStep(AWKWARD, "minecraft:sugar", "minecraft:swiftness"),
                                new BrewStep(
                                        "minecraft:swiftness",
                                        "minecraft:fermented_spider_eye",
                                        "minecraft:slowness"))));
        // Splash and lingering variants are real vanilla conversions from each base potion: gunpowder turns a
        // drinkable potion into a splash potion, and dragon's breath turns a splash potion into a lingering one.
        for (Map.Entry<String, BrewRecipe> base : List.copyOf(recipes.entrySet())) {
            String target = base.getKey();
            String basePotion = base.getValue().steps().getLast().toPotion();
            List<BrewStep> splash = new java.util.ArrayList<>(base.getValue().steps());
            splash.add(
                    new BrewStep(basePotion, "minecraft:gunpowder", basePotion, BrewStep.DRINKABLE, BrewStep.SPLASH));
            recipes.put(target + "#splash", new BrewRecipe(target + "#splash", splash));
            List<BrewStep> lingering = new java.util.ArrayList<>(splash);
            lingering.add(new BrewStep(
                    basePotion, "minecraft:dragon_breath", basePotion, BrewStep.SPLASH, BrewStep.LINGERING));
            recipes.put(target + "#lingering", new BrewRecipe(target + "#lingering", lingering));
        }
        if (recipes.size() > MAX_TARGETS) {
            throw new IllegalStateException("brewing catalog exceeds " + MAX_TARGETS);
        }
        return Map.copyOf(recipes);
    }

    private static void add(Map<String, BrewRecipe> recipes, String target, String ingredient) {
        recipes.put(
                target,
                new BrewRecipe(
                        target,
                        List.of(
                                new BrewStep(WATER, "minecraft:nether_wart", AWKWARD),
                                new BrewStep(AWKWARD, ingredient, target))));
    }

    /** The full chain from water, or empty for a target the catalog does not support. */
    public static Optional<BrewRecipe> find(String target) {
        if (target == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(RECIPES.get(target.strip().toLowerCase(Locale.ROOT)));
    }

    /** The supported target ids, in catalog order. */
    public static List<String> targets() {
        return List.copyOf(RECIPES.keySet());
    }
}
