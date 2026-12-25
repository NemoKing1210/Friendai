package dev.friendai.features.knowledge.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ExpeditionKitPolicyTest {
    private static final String PICKAXE = "minecraft:iron_pickaxe";

    private static ExpeditionKitPolicy.Stack stack(String id, int count) {
        return new ExpeditionKitPolicy.Stack(id, count);
    }

    private static ExpeditionKitPolicy.Stack tool(String kind, int durability) {
        return new ExpeditionKitPolicy.Stack(PICKAXE, 1, durability, Set.of(kind), "", 0.0, Map.of());
    }

    private static ExpeditionKitPolicy.Stack pickaxe(String id, int durability, boolean harvestsTarget) {
        return new ExpeditionKitPolicy.Stack(
                id, 1, durability, Set.of(ExpeditionKitPolicy.PICKAXE_TOOL), "", 0.0, Map.of(), harvestsTarget);
    }

    private static ExpeditionKitPolicy.Facts ready() {
        return new ExpeditionKitPolicy.Facts(20, 10, List.of(), Map.of(), 0, Set.of(), false, false);
    }

    @Test
    void aSurfacedTripWithFoodAndRoomHasNothingToFix() {
        assertTrue(ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.SURFACE, ready())
                .isEmpty());
    }

    @Test
    void lowFoodAndAFullBagAreBothNamed() {
        var facts = new ExpeditionKitPolicy.Facts(5, 1, List.of(), Map.of(), 0, Set.of(), false, true);
        List<String> problems = ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.SURFACE, facts);
        assertEquals(2, problems.size(), problems.toString());
        assertTrue(problems.get(0).contains("need food"), problems.toString());
        assertTrue(problems.get(1).contains("free inventory slots"), problems.toString());
    }

    @Test
    void aShortLocalWalkToleratesLessFoodThanAnExpedition() {
        var local = new ExpeditionKitPolicy.Facts(4, 10, List.of(), Map.of(), 0, Set.of(), false, false);
        assertTrue(ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.SURFACE, local)
                .isEmpty());
        var starving = new ExpeditionKitPolicy.Facts(2, 10, List.of(), Map.of(), 0, Set.of(), false, false);
        assertFalse(ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.SURFACE, starving)
                .isEmpty());
        var expedition = new ExpeditionKitPolicy.Facts(4, 10, List.of(), Map.of(), 0, Set.of(), false, true);
        assertFalse(ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.SURFACE, expedition)
                .isEmpty());
    }

    @Test
    void carriedFoodCountsTowardTheHungerRequirement() {
        var withoutFood = new ExpeditionKitPolicy.Facts(2, 10, List.of(), Map.of(), 0, Set.of(), false, false);
        assertFalse(ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.SURFACE, withoutFood)
                .isEmpty());
        // Hunger 2 plus one bread's five points is enough for a short walk: the companion eats and goes.
        var withFood = new ExpeditionKitPolicy.Facts(2, 10, List.of(), Map.of(), 0, Set.of(), false, false, 5);
        assertTrue(ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.SURFACE, withFood)
                .isEmpty());
    }

    @Test
    void aDeepMineStillNeedsADurablePickaxe() {
        var facts = new ExpeditionKitPolicy.Facts(
                20, 10, List.of(tool(ExpeditionKitPolicy.PICKAXE_TOOL, 100)), Map.of(), 0, Set.of(), false, false);
        List<String> problems = ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.MINE_DEEP, facts);
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.get(0).contains("160 durability"), problems.toString());
    }

    @Test
    void twoStonePickaxesCarryADeepMineTogether() {
        // 131 each: neither one reaches 160, but a player swaps them as they break and together they cover the trip.
        var facts = new ExpeditionKitPolicy.Facts(
                20,
                10,
                List.of(pickaxe("minecraft:stone_pickaxe", 131, true), pickaxe("minecraft:stone_pickaxe", 131, true)),
                Map.of(),
                0,
                Set.of(),
                false,
                false);
        assertTrue(ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.MINE_DEEP, facts)
                .isEmpty());
    }

    @Test
    void aPickaxeThatCannotHarvestTheTargetAddsNoCapacity() {
        // A high-durability pickaxe of the wrong tier must not pass a mine it would only destroy the drops of.
        var facts = new ExpeditionKitPolicy.Facts(
                20, 10, List.of(pickaxe("minecraft:wooden_pickaxe", 300, false)), Map.of(), 0, Set.of(), false, false);
        List<String> problems = ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.MINE_DEEP, facts);
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.get(0).contains("160 durability"), problems.toString());
    }

    @Test
    void theRefusalNamesTheTotalTheBagMustReach() {
        var facts = new ExpeditionKitPolicy.Facts(
                20, 10, List.of(pickaxe("minecraft:stone_pickaxe", 131, true)), Map.of(), 0, Set.of(), false, false);
        List<String> problems = ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.MINE_DEEP, facts);
        assertTrue(problems.get(0).contains("in total"), problems.toString());
    }

    @Test
    void oneStonePickaxeRefusalNamesTheCarriedShortfallAndHowManyMoreToBring() {
        var facts = new ExpeditionKitPolicy.Facts(
                20, 10, List.of(pickaxe("minecraft:stone_pickaxe", 131, true)), Map.of(), 0, Set.of(), false, false);
        List<String> problems = ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.MINE_DEEP, facts);

        assertEquals(1, problems.size(), problems.toString());
        String refusal = problems.get(0);
        assertTrue(refusal.contains("carried 131 of 160 durability"), refusal);
        assertTrue(refusal.contains("29 short"), refusal);
        assertTrue(refusal.contains("bring 1 more pickaxe, 2 in total"), refusal);
        assertFalse(ExpeditionKitPolicy.hasPickaxe(ExpeditionKitPolicy.Stage.MINE_DEEP, facts));
    }

    @Test
    void noPickaxeAsksForTwoStonePickaxesToCoverADeepMine() {
        List<String> problems = ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.MINE_DEEP, ready());

        assertEquals(1, problems.size(), problems.toString());
        String refusal = problems.get(0);
        assertTrue(refusal.contains("carried 0 of 160 durability"), refusal);
        assertTrue(refusal.contains("160 short"), refusal);
        assertTrue(refusal.contains("bring 2 more pickaxes, 2 in total"), refusal);
    }

    @Test
    void aWornStonePickaxeAsksForEnoughFreshOnesToCoverTheShortfall() {
        var facts = new ExpeditionKitPolicy.Facts(
                20, 10, List.of(pickaxe("minecraft:stone_pickaxe", 10, true)), Map.of(), 0, Set.of(), false, false);
        String refusal = ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.MINE_DEEP, facts)
                .getFirst();

        assertTrue(refusal.contains("carried 10 of 160 durability"), refusal);
        assertTrue(refusal.contains("150 short"), refusal);
        assertTrue(refusal.contains("bring 2 more pickaxes, 3 in total"), refusal);
    }

    @Test
    void torchesAreOptionalForADeepMine() {
        // Torches only light the way when the companion happens to carry them; a missing torch never stops a dig.
        var facts = new ExpeditionKitPolicy.Facts(
                20, 10, List.of(tool(ExpeditionKitPolicy.PICKAXE_TOOL, 300)), Map.of(), 0, Set.of(), false, true);
        assertTrue(ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.MINE_DEEP, facts)
                .isEmpty());
    }

    @Test
    void anOffhandPickaxeCountsTowardTheTrip() {
        // The tool selector swaps a useful offhand tool into the main hand, so it is not a lost pickaxe.
        var facts = new ExpeditionKitPolicy.Facts(
                20,
                10,
                List.of(),
                Map.of(ExpeditionKitPolicy.SLOT_OFFHAND, tool(ExpeditionKitPolicy.PICKAXE_TOOL, 500)),
                0,
                Set.of(),
                false,
                false);
        assertTrue(ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.MINE_DEEP, facts)
                .isEmpty());
    }

    @Test
    void aShallowMineAcceptsAWoodenPickaxe() {
        var facts = new ExpeditionKitPolicy.Facts(
                20, 10, List.of(tool(ExpeditionKitPolicy.PICKAXE_TOOL, 24)), Map.of(), 0, Set.of(), false, false);
        assertTrue(ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.MINE_SHALLOW, facts)
                .isEmpty());
    }

    @Test
    void aBowWithoutArrowsIsNotADepartureProblem() {
        // A bow with no arrows is inert; a player puts it away and uses a sword instead of cancelling the trip.
        var facts = new ExpeditionKitPolicy.Facts(
                20, 10, List.of(stack("minecraft:bow", 1)), Map.of(), 0, Set.of(), true, false);
        assertTrue(ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.COMBAT, facts)
                .isEmpty());
    }

    @Test
    void theNetherNeedsFireResistance() {
        var facts = new ExpeditionKitPolicy.Facts(20, 10, List.of(), Map.of(), 0, Set.of(), false, true);
        List<String> problems = ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.NETHER, facts);
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.get(0).contains("fire resistance"), problems.toString());
    }

    @Test
    void theOceanNeedsWaterBreathing() {
        var facts = new ExpeditionKitPolicy.Facts(20, 10, List.of(), Map.of(), 0, Set.of(), false, true);
        List<String> problems = ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.OCEAN, facts);
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.get(0).contains("water breathing"), problems.toString());
    }

    @Test
    void anAvailableEffectSatisfiesTheEffectRule() {
        var active = new ExpeditionKitPolicy.Facts(
                20, 10, List.of(), Map.of(), 0, Set.of("minecraft:fire_resistance"), false, true);
        assertTrue(ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.NETHER, active)
                .isEmpty());
        // The adapter turns a carried potion into the effect it would grant, so the pure policy sees one rule.
        var carriedPotion = new ExpeditionKitPolicy.Facts(
                20,
                10,
                List.of(stack("minecraft:potion", 1)),
                Map.of(),
                0,
                Set.of("minecraft:water_breathing"),
                false,
                true);
        assertTrue(ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.OCEAN, carriedPotion)
                .isEmpty());
    }

    @Test
    void aLocalWalkDoesNotDemandTheStagesPotion() {
        // An owner sending the companion into the nearby Nether for a minute does not have to brew first; the
        // hazard rules belong to a trip that leaves.
        var facts = new ExpeditionKitPolicy.Facts(20, 10, List.of(), Map.of(), 0, Set.of(), false, false);
        assertTrue(ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.NETHER, facts)
                .isEmpty());
        assertTrue(ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.OCEAN, facts)
                .isEmpty());
    }

    @Test
    void anExpeditionMineAlsoAsksForTheHazardsProtection() {
        // A deep expedition carries the pickaxe and still asks for what the trip itself risks; torches are optional.
        var facts = new ExpeditionKitPolicy.Facts(
                20, 10, List.of(tool(ExpeditionKitPolicy.PICKAXE_TOOL, 300)), Map.of(), 0, Set.of(), false, true);
        assertTrue(ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.MINE_DEEP, facts)
                .isEmpty());
        var hazarding = new ExpeditionKitPolicy.Facts(20, 10, List.of(), Map.of(), 0, Set.of(), false, true);
        assertFalse(ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.NETHER, hazarding)
                .isEmpty());
    }

    @Test
    void theRefusalNamesAtMostThreeReasons() {
        String refusal = ExpeditionKitPolicy.refusal(List.of("one", "two", "three", "four"));
        assertEquals(3, refusal.split("; ", -1).length, "the refusal is bounded: " + refusal);
        assertFalse(refusal.contains("four"), refusal);
    }

    @Test
    void aStarvingBagWithNoPickaxeNamesEveryReason() {
        var facts = new ExpeditionKitPolicy.Facts(2, 0, List.of(), Map.of(), 0, Set.of(), false, false);
        List<String> problems = ExpeditionKitPolicy.problems(ExpeditionKitPolicy.Stage.MINE_DEEP, facts);
        assertEquals(3, problems.size(), problems.toString());
        assertTrue(problems.get(0).contains("need food"), problems.toString());
        assertTrue(problems.get(1).contains("free inventory slots"), problems.toString());
        assertTrue(problems.get(2).contains("pickaxe"), problems.toString());
        assertEquals(3, ExpeditionKitPolicy.refusal(problems).split("; ", -1).length, problems.toString());
    }

    @Test
    void aRelevantEnchantmentKeepsTheWornPiece() {
        var plain =
                new ExpeditionKitPolicy.Stack("minecraft:diamond_chestplate", 1, 500, Set.of(), "chest", 8.0, Map.of());
        var enchanted = new ExpeditionKitPolicy.Stack(
                "minecraft:iron_chestplate", 1, 500, Set.of(), "chest", 6.0, Map.of("minecraft:fire_protection", 3));
        assertTrue(ExpeditionKitPolicy.keepWorn(
                enchanted, plain, ExpeditionKitPolicy.relevantEnchantments(ExpeditionKitPolicy.Stage.NETHER)));
    }

    @Test
    void plainArmorIsStillReplacedByClearlyBetterPlainArmor() {
        var leather =
                new ExpeditionKitPolicy.Stack("minecraft:leather_chestplate", 1, 100, Set.of(), "chest", 3.0, Map.of());
        var diamond =
                new ExpeditionKitPolicy.Stack("minecraft:diamond_chestplate", 1, 500, Set.of(), "chest", 8.0, Map.of());
        assertFalse(ExpeditionKitPolicy.keepWorn(leather, diamond, Set.of()));
    }

    @Test
    void equalPiecesDoNotFlipFlop() {
        var worn = new ExpeditionKitPolicy.Stack("minecraft:iron_chestplate", 1, 200, Set.of(), "chest", 6.0, Map.of());
        var bag = new ExpeditionKitPolicy.Stack("minecraft:iron_chestplate", 1, 300, Set.of(), "chest", 6.0, Map.of());
        assertTrue(ExpeditionKitPolicy.keepWorn(worn, bag, Set.of()));
    }

    @Test
    void aRelevantEnchantmentOutranksAPlainPieceOnlyWhenTheNewOneLacksItToo() {
        var enchantedWorn = new ExpeditionKitPolicy.Stack(
                "minecraft:iron_helmet", 1, 200, Set.of(), "head", 2.0, Map.of("minecraft:respiration", 2));
        var enchantedBetter = new ExpeditionKitPolicy.Stack(
                "minecraft:diamond_helmet", 1, 300, Set.of(), "head", 3.0, Map.of("minecraft:respiration", 1));
        assertFalse(ExpeditionKitPolicy.keepWorn(
                enchantedWorn,
                enchantedBetter,
                ExpeditionKitPolicy.relevantEnchantments(ExpeditionKitPolicy.Stage.OCEAN)));
    }

    @Test
    void aStageWithoutASpecialRuleAsksForNothingExtra() {
        assertNull(ExpeditionKitPolicy.pickaxeProblem(ExpeditionKitPolicy.Stage.SURFACE, ready()));
        assertTrue(ExpeditionKitPolicy.relevantEnchantments(ExpeditionKitPolicy.Stage.SURFACE)
                .isEmpty());
        assertTrue(ExpeditionKitPolicy.relevantEnchantments(null).isEmpty());
    }

    @Test
    void pickaxeShortfallIsAStructuredDurabilityDeficit() {
        var facts = new ExpeditionKitPolicy.Facts(
                20, 10, List.of(pickaxe("minecraft:stone_pickaxe", 10, true)), Map.of(), 0, Set.of(), false, false);
        var shortfall = ExpeditionKitPolicy.pickaxeShortfall(ExpeditionKitPolicy.Stage.MINE_DEEP, facts);
        assertEquals(10, shortfall.carriedCapacity());
        assertEquals(160, shortfall.requiredDurability());
        assertEquals(150, shortfall.shortfall());
        assertEquals(2, shortfall.additionalPickaxes());
        assertEquals(3, shortfall.totalPickaxes());
        assertTrue(ExpeditionKitPolicy.pickaxeShortfall(ExpeditionKitPolicy.Stage.SURFACE, facts) == null);
    }
}
