package dev.friendai.features.knowledge.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ResourcePlacePolicyTest {
    @Test
    void woodSpeciesPreferTheirOwnBiomeAndAvoidTheOppositeOne() {
        assertTrue(ResourcePlacePolicy.affinity("minecraft:birch_log", "minecraft:birch_forest") > 0);
        assertTrue(ResourcePlacePolicy.affinity("minecraft:oak_log", "minecraft:forest") > 0);
        assertTrue(ResourcePlacePolicy.affinity("minecraft:spruce_log", "minecraft:taiga") > 0);
        assertTrue(ResourcePlacePolicy.affinity("minecraft:jungle_log", "minecraft:jungle") > 0);
        assertTrue(ResourcePlacePolicy.affinity("minecraft:birch_log", "minecraft:desert") < 0);
    }

    @Test
    void genericWoodPrefersWoodedBiomesAndRejectsTreelessOnes() {
        assertTrue(ResourcePlacePolicy.affinity(ResourceFamily.ANY_WOOD, "minecraft:forest") > 0);
        assertTrue(ResourcePlacePolicy.affinity(ResourceFamily.ANY_WOOD, "minecraft:taiga") > 0);
        assertTrue(ResourcePlacePolicy.affinity(ResourceFamily.ANY_WOOD, "minecraft:savanna") > 0);
        assertTrue(ResourcePlacePolicy.affinity(ResourceFamily.ANY_WOOD, "minecraft:desert") < 0);
        assertTrue(ResourcePlacePolicy.affinity(ResourceFamily.ANY_WOOD, "minecraft:badlands") < 0);
        assertEquals(0.0, ResourcePlacePolicy.affinity(ResourceFamily.ANY_WOOD, "minecraft:custom_biome"));
    }

    @Test
    void plantsPreferTemperateBiomesAndDryPlantsPreferDesert() {
        assertTrue(ResourcePlacePolicy.affinity("minecraft:poppy", "minecraft:meadow") > 0);
        assertTrue(ResourcePlacePolicy.affinity("minecraft:cactus", "minecraft:desert") > 0);
        assertTrue(ResourcePlacePolicy.affinity("minecraft:cactus", "minecraft:taiga") < 0);
    }

    @Test
    void oresAndBlankBiomesStayNeutral() {
        assertEquals(0.0, ResourcePlacePolicy.affinity("minecraft:coal", "minecraft:desert"));
        assertEquals(0.0, ResourcePlacePolicy.affinity("minecraft:raw_iron", "minecraft:meadow"));
        assertEquals(0.0, ResourcePlacePolicy.affinity("minecraft:oak_log", ""));
        assertEquals(0.0, ResourcePlacePolicy.affinity(null, "minecraft:forest"));
    }
}
