package dev.friendai.features.construction.blueprint;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Chooses a coherent building palette from the biome, the materials observed nearby and the stock the companion
 * carries or remembers, so a house in a snowy biome uses the wood that actually grows there instead of oak named by
 * habit. Pure data and precedence: the Minecraft adapter supplies the observed counts and checks that every block id
 * exists in the running game.
 *
 * <p>Precedence for the wood family: an explicitly requested family, then the biome's family when it is observed
 * locally or stocked, then the most common local family, then the most common stocked family, then the biome's
 * family, then oak. Explicit block arguments for walls, floor, roof, windows or door always win in {@link Generators}.
 */
public final class ConstructionPalette {
    /** Where the chosen wood family came from, for the preview text and notes. */
    public enum Source {
        REQUESTED,
        LOCAL,
        STOCK,
        BIOME,
        DEFAULT
    }

    /** The block states of one wood family; every field is a full block id. */
    public record Wood(
            String family,
            String planks,
            String log,
            String stairs,
            String slab,
            String door,
            String fence,
            String fenceGate) {
        public Wood {
            family = family == null ? "" : family;
        }
    }

    /** The resolved defaults for a generator: chosen wood, floor, roof, windows and where the wood came from. */
    public record Choice(Wood wood, String floor, String roof, String windows, Source source, String biome) {
        public Choice {
            if (wood == null || floor == null || roof == null || windows == null || source == null) {
                throw new IllegalArgumentException("a palette choice must be complete");
            }
            biome = biome == null ? "" : biome;
        }
    }

    /** The inputs a caller observed; every map may be empty. */
    public record Input(
            String biomeId,
            Map<String, Integer> localFamilies,
            Map<String, Integer> localFloors,
            Map<String, Integer> stockedItems,
            String requestedWood,
            String requestedFloor,
            String requestedRoof,
            String requestedWindows) {
        public Input {
            biomeId = biomeId == null ? "" : biomeId;
            localFamilies = localFamilies == null ? Map.of() : Map.copyOf(localFamilies);
            localFloors = localFloors == null ? Map.of() : Map.copyOf(localFloors);
            stockedItems = stockedItems == null ? Map.of() : Map.copyOf(stockedItems);
            requestedWood = requestedWood == null ? "" : requestedWood.strip();
            requestedFloor = requestedFloor == null ? "" : requestedFloor.strip();
            requestedRoof = requestedRoof == null ? "" : requestedRoof.strip();
            requestedWindows = requestedWindows == null ? "" : requestedWindows.strip();
        }
    }

    /** The standard overworld and nether wood families, in a fixed order for deterministic tie breaks. */
    public static final List<String> FAMILIES = List.of(
            "oak",
            "spruce",
            "birch",
            "jungle",
            "acacia",
            "dark_oak",
            "mangrove",
            "cherry",
            "pale_oak",
            "crimson",
            "warped",
            "bamboo");

    private static final String DEFAULT_WINDOW = "minecraft:glass_pane";
    private static final String DEFAULT_FAMILY = "oak";
    private static final String NOT_WOOD = "none";

    private ConstructionPalette() {}

    /** The block set of one wood family, or empty when the family is unknown or its planks do not exist in game. */
    public static Optional<Wood> wood(String family, Predicate<String> knownState) {
        String name = normalizeFamily(family);
        if (!FAMILIES.contains(name)) {
            return Optional.empty();
        }
        String planks = NS + name + "_planks";
        if (!knownState.test(planks)) {
            return Optional.empty();
        }
        String log = switch (name) {
            case "bamboo" -> NS + "bamboo_block";
            case "crimson", "warped" -> NS + name + "_stem";
            default -> NS + name + "_log";
        };
        return Optional.of(new Wood(
                name,
                planks,
                log,
                NS + name + "_stairs",
                NS + name + "_slab",
                NS + name + "_door",
                NS + name + "_fence",
                NS + name + "_fence_gate"));
    }

    /** The wood family a biome suggests, from its id alone; never empty. */
    public static String biomeFamily(String biomeId) {
        String id = biomeId == null ? "" : biomeId.strip().toLowerCase(Locale.ROOT);
        if (id.contains("snowy")
                || id.contains("frozen")
                || id.contains("taiga")
                || id.contains("grove")
                || id.contains("ice")) {
            return "spruce";
        }
        if (id.contains("birch")) {
            return "birch";
        }
        if (id.contains("dark_forest")) {
            return "dark_oak";
        }
        if (id.contains("bamboo")) {
            return "bamboo";
        }
        if (id.contains("jungle")) {
            return "jungle";
        }
        if (id.contains("savanna") || id.contains("badlands")) {
            return "acacia";
        }
        if (id.contains("mangrove")) {
            return "mangrove";
        }
        if (id.contains("cherry")) {
            return "cherry";
        }
        if (id.contains("pale_garden")) {
            return "pale_oak";
        }
        if (id.contains("crimson_forest")) {
            return "crimson";
        }
        if (id.contains("warped_forest")) {
            return "warped";
        }
        return DEFAULT_FAMILY;
    }

    /** Resolves one palette for a generator or a preview from the observed facts. */
    public static Choice choose(Input input, Predicate<String> knownState) {
        Input facts = input == null ? new Input("", null, null, null, null, null, null, null) : input;
        String biomeFamily = biomeFamily(facts.biomeId());
        String requested = normalizeFamily(facts.requestedWood());
        List<String> local = ranked(facts.localFamilies());
        List<String> stock = stockedFamilies(facts.stockedItems());
        Wood chosen = null;
        Source source = Source.DEFAULT;
        if (!requested.isBlank() && !NOT_WOOD.equals(requested)) {
            Optional<Wood> found = wood(requested, knownState);
            if (found.isPresent()) {
                chosen = found.get();
                source = Source.REQUESTED;
            }
        }
        if (chosen == null) {
            for (String family : local) {
                Optional<Wood> found = wood(family, knownState);
                if (found.isPresent()) {
                    chosen = found.get();
                    source = Source.LOCAL;
                    break;
                }
            }
        }
        if (chosen == null && stock.contains(biomeFamily)) {
            chosen = wood(biomeFamily, knownState).orElse(null);
            source = Source.BIOME;
        }
        if (chosen == null) {
            for (String family : stock) {
                Optional<Wood> found = wood(family, knownState);
                if (found.isPresent()) {
                    chosen = found.get();
                    source = Source.STOCK;
                    break;
                }
            }
        }
        if (chosen == null) {
            Optional<Wood> biomeWood = wood(biomeFamily, knownState);
            if (biomeWood.isPresent()) {
                chosen = biomeWood.get();
                source = Source.BIOME;
            }
        }
        if (chosen == null) {
            chosen = wood(DEFAULT_FAMILY, knownState)
                    .orElse(new Wood(
                            DEFAULT_FAMILY,
                            NS + "oak_planks",
                            NS + "oak_log",
                            NS + "oak_stairs",
                            NS + "oak_slab",
                            NS + "oak_door",
                            NS + "oak_fence",
                            NS + "oak_fence_gate"));
            source = Source.DEFAULT;
        }
        String floor = requestedOr(facts.requestedFloor(), defaultFloor(facts, chosen, knownState));
        String roof = requestedOr(facts.requestedRoof(), chosen.stairs());
        String windows = requestedOr(facts.requestedWindows(), DEFAULT_WINDOW);
        return new Choice(chosen, floor, roof, windows, source, facts.biomeId());
    }

    private static String defaultFloor(Input facts, Wood wood, Predicate<String> knownState) {
        String best = "";
        int bestCount = 0;
        for (Map.Entry<String, Integer> entry : facts.localFloors().entrySet()) {
            int count = entry.getValue() == null ? 0 : entry.getValue();
            if (count > bestCount && knownState.test(entry.getKey())) {
                best = entry.getKey();
                bestCount = count;
            }
        }
        if (!best.isBlank()) {
            return best;
        }
        if (facts.stockedItems().getOrDefault(NS + "cobblestone", 0) > 0) {
            return NS + "cobblestone";
        }
        return wood.planks();
    }

    /** Stock families ranked by how many planks, logs, doors or fences of that family are carried or stored. */
    public static List<String> stockedFamilies(Map<String, Integer> stockedItems) {
        if (stockedItems == null || stockedItems.isEmpty()) {
            return List.of();
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String family : FAMILIES) {
            int total = 0;
            if (family.equals("bamboo")) {
                total += stockedItems.getOrDefault(NS + "bamboo_block", 0);
                total += stockedItems.getOrDefault(NS + "bamboo_mosaic", 0);
            }
            for (Map.Entry<String, Integer> item : stockedItems.entrySet()) {
                String id = item.getKey();
                int count = item.getValue() == null ? 0 : item.getValue();
                if (count <= 0) {
                    continue;
                }
                if (id.equals(NS + family + "_planks")
                        || id.equals(NS + family + "_log")
                        || id.equals(NS + family + "_door")
                        || id.equals(NS + family + "_fence")
                        || id.equals(NS + family + "_stairs")
                        || id.equals(NS + family + "_slab")
                        || family.equals("bamboo") && id.equals(NS + "bamboo_block")
                        || (family.equals("crimson") || family.equals("warped")) && id.equals(NS + family + "_stem")) {
                    total += count;
                }
            }
            if (total > 0) {
                counts.put(family, total);
            }
        }
        List<String> ranked = new ArrayList<>(counts.keySet());
        ranked.sort(
                Comparator.comparingInt((String family) -> -counts.get(family)).thenComparingInt(FAMILIES::indexOf));
        return List.copyOf(ranked);
    }

    private static List<String> ranked(Map<String, Integer> families) {
        if (families == null || families.isEmpty()) {
            return List.of();
        }
        List<String> ranked = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : families.entrySet()) {
            if (entry.getValue() != null && entry.getValue() > 0) {
                ranked.add(normalizeFamily(entry.getKey()));
            }
        }
        ranked.sort(Comparator.comparingInt((String family) -> -families.getOrDefault(family, 0))
                .thenComparingInt(family -> {
                    int index = FAMILIES.indexOf(family);
                    return index < 0 ? Integer.MAX_VALUE : index;
                }));
        return List.copyOf(ranked);
    }

    private static String requestedOr(String requested, String fallback) {
        return requested == null || requested.isBlank() ? fallback : requested.strip();
    }

    private static String normalizeFamily(String family) {
        if (family == null) {
            return "";
        }
        String name = family.strip().toLowerCase(Locale.ROOT);
        if (name.startsWith(NS)) {
            name = name.substring(NS.length());
        }
        for (String suffix : List.of("_planks", "_log", "_wood", "_stem", "_stairs", "_slab", "_door", "_fence")) {
            if (name.endsWith(suffix)) {
                name = name.substring(0, name.length() - suffix.length());
                break;
            }
        }
        if (name.equals("bamboo_block") || name.equals("bamboo_mosaic")) {
            return "bamboo";
        }
        return name;
    }

    private static final String NS = "minecraft:";
}
