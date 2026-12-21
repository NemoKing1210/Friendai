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

    @Test
    void wallsOffALitCreeperInRoofedEnclosureWithNoEscapeAndCarriedBlocks() {
        // No rope to a safe step, roofed, two carried blocks, nothing behind the wall: seal the passage.
        assertEquals(
                CreeperPolicy.Action.WALL,
                CreeperPolicy.decide(new CreeperPolicy.Input(true, 4.0, false, false, false, true, true, 2, false)));
    }

    @Test
    void doesNotWallWhenTheSkyIsOpen() {
        // Open field: not enclosed, so the old retreat/melee rules apply.
        assertEquals(
                CreeperPolicy.Action.RETREAT,
                CreeperPolicy.decide(new CreeperPolicy.Input(true, 4.0, false, true, false, true, false, 64, false)));
        assertEquals(
                CreeperPolicy.Action.MELEE,
                CreeperPolicy.decide(new CreeperPolicy.Input(true, 4.0, false, false, false, true, false, 64, false)));
    }

    @Test
    void doesNotWallWithoutTwoBlocksABystanderOrAnEscapeStep() {
        // Only one block carried.
        assertEquals(
                CreeperPolicy.Action.MELEE,
                CreeperPolicy.decide(new CreeperPolicy.Input(true, 4.0, false, false, false, true, true, 1, false)));
        // The owner or a sibling would be walled in.
        assertEquals(
                CreeperPolicy.Action.MELEE,
                CreeperPolicy.decide(new CreeperPolicy.Input(true, 4.0, false, false, false, true, true, 8, true)));
        // A safe step away exists, so it retreats instead of walling.
        assertEquals(
                CreeperPolicy.Action.RETREAT,
                CreeperPolicy.decide(new CreeperPolicy.Input(true, 4.0, false, true, false, true, true, 8, false)));
    }

    @Test
    void aShieldOrBowStillWinsBeforeWalling() {
        assertEquals(
                CreeperPolicy.Action.KITE_SHOOT,
                CreeperPolicy.decide(new CreeperPolicy.Input(true, 6.0, true, false, false, true, true, 8, false)));
        assertEquals(
                CreeperPolicy.Action.SHIELD,
                CreeperPolicy.decide(new CreeperPolicy.Input(true, 3.0, false, false, true, true, true, 8, false)));
    }
}
