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
}
