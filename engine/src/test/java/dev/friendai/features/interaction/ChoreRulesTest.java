package dev.friendai.features.interaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ChoreRulesTest {
    @Test
    void aCarriedSaplingNamesTheWoodItReplants() {
        assertEquals(Optional.of("minecraft:oak_log"), ChoreRules.woodForSapling("minecraft:oak_sapling"));
        assertEquals(Optional.of("minecraft:mangrove_log"), ChoreRules.woodForSapling("minecraft:mangrove_propagule"));
        assertEquals(Optional.empty(), ChoreRules.woodForSapling("minecraft:bone_meal"));
        assertEquals(Optional.empty(), ChoreRules.woodForSapling(null));
    }

    @Test
    void saplingMatchesWoodAndReplantRefusesProtectedOrUnsafeSpots() {
        assertEquals(
                "oak_sapling", ChoreRules.matchingSapling("minecraft:oak_log").orElseThrow());
        assertEquals(
                "dark_oak_sapling", ChoreRules.matchingSapling("dark_oak_log").orElseThrow());
        assertEquals(
                "mangrove_propagule",
                ChoreRules.matchingSapling("minecraft:mangrove_log").orElseThrow());
        assertTrue(ChoreRules.matchingSapling("minecraft:crimson_stem").isEmpty());
        assertTrue(ChoreRules.matchingSapling("minecraft:warped_stem").isEmpty());
        assertTrue(ChoreRules.matchingSapling("stripped_oak_log").isEmpty());
        assertTrue(ChoreRules.matchingSapling("stone").isEmpty());
        var ok = new ChoreRules.ReplantFacts("oak_log", true, true, false, false, 1, false);
        assertEquals(
                new ChoreRules.ReplantPlan("oak_sapling", false),
                ChoreRules.replan("minecraft:oak_log", ok).orElseThrow());
        assertTrue(ChoreRules.replan(
                        "minecraft:oak_log", new ChoreRules.ReplantFacts("oak_log", true, true, true, false, 1, false))
                .isEmpty());
        assertTrue(ChoreRules.replan(
                        "minecraft:oak_log",
                        new ChoreRules.ReplantFacts("oak_log", false, true, false, false, 1, false))
                .isEmpty());
        assertTrue(ChoreRules.replan(
                        "minecraft:oak_log",
                        new ChoreRules.ReplantFacts("oak_log", true, false, false, false, 1, false))
                .isEmpty());
        assertTrue(ChoreRules.replan(
                        "minecraft:oak_log", new ChoreRules.ReplantFacts("oak_log", true, true, false, false, 0, false))
                .isEmpty());
        assertTrue(ChoreRules.replan(
                        "minecraft:dark_oak_log",
                        new ChoreRules.ReplantFacts("dark_oak_log", true, true, false, false, 4, true))
                .orElseThrow()
                .usesFour());
    }

    @Test
    void composterLayersProduceBoneMealOnlyWithRoom() {
        assertEquals(1, ChoreRules.feedComposter(0, true, true).orElseThrow().layers());
        var ready = ChoreRules.feedComposter(6, true, true).orElseThrow();
        assertTrue(ready.ready());
        assertEquals(1, ready.boneMeal());
        assertEquals(0, ready.layers());
        assertTrue(ChoreRules.feedComposter(6, true, false).isEmpty(), "the seventh layer needs bag room");
        assertTrue(ChoreRules.feedComposter(0, false, true).isEmpty());
        assertTrue(ChoreRules.feedComposter(7, true, true).isEmpty());
    }

    @Test
    void bucketActionsCheckReachCostProtectionAndSurface() {
        var water = new ChoreRules.BucketFacts(
                ChoreRules.BucketAction.FILL_WATER, 3, false, true, true, true, false, false);
        assertTrue(water.allowed());
        assertTrue(ChoreRules.bucketRefusal(water).isEmpty());
        var far =
                new ChoreRules.BucketFacts(ChoreRules.BucketAction.FILL_LAVA, 9, false, true, true, true, false, false);
        assertEquals(
                ChoreRules.Refusal.OUT_OF_REACH, ChoreRules.bucketRefusal(far).orElseThrow());
        var protected_ =
                new ChoreRules.BucketFacts(ChoreRules.BucketAction.FILL_WATER, 3, true, true, true, true, false, false);
        assertEquals(
                ChoreRules.Refusal.PROTECTED,
                ChoreRules.bucketRefusal(protected_).orElseThrow());
        var noBucket = new ChoreRules.BucketFacts(
                ChoreRules.BucketAction.SCOOP_FISH, 3, false, true, true, false, false, true);
        assertEquals(
                ChoreRules.Refusal.NO_ITEM, ChoreRules.bucketRefusal(noBucket).orElseThrow());
        var noBank = new ChoreRules.BucketFacts(
                ChoreRules.BucketAction.SCOOP_POWDER_SNOW, 3, false, true, false, true, false, false);
        assertEquals(
                ChoreRules.Refusal.WOULD_ENTER_FLUID,
                ChoreRules.bucketRefusal(noBank).orElseThrow());
        var pourNoBucket = new ChoreRules.BucketFacts(
                ChoreRules.BucketAction.POUR_WATER, 3, false, true, true, false, false, false);
        assertEquals(
                ChoreRules.Refusal.NO_ITEM,
                ChoreRules.bucketRefusal(pourNoBucket).orElseThrow());
        assertEquals(2, ChoreRules.collectEggs(5, 2));
        assertEquals(0, ChoreRules.collectEggs(0, 4));
    }

    @Test
    void stripLogRequiresOwnLogAxeRoomAndRollsBackOnCancel() {
        assertTrue(ChoreRules.stripPlan(true, true, true, false).orElseThrow().pickupOnCancel());
        assertTrue(ChoreRules.stripPlan(false, true, true, false).isEmpty());
        assertTrue(ChoreRules.stripPlan(true, false, true, false).isEmpty());
        assertTrue(ChoreRules.stripPlan(true, true, false, false).isEmpty());
        assertTrue(ChoreRules.stripPlan(true, true, true, true).isEmpty());
        assertEquals(
                List.of("minecraft:stripped_oak_log"),
                ChoreRules.rollbackStrip(List.of(), "minecraft:stripped_oak_log", true));
        assertEquals(
                List.of("minecraft:apple"),
                ChoreRules.rollbackStrip(List.of("minecraft:apple"), "minecraft:stripped_oak_log", false));
    }
}
