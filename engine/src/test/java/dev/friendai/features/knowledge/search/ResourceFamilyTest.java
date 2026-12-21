package dev.friendai.features.knowledge.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ResourceFamilyTest {
    @Test
    void logsBecomeAnyWood() {
        assertEquals(
                Optional.of("#minecraft:logs"),
                ResourceFamily.ofBlocks(
                        Set.of("minecraft:acacia_log", "minecraft:oak_log", "minecraft:dark_oak_wood")));
        assertEquals(
                Optional.of("#minecraft:logs"),
                ResourceFamily.ofBlocks(Set.of("minecraft:crimson_stem", "minecraft:warped_hyphae")));
    }

    @Test
    void leavesBecomeLeaves() {
        assertEquals(
                Optional.of("#minecraft:leaves"),
                ResourceFamily.ofBlocks(Set.of("minecraft:oak_leaves", "minecraft:acacia_leaves")));
    }

    @Test
    void oresBecomeTheirItemFamily() {
        assertEquals(
                Optional.of("minecraft:raw_iron"),
                ResourceFamily.ofBlocks(Set.of("minecraft:iron_ore", "minecraft:deepslate_iron_ore")));
        assertEquals(
                Optional.of("minecraft:coal"),
                ResourceFamily.ofBlocks(Set.of("minecraft:coal_ore", "minecraft:deepslate_coal_ore")));
    }

    @Test
    void aPlankSetIsTheWoodFamily() {
        assertEquals(
                Optional.of(ResourceFamily.ANY_WOOD),
                ResourceFamily.ofBlocks(Set.of("minecraft:oak_planks", "minecraft:birch_planks")));
        assertEquals(Optional.of(ResourceFamily.ANY_WOOD), ResourceFamily.ofBlocks(Set.of("minecraft:oak_planks")));
    }

    @Test
    void stoneAndItsDropsShareOneQuarryFamily() {
        assertEquals(
                Optional.of(ResourceFamily.STONE),
                ResourceFamily.ofBlocks(Set.of("minecraft:stone", "minecraft:cobblestone")));
        assertEquals(Optional.of(ResourceFamily.STONE), ResourceFamily.ofBlocks(Set.of("minecraft:cobblestone")));
        assertEquals(
                Optional.of(ResourceFamily.STONE),
                ResourceFamily.ofBlocks(Set.of("minecraft:deepslate", "minecraft:cobbled_deepslate")));
    }

    @Test
    void singleBlockKeepsItsId() {
        assertEquals(Optional.of("minecraft:stone"), ResourceFamily.ofBlocks(Set.of("minecraft:stone")));
    }

    @Test
    void mixedIdsHaveNoFamily() {
        assertTrue(ResourceFamily.ofBlocks(Set.of("minecraft:oak_log", "minecraft:stone"))
                .isEmpty());
    }

    @Test
    void severalSurfacePlantsShareASurfaceFamily() {
        assertEquals(
                Optional.of(ResourceFamily.SURFACE_PLANTS),
                ResourceFamily.ofBlocks(Set.of("minecraft:short_grass", "minecraft:wheat", "minecraft:fern")));
        assertTrue(ResourceFamily.isPlant(ResourceFamily.SURFACE_PLANTS));
        assertTrue(ResourceFamily.isSurfaceVegetation(ResourceFamily.SURFACE_PLANTS));
        assertTrue(
                ResourceFamily.ofBlocks(Set.of("minecraft:short_grass", "minecraft:stone"))
                        .isEmpty(),
                "a plant mixed with stone has no shared surface family");
    }
}
