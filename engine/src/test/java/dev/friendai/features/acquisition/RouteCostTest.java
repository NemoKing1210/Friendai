package dev.friendai.features.acquisition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.item.Tier;
import org.junit.jupiter.api.Test;

/** A distant or worn source costs more than a near or fresh one, and the pieces add up in ticks. */
class RouteCostTest {
    private static RouteCost.Leg leg(double distance, int blocks, ToolNeed tool, boolean back) {
        return new RouteCost.Leg(distance, blocks, tool, back);
    }

    private static ToolNeed pickaxe(Tier tier) {
        return new ToolNeed(ToolKind.PICKAXE, tier);
    }

    @Test
    void aNearerSourceIsCheaperThanADistantOne() {
        long near = RouteCost.travelled(leg(8, 4, pickaxe(Tier.IRON), true), 1);
        long far = RouteCost.travelled(leg(64, 4, pickaxe(Tier.IRON), true), 1);
        assertTrue(far > near, "the far route must cost more ticks: near=" + near + " far=" + far);
    }

    @Test
    void aBetterToolBreaksFaster() {
        long stone = RouteCost.travelled(leg(8, 8, pickaxe(Tier.STONE), true), 1);
        long diamond = RouteCost.travelled(leg(8, 8, pickaxe(Tier.DIAMOND), true), 1);
        assertTrue(diamond < stone, "a diamond pickaxe is faster: stone=" + stone + " diamond=" + diamond);
    }

    @Test
    void aReturnTripCostsMoreThanAOneWayOne() {
        long oneWay = RouteCost.travelled(leg(32, 4, pickaxe(Tier.IRON), false), 1);
        long roundTrip = RouteCost.travelled(leg(32, 4, pickaxe(Tier.IRON), true), 1);
        assertTrue(roundTrip > oneWay, "walking back is part of the trip: one=" + oneWay + " round=" + roundTrip);
    }

    @Test
    void aWornToolWithoutASpareCostsTheReplacementTrip() {
        long fresh = RouteCost.toolWear(16, RouteCost.breakTicks(pickaxe(Tier.IRON)), 1_000, false);
        long worn = RouteCost.toolWear(16, RouteCost.breakTicks(pickaxe(Tier.IRON)), 10, false);
        long wornWithSpare = RouteCost.toolWear(16, RouteCost.breakTicks(pickaxe(Tier.IRON)), 10, true);
        assertTrue(fresh == 0L, "a fresh tool adds nothing");
        assertTrue(worn > 0L, "a nearly broken tool costs a detour: " + worn);
        assertTrue(wornWithSpare == 0L, "a spare removes the detour");
    }

    @Test
    void durabilityIsComparedWithBlocksNotWithBreakTicks() {
        // 20 blocks of work against a tool with 20 durability points is exactly enough: no replacement trip. The old
        // comparison multiplied the requirement by the break time and called this tool worn.
        long exact = RouteCost.toolWear(20, RouteCost.breakTicks(pickaxe(Tier.IRON)), 20, false);
        long short_ = RouteCost.toolWear(20, RouteCost.breakTicks(pickaxe(Tier.IRON)), 19, false);
        assertTrue(exact == 0L, "a tool with enough points covers the work");
        assertTrue(short_ > 0L, "one point short costs the detour: " + short_);
    }

    @Test
    void cookingWithoutFuelCostsMore() {
        long withFuel = RouteCost.cooking(8, 200, true);
        long withoutFuel = RouteCost.cooking(8, 200, false);
        assertTrue(withoutFuel > withFuel, "fetching fuel costs time: " + withoutFuel + " vs " + withFuel);
    }

    @Test
    void aMissingStationAddsItsPlacement() {
        assertTrue(RouteCost.stationSetup(true) == 0);
        assertTrue(RouteCost.stationSetup(false) > 0);
    }

    @Test
    void aDistantHardBlockLosesToANearerSoftOneOfEqualDistanceEstimate() {
        // Two remembered sites with the same trip estimate; the one whose block breaks faster must cost less overall.
        long hard = RouteCost.SOURCE_START_TICKS + 6 * RouteCost.breakTicks(pickaxe(Tier.WOOD));
        long soft = RouteCost.SOURCE_START_TICKS + 6 * RouteCost.breakTicks(pickaxe(Tier.NETHERITE));
        assertTrue(soft < hard, "the faster break wins at the same trip: soft=" + soft + " hard=" + hard);
    }

    @Test
    void nightExposureAddsRiskOnlyForExposedSurfaceTravel() {
        assertTrue(RouteCost.exposure(20, true, true) > 0, "exposed night travel adds risk");
        assertEquals(0L, RouteCost.exposure(20, false, true), "daylight has no night risk");
        assertEquals(0L, RouteCost.exposure(20, true, false), "sheltered travel has no night risk");
        assertTrue(RouteCost.exposureFromTicks(120, true, true) > 0);
        assertEquals(0L, RouteCost.exposureFromTicks(120, false, true));
    }
}
