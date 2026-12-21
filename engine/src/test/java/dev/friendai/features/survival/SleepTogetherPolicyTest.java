package dev.friendai.features.survival;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SleepTogetherPolicyTest {
    private static SleepTogetherPolicy.Eligibility ok() {
        return new SleepTogetherPolicy.Eligibility(true, true, true, true, false, true, false);
    }

    @Test
    void eligibilityRefusesAllClosedReasonsAndOnlyTriesOnce() {
        assertTrue(ok().refusal().isEmpty());
        assertTrue(new SleepTogetherPolicy.Eligibility(false, true, true, true, false, true, false)
                .refusal()
                .isPresent());
        assertTrue(new SleepTogetherPolicy.Eligibility(true, false, true, true, false, true, false)
                .refusal()
                .isPresent());
        assertTrue(new SleepTogetherPolicy.Eligibility(true, true, false, true, false, true, false)
                .refusal()
                .isPresent());
        assertEquals(
                SleepTogetherPolicy.Refusal.NO_BED_DIMENSION,
                new SleepTogetherPolicy.Eligibility(true, true, true, false, false, true, false)
                        .refusal()
                        .orElseThrow());
        assertEquals(
                SleepTogetherPolicy.Refusal.THREAT_NEARBY,
                new SleepTogetherPolicy.Eligibility(true, true, true, true, true, true, false)
                        .refusal()
                        .orElseThrow());
        assertEquals(
                SleepTogetherPolicy.Refusal.OWNER_TOO_FAR,
                new SleepTogetherPolicy.Eligibility(true, true, true, true, false, false, false)
                        .refusal()
                        .orElseThrow());
        assertEquals(
                SleepTogetherPolicy.Refusal.ALREADY_TRIED,
                new SleepTogetherPolicy.Eligibility(true, true, true, true, false, true, true)
                        .refusal()
                        .orElseThrow());
        assertTrue(SleepTogetherPolicy.bedAllowedDimension("minecraft:overworld"));
        assertFalse(SleepTogetherPolicy.bedAllowedDimension("minecraft:the_nether"));
        assertFalse(
                SleepTogetherPolicy.bedAllowedDimension("minecraft:the_end"),
                "a bed explodes in the End, so it is not a place to sleep or to place one");
    }

    @Test
    void choosesExistingThenCarriedThenCraftsFromMatchingWoolAndPlanks() {
        assertEquals(
                Optional.of(SleepTogetherPolicy.BedSource.EXISTING),
                SleepTogetherPolicy.chooseBed(new SleepTogetherPolicy.Inventory(0, 0, true, true)));
        assertEquals(
                Optional.of(SleepTogetherPolicy.BedSource.CARRIED),
                SleepTogetherPolicy.chooseBed(new SleepTogetherPolicy.Inventory(0, 0, true, false)));
        assertEquals(
                Optional.of(SleepTogetherPolicy.BedSource.CRAFT),
                SleepTogetherPolicy.chooseBed(new SleepTogetherPolicy.Inventory(3, 3, false, false)));
        assertTrue(SleepTogetherPolicy.chooseBed(new SleepTogetherPolicy.Inventory(2, 3, false, false))
                .isEmpty());
        assertTrue(SleepTogetherPolicy.chooseBed(new SleepTogetherPolicy.Inventory(3, 2, false, false))
                .isEmpty());

        var plan = SleepTogetherPolicy.craftBed(
                        List.of(
                                "minecraft:red_wool",
                                "minecraft:red_wool",
                                "minecraft:blue_wool",
                                "minecraft:red_wool"),
                        5)
                .orElseThrow();
        assertEquals("minecraft:red_wool", plan.woolColor());
        assertEquals(3, plan.woolUsed());
        assertEquals(3, plan.planksUsed());
        assertTrue(
                SleepTogetherPolicy.craftBed(
                                List.of("minecraft:red_wool", "minecraft:blue_wool", "minecraft:blue_wool"), 5)
                        .isEmpty(),
                "matching color is required");
    }

    @Test
    void spotMustBeSafeAndOnlyOwnPlacedBedIsRemovedOnWake() {
        var safe = new SleepTogetherPolicy.BedSpot(true, true, true, true, false);
        assertTrue(SleepTogetherPolicy.spotRefusal(safe).isEmpty());
        assertEquals(
                SleepTogetherPolicy.Refusal.NO_SAFE_SPOT,
                SleepTogetherPolicy.spotRefusal(new SleepTogetherPolicy.BedSpot(true, true, true, false, false))
                        .orElseThrow());
        assertEquals(
                SleepTogetherPolicy.Refusal.NO_SAFE_SPOT,
                SleepTogetherPolicy.spotRefusal(new SleepTogetherPolicy.BedSpot(true, true, true, true, true))
                        .orElseThrow());
        assertEquals(new SleepTogetherPolicy.WakeResult(true, 1, false), SleepTogetherPolicy.onWake(true, false));
        assertEquals(new SleepTogetherPolicy.WakeResult(false, 0, true), SleepTogetherPolicy.onWake(false, false));
        assertFalse(SleepTogetherPolicy.onWake(true, true).removePlacedBed());
    }
}
