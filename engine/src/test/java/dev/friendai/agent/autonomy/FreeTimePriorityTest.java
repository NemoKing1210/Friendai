package dev.friendai.agent.autonomy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FreeTimePriorityTest {
    private static DevelopmentPlan.Facts facts(FreeTimePriority priority) {
        // Unsheltered bare base with no food and no gear: the same facts for every preference.
        return new DevelopmentPlan.Facts(
                new BaseAgenda.Facilities(false, 0, 1, 0, 0, 0, 0),
                1,
                "WOOD",
                List.of("minecraft:wooden_pickaxe"),
                true,
                true,
                true,
                1000L,
                priority);
    }

    @Test
    void theTwoPreferencesRankIdenticalFactsDifferently() {
        var none = DevelopmentPlan.resolve(facts(FreeTimePriority.NONE), null, Set.of(), Set.of());
        var food = DevelopmentPlan.resolve(facts(FreeTimePriority.FOOD_AND_FARMING), null, Set.of(), Set.of());
        var base = DevelopmentPlan.resolve(facts(FreeTimePriority.BASE_AND_WORKSHOP), null, Set.of(), Set.of());

        assertEquals("SHELTER", none.state().milestoneId(), "without a preference the existing order applies");
        assertEquals("FOOD", food.state().milestoneId(), "food preference favors eligible food work");
        assertEquals("SHELTER", base.state().milestoneId(), "base preference favors the eligible shelter facility");
        assertTrue(food.state().milestoneId().equals("FOOD")
                && base.state().milestoneId().equals("SHELTER"));
    }

    @Test
    void foodPreferenceFavorsFoodAndFarmingNeedsWhileBaseFavorsFacilities() {
        List<Need> needs = List.of(
                new Need(NeedKind.GEAR, 55, Executor.DIRECTOR, "gear"),
                new Need(NeedKind.FARM, 45, Executor.DIRECTOR, "farm"),
                new Need(NeedKind.BUILD, 35, Executor.DIRECTOR, "build"),
                new Need(NeedKind.FOOD, 75, Executor.DIRECTOR, "food"));
        var foodOrder = FreeTimePriority.orderNeeds(needs, FreeTimePriority.FOOD_AND_FARMING);
        assertEquals("FARM", foodOrder.getFirst().kind().name());
        assertTrue(foodOrder.indexOf(needs.get(1)) < foodOrder.indexOf(needs.get(0)));
        assertEquals("FOOD", foodOrder.get(1).kind().name());
        var baseOrder = FreeTimePriority.orderNeeds(needs, FreeTimePriority.BASE_AND_WORKSHOP);
        assertEquals("BUILD", baseOrder.getFirst().kind().name());
        assertTrue(baseOrder.indexOf(needs.get(2)) < baseOrder.indexOf(needs.get(0)));
        assertTrue(baseOrder.indexOf(needs.get(2)) < baseOrder.indexOf(needs.get(3)));
        assertEquals(needs, FreeTimePriority.orderNeeds(needs, FreeTimePriority.NONE));
        assertEquals(
                List.of(NeedKind.STORAGE, NeedKind.BUILD, NeedKind.GEAR),
                FreeTimePriority.fallbackOrder(
                        FreeTimePriority.BASE_AND_WORKSHOP, List.of(NeedKind.GEAR, NeedKind.STORAGE, NeedKind.BUILD)));
    }

    @Test
    void aChangedPreferenceSwitchesOnlyToAnEligibleFavoredMilestoneAndSafetyStaysFirst() {
        var stored = new DevelopmentPlan.State("GEAR_WOOD", 100, "craft a wooden pickaxe", "");
        var facts = facts(FreeTimePriority.FOOD_AND_FARMING);
        var switched = DevelopmentPlan.resolve(facts, stored, Set.of(), Set.of());
        assertEquals("FOOD", switched.state().milestoneId());

        // When the favored building milestone is unavailable, the stored independent work keeps its place.
        var storedFood = new DevelopmentPlan.State("FOOD", 100, "gather food", "");
        var baseFacts = new DevelopmentPlan.Facts(
                new BaseAgenda.Facilities(false, 0, 1, 0, 0, 0, 0),
                1,
                "WOOD",
                List.of("minecraft:wooden_pickaxe"),
                false,
                true,
                true,
                1000L,
                FreeTimePriority.BASE_AND_WORKSHOP);
        var kept = DevelopmentPlan.resolve(baseFacts, storedFood, Set.of(), Set.of());
        assertEquals("FOOD", kept.state().milestoneId(), "a prohibited building milestone is never selected");

        // The hunger reflex is still a reflex in ShiftPolicy; a priority cannot turn it into a director choice.
        assertTrue(
                ShiftPolicy.cancelsRunningShift(NeedKind.HUNGER),
                "urgent safety needs remain outside preference ranking");
        assertFalse(FreeTimePriority.FOOD_AND_FARMING.favors(NeedKind.HUNGER));
        assertEquals(
                FreeTimePriority.FOOD_AND_FARMING,
                FreeTimePriority.parse("food").orElseThrow());
        assertEquals(FreeTimePriority.NONE, FreeTimePriority.parse("").orElseThrow());
        assertTrue(FreeTimePriority.parse("unknown-priority").isEmpty());
    }
}
