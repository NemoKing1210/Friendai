package dev.friendai.features.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class WeaponPolicyTest {

    @Test
    void balancedPrefersBestSafeDps() {
        WeaponPolicy.Score sword = WeaponPolicy.score(
                WeaponPolicy.Facts.melee(8.0, 3.0, 0.8, false, true, 2.0, true), FightingStyle.BALANCED);
        WeaponPolicy.Score axe = WeaponPolicy.score(
                WeaponPolicy.Facts.melee(6.0, 3.0, 0.8, true, false, 2.0, true), FightingStyle.BALANCED);
        assertTrue(sword.utility() > axe.utility(), "sword " + sword.utility() + " vs axe " + axe.utility());
        assertEquals(WeaponPolicy.Intent.STRIKE, sword.intent());
    }

    @Test
    void unsafeWeaponScoresMuchLower() {
        WeaponPolicy.Score safe = WeaponPolicy.score(
                WeaponPolicy.Facts.melee(8.0, 3.0, 0.8, false, true, 2.0, true), FightingStyle.BALANCED);
        WeaponPolicy.Score unsafe = WeaponPolicy.score(
                WeaponPolicy.Facts.melee(8.0, 3.0, 0.8, false, true, 2.0, false), FightingStyle.BALANCED);
        assertTrue(safe.utility() > unsafe.utility());
    }

    @Test
    void cautiousPrefersSafeDistance() {
        WeaponPolicy.Score score = WeaponPolicy.score(
                WeaponPolicy.Facts.melee(8.0, 3.0, 0.8, false, true, 2.0, true), FightingStyle.CAUTIOUS);
        assertTrue(score.preferredDistance() > 3.0, "cautious distance was " + score.preferredDistance());
        assertEquals(WeaponPolicy.Intent.KEEP_RANGE, score.intent());
    }

    @Test
    void cautiousBlocksWhenThePositionIsUnsafe() {
        WeaponPolicy.Score score = WeaponPolicy.score(
                WeaponPolicy.Facts.melee(8.0, 3.0, 0.8, false, true, 2.0, false), FightingStyle.CAUTIOUS);
        assertEquals(WeaponPolicy.Intent.BLOCK, score.intent());
    }

    @Test
    void meleeStyleClosesWhenSafe() {
        WeaponPolicy.Score score = WeaponPolicy.score(
                WeaponPolicy.Facts.melee(8.0, 3.0, 0.8, false, true, 7.0, true), FightingStyle.MELEE);
        assertEquals(WeaponPolicy.Intent.CLOSE, score.intent());
        WeaponPolicy.Score inReach = WeaponPolicy.score(
                WeaponPolicy.Facts.melee(8.0, 3.0, 0.8, false, true, 2.0, true), FightingStyle.MELEE);
        assertEquals(WeaponPolicy.Intent.STRIKE, inReach.intent());
    }

    @Test
    void rangedStyleKeepsUsefulRange() {
        WeaponPolicy.Score score =
                WeaponPolicy.score(WeaponPolicy.Facts.bow(0.9, 10.0, true, false), FightingStyle.RANGED);
        assertTrue(score.usable());
        assertEquals(WeaponPolicy.Intent.KEEP_RANGE, score.intent());
        assertEquals(WeaponPolicy.BOW_DISTANCE, score.preferredDistance(), 1e-9);

        WeaponPolicy.Score meleeWithBow = WeaponPolicy.score(
                WeaponPolicy.Facts.melee(8.0, 3.0, 0.8, false, true, 2.0, true), FightingStyle.RANGED);
        assertTrue(score.utility() > meleeWithBow.utility());
    }

    @Test
    void hysteresisPreventsDistanceOscillation() {
        WeaponPolicy.Band band = WeaponPolicy.band(2.9, 3.0, WeaponPolicy.Band.UNKNOWN);
        assertEquals(WeaponPolicy.Band.IN_REACH, band);
        // Just beyond reach: still inside until the leave threshold.
        assertEquals(WeaponPolicy.Band.IN_REACH, WeaponPolicy.band(3.5, 3.0, band));
        assertEquals(WeaponPolicy.Band.IN_REACH, WeaponPolicy.band(3.9, 3.0, band));
        band = WeaponPolicy.band(4.1, 3.0, band);
        assertEquals(WeaponPolicy.Band.OUT_OF_REACH, band);
        // Inside the hysteresis band the previous band is kept.
        assertEquals(WeaponPolicy.Band.OUT_OF_REACH, WeaponPolicy.band(3.7, 3.0, WeaponPolicy.Band.OUT_OF_REACH));
        assertEquals(WeaponPolicy.Band.IN_REACH, WeaponPolicy.band(3.7, 3.0, WeaponPolicy.Band.IN_REACH));
        // Coming back needs to be inside the enter threshold.
        assertEquals(WeaponPolicy.Band.IN_REACH, WeaponPolicy.band(3.4, 3.0, WeaponPolicy.Band.OUT_OF_REACH));
        assertEquals(WeaponPolicy.Band.IN_REACH, WeaponPolicy.band(3.4, 3.0, WeaponPolicy.Band.IN_REACH));
        assertEquals(WeaponPolicy.Band.OUT_OF_REACH, WeaponPolicy.band(3.4, 3.0, WeaponPolicy.Band.UNKNOWN));
    }

    @Test
    void bowStartsOnlyAboveTheStyleThreshold() {
        assertFalse(WeaponPolicy.bowWanted(FightingStyle.BALANCED, 6.0, false, false, false));
        assertTrue(WeaponPolicy.bowWanted(FightingStyle.BALANCED, 6.1, false, false, false));
        assertTrue(WeaponPolicy.bowWanted(FightingStyle.RANGED, 4.1, false, false, false));
        assertFalse(WeaponPolicy.bowWanted(FightingStyle.RANGED, 3.9, false, false, false));
        assertTrue(WeaponPolicy.bowWanted(FightingStyle.MELEE, 10.1, false, false, false));
        assertFalse(WeaponPolicy.bowWanted(FightingStyle.MELEE, 9.9, false, false, false));
    }

    @Test
    void heldBowLeavesOnlyBelowTheHysteresisBand() {
        assertTrue(WeaponPolicy.bowWanted(FightingStyle.BALANCED, 5.0, false, false, true));
        assertFalse(WeaponPolicy.bowWanted(FightingStyle.BALANCED, 4.4, false, false, true));
        assertTrue(WeaponPolicy.bowWanted(FightingStyle.MELEE, 8.6, false, false, true));
        assertFalse(WeaponPolicy.bowWanted(FightingStyle.MELEE, 8.4, false, false, true));
    }

    @Test
    void flyingTargetAlwaysWantsTheBow() {
        assertTrue(WeaponPolicy.bowWanted(FightingStyle.MELEE, 1.0, true, false, false));
        assertTrue(WeaponPolicy.bowWanted(FightingStyle.RANGED, 1.0, true, false, true));
    }

    @Test
    void balancedUnreachableTargetWantsTheBow() {
        assertTrue(WeaponPolicy.bowWanted(FightingStyle.BALANCED, 2.0, false, true, false));
        assertFalse(WeaponPolicy.bowWanted(FightingStyle.MELEE, 2.0, false, true, false));
    }

    @Test
    void smiteBeatsSharpnessAgainstTheUndead() {
        WeaponPolicy.MeleeFacts smite = new WeaponPolicy.MeleeFacts(9.6, 0.9, 5.0, 0.0, 0.0, 1.6, false, true);
        WeaponPolicy.MeleeFacts sharpness = new WeaponPolicy.MeleeFacts(9.6, 0.9, 0.0, 5.0, 0.0, 1.6, false, true);
        WeaponPolicy.TargetTraits undead = new WeaponPolicy.TargetTraits(true, false, false, false);
        WeaponPolicy.TargetTraits plain = WeaponPolicy.TargetTraits.none();
        assertTrue(
                WeaponPolicy.meleeScore(smite, undead) > WeaponPolicy.meleeScore(sharpness, undead),
                "Smite should beat Sharpness on undead");
        assertTrue(
                WeaponPolicy.meleeScore(sharpness, plain) > WeaponPolicy.meleeScore(smite, plain),
                "against a living target only the Sharpness bonus remains");
    }

    @Test
    void axeOutranksASimilarSwordAgainstAShieldedTarget() {
        WeaponPolicy.MeleeFacts axe = new WeaponPolicy.MeleeFacts(8.5, 0.9, 0.0, 0.0, 0.0, 0.9, true, false);
        WeaponPolicy.MeleeFacts sword = new WeaponPolicy.MeleeFacts(8.8, 0.9, 0.0, 0.0, 0.0, 1.6, false, true);
        WeaponPolicy.TargetTraits shielded = new WeaponPolicy.TargetTraits(false, true, false, false);
        assertTrue(WeaponPolicy.meleeScore(axe, shielded) > WeaponPolicy.meleeScore(sword, shielded));
        assertTrue(WeaponPolicy.meleeScore(sword, WeaponPolicy.TargetTraits.none())
                > WeaponPolicy.meleeScore(axe, WeaponPolicy.TargetTraits.none()));
    }

    @Test
    void durabilityMarginBreaksNearTies() {
        WeaponPolicy.MeleeFacts healthy = new WeaponPolicy.MeleeFacts(10.0, 1.0, 0.0, 0.0, 0.0, 1.6, false, true);
        WeaponPolicy.MeleeFacts nearlyBroken = new WeaponPolicy.MeleeFacts(10.0, 0.02, 0.0, 0.0, 0.0, 1.6, false, true);
        assertTrue(WeaponPolicy.meleeScore(healthy, WeaponPolicy.TargetTraits.none())
                > WeaponPolicy.meleeScore(nearlyBroken, WeaponPolicy.TargetTraits.none()));
    }

    @Test
    void aNearlyBrokenWeaponIsStillUsed() {
        // The game lets a player swing a weapon down to its last durability; the policy no longer discards it early.
        WeaponPolicy.Score score = WeaponPolicy.score(
                WeaponPolicy.Facts.melee(12.0, 4.0, 0.05, false, true, 2.0, true), FightingStyle.BALANCED);
        assertTrue(score.usable());
        assertTrue(score.utility() > 0.0);
    }
}
