package dev.friendai.features.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class CreeperPolicyTest {

    @Test
    void kitesAndShootsASwellingCreeperWhenThereIsRoom() {
        assertEquals(
                CreeperPolicy.Action.KITE_SHOOT,
                CreeperPolicy.decide(new CreeperPolicy.Input(true, 6.0, true, true, false, false)));
    }

    @Test
    void retreatsFromASwellingCreeperWhenNoBowIsAvailable() {
        assertEquals(
                CreeperPolicy.Action.RETREAT,
                CreeperPolicy.decide(new CreeperPolicy.Input(true, 5.5, false, true, true, true)));
    }

    @Test
    void shieldsWhenItIsAboutToDetonateAndRetreatIsNotPossible() {
        assertEquals(
                CreeperPolicy.Action.SHIELD,
                CreeperPolicy.decide(new CreeperPolicy.Input(true, 3.0, false, false, true, true)));
        assertEquals(
                CreeperPolicy.Action.RETREAT,
                CreeperPolicy.decide(new CreeperPolicy.Input(true, 3.0, false, true, true, false)));
    }

    @Test
    void shootsACreeperAtRangeBeforeTheFuseStarts() {
        assertEquals(
                CreeperPolicy.Action.KITE_SHOOT,
                CreeperPolicy.decide(new CreeperPolicy.Input(false, 10.0, true, true, false, false)));
        assertEquals(
                CreeperPolicy.Action.MELEE,
                CreeperPolicy.decide(new CreeperPolicy.Input(false, 3.0, true, true, false, false)));
    }

    @Test
    void fightsBackWhenCorneredWithNoShield() {
        assertEquals(
                CreeperPolicy.Action.MELEE,
                CreeperPolicy.decide(new CreeperPolicy.Input(true, 3.0, false, false, false, false)));
    }
}
