package dev.friendai.features.knowledge.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.OptionalInt;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ResourceSearchProfileTest {
    @Test
    void stoneCanBeSearchedByExcavatingWithoutInventingAnAbsoluteDepth() {
        var profile = ResourceSearchProfile.builtin("minecraft:stone", "minecraft:overworld");
        assertTrue(profile.allows("minecraft:overworld", ResourceSearchProfile.Strategy.MINE));
        assertTrue(profile.targetY().isEmpty());
    }

    @Test
    void strategyAndDimensionMustBePermitted() {
        var profile = new ResourceSearchProfile(
                "minecraft:diamond",
                Set.of("minecraft:overworld"),
                OptionalInt.of(-58),
                Set.of(ResourceSearchProfile.Strategy.CAVE));
        assertTrue(profile.allows("minecraft:overworld", ResourceSearchProfile.Strategy.CAVE));
        assertFalse(profile.allows("minecraft:the_nether", ResourceSearchProfile.Strategy.CAVE));
        assertFalse(profile.allows("minecraft:overworld", ResourceSearchProfile.Strategy.SURFACE));
    }

    @Test
    void unknownModdedOreHasNoInventedDepthOrSearchStrategy() {
        var profile = ResourceSearchProfile.builtin("example:deep_ore", "minecraft:overworld");
        assertTrue(profile.targetY().isEmpty());
        assertTrue(profile.strategies().isEmpty());
    }

    @Test
    void flowersBushesAndCactiAreSearchedOnTheSurface() {
        // A live session: "pick the flowers" ended with "no search strategy for #minecraft:flowers".
        for (String family : new String[] {
            "#minecraft:flowers",
            "#minecraft:small_flowers",
            "minecraft:poppy",
            "minecraft:red_tulip",
            "minecraft:dead_bush",
            "minecraft:cactus",
            "minecraft:sugar_cane",
            "minecraft:red_mushroom"
        }) {
            var profile = ResourceSearchProfile.builtin(family, "minecraft:overworld");
            assertTrue(profile.allows("minecraft:overworld", ResourceSearchProfile.Strategy.SURFACE), family);
            assertFalse(profile.allows("minecraft:overworld", ResourceSearchProfile.Strategy.MINE), family);
        }
    }

    @Test
    void ordinaryGroundIsSearchableByWalkingOrDigging() {
        for (String family : new String[] {"minecraft:sand", "minecraft:gravel", "minecraft:dirt", "minecraft:clay"}) {
            var profile = ResourceSearchProfile.builtin(family, "minecraft:overworld");
            assertTrue(profile.allows("minecraft:overworld", ResourceSearchProfile.Strategy.SURFACE), family);
            assertTrue(profile.allows("minecraft:overworld", ResourceSearchProfile.Strategy.MINE), family);
        }
        var netherrack = ResourceSearchProfile.builtin("minecraft:netherrack", "minecraft:the_nether");
        assertTrue(netherrack.allows("minecraft:the_nether", ResourceSearchProfile.Strategy.MINE));
        assertFalse(netherrack.allows("minecraft:overworld", ResourceSearchProfile.Strategy.MINE));
    }

    @Test
    void cobblestoneUsesTheStoneQuarryProfile() {
        var profile = ResourceSearchProfile.builtin("minecraft:stone", "minecraft:overworld");
        assertTrue(profile.allows("minecraft:overworld", ResourceSearchProfile.Strategy.MINE));
    }

    @Test
    void anUnknownTagIsNotTakenForVegetation() {
        assertTrue(ResourceSearchProfile.builtin("#minecraft:base_stone_overworld", "minecraft:overworld")
                .strategies()
                .isEmpty());
    }

    @Test
    void woodFamilyIsSurface() {
        for (String family : new String[] {
            "#minecraft:logs", "#minecraft:leaves", "#minecraft:crops", "minecraft:oak_wood", "minecraft:oak_planks"
        }) {
            var profile = ResourceSearchProfile.builtin(family, "minecraft:overworld");
            assertTrue(profile.allows("minecraft:overworld", ResourceSearchProfile.Strategy.SURFACE), family);
        }
    }

    @Test
    void anOreWellBelowTheBodyIsMinedRatherThanSweptFromTheSurface() {
        // The live session: "give me iron" walked the meadow for minutes above a vein at Y 16.
        var iron = ResourceSearchProfile.builtin("minecraft:raw_iron", "minecraft:overworld");
        int depth = iron.targetY().orElseThrow();

        assertEquals(
                ResourceSearchProfile.Strategy.MINE,
                iron.autoStrategy(depth + 40),
                "a body forty blocks over the ore cannot see it by walking");
        assertEquals(
                ResourceSearchProfile.Strategy.SURFACE,
                iron.autoStrategy(depth + 1),
                "an ore just underfoot is still cheapest to walk over");
    }

    @Test
    void oreSearchAtTheTargetDepthKeepsWorkingUnderground() {
        var iron = ResourceSearchProfile.builtin("minecraft:raw_iron", "minecraft:overworld");
        assertEquals(ResourceSearchProfile.Strategy.MINE, iron.autoStrategy(16, true));
        assertEquals(ResourceSearchProfile.Strategy.SURFACE, iron.autoStrategy(16, false));

        var logs = ResourceSearchProfile.builtin("#minecraft:logs", "minecraft:overworld");
        assertEquals(ResourceSearchProfile.Strategy.SURFACE, logs.autoStrategy(16, true));
    }

    @Test
    void aKnownCaveReplacesAMineThePickaxeCannotFinish() {
        var iron = ResourceSearchProfile.builtin("minecraft:raw_iron", "minecraft:overworld");
        assertEquals(
                ResourceSearchProfile.Strategy.MINE,
                iron.whenPickaxeMissing(ResourceSearchProfile.Strategy.MINE, false, false),
                "without a cave the mine stays and the departure gate names the missing pickaxe");
        assertEquals(
                ResourceSearchProfile.Strategy.CAVE,
                iron.whenPickaxeMissing(ResourceSearchProfile.Strategy.MINE, false, true),
                "a known cave reaches the ore with the stone pickaxe a player would bring");
        assertEquals(
                ResourceSearchProfile.Strategy.MINE,
                iron.whenPickaxeMissing(ResourceSearchProfile.Strategy.MINE, true, true),
                "a suitable pickaxe keeps the direct mine");
        assertEquals(
                ResourceSearchProfile.Strategy.SURFACE,
                iron.whenPickaxeMissing(ResourceSearchProfile.Strategy.SURFACE, false, true),
                "a non-mine choice is left alone");
    }

    @Test
    void theAutomaticChoiceKeepsEachResourcesOwnReach() {
        var coal = ResourceSearchProfile.builtin("minecraft:coal", "minecraft:overworld");
        assertEquals(
                ResourceSearchProfile.Strategy.SURFACE,
                coal.autoStrategy(70),
                "coal at Y 96 is reachable from the surface, so no shaft is dug for it");

        var stone = ResourceSearchProfile.builtin("minecraft:stone", "minecraft:overworld");
        assertEquals(ResourceSearchProfile.Strategy.MINE, stone.autoStrategy(4), "stone is only ever quarried");

        var logs = ResourceSearchProfile.builtin("#minecraft:logs", "minecraft:overworld");
        assertEquals(
                ResourceSearchProfile.Strategy.SURFACE,
                logs.autoStrategy(-50),
                "a profile without mining never digs, however far below the body it is");
    }
}
