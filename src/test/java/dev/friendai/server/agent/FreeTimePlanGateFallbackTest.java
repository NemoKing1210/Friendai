package dev.friendai.server.agent;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.acquisition.ObtainPlan;
import dev.friendai.features.acquisition.ObtainStep;
import dev.friendai.features.acquisition.ToolNeed;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The food fallback must answer both acquisition shapes, including the batch item 645 named. */
class FreeTimePlanGateFallbackTest {
    @Test
    void bothAcquisitionShapesAreEligibleForTheFoodFallback() {
        assertTrue(FreeTimePlanGate.eligibleForFoodFallback("obtain_item"));
        assertTrue(
                FreeTimePlanGate.eligibleForFoodFallback("obtain_items"),
                "a batch food row must reach the fallback, not be refused outright");
    }

    @Test
    void unrelatedToolsAreNot() {
        assertFalse(FreeTimePlanGate.eligibleForFoodFallback("mine_blocks"));
        assertFalse(FreeTimePlanGate.eligibleForFoodFallback("craft_item"));
    }

    private static boolean acceptable(String candidate, ObtainStep... steps) {
        return FreeTimePlanGate.acceptableFoodPlan(
                new ObtainPlan(List.of(steps), Map.of(), steps.length),
                candidate,
                block -> block.equals("minecraft:oak_leaves"));
    }

    @Test
    void aFoodPlanStaysInFoodSources() {
        assertTrue(acceptable(
                "minecraft:apple",
                new ObtainStep.Explore("minecraft:oak_leaves", false, 0),
                new ObtainStep.Mine("minecraft:oak_leaves", 64, ToolNeed.HAND)));
    }

    @Test
    void aToolChainOrUnrelatedSearchIsNotAFoodPlan() {
        assertFalse(acceptable(
                "minecraft:apple",
                new ObtainStep.Craft("minecraft:stone_pickaxe", 1),
                new ObtainStep.Explore("minecraft:oak_leaves", false, 0),
                new ObtainStep.Mine("minecraft:oak_leaves", 64, ToolNeed.HAND)));
        assertFalse(acceptable("minecraft:apple", new ObtainStep.Explore("minecraft:deepslate_iron_ore", true, 16)));
        assertFalse(acceptable(
                "minecraft:apple",
                new ObtainStep.Mine(
                        "minecraft:oak_leaves",
                        1,
                        new ToolNeed(
                                dev.friendai.features.acquisition.ToolKind.PICKAXE,
                                dev.friendai.foundation.item.Tier.WOOD))));
        List<ObtainStep> tooMany = new ArrayList<>();
        for (int i = 0; i < 9; i++) tooMany.add(new ObtainStep.Pickup("minecraft:apple", 1));
        assertFalse(FreeTimePlanGate.acceptableFoodPlan(
                new ObtainPlan(tooMany, Map.of(), tooMany.size()),
                "minecraft:apple",
                Set.of("minecraft:oak_leaves")::contains));
    }
}
