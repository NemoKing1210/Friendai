package dev.friendai.features.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.item.Tier;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class GearAdviceTest {
    private static final String COBBLE = "minecraft:cobblestone";
    private static final String STICK = "minecraft:stick";
    private static final String IRON = "minecraft:iron_ingot";

    private static FakeRecipeBook gearBook() {
        Ingredient cobble = Ingredient.of(COBBLE);
        Ingredient iron = Ingredient.of(IRON);
        Ingredient stick = Ingredient.of(STICK);
        Ingredient planks = Ingredient.tag("minecraft:planks", "minecraft:oak_planks", "minecraft:birch_planks");
        return FakeRecipeBook.vanillaLike()
                .add(new Recipe(
                        "test:stone_pickaxe",
                        "minecraft:stone_pickaxe",
                        1,
                        List.of(cobble, cobble, cobble, stick, stick),
                        Station.CRAFTING_TABLE))
                .add(new Recipe(
                        "test:stone_axe",
                        "minecraft:stone_axe",
                        1,
                        List.of(cobble, cobble, cobble, stick, stick),
                        Station.CRAFTING_TABLE))
                .add(new Recipe(
                        "minecraft:wooden_axe",
                        "minecraft:wooden_axe",
                        1,
                        List.of(planks, planks, planks, stick, stick),
                        Station.CRAFTING_TABLE))
                .add(new Recipe(
                        "minecraft:iron_chestplate",
                        "minecraft:iron_chestplate",
                        1,
                        Collections.nCopies(8, iron),
                        Station.CRAFTING_TABLE));
    }

    private static List<String> items(List<GearAdvice.Suggestion> suggestions) {
        return suggestions.stream().map(GearAdvice.Suggestion::item).toList();
    }

    @Test
    void suggestsTheHighestCraftableToolAndArmorTierFromUsableStock() {
        List<GearAdvice.Suggestion> suggestions = GearAdvice.craftable(
                Map.of(COBBLE, 3, STICK, 2, IRON, 8),
                List.of(),
                gearBook(),
                Set.of(Station.INVENTORY, Station.CRAFTING_TABLE));

        List<String> items = items(suggestions);
        assertTrue(items.contains("minecraft:iron_pickaxe"), "highest affordable pickaxe: " + items);
        assertTrue(items.contains("minecraft:stone_axe"), "affordable axe upgrade: " + items);
        assertTrue(items.contains("minecraft:iron_chestplate"), "affordable armor: " + items);
        assertFalse(items.contains("minecraft:stone_pickaxe"), "a higher pickaxe beats the lower one: " + items);
        assertTrue(suggestions.size() <= GearAdvice.MAX_SUGGESTIONS, "the list stays bounded: " + suggestions);
    }

    @Test
    void skipsGearAlreadyOwnedAtTheSameOrBetterTier() {
        List<GearAdvice.Suggestion> suggestions = GearAdvice.craftable(
                Map.of(COBBLE, 3, STICK, 2, IRON, 8),
                List.of("minecraft:iron_pickaxe", "minecraft:iron_chestplate"),
                gearBook(),
                Set.of(Station.INVENTORY, Station.CRAFTING_TABLE));

        List<String> items = items(suggestions);
        assertFalse(items.contains("minecraft:iron_pickaxe"), "an owned iron pickaxe is not crafted again");
        assertFalse(items.contains("minecraft:iron_chestplate"), "owned armor is not crafted again");
        assertTrue(items.contains("minecraft:stone_axe"), "a missing tool upgrade is still offered: " + items);
    }

    @Test
    void refusesSuggestionsWithoutIngredientsOrStation() {
        assertTrue(
                GearAdvice.craftable(Map.of(COBBLE, 3, STICK, 2), List.of(), gearBook(), Set.of(Station.INVENTORY))
                        .isEmpty(),
                "without a crafting table the recipe is not craftable now");
        assertTrue(
                GearAdvice.craftable(
                                Map.of(COBBLE, 3),
                                List.of(),
                                gearBook(),
                                Set.of(Station.INVENTORY, Station.CRAFTING_TABLE))
                        .isEmpty(),
                "missing sticks keep the recipe out of reach");
    }

    @Test
    void promptLineIsBoundedAndEmptyWithoutSuggestions() {
        assertEquals("", GearAdvice.promptLine(List.of()));
        assertEquals("", GearAdvice.promptLine(null));

        List<GearAdvice.Suggestion> suggestions = List.of(
                new GearAdvice.Suggestion("minecraft:a", "a", Tier.STONE),
                new GearAdvice.Suggestion("minecraft:b", "b", Tier.STONE),
                new GearAdvice.Suggestion("minecraft:c", "c", Tier.IRON),
                new GearAdvice.Suggestion("minecraft:d", "d", Tier.IRON),
                new GearAdvice.Suggestion("minecraft:e", "e", Tier.DIAMOND));
        String line = GearAdvice.promptLine(suggestions);
        assertTrue(line.startsWith("Gear upgrades craftable from usable carried stock now: "), line);
        assertTrue(line.contains("minecraft:d"), line);
        assertFalse(line.contains("minecraft:e"), "only the bounded number of suggestions is shown: " + line);
    }
}
