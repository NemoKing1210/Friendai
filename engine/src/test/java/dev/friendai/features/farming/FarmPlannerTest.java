package dev.friendai.features.farming;

import static dev.friendai.features.farming.FarmFixtures.WHEAT_SEEDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FarmPlannerTest {
    private static FarmPlan plan(FarmSnapshot snapshot) {
        return FarmPlanner.plan(snapshot, FarmGoal.defaults(), FarmFixtures.book());
    }

    @Test
    void harvestsRipeCellsWithReplantPairs() {
        FarmSnapshot snapshot = FarmFixtures.field(Map.of(WHEAT_SEEDS, 3), "RRR");
        List<FieldCell> c = snapshot.cells();
        assertEquals(
                List.of(
                        new FarmStep.Harvest(c.get(0)), new FarmStep.Replant(c.get(0), WHEAT_SEEDS),
                        new FarmStep.Harvest(c.get(1)), new FarmStep.Replant(c.get(1), WHEAT_SEEDS),
                        new FarmStep.Harvest(c.get(2)), new FarmStep.Replant(c.get(2), WHEAT_SEEDS)),
                plan(snapshot).steps());
    }

    @Test
    void fruitIsHarvestedButNotReplanted() {
        FarmSnapshot snapshot = FarmFixtures.field(Map.of(), "F");
        assertEquals(
                List.of(new FarmStep.Harvest(snapshot.cells().get(0))),
                plan(snapshot).steps());
    }

    @Test
    void serpentineOrder() {
        FarmSnapshot snapshot = FarmFixtures.field(Map.of(WHEAT_SEEDS, 6), "RR", "RR", "RR");
        List<int[]> visited = new ArrayList<>();
        for (FarmStep step : plan(snapshot).steps()) {
            if (step instanceof FarmStep.Harvest harvest) {
                visited.add(new int[] {harvest.cell().dx(), harvest.cell().dz()});
            }
        }
        assertEquals(
                List.of("0,0", "1,0", "1,1", "0,1", "0,2", "1,2"),
                visited.stream().map(p -> p[0] + "," + p[1]).toList());
    }

    @Test
    void emptyAndBlockedFieldGivesEmptyPlan() {
        for (FarmSnapshot snapshot : List.of(FarmFixtures.field(Map.of()), FarmFixtures.field(Map.of(), "###"))) {
            FarmPlan plan = plan(snapshot);
            assertTrue(plan.steps().isEmpty());
            assertEquals("nothing to do", plan.describe());
        }
    }

    @Test
    void maxStepsCapsThePlan() {
        FarmSnapshot snapshot = FarmFixtures.field(Map.of(WHEAT_SEEDS, 40), "R".repeat(40));
        FarmPlan plan = FarmPlanner.plan(snapshot, new FarmGoal(null, false, false, 0, 10), FarmFixtures.book());
        assertEquals(10, plan.steps().size());
    }

    @Test
    void anOddStepCapLeavesCompleteHarvestReplantPairs() {
        FarmSnapshot snapshot = FarmFixtures.field(Map.of(WHEAT_SEEDS, 40), "R".repeat(40));
        FarmPlan plan = FarmPlanner.plan(snapshot, new FarmGoal(null, false, false, 0, 7), FarmFixtures.book());

        List<FarmStep> steps = plan.steps().stream()
                .filter(step -> !(step instanceof FarmStep.NeedSeeds))
                .toList();
        assertTrue(steps.size() <= 7, steps.toString());
        for (int i = 0; i < steps.size(); i += 2) {
            assertInstanceOf(FarmStep.Harvest.class, steps.get(i), "every harvest has its replant: " + steps);
            assertTrue(i + 1 < steps.size(), "a harvest must not lose its replant to the cap: " + steps);
            assertInstanceOf(FarmStep.Replant.class, steps.get(i + 1), "every harvest has its replant: " + steps);
        }
        assertEquals(
                steps.size() / 2,
                count(plan, FarmStep.Harvest.class),
                "each kept harvest is paired, so seed accounting matches the retained units");
    }

    @Test
    void seedAccountingIgnoresDroppedHarvests() {
        // Ten ripe cells each needing a replant, but the seed shortfall must count only the cells the cap keeps.
        FarmSnapshot snapshot = FarmFixtures.field(Map.of(), "R".repeat(10));
        FarmPlan plan = FarmPlanner.plan(snapshot, new FarmGoal(null, false, false, 6, 6), FarmFixtures.book(0.0));

        assertEquals(3, count(plan, FarmStep.Harvest.class), plan.steps().toString());
        assertEquals(3, count(plan, FarmStep.Replant.class), plan.steps().toString());
        assertEquals(List.of(new FarmStep.NeedSeeds(WHEAT_SEEDS, 3)), needs(plan));
    }

    @Test
    void aCappedPlanStillCountsOnlyCellsItWorksAsUnsown() {
        // Two ripe cells and two empty cells with no seeds: only the harvest pair fits in four steps.
        FarmSnapshot snapshot = FarmFixtures.field(Map.of(), "RR..");
        FarmPlan plan = FarmPlanner.plan(snapshot, new FarmGoal(null, false, false, 6, 4), FarmFixtures.book(0.0));

        assertEquals(2, count(plan, FarmStep.Harvest.class), plan.steps().toString());
        assertEquals(0, plan.unsown(), "cells beyond the cap are not reported as unsown: " + plan.steps());
        assertEquals(List.of(new FarmStep.NeedSeeds(WHEAT_SEEDS, 2)), needs(plan));
    }

    @Test
    void aLargeFieldStaysWithinItsBudget() {
        FarmSnapshot snapshot = FarmFixtures.field(Map.of(WHEAT_SEEDS, 900), "R".repeat(450) + ".".repeat(450));
        FarmPlan plan = FarmPlanner.plan(snapshot, new FarmGoal(null, true, true, 0, 40), FarmFixtures.book());
        long steps = plan.steps().stream()
                .filter(step -> !(step instanceof FarmStep.NeedSeeds))
                .count();
        assertTrue(steps <= 40, "the plan respects its step budget: " + steps);
    }

    @Test
    void isDeterministic() {
        FarmSnapshot snapshot = FarmFixtures.field(Map.of(WHEAT_SEEDS, 4), "RgR", "kRr");
        assertEquals(plan(snapshot).steps(), plan(snapshot).steps());
    }

    @Test
    void growingCellsAreLeftAlone() {
        assertTrue(plan(FarmFixtures.field(Map.of(), "gk")).steps().isEmpty());
    }

    private static List<FarmStep.Sow> sows(FarmPlan plan) {
        return plan.steps().stream()
                .filter(FarmStep.Sow.class::isInstance)
                .map(FarmStep.Sow.class::cast)
                .toList();
    }

    private static List<FarmStep.NeedSeeds> needs(FarmPlan plan) {
        return plan.steps().stream()
                .filter(FarmStep.NeedSeeds.class::isInstance)
                .map(FarmStep.NeedSeeds.class::cast)
                .toList();
    }

    private static long count(FarmPlan plan, Class<? extends FarmStep> type) {
        return plan.steps().stream().filter(type::isInstance).count();
    }

    @Test
    void sowsEmptyFarmlandWithCarriedSeeds() {
        FarmPlan plan = plan(FarmFixtures.field(Map.of(WHEAT_SEEDS, 2), ".."));
        assertEquals(2, sows(plan).size());
        assertTrue(sows(plan).stream().allMatch(sow -> sow.seed().equals(WHEAT_SEEDS)));
        assertEquals(0, plan.unsown());
        assertTrue(needs(plan).isEmpty());
    }

    @Test
    void foodNeedHighPrefersCarrots() {
        Map<String, Integer> seeds = Map.of(WHEAT_SEEDS, 5, FarmFixtures.CARROT, 5);
        FarmSnapshot hungry = FarmFixtures.withFoodNeed(FarmFixtures.field(seeds, ".."), FoodNeed.HIGH);
        assertTrue(sows(plan(hungry)).stream().allMatch(sow -> sow.seed().equals(FarmFixtures.CARROT)));
        assertEquals(2, sows(plan(hungry)).size());
    }

    @Test
    void diversityPrefersTheLeastRepresentedCrop() {
        Map<String, Integer> seeds = Map.of(WHEAT_SEEDS, 5, FarmFixtures.CARROT, 5);
        FarmPlan plan = plan(FarmFixtures.field(seeds, "kk."));
        assertEquals(WHEAT_SEEDS, sows(plan).get(0).seed());
    }

    @Test
    void soilConstrainsChoice() {
        FarmPlan soulSand = plan(FarmFixtures.field(Map.of(WHEAT_SEEDS, 3), "S"));
        assertTrue(sows(soulSand).isEmpty());
        assertEquals(1, soulSand.unsown());
        FarmPlan farmland = plan(FarmFixtures.field(Map.of(FarmFixtures.NETHER_WART, 3), "."));
        assertTrue(sows(farmland).isEmpty());
        assertEquals(1, farmland.unsown());
    }

    @Test
    void explicitCropWins() {
        Map<String, Integer> seeds = Map.of(WHEAT_SEEDS, 3, FarmFixtures.CARROT, 3);
        FarmSnapshot field = FarmFixtures.field(seeds, ".");
        FarmPlan carrots =
                FarmPlanner.plan(field, new FarmGoal(FarmFixtures.CARROT, false, false, 0, 512), FarmFixtures.book());
        assertEquals(FarmFixtures.CARROT, sows(carrots).get(0).seed());

        FarmSnapshot onlyWheat = FarmFixtures.field(Map.of(WHEAT_SEEDS, 3), ".");
        FarmPlan missing = FarmPlanner.plan(
                onlyWheat, new FarmGoal(FarmFixtures.CARROT, false, false, 0, 512), FarmFixtures.book());
        assertEquals(1, missing.unsown());
        assertEquals(List.of(new FarmStep.NeedSeeds(FarmFixtures.CARROT, 1)), needs(missing));
    }

    @Test
    void aHarvestOrderPicksOnlyItsCropUpToTheLimit() {
        FarmSnapshot field = FarmFixtures.withHoe(
                FarmFixtures.field(Map.of(WHEAT_SEEDS, 3, FarmFixtures.CARROT, 3), "rrR.", "Rr."), true);
        FarmPlan plan = FarmPlanner.plan(
                field, new FarmGoal(null, true, true, 0, 512, "minecraft:carrots", 2), FarmFixtures.book());

        List<FarmStep.Harvest> harvests = plan.steps().stream()
                .filter(FarmStep.Harvest.class::isInstance)
                .map(FarmStep.Harvest.class::cast)
                .toList();
        assertEquals(2, harvests.size());
        assertEquals(
                List.of("0,0", "1,0"),
                harvests.stream().map(h -> h.cell().dx() + "," + h.cell().dz()).toList());
        harvests.forEach(h -> assertEquals("minecraft:carrots", h.cell().crop()));
        assertEquals(2, count(plan, FarmStep.Replant.class));
        assertTrue(sows(plan).isEmpty(), "a harvest run does not sow the empty soil");
        assertEquals(0, plan.unsown());
        assertTrue(plan.steps().stream().noneMatch(FarmStep.Till.class::isInstance), "a harvest run does not till");
        // The third carrot and both wheat cells are left for someone who asked for them.
        assertTrue(plan.steps().stream()
                .noneMatch(step ->
                        step instanceof FarmStep.Harvest h && !h.cell().crop().equals("minecraft:carrots")));
    }

    @Test
    void aHarvestOrderWithoutALimitPicksEveryCellOfItsCrop() {
        FarmSnapshot field = FarmFixtures.field(Map.of(), "rrr", "RRR");
        FarmPlan plan = FarmPlanner.plan(
                field, new FarmGoal(null, false, false, 0, 512, "minecraft:carrots", 0), FarmFixtures.book());
        assertEquals(3, count(plan, FarmStep.Harvest.class));
        assertEquals(3, count(plan, FarmStep.Replant.class));
    }

    @Test
    void aHarvestOrderForAnAbsentCropPlansNothing() {
        FarmPlan plan = FarmPlanner.plan(
                FarmFixtures.field(Map.of(WHEAT_SEEDS, 3), "RR."),
                new FarmGoal(null, false, false, 0, 512, "minecraft:carrots", 4),
                FarmFixtures.book());
        assertTrue(plan.steps().isEmpty());
    }

    @Test
    void shortageKeepsUsefulPartialPlan() {
        FarmPlan plan = plan(FarmFixtures.field(Map.of(), "RR.."));
        assertEquals(2, count(plan, FarmStep.Harvest.class));
        assertEquals(2, count(plan, FarmStep.Replant.class));
        assertEquals(2, plan.unsown());
        assertEquals(List.of(new FarmStep.NeedSeeds(WHEAT_SEEDS, 2)), needs(plan));
    }

    @Test
    void oneCarriedSeedSowsOneOfTwoCells() {
        FarmPlan plan = plan(FarmFixtures.field(Map.of(WHEAT_SEEDS, 1), "RR.."));
        assertEquals(1, sows(plan).size());
        assertEquals(1, plan.unsown());
        assertEquals(List.of(new FarmStep.NeedSeeds(WHEAT_SEEDS, 1)), needs(plan));
    }

    @Test
    void noSeedsAtAllStillHarvests() {
        FarmPlan plan = plan(FarmFixtures.field(Map.of(), "R."));
        assertEquals(1, count(plan, FarmStep.Harvest.class));
        assertEquals(1, count(plan, FarmStep.Replant.class));
        assertEquals(1, plan.unsown());
        assertEquals(1, needs(plan).size());
    }

    @Test
    void replantShortageIsReported() {
        FarmPlan plan =
                FarmPlanner.plan(FarmFixtures.field(Map.of(), "R"), FarmGoal.defaults(), FarmFixtures.book(0.0));
        assertEquals(1, count(plan, FarmStep.Replant.class));
        assertEquals(List.of(new FarmStep.NeedSeeds(WHEAT_SEEDS, 1)), needs(plan));
    }

    @Test
    void reserveBlocksSowingNotReplanting() {
        FarmPlan plan = FarmPlanner.plan(
                FarmFixtures.field(Map.of(WHEAT_SEEDS, 2), "R."),
                new FarmGoal(null, false, false, 2, 512),
                FarmFixtures.book());
        assertEquals(1, count(plan, FarmStep.Replant.class));
        assertTrue(sows(plan).isEmpty());
        assertEquals(1, plan.unsown());
    }

    @Test
    void usesExpectedHarvestSeedsForSowing() {
        FarmPlan plan =
                FarmPlanner.plan(FarmFixtures.field(Map.of(), "R."), FarmGoal.defaults(), FarmFixtures.book(3.0));
        assertEquals(1, count(plan, FarmStep.Replant.class));
        assertEquals(1, sows(plan).size());
        assertEquals(0, plan.unsown());
    }

    private static FarmPlan plan(FarmSnapshot snapshot, boolean till, boolean boneMeal) {
        return FarmPlanner.plan(snapshot, new FarmGoal(null, till, boneMeal, 0, 512), FarmFixtures.book());
    }

    @Test
    void tillsOnlyWithHoeAndGoal() {
        FarmSnapshot noHoe = FarmFixtures.field(Map.of(WHEAT_SEEDS, 3), "ttt");
        assertTrue(plan(FarmFixtures.withHoe(noHoe, true), false, false).steps().isEmpty());
        FarmPlan blocked = plan(noHoe, true, false);
        assertTrue(blocked.steps().isEmpty());
        assertTrue(blocked.notes().contains("missing hoe"));
        FarmPlan tilled = plan(FarmFixtures.withHoe(noHoe, true), true, false);
        assertEquals(6, tilled.steps().size());
        for (int i = 0; i < 6; i += 2) {
            assertInstanceOf(FarmStep.Till.class, tilled.steps().get(i));
            assertInstanceOf(FarmStep.Sow.class, tilled.steps().get(i + 1));
        }
    }

    @Test
    void tillCapIs16() {
        FarmSnapshot field = FarmFixtures.withHoe(FarmFixtures.field(Map.of(WHEAT_SEEDS, 20), "t".repeat(20)), true);
        assertEquals(16, count(plan(field, true, false), FarmStep.Till.class));
    }

    @Test
    void tilledCellWithoutSeedsIsUnsown() {
        FarmPlan plan = plan(FarmFixtures.withHoe(FarmFixtures.field(Map.of(), "t"), true), true, false);
        assertEquals(1, count(plan, FarmStep.Till.class));
        assertTrue(sows(plan).isEmpty());
        assertEquals(1, plan.unsown());
        assertEquals(1, needs(plan).size());
    }

    @Test
    void bonemealOrdersByAgeDescending() {
        FarmSnapshot field = FarmFixtures.withBoneMeal(FarmFixtures.field(Map.of(), "153"), 2);
        List<FieldCell> c = field.cells();
        FarmPlan plan = plan(field, false, true);
        assertEquals(List.of(new FarmStep.Bonemeal(c.get(1)), new FarmStep.Bonemeal(c.get(2))), plan.steps());
    }

    @Test
    void bonemealOnlyWhenRequested() {
        FarmSnapshot field = FarmFixtures.withBoneMeal(FarmFixtures.field(Map.of(), "153"), 2);
        assertEquals(0, count(plan(field, false, false), FarmStep.Bonemeal.class));
        FarmPlan none = plan(FarmFixtures.withBoneMeal(field, 0), false, true);
        assertEquals(0, count(none, FarmStep.Bonemeal.class));
        assertTrue(none.notes().contains("no bone meal"));
    }

    @Test
    void stepOrderIsHarvestSowTillBonemeal() {
        FarmSnapshot field = FarmFixtures.withBoneMeal(
                FarmFixtures.withHoe(FarmFixtures.field(Map.of(WHEAT_SEEDS, 9), "R.t3"), true), 1);
        List<FarmStep> steps = plan(field, true, true).steps();
        List<Class<?>> order =
                List.of(FarmStep.Harvest.class, FarmStep.Sow.class, FarmStep.Till.class, FarmStep.Bonemeal.class);
        int last = -1;
        for (Class<?> type : order) {
            int first = -1;
            for (int i = 0; i < steps.size(); i++) {
                if (type.isInstance(steps.get(i))) {
                    first = i;
                    break;
                }
            }
            assertTrue(first > last, type.getSimpleName() + " out of order in " + steps);
            last = first;
        }
    }
}
