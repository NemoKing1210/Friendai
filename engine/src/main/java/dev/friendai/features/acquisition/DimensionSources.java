package dev.friendai.features.acquisition;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Which dimension a material is only found in, for an acquisition order that cannot be satisfied where the companion
 * stands. This is a small, honest table of the vanilla materials that exist in one dimension and not another — the
 * planner still does all the real work of deciding what a plan needs and what it can find; this only says "the nether
 * has quartz, the overworld does not". An item without an entry returns empty, so acquisition keeps its current
 * single-dimension behaviour and never invents a trip.
 */
public final class DimensionSources {
    public static final String OVERWORLD = "minecraft:overworld";
    public static final String NETHER = "minecraft:the_nether";
    public static final String END = "minecraft:the_end";

    /** Materials that only spawn in the nether, mapped to one of them a plan can actually mine here. */
    private static final Map<String, String> NETHER_ONLY = Map.ofEntries(
            Map.entry("minecraft:quartz", "minecraft:nether_quartz_ore"),
            Map.entry("minecraft:nether_wart", "minecraft:nether_wart"),
            Map.entry("minecraft:blaze_rod", "minecraft:blaze_rod"),
            Map.entry("minecraft:blaze_powder", "minecraft:blaze_powder"),
            Map.entry("minecraft:glowstone_dust", "minecraft:glowstone"),
            Map.entry("minecraft:magma_cream", "minecraft:magma_cream"),
            Map.entry("minecraft:netherite_scrap", "minecraft:ancient_debris"),
            Map.entry("minecraft:netherite_ingot", "minecraft:ancient_debris"),
            Map.entry("minecraft:ancient_debris", "minecraft:ancient_debris"),
            Map.entry("minecraft:crimson_stem", "minecraft:crimson_stem"),
            Map.entry("minecraft:warped_stem", "minecraft:warped_stem"));

    /** The block a nether trip would look for, when the item is nether-only; empty for anything else. */
    private static final Map<String, String> END_ONLY = Map.of(
            "minecraft:chorus_fruit", "minecraft:chorus_plant",
            "minecraft:popped_chorus_fruit", "minecraft:chorus_plant",
            "minecraft:end_stone", "minecraft:end_stone",
            "minecraft:shulker_shell", "minecraft:shulker");

    private DimensionSources() {}

    /**
     * The dimension a plan must travel to for {@code item} when it is only found there, or empty when the item has an
     * overworld source, is unknown, or the companion is already in that dimension. Never claims a trip it cannot name a
     * real source block for.
     */
    public static Optional<Requirement> forItem(String item, String currentDimension) {
        if (item == null || item.isBlank()) return Optional.empty();
        String dimension = currentDimension == null ? OVERWORLD : currentDimension;
        if (NETHER_ONLY.containsKey(item) && !NETHER.equals(dimension)) {
            return Optional.of(new Requirement(NETHER, NETHER_ONLY.get(item)));
        }
        if (END_ONLY.containsKey(item) && !END.equals(dimension)) {
            return Optional.of(new Requirement(END, END_ONLY.get(item)));
        }
        return Optional.empty();
    }

    /**
     * Puts the trip to the required dimension first, ahead of whatever the planning pass found in the current one.
     * A nether-only material planned in the overworld may still produce exploratory steps the planner could not
     * execute here; the trip leads and the plan is rebuilt from the destination's world afterwards.
     */
    public static ObtainPlan withTravelFirst(ObtainPlan plan, Requirement requirement) {
        if (requirement == null) return plan;
        for (ObtainStep step : plan.steps()) {
            if (step instanceof ObtainStep.Travel travel && travel.dimension().equals(requirement.dimension())) {
                return plan;
            }
        }
        List<ObtainStep> steps = new ArrayList<>(plan.steps().size() + 1);
        steps.add(new ObtainStep.Travel(requirement.dimension()));
        steps.addAll(plan.steps());
        // The current-dimension shortfall is no longer a refusal: the trip is followed by a fresh plan built from
        // the destination's facts, so the leading travel step is executable on its own.
        return new ObtainPlan(
                steps, Map.of(), steps.size(), plan.conditional(), plan.work(), plan.limited(), plan.supplied());
    }

    /** A dimension the item needs and the source block a plan can look for once it arrives. */
    public record Requirement(String dimension, String sourceBlock) {}
}
