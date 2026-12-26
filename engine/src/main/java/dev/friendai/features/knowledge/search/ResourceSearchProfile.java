package dev.friendai.features.knowledge.search;

import dev.friendai.foundation.item.OreDepths;
import java.util.OptionalInt;
import java.util.Set;

/** Resource-specific search strategies. This is policy data, not evidence about hidden locations. */
public record ResourceSearchProfile(
        String family, Set<String> dimensions, OptionalInt targetY, Set<Strategy> strategies) {
    public enum Strategy {
        AUTO,
        SURFACE,
        CAVE,
        MINE
    }

    /**
     * How far above a catalogued depth a body may still be and see that depth from the surface it walks. A surface
     * sweep sees the blocks around and just under the ground it walks on; an ore this many blocks further down is
     * behind rock, so no amount of walking finds it.
     */
    public static final int SURFACE_VISIBILITY_DEPTH = 4;

    public ResourceSearchProfile {
        if (family == null || family.isBlank()) throw new IllegalArgumentException("family must not be blank");
        dimensions = Set.copyOf(dimensions == null ? Set.of() : dimensions);
        targetY = targetY == null ? OptionalInt.empty() : targetY;
        strategies = Set.copyOf(strategies == null ? Set.of() : strategies);
    }

    public boolean allows(String dimension, Strategy strategy) {
        return (dimensions.isEmpty() || dimensions.contains(dimension)) && supports(strategy);
    }

    /**
     * The strategy an automatic search picks for a body at {@code bodyY}, in the order a player would try them.
     *
     * <p>A catalogued depth well below the body rules the surface out: the search would walk over the target the whole
     * time and never look at it, which is how an iron order turned into a stroll around the meadow. When the body can
     * be near the depth, the cheap surface sweep stays first, then mining, then the cave the caller had to observe.
     */
    public Strategy autoStrategy(int bodyY) {
        return autoStrategy(bodyY, false);
    }

    /** Keeps an ore search underground if the companion has already reached cover at the search depth. */
    public Strategy autoStrategy(int bodyY, boolean underground) {
        if (supports(Strategy.MINE)
                && targetY.isPresent()
                && (underground || bodyY > targetY.getAsInt() + SURFACE_VISIBILITY_DEPTH)) {
            return Strategy.MINE;
        }
        if (supports(Strategy.SURFACE)) return Strategy.SURFACE;
        if (supports(Strategy.MINE)) return Strategy.MINE;
        return Strategy.CAVE;
    }

    /**
     * The strategy to use when the automatic choice is a mine the carried pickaxe cannot finish. A known cave is the
     * route a player with a stone pickaxe takes, so it replaces the mine; without one the mine stays and the departure
     * gate names the missing tool. A surface walk is never the fallback for a target far below: it would pass over the
     * ore without ever seeing it.
     */
    public Strategy whenPickaxeMissing(Strategy wanted, boolean suitablePickaxe, boolean caveEntranceObserved) {
        if (wanted != Strategy.MINE || suitablePickaxe) return wanted;
        return caveEntranceObserved && supports(Strategy.CAVE) ? Strategy.CAVE : wanted;
    }

    private boolean supports(Strategy strategy) {
        return strategies.contains(Strategy.AUTO) || strategies.contains(strategy);
    }

    /** Stone for the first tools needs a shallow quarry, not an ore expedition. */
    public boolean shallowStone() {
        return family.equals("minecraft:stone");
    }

    private static final java.util.Map<String, String> ORDINARY_SURFACE_FAMILIES = java.util.Map.of(
            "minecraft:sand", "minecraft:overworld",
            "minecraft:gravel", "minecraft:overworld",
            "minecraft:dirt", "minecraft:overworld",
            "minecraft:clay", "minecraft:overworld",
            "minecraft:netherrack", "minecraft:the_nether",
            "minecraft:soul_sand", "minecraft:the_nether",
            "minecraft:soul_soil", "minecraft:the_nether",
            "minecraft:end_stone", "minecraft:the_end");

    /**
     * Whether a search strategy can look for this block in this dimension. A block whose family has no strategy (for
     * example a placed wall torch or a decorative block) must never become a speculative mine or exploration target.
     */
    public static boolean supportsBlockSearch(String blockId, String dimension) {
        if (blockId == null || blockId.isBlank()) {
            return false;
        }
        String family = ResourceFamily.ofBlocks(Set.of(blockId)).orElse(blockId);
        return !builtin(family, dimension == null ? "" : dimension).strategies().isEmpty();
    }

    /** Conservative built-in policy; a catalogued target Y is a hint, not an optimality claim. */
    public static ResourceSearchProfile builtin(String family, String dimension) {
        OptionalInt depth = OreDepths.depthFor(family);
        Set<Strategy> allowed;
        if (family.equals("minecraft:stone") && dimension.equals("minecraft:overworld")) {
            allowed = Set.of(Strategy.MINE);
        } else if (depth.isPresent()) {
            allowed = family.equals("minecraft:coal") || family.equals("minecraft:raw_iron")
                    ? Set.of(Strategy.SURFACE, Strategy.CAVE, Strategy.MINE)
                    : Set.of(Strategy.CAVE, Strategy.MINE);
        } else if (ResourceFamily.isPlant(family)) {
            allowed = Set.of(Strategy.SURFACE);
        } else if (ORDINARY_SURFACE_FAMILIES.getOrDefault(family, "").equals(dimension)) {
            // Common ground and rock a player simply walks to and digs: both a surface sweep and a short mine work.
            allowed = Set.of(Strategy.SURFACE, Strategy.MINE);
        } else {
            allowed = Set.of();
        }
        return new ResourceSearchProfile(family, Set.of(dimension), depth, allowed);
    }
}
