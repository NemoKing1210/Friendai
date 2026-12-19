package dev.friendai.features.construction.blueprint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ConstructionPaletteTest {
    private static final Set<String> KNOWN = Set.of(
            "minecraft:oak_planks",
            "minecraft:oak_log",
            "minecraft:oak_stairs",
            "minecraft:oak_slab",
            "minecraft:oak_door",
            "minecraft:oak_fence",
            "minecraft:oak_fence_gate",
            "minecraft:spruce_planks",
            "minecraft:spruce_log",
            "minecraft:spruce_stairs",
            "minecraft:spruce_slab",
            "minecraft:spruce_door",
            "minecraft:spruce_fence",
            "minecraft:spruce_fence_gate",
            "minecraft:birch_planks",
            "minecraft:birch_log",
            "minecraft:birch_stairs",
            "minecraft:birch_slab",
            "minecraft:birch_door",
            "minecraft:birch_fence",
            "minecraft:birch_fence_gate",
            "minecraft:cobblestone",
            "minecraft:glass_pane");

    private static ConstructionPalette.Choice choose(
            String biome,
            Map<String, Integer> local,
            Map<String, Integer> floors,
            Map<String, Integer> stock,
            String requested) {
        return ConstructionPalette.choose(
                new ConstructionPalette.Input(biome, local, floors, stock, requested, null, null, null),
                KNOWN::contains);
    }

    @Test
    void snowyBiomeChoosesSpruce() {
        ConstructionPalette.Choice choice = choose("minecraft:snowy_taiga", Map.of(), Map.of(), Map.of(), null);
        assertEquals("spruce", choice.wood().family(), "snowy biome wood");
        assertEquals(ConstructionPalette.Source.BIOME, choice.source(), "source");
        assertEquals("minecraft:spruce_planks", choice.wood().planks());
        assertEquals("minecraft:spruce_stairs", choice.roof());
        assertEquals("minecraft:spruce_door", choice.wood().door());
    }

    @Test
    void localSpeciesWinsWithoutBiomeWood() {
        ConstructionPalette.Choice choice =
                choose("minecraft:plains", Map.of("birch", 4, "oak", 1), Map.of(), Map.of(), null);
        assertEquals("birch", choice.wood().family(), "local wood");
        assertEquals(ConstructionPalette.Source.LOCAL, choice.source(), "source");
    }

    @Test
    void stockedFamilyWinsWhenBiomeWoodIsNotLocal() {
        ConstructionPalette.Choice choice =
                choose("minecraft:snowy_plains", Map.of(), Map.of(), Map.of("minecraft:oak_planks", 12), null);
        assertEquals("oak", choice.wood().family(), "stocked wood");
        assertEquals(ConstructionPalette.Source.STOCK, choice.source(), "source");
    }

    @Test
    void requestedFamilyOverridesEverything() {
        ConstructionPalette.Choice choice = choose(
                "minecraft:snowy_taiga",
                Map.of("spruce", 10),
                Map.of("minecraft:cobblestone", 3),
                Map.of("minecraft:oak_planks", 9),
                "birch");
        assertEquals("birch", choice.wood().family(), "requested wood");
        assertEquals(ConstructionPalette.Source.REQUESTED, choice.source(), "source");
        assertEquals("minecraft:cobblestone", choice.floor(), "local floor");
    }

    @Test
    void floorFallsBackToPlanksWhenNothingBetterIsKnown() {
        ConstructionPalette.Choice choice = choose("minecraft:snowy_taiga", Map.of(), Map.of(), Map.of(), null);
        assertEquals("minecraft:spruce_planks", choice.floor(), "floor");
        assertEquals("minecraft:glass_pane", choice.windows(), "windows");
    }

    @Test
    void stockingOnlyPlanksOfAKnownFamilyWorks() {
        assertTrue(ConstructionPalette.stockedFamilies(Map.of("minecraft:spruce_door", 1))
                .contains("spruce"));
    }
}
