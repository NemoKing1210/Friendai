package dev.friendai.features.acquisition;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.acquisition.StepVerification.Evidence;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class StepVerificationTest {
    private static final ObtainStep MINE = new ObtainStep.Mine("minecraft:oak_log", 3, ToolNeed.HAND);
    private static final String LOG = "minecraft:oak_log";

    private static Evidence evidence(int logs, int blocks, Set<Long> sites) {
        Map<String, Integer> products = new LinkedHashMap<>();
        products.put(LOG, logs);
        return new Evidence(products, blocks, sites);
    }

    private static Evidence evidence(int logs, int blocks) {
        return evidence(logs, blocks, Set.of());
    }

    @Test
    void aMineThatChangedNothingIsNotProgress() {
        Evidence before = evidence(0, 2);
        assertFalse(StepVerification.progressed(MINE, StepVerification.between(before, before, false)));
    }

    @Test
    void aMineThatAddedItsOwnProductIsProgress() {
        Evidence before = evidence(0, 2);
        Evidence after = evidence(1, 2);
        assertTrue(StepVerification.progressed(MINE, StepVerification.between(before, after, false)));
    }

    @Test
    void aMineWhoseBagChangedOnlyOutsideItsProductsIsNotProgress() {
        // The block dropped a sapling or the companion ate something: the oak log count is unchanged.
        Evidence before = evidence(0, 2);
        Evidence after = evidence(0, 2);
        assertFalse(StepVerification.progressed(MINE, StepVerification.between(before, after, false)));
    }

    @Test
    void aMineThatRevealedMoreOfItsOwnBlockIsProgress() {
        Evidence before = evidence(0, 2);
        Evidence after = evidence(0, 3);
        assertTrue(StepVerification.progressed(MINE, StepVerification.between(before, after, false)));
    }

    @Test
    void aMineThatGivenUpASourceIsNotProgress() {
        Evidence before = evidence(0, 3);
        Evidence after = evidence(0, 2);
        assertFalse(StepVerification.progressed(MINE, StepVerification.between(before, after, false)));
    }

    @Test
    void aMineThatFoundASiteAtEqualCountIsProgress() {
        // A replacement site of the same block is a new source even when the number of sites did not rise.
        Evidence before = evidence(0, 0, Set.of(1L));
        Evidence after = evidence(0, 0, Set.of(2L));
        assertTrue(StepVerification.progressed(MINE, StepVerification.between(before, after, false)));
    }

    @Test
    void aMineThatLostItsOnlySiteForAnotherGainsNothing() {
        // Two sites were known and one is gone: the remaining site is not new evidence, and the loss is not progress.
        Evidence before = evidence(0, 0, Set.of(1L, 2L));
        Evidence after = evidence(0, 0, Set.of(2L));
        assertFalse(StepVerification.progressed(MINE, StepVerification.between(before, after, false)));
    }

    @Test
    void anArrivedTravelStepIsProgressWithoutProducingAnItem() {
        ObtainStep travel = new ObtainStep.Travel("minecraft:the_nether");
        Evidence before = evidence(0, 0);

        // Arriving yields no carried or source evidence of its own; judging it by production made the trip report an
        // unchanged step and fail the order after a real arrival.
        assertTrue(StepVerification.progressed(travel, StepVerification.between(before, before, false)));
    }

    @Test
    void aVisitIsProgressOnlyWhenItVerifiedTheSite() {
        ObtainStep visit = new ObtainStep.VisitResource(7L, "minecraft:overworld", "minecraft:oak_log");
        Evidence before = evidence(0, 0);

        assertTrue(StepVerification.progressed(visit, StepVerification.between(before, before, true)));
        assertFalse(StepVerification.progressed(visit, StepVerification.between(before, evidence(9, 9), false)));
    }

    @Test
    void aTraderInspectionIsNotJudgedByCarriedEffects() {
        ObtainStep inspect = new ObtainStep.InspectTrader(java.util.UUID.randomUUID());
        Evidence before = evidence(0, 0);

        assertTrue(StepVerification.progressed(inspect, StepVerification.between(before, before, false)));
    }

    @Test
    void aHuntOrMineWithoutItsDropMayTryAgainWhileADeterministicStepCannot() {
        assertTrue(StepVerification.yieldMayMiss(new ObtainStep.Hunt("minecraft:enderman", 1)));
        // Gravel into flint or grass into seeds can miss twice; that variance is not proof the route is stuck.
        assertTrue(StepVerification.yieldMayMiss(MINE), "a stochastic mine may retry instead of failing outright");
        assertFalse(StepVerification.yieldMayMiss(new ObtainStep.Craft("minecraft:oak_planks", 4)));
    }

    @Test
    void aCraftIsJudgedByWhatItProduced() {
        ObtainStep craft = new ObtainStep.Craft("minecraft:oak_planks", 4);
        Map<String, Integer> empty = new LinkedHashMap<>();
        Map<String, Integer> planks = new LinkedHashMap<>();
        planks.put("minecraft:oak_planks", 4);

        assertTrue(StepVerification.progressed(
                craft,
                StepVerification.between(new Evidence(empty, 0, Set.of()), new Evidence(planks, 0, Set.of()), false)));
        assertFalse(StepVerification.progressed(
                craft,
                StepVerification.between(new Evidence(empty, 0, Set.of()), new Evidence(empty, 0, Set.of()), false)));
    }

    @Test
    void anExploreIsCreditedOnlyWhenItRevealedItsBlock() {
        ObtainStep explore = new ObtainStep.Explore("minecraft:iron_ore", true, 16);
        Map<String, Integer> products = new LinkedHashMap<>();
        products.put("minecraft:raw_iron", 0);
        Evidence before = new Evidence(products, 0, Set.of());
        Evidence sighted = new Evidence(products, 2, Set.of());

        assertTrue(StepVerification.progressed(explore, StepVerification.between(before, sighted, false)));
        assertFalse(StepVerification.progressed(explore, StepVerification.between(before, before, false)));
    }

    @Test
    void anExploreThatSeesTheSameSiteAgainIsNotProgress() {
        ObtainStep explore = new ObtainStep.Explore("minecraft:cobblestone", false, 0);
        Map<String, Integer> products = products();
        Evidence before = new Evidence(products, 0, Set.of(11L));
        Evidence same = new Evidence(products, 0, Set.of(11L));
        Evidence replacement = new Evidence(products, 0, Set.of(12L));

        assertFalse(StepVerification.progressed(explore, StepVerification.between(before, same, false)));
        assertTrue(StepVerification.progressed(explore, StepVerification.between(before, replacement, false)));
    }

    private static Map<String, Integer> products() {
        Map<String, Integer> products = new LinkedHashMap<>();
        products.put("minecraft:cobblestone", 0);
        return products;
    }

    @Test
    void aBagDifferenceOutsideTheStepProductsIsIgnored() {
        // A stack the step never touches moves the bag, but the step's own product map is what is compared.
        Map<String, Integer> before = new LinkedHashMap<>();
        before.put(LOG, 0);
        before.put("minecraft:bread", 1);
        Map<String, Integer> after = new LinkedHashMap<>();
        after.put(LOG, 0);
        after.put("minecraft:bread", 0);

        assertFalse(StepVerification.produced(before, after));
    }

    @Test
    void evidenceSnapshotsOnlyTheNamedProducts() {
        Map<String, Integer> bag = new LinkedHashMap<>();
        bag.put(LOG, 2);
        bag.put("minecraft:stick", 7);

        Evidence evidence = Evidence.of(bag, Set.of(LOG), 0, Set.of());

        assertTrue(evidence.products().containsKey(LOG));
        assertFalse(evidence.products().containsKey("minecraft:stick"));
    }

    @Test
    void anEvidenceSnapshotWithNothingCountsAsNoEffect() {
        Evidence before = Evidence.NONE;
        Evidence after = new Evidence(Map.of(), 0, new LinkedHashSet<>());

        assertFalse(after.betterThan(before));
    }

    @Test
    void anExploreThatConfirmsAKnownTargetIsProgress() {
        ObtainStep explore = new ObtainStep.Explore("minecraft:spruce_log", true, 16);
        Map<String, Integer> products = new LinkedHashMap<>();
        products.put("minecraft:spruce_log", 0);
        Evidence same = new Evidence(products, 0, Set.of());

        // The search confirmed the target from existing evidence (0 viewpoints, no new block): verified=true.
        assertTrue(
                StepVerification.progressed(explore, StepVerification.between(same, same, true)),
                "a search that confirmed a known target is progress, so the next plan can mine it");
        assertFalse(
                StepVerification.progressed(explore, StepVerification.between(same, same, false)),
                "an unverified search over the same evidence is still not progress");
    }
}
