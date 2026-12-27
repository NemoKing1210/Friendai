package dev.friendai.features.crafting;

import dev.friendai.foundation.item.Tier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What the companion could craft right now to improve its tools or armor from usable carried stock. The planner gets
 * one bounded line of these suggestions and decides whether preparation pays off for the current work; small jobs can
 * skip it, and the caller has already removed owner spending floors and queued-work reserves from the inventory.
 */
public final class GearAdvice {
    /** Most suggestions shown to the planner; the rest would only spend prompt budget. */
    public static final int MAX_SUGGESTIONS = 4;

    private static final String NAMESPACE = "minecraft:";

    private record Material(Tier tier, String name) {}

    private record Family(String piece, List<Material> materials) {}

    private static final List<Material> TOOL_MATERIALS = List.of(
            new Material(Tier.WOOD, "wooden"),
            new Material(Tier.STONE, "stone"),
            new Material(Tier.IRON, "iron"),
            new Material(Tier.DIAMOND, "diamond"));

    private static final List<Material> ARMOR_MATERIALS = List.of(
            new Material(Tier.WOOD, "leather"), new Material(Tier.IRON, "iron"), new Material(Tier.DIAMOND, "diamond"));

    /** Ordered by usefulness for ordinary work and safety; armor appears before the lesser shovels. */
    private static final List<Family> ORDERED_FAMILIES = List.of(
            new Family("pickaxe", TOOL_MATERIALS),
            new Family("axe", TOOL_MATERIALS),
            new Family("sword", TOOL_MATERIALS),
            new Family("chestplate", ARMOR_MATERIALS),
            new Family("leggings", ARMOR_MATERIALS),
            new Family("helmet", ARMOR_MATERIALS),
            new Family("boots", ARMOR_MATERIALS),
            new Family("shovel", TOOL_MATERIALS));

    /** One craftable upgrade: the exact item id, a short player-facing label and its material tier. */
    public record Suggestion(String item, String label, Tier tier) {}

    private GearAdvice() {}

    /**
     * The highest craftable upgrade for each tool kind and armor piece, as far as the usable inventory, recipes and
     * available stations allow. Gear already owned at the same or a better tier is never suggested again.
     */
    public static List<Suggestion> craftable(
            Map<String, Integer> usableInventory,
            Iterable<String> ownedGearIds,
            RecipeBook book,
            Set<Station> stations) {
        if (usableInventory == null || usableInventory.isEmpty() || book == null) return List.of();
        List<String> owned = new ArrayList<>();
        if (ownedGearIds != null) {
            for (String id : ownedGearIds) {
                if (id != null && !id.isBlank()) owned.add(id);
            }
        }
        Set<Station> available = stations == null ? Set.of() : stations;
        List<Suggestion> suggestions = new ArrayList<>();
        for (Family family : ORDERED_FAMILIES) {
            if (suggestions.size() >= MAX_SUGGESTIONS) break;
            Suggestion suggestion = bestUpgrade(family, usableInventory, owned, book, available);
            if (suggestion != null) suggestions.add(suggestion);
        }
        return List.copyOf(suggestions);
    }

    private static Suggestion bestUpgrade(
            Family family, Map<String, Integer> inventory, List<String> owned, RecipeBook book, Set<Station> stations) {
        Tier current = bestOwnedTier(family, owned);
        for (int i = family.materials().size() - 1; i >= 0; i--) {
            Material material = family.materials().get(i);
            if (material.tier().ordinal() <= current.ordinal()) break;
            String item = itemId(family, material);
            if (book.producing(item).isEmpty()) continue;
            CraftPlan plan;
            try {
                plan = CraftPlanner.planNew(item, 1, inventory, book, stations);
            } catch (RuntimeException unavailable) {
                continue;
            }
            if (plan.ok() && !plan.steps().isEmpty()) {
                return new Suggestion(item, material.name() + " " + family.piece(), material.tier());
            }
        }
        return null;
    }

    private static String itemId(Family family, Material material) {
        return NAMESPACE + material.name() + "_" + family.piece();
    }

    private static Tier bestOwnedTier(Family family, List<String> owned) {
        String suffix = "_" + family.piece();
        Tier best = Tier.NONE;
        for (String id : owned) {
            String path = id.startsWith(NAMESPACE) ? id.substring(NAMESPACE.length()) : id;
            if (!path.endsWith(suffix)) continue;
            String prefix = path.substring(0, path.length() - suffix.length());
            Tier tier = tierOf(prefix);
            if (tier != null && tier.ordinal() > best.ordinal()) best = tier;
        }
        return best;
    }

    /** Maps an item-id material prefix to a tier; gold, chainmail and copper count as stone-grade armor. */
    private static Tier tierOf(String prefix) {
        return switch (prefix) {
            case "wooden", "leather" -> Tier.WOOD;
            case "stone", "chainmail", "golden", "gold", "copper", "turtle" -> Tier.STONE;
            case "iron" -> Tier.IRON;
            case "diamond" -> Tier.DIAMOND;
            case "netherite" -> Tier.NETHERITE;
            default -> null;
        };
    }

    /** The bounded world-fact line for the planner, empty when nothing craftable improves the companion's gear. */
    public static String promptLine(List<Suggestion> suggestions) {
        if (suggestions == null || suggestions.isEmpty()) return "";
        String items = suggestions.stream()
                .limit(MAX_SUGGESTIONS)
                .map(Suggestion::item)
                .collect(Collectors.joining(", "));
        return "Gear upgrades craftable from usable carried stock now: " + items;
    }
}
