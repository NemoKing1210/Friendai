package dev.friendai.features.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

class SpacingPolicyTest {

    @Test
    void strikesWhenTheCooldownIsReadyAndTheTargetIsInReach() {
        SpacingPolicy.Output out = SpacingPolicy.decide(new SpacingPolicy.Input(2.8, 3.0, true, 1, false, false));
        assertEquals(SpacingPolicy.Mode.STRIKE, out.mode());
        assertEquals(0.0, out.forward(), 1e-9);
        assertEquals(2.75, out.desiredDistance(), 1e-9);
    }

    @Test
    void approachesOutsideReach() {
        SpacingPolicy.Output out = SpacingPolicy.decide(new SpacingPolicy.Input(7.0, 3.0, true, 1, true, true));
        assertEquals(SpacingPolicy.Mode.APPROACH, out.mode());
        assertEquals(1.0, out.forward(), 1e-9);
    }

    @Test
    void strafesBetweenSwingsInsteadOfStandingStill() {
        SpacingPolicy.Output out = SpacingPolicy.decide(new SpacingPolicy.Input(2.8, 3.0, false, 1, false, true));
        assertEquals(SpacingPolicy.Mode.STRAFE, out.mode());
        assertEquals(1.0, out.strafe(), 1e-9);
        assertFalse(out.forward() < 0.0, "a strafe stays near the target");
    }

    @Test
    void backsOffWhenOutnumberedInReachAndSpaceIsBehind() {
        SpacingPolicy.Output out = SpacingPolicy.decide(new SpacingPolicy.Input(2.6, 3.0, false, 2, true, true));
        assertEquals(SpacingPolicy.Mode.BACK_OFF, out.mode());
        assertEquals(-1.0, out.forward(), 1e-9);
        assertEquals(4.0, out.desiredDistance(), 1e-9);
    }

    @Test
    void holdsWhenEveryStepIsUnsafe() {
        SpacingPolicy.Output out = SpacingPolicy.decide(new SpacingPolicy.Input(2.8, 3.0, false, 2, false, false));
        assertEquals(SpacingPolicy.Mode.HOLD, out.mode());
    }
}
