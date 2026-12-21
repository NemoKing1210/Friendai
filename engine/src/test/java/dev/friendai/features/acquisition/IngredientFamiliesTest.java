package dev.friendai.features.acquisition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.crafting.Ingredient;
import org.junit.jupiter.api.Test;

/** A gathering search for a plank recipe must not narrow to a species tag that is not around. */
class IngredientFamiliesTest {
    @Test
    void aSpeciesLogTagWidensToAnyLog() {
        Ingredient oak = Ingredient.tag("minecraft:oak_logs", "minecraft:oak_log");
        assertEquals(
                java.util.Optional.of("#minecraft:logs"),
                IngredientFamilies.searchTag(oak),
                "an oak-only search cannot succeed in a spruce forest");
    }

    @Test
    void theSharedLogFamiliesKeepTheBroadTag() {
        assertEquals(
                java.util.Optional.of("#minecraft:logs"),
                IngredientFamilies.searchTag(
                        Ingredient.tag("minecraft:planks", "minecraft:oak_planks", "minecraft:birch_planks")));
        assertEquals(
                java.util.Optional.of("#minecraft:logs"),
                IngredientFamilies.searchTag(Ingredient.tag("minecraft:logs", "minecraft:oak_log")));
    }

    @Test
    void anOrdinaryItemHasNoFamilySearch() {
        assertTrue(
                IngredientFamilies.searchTag(Ingredient.of("minecraft:stick")).isEmpty());
    }
}
