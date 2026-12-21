package dev.friendai.features.acquisition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DimensionSourcesTest {
    @Test
    void aNetherOnlyItemFromTheOverworldNeedsANetherTrip() {
        var need = DimensionSources.forItem("minecraft:quartz", DimensionSources.OVERWORLD)
                .orElseThrow();
        assertEquals(DimensionSources.NETHER, need.dimension());
        assertEquals("minecraft:nether_quartz_ore", need.sourceBlock(), "a plan can mine the real block on arrival");
    }

    @Test
    void anItemAlreadyInThatDimensionNeedsNoTrip() {
        assertTrue(
                DimensionSources.forItem("minecraft:quartz", DimensionSources.NETHER)
                        .isEmpty(),
                "already in the nether, no trip");
    }

    @Test
    void anOverworldItemNeverNeedsATrip() {
        assertTrue(DimensionSources.forItem("minecraft:raw_iron", DimensionSources.OVERWORLD)
                .isEmpty());
        assertTrue(
                DimensionSources.forItem("minecraft:cobblestone", DimensionSources.NETHER)
                        .isEmpty(),
                "a nether body needs no trip for an overworld item it can also find");
    }

    @Test
    void anEndOnlyItemFromTheOverworldNeedsAnEndTrip() {
        var need = DimensionSources.forItem("minecraft:end_stone", DimensionSources.OVERWORLD)
                .orElseThrow();
        assertEquals(DimensionSources.END, need.dimension());
    }

    @Test
    void anUnknownItemIsNeverSentOnAVoyage() {
        assertTrue(DimensionSources.forItem("minecraft:not_a_real_item", DimensionSources.OVERWORLD)
                .isEmpty());
        assertTrue(DimensionSources.forItem(null, DimensionSources.OVERWORLD).isEmpty());
        assertTrue(DimensionSources.forItem("", DimensionSources.OVERWORLD).isEmpty());
    }
}
