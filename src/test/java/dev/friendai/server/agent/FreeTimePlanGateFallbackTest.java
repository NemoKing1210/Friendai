package dev.friendai.server.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.acquisition.ObtainPlan;
import dev.friendai.features.acquisition.ObtainStep;
import dev.friendai.features.acquisition.Source;
import dev.friendai.features.acquisition.ToolNeed;
import dev.friendai.features.acquisition.WorldFacts;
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
    void aCraftPlanThatExceedsCarriedIngredientsIsRefusedBeforeQueueing() {
        com.google.gson.JsonArray steps = new com.google.gson.JsonArray();
        com.google.gson.JsonObject craft = new com.google.gson.JsonObject();
        craft.addProperty("tool", "craft_item");
        com.google.gson.JsonObject args = new com.google.gson.JsonObject();
        args.addProperty("item", "minecraft:stick");
        args.addProperty("count", 6);
        craft.add("args", args);
        steps.add(craft);
        var book = dev.friendai.features.crafting.FakeRecipeBook.vanillaLike();
        String missing = FreeTimePlanGate.craftPreflight(
                steps, Map.of("minecraft:stick", 2), book, Set.of(dev.friendai.features.crafting.Station.INVENTORY));
        assertFalse(missing.isBlank(), "crafting 6 sticks with 2 sticks and no planks must be refused");
        assertTrue(missing.contains("minecraft:stick"), missing);
        assertTrue(missing.contains("planks"), missing);

        String supplied = FreeTimePlanGate.craftPreflight(
                steps,
                Map.of("minecraft:stick", 2, "minecraft:oak_planks", 4),
                book,
                Set.of(dev.friendai.features.crafting.Station.INVENTORY));
        assertTrue(supplied.isBlank(), "four planks cover six sticks: " + supplied);
    }

    @Test
    void aLaterCraftSeesWhatEarlierCraftsConsumed() {
        com.google.gson.JsonArray steps = new com.google.gson.JsonArray();
        for (int i = 0; i < 2; i++) {
            com.google.gson.JsonObject craft = new com.google.gson.JsonObject();
            craft.addProperty("tool", "craft_item");
            com.google.gson.JsonObject args = new com.google.gson.JsonObject();
            args.addProperty("item", "minecraft:stick");
            args.addProperty("count", 4);
            craft.add("args", args);
            steps.add(craft);
        }
        var book = dev.friendai.features.crafting.FakeRecipeBook.vanillaLike();
        String missing = FreeTimePlanGate.craftPreflight(
                steps,
                Map.of("minecraft:oak_planks", 2),
                book,
                Set.of(dev.friendai.features.crafting.Station.INVENTORY));
        assertFalse(missing.isBlank(), "the second stick batch has no planks left");
        assertTrue(missing.contains("minecraft:stick"), missing);
    }

    @Test
    void aCraftAfterAnUnknownSupplyStepIsLeftToLiveReplanning() {
        com.google.gson.JsonArray steps = new com.google.gson.JsonArray();
        com.google.gson.JsonObject obtain = new com.google.gson.JsonObject();
        obtain.addProperty("tool", "obtain_item");
        com.google.gson.JsonObject obtainArgs = new com.google.gson.JsonObject();
        obtainArgs.addProperty("item", "minecraft:oak_log");
        obtain.add("args", obtainArgs);
        steps.add(obtain);
        com.google.gson.JsonObject craft = new com.google.gson.JsonObject();
        craft.addProperty("tool", "craft_item");
        com.google.gson.JsonObject craftArgs = new com.google.gson.JsonObject();
        craftArgs.addProperty("item", "minecraft:stick");
        craftArgs.addProperty("count", 4);
        craft.add("args", craftArgs);
        steps.add(craft);
        String problem = FreeTimePlanGate.craftPreflight(
                steps,
                Map.of(),
                dev.friendai.features.crafting.FakeRecipeBook.vanillaLike(),
                Set.of(dev.friendai.features.crafting.Station.INVENTORY));
        assertTrue(problem.isBlank(), "the earlier obtain may supply the log: " + problem);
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

    @Test
    void mutuallyExclusiveCraftsEachSeeTheSameStockButARepeatConsumesEveryIteration() {
        var book = dev.friendai.features.crafting.FakeRecipeBook.vanillaLike();
        String branchPlan = "[{\"when\":{\"has_item\":\"minecraft:oak_planks\"},"
                + "\"then\":[{\"tool\":\"craft_item\",\"args\":{\"item\":\"minecraft:stick\",\"count\":4}}],"
                + "\"else\":[{\"tool\":\"craft_item\",\"args\":{\"item\":\"minecraft:stick\",\"count\":4}}]}]";
        String branches = FreeTimePlanGate.craftPreflight(
                com.google.gson.JsonParser.parseString(branchPlan).getAsJsonArray(),
                Map.of("minecraft:oak_planks", 2),
                book,
                Set.of(dev.friendai.features.crafting.Station.INVENTORY));
        assertTrue(branches.isBlank(), "each mutually exclusive branch fits the two planks: " + branches);
        String repeat = "[{\"repeat\":{\"steps\":[{\"tool\":\"craft_item\",\"args\":"
                + "{\"item\":\"minecraft:stick\",\"count\":4}}],"
                + "\"until\":{\"type\":\"has_item\",\"item\":\"minecraft:stick\",\"count\":8},\"max_iterations\":2}}]";
        String repeated = FreeTimePlanGate.craftPreflight(
                com.google.gson.JsonParser.parseString(repeat).getAsJsonArray(),
                Map.of("minecraft:oak_planks", 2),
                book,
                Set.of(dev.friendai.features.crafting.Station.INVENTORY));
        assertFalse(repeated.isBlank(), "the second repeat iteration has no planks");
        assertTrue(repeated.contains("minecraft:stick"), repeated);
    }

    @Test
    void aRepeatStopsWhenItsProvenGuardAlreadyHoldsOrIsSatisfiedByOneCraft() {
        var book = dev.friendai.features.crafting.FakeRecipeBook.vanillaLike();
        String zero = "[{\"repeat\":{\"steps\":[{\"tool\":\"craft_item\",\"args\":"
                + "{\"item\":\"minecraft:stick\",\"count\":4}}],"
                + "\"until\":{\"type\":\"has_item\",\"item\":\"minecraft:stick\",\"count\":4},"
                + "\"max_iterations\":4}}]";
        String already = FreeTimePlanGate.craftPreflight(
                com.google.gson.JsonParser.parseString(zero).getAsJsonArray(),
                Map.of("minecraft:stick", 4),
                book,
                Set.of(dev.friendai.features.crafting.Station.INVENTORY));
        assertTrue(already.isBlank(), "the stop guard already holds before entry: " + already);
        String one = "[{\"repeat\":{\"steps\":[{\"tool\":\"craft_item\",\"args\":"
                + "{\"item\":\"minecraft:stick\",\"count\":4}}],"
                + "\"until\":{\"type\":\"has_item\",\"item\":\"minecraft:stick\",\"count\":4},"
                + "\"max_iterations\":4}}]";
        String satisfied = FreeTimePlanGate.craftPreflight(
                com.google.gson.JsonParser.parseString(one).getAsJsonArray(),
                Map.of("minecraft:oak_planks", 2),
                book,
                Set.of(dev.friendai.features.crafting.Station.INVENTORY));
        assertTrue(satisfied.isBlank(), "one craft satisfies the guard without a second iteration: " + satisfied);
    }

    private static WorldFacts facts(Map<String, Integer> blocks) {
        return new WorldFacts(blocks, Map.of(), Map.of(), Map.of(), Set.of(), true, true);
    }

    private static Source source(String block) {
        return new Source.Mine(block, ToolNeed.HAND, 1.0, true, 0, true);
    }

    private static final Map<String, List<Source>> FOOD_SOURCES = Map.of(
            "minecraft:apple", List.of(source("minecraft:oak_leaves")),
            "minecraft:bread", List.of(source("minecraft:wheat")),
            "minecraft:carrot", List.of(source("minecraft:carrots")),
            "minecraft:sweet_berries", List.of(source("minecraft:sweet_berry_bush")));

    @Test
    void snowyTaigaFactsPreferTheFoodSourceThatIsActuallyPresent() {
        List<String> order = FreeTimePlanGate.foodFallbackOrder(
                FreeTimePlanGate.FOOD_FALLBACKS,
                facts(Map.of("minecraft:sweet_berry_bush", 2)),
                id -> true,
                FOOD_SOURCES::get,
                "minecraft:snowy_taiga");

        assertEquals("minecraft:sweet_berries", order.getFirst(), "a present local source wins: " + order);
        assertFalse(order.contains("minecraft:apple"), "oak leaves are not plausible in a snowy taiga: " + order);
        assertFalse(order.contains("minecraft:bread"), "wheat is not plausible in a snowy taiga: " + order);
    }

    @Test
    void snowyTaigaWithoutPresentFoodOnlyAdmitsThePlausibleExploreFallback() {
        List<String> order = FreeTimePlanGate.foodFallbackOrder(
                FreeTimePlanGate.FOOD_FALLBACKS,
                facts(Map.of()),
                id -> true,
                FOOD_SOURCES::get,
                "minecraft:snowy_taiga");

        assertEquals(List.of("minecraft:sweet_berries"), order, "only the taiga berry search is plausible");
    }

    @Test
    void aBiomeWithoutAPlausibleFallbackLeavesNothingToSearch() {
        List<String> order = FreeTimePlanGate.foodFallbackOrder(
                FreeTimePlanGate.FOOD_FALLBACKS, facts(Map.of()), id -> true, FOOD_SOURCES::get, "minecraft:desert");

        assertTrue(order.isEmpty(), "nothing locally plausible to search for in a desert: " + order);
    }

    @Test
    void aPresentSourceBeatsAPlausibleOneAndSafeFilterApplies() {
        List<String> order = FreeTimePlanGate.foodFallbackOrder(
                FreeTimePlanGate.FOOD_FALLBACKS,
                facts(Map.of("minecraft:oak_leaves", 1)),
                id -> !id.equals("minecraft:apple"),
                FOOD_SOURCES::get,
                "minecraft:plains");

        assertFalse(order.contains("minecraft:apple"), "an unsafe present food is filtered out: " + order);
        assertTrue(order.contains("minecraft:carrot") || order.contains("minecraft:bread"), order.toString());

        List<String> withApple = FreeTimePlanGate.foodFallbackOrder(
                FreeTimePlanGate.FOOD_FALLBACKS,
                facts(Map.of("minecraft:oak_leaves", 1)),
                id -> true,
                FOOD_SOURCES::get,
                "minecraft:plains");
        assertEquals("minecraft:apple", withApple.getFirst(), "the present source is preferred: " + withApple);
    }
}
