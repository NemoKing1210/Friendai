package dev.friendai.agent.coordination;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Pure choice for an automatic teammate help offer: given a live need (for example a wood job without an axe),
 * verified donor stock and whether a crafting station is reachable, choose either a direct spare item or a
 * bounded craft whose recipe the donor can afford. Never promises reserved stock and never offers the same need
 * twice.
 */
public final class TeamHelpPolicy {
    public record Need(String id, String tool, boolean satisfied) {}

    public record Recipe(String result, int output, Map<String, Integer> ingredients) {}

    public record Offer(String needId, String item, int count, boolean crafted) {}

    public record Donor(
            String name,
            Map<String, Integer> spareStock,
            Map<String, Integer> reservedStock,
            boolean stationReachable,
            List<Recipe> recipes) {}

    private TeamHelpPolicy() {}

    public static Optional<Offer> choose(Need need, List<Donor> donors, java.util.Set<String> offeredNeedIds) {
        if (need == null || need.satisfied() || need.id() == null || offeredNeedIds.contains(need.id())) {
            return Optional.empty();
        }
        String wanted = desiredItem(need.tool());
        if (wanted == null) return Optional.empty();
        for (Donor donor : donors) {
            int spare = Math.max(
                    0,
                    donor.spareStock().getOrDefault(wanted, 0)
                            - donor.reservedStock().getOrDefault(wanted, 0));
            if (spare > 0) return Optional.of(new Offer(need.id(), wanted, Math.min(spare, 1), false));
            if (!donor.stationReachable()) continue;
            for (Recipe recipe : donor.recipes()) {
                if (!recipe.result().equals(wanted)) continue;
                boolean affordable = true;
                for (var ingredient : recipe.ingredients().entrySet()) {
                    int available = donor.spareStock().getOrDefault(ingredient.getKey(), 0)
                            - donor.reservedStock().getOrDefault(ingredient.getKey(), 0);
                    if (available < ingredient.getValue()) {
                        affordable = false;
                        break;
                    }
                }
                // A shared spare-cost estimate keeps the offer bounded to the minimum recipe output.
                if (affordable) return Optional.of(new Offer(need.id(), wanted, Math.min(recipe.output(), 1), true));
            }
        }
        return Optional.empty();
    }

    private static String desiredItem(String tool) {
        if (tool == null) return null;
        return switch (tool.toLowerCase(Locale.ROOT)) {
            case "wood", "gather_wood", "felling" -> "minecraft:stone_axe";
            case "mining" -> "minecraft:stone_pickaxe";
            case "dig" -> "minecraft:shovel";
            case "hunting", "combat" -> "minecraft:stone_sword";
            default -> null;
        };
    }
}
