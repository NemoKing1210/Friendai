package dev.friendai.features.knowledge.search;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Data-driven biome affinity for resource families. These are search hints to verify by observing the world, never
 * knowledge of hidden blocks; an empty or unknown biome keeps the neutral score.
 */
public final class ResourcePlacePolicy {
    private static final Map<String, List<String>> BIOME_HINTS = Map.ofEntries(
            Map.entry("oak", List.of("forest", "plains", "swamp", "meadow")),
            Map.entry("birch", List.of("birch_forest", "forest")),
            Map.entry("spruce", List.of("taiga", "grove", "snowy")),
            Map.entry("jungle", List.of("jungle", "bamboo_jungle")),
            Map.entry("acacia", List.of("savanna")),
            Map.entry("dark_oak", List.of("dark_forest")),
            Map.entry("mangrove", List.of("mangrove_swamp")),
            Map.entry("cherry", List.of("cherry_grove")),
            Map.entry("crimson", List.of("crimson_forest")),
            Map.entry("warped", List.of("warped_forest")),
            Map.entry("cactus", List.of("desert")),
            Map.entry("dead_bush", List.of("desert", "badlands")),
            Map.entry("sugar_cane", List.of("river", "swamp", "desert")),
            Map.entry("bamboo", List.of("jungle", "bamboo_jungle")),
            Map.entry("sweet_berry", List.of("taiga", "grove", "snowy")),
            Map.entry("mushroom", List.of("mushroom_fields", "dark_forest")),
            Map.entry("emerald", List.of("mountains", "meadow", "grove")));

    private static final Set<String> GENERAL_PLANT_BIOMES =
            Set.of("plains", "meadow", "forest", "flower_forest", "sunflower_plains", "birch_forest", "taiga");

    /** Wooded biomes for a generic wood family such as {@code #minecraft:logs} that names no tree species. */
    private static final List<String> WOODED_BIOMES = List.of(
            "forest",
            "plains",
            "meadow",
            "taiga",
            "jungle",
            "savanna",
            "swamp",
            "mangrove",
            "cherry",
            "grove",
            "old_growth",
            "bamboo",
            "sparse_jungle",
            "wooded_badlands",
            "snowy_taiga");

    /** Biomes where a surface wood search finds no trees; the frontier is skipped unless it crosses a biome edge. */
    private static final List<String> TREELESS_BIOMES =
            List.of("desert", "badlands", "beach", "stony_shore", "ice_spikes", "frozen_peaks", "stony_peaks");

    private ResourcePlacePolicy() {}

    /**
     * Bonus points for a frontier in {@code biomeId}: positive when the biome matches the family, slightly negative
     * for a clearly mismatched wood or dry-plant biome, and zero when no affinity is known.
     */
    public static double affinity(String family, String biomeId) {
        if (family == null || family.isBlank() || biomeId == null || biomeId.isBlank()) return 0.0;
        String biome = path(biomeId);
        String path = path(family);
        if (ResourceFamily.isWood(family)) {
            String species = species(path);
            List<String> hints = BIOME_HINTS.get(species);
            if (hints != null) {
                return hints.stream().anyMatch(biome::contains) ? 12.0 : -2.0;
            }
            if (WOODED_BIOMES.stream().anyMatch(biome::contains)) {
                return 8.0;
            }
            return TREELESS_BIOMES.stream().anyMatch(biome::contains) ? -2.0 : 0.0;
        }
        for (Map.Entry<String, List<String>> entry : BIOME_HINTS.entrySet()) {
            if (path.contains(entry.getKey())) {
                return entry.getValue().stream().anyMatch(biome::contains) ? 12.0 : -2.0;
            }
        }
        if (ResourceFamily.isPlant(family)) {
            return GENERAL_PLANT_BIOMES.contains(biome) ? 8.0 : 0.0;
        }
        return 0.0;
    }

    private static String species(String path) {
        String value = path;
        for (String suffix : List.of("_log", "_wood", "_stem", "_hyphae", "_leaves", "_sapling", "_planks")) {
            if (value.endsWith(suffix)) {
                return value.substring(0, value.length() - suffix.length());
            }
        }
        return value;
    }

    private static String path(String id) {
        String lower = id.toLowerCase(Locale.ROOT);
        int separator = lower.indexOf(':');
        return separator < 0 ? lower : lower.substring(separator + 1);
    }
}
