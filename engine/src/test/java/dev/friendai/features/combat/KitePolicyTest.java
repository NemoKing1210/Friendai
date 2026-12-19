package dev.friendai.features.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class KitePolicyTest {

    @Test
    void backsAwayFromAClosingTargetWhileDrawing() {
        KitePolicy.Output out = KitePolicy.decide(new KitePolicy.Input(2.5, 8.0, true, false, true, false));
        assertEquals(KitePolicy.Mode.FALL_BACK, out.mode());
        assertTrue(out.moveAway());
    }

    @Test
    void keepsDistanceInTheComfortWindowAndKeepsDrawing() {
        KitePolicy.Output out = KitePolicy.decide(new KitePolicy.Input(4.0, 8.0, true, false, true, false));
        assertEquals(KitePolicy.Mode.KEEP_DISTANCE, out.mode());
        assertTrue(out.moveAway());
        KitePolicy.Output comfortable = KitePolicy.decide(new KitePolicy.Input(7.0, 8.0, true, false, true, false));
        assertEquals(KitePolicy.Mode.HOLD, comfortable.mode());
        assertFalse(comfortable.moveAway());
    }

    @Test
    void backsAwayWhileEatingAgainstANearbyThreat() {
        KitePolicy.Output out = KitePolicy.decide(new KitePolicy.Input(5.0, 8.0, false, true, true, false));
        assertEquals(KitePolicy.Mode.FALL_BACK, out.mode());
        assertTrue(out.moveAway());
    }

    @Test
    void corneredOrUnsafeGroundHoldsPosition() {
        assertEquals(
                KitePolicy.Mode.HOLD,
                KitePolicy.decide(new KitePolicy.Input(2.0, 8.0, true, false, false, false))
                        .mode());
        assertEquals(
                KitePolicy.Mode.HOLD,
                KitePolicy.decide(new KitePolicy.Input(2.0, 8.0, true, false, true, true))
                        .mode());
    }

    @Test
    void idleKitingWithNoDrawOrHealDoesNothing() {
        assertEquals(
                KitePolicy.Mode.HOLD,
                KitePolicy.decide(new KitePolicy.Input(2.0, 8.0, false, false, true, false))
                        .mode());
    }
}
