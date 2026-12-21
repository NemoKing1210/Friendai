package dev.friendai.features.navigation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LavaBridgePolicyTest {
    private static LavaBridgePolicy.Facts ok(int width) {
        return new LavaBridgePolicy.Facts(width, true, false, true, false, false, false, false);
    }

    @Test
    void plansOneAndTwoCellGapsWithRealBlockCost() {
        var one = assertInstanceOf(
                LavaBridgePolicy.Planned.class,
                LavaBridgePolicy.plan(ok(1), new LavaBridgePolicy.Material("minecraft:cobblestone", true, false, 1)));
        assertEquals(1, one.plan().cost());
        assertEquals(1, one.plan().cells().size(), "one bridge cell per gap cell");
        var two = assertInstanceOf(
                LavaBridgePolicy.Planned.class,
                LavaBridgePolicy.plan(ok(2), new LavaBridgePolicy.Material("minecraft:dirt", true, false, 2)));
        assertEquals(2, two.plan().cost());
        assertEquals(2, two.plan().cells().size(), "a two-wide gap needs two cells, not three");
    }

    @Test
    void refusesWideGapsUnsafeLandingSupportMaterialsProtectionAndHazards() {
        var cobble = new LavaBridgePolicy.Material("minecraft:cobblestone", true, false, 4);
        assertEquals(
                LavaBridgePolicy.Refusal.GAP_TOO_WIDE,
                ((LavaBridgePolicy.Refused) LavaBridgePolicy.plan(ok(3), cobble)).reason());
        assertEquals(
                LavaBridgePolicy.Refusal.LANDING_UNSAFE,
                ((LavaBridgePolicy.Refused) LavaBridgePolicy.plan(
                                new LavaBridgePolicy.Facts(1, false, false, true, false, false, false, false), cobble))
                        .reason());
        assertEquals(
                LavaBridgePolicy.Refusal.NO_SUPPORT,
                ((LavaBridgePolicy.Refused) LavaBridgePolicy.plan(
                                new LavaBridgePolicy.Facts(1, true, false, false, false, false, false, false), cobble))
                        .reason());
        assertEquals(
                LavaBridgePolicy.Refusal.NO_MATERIAL,
                ((LavaBridgePolicy.Refused) LavaBridgePolicy.plan(
                                ok(2), new LavaBridgePolicy.Material("minecraft:cobblestone", true, false, 1)))
                        .reason());
        assertEquals(
                LavaBridgePolicy.Refusal.PROTECTED_CELL,
                ((LavaBridgePolicy.Refused) LavaBridgePolicy.plan(
                                new LavaBridgePolicy.Facts(1, true, false, true, true, false, false, false), cobble))
                        .reason());
        assertEquals(
                LavaBridgePolicy.Refusal.FLOWING_LAVA,
                ((LavaBridgePolicy.Refused) LavaBridgePolicy.plan(
                                new LavaBridgePolicy.Facts(1, true, false, true, false, true, false, false), cobble))
                        .reason());
        assertEquals(
                LavaBridgePolicy.Refusal.HAZARD_ABOVE,
                ((LavaBridgePolicy.Refused) LavaBridgePolicy.plan(
                                new LavaBridgePolicy.Facts(1, true, false, true, false, false, true, false), cobble))
                        .reason());
        assertEquals(
                LavaBridgePolicy.Refusal.WRONG_MATERIAL,
                ((LavaBridgePolicy.Refused) LavaBridgePolicy.plan(
                                ok(1), new LavaBridgePolicy.Material("minecraft:sand", true, false, 4)))
                        .reason());
        assertEquals(
                LavaBridgePolicy.Refusal.WRONG_MATERIAL,
                ((LavaBridgePolicy.Refused) LavaBridgePolicy.plan(
                                ok(1), new LavaBridgePolicy.Material("minecraft:gravel", true, true, 4)))
                        .reason());
    }

    @Test
    void neverStepsOntoUnplacedBridge() {
        var planned = assertInstanceOf(
                LavaBridgePolicy.Planned.class,
                LavaBridgePolicy.plan(ok(1), new LavaBridgePolicy.Material("minecraft:cobblestone", true, false, 1)));
        assertFalse(LavaBridgePolicy.canMoveOnto(planned, false));
        assertTrue(LavaBridgePolicy.canMoveOnto(planned, true));
        assertTrue(LavaBridgePolicy.stepRefusal(planned, false).isPresent());
        assertTrue(LavaBridgePolicy.stepRefusal(planned, true).isEmpty());
    }
}
