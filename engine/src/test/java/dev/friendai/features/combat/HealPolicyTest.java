package dev.friendai.features.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class HealPolicyTest {

    private static HealPolicy.Input input(
            double health,
            int food,
            boolean hasFood,
            boolean golden,
            boolean potion,
            boolean combat,
            double distance,
            boolean threatened) {
        return new HealPolicy.Input(health, food, 20, hasFood, golden, potion, combat, distance, threatened);
    }

    @Test
    void lowHealthSafeInCombatPrefersAGoldenApple() {
        assertEquals(
                HealPolicy.Choice.EAT_GOLDEN_APPLE,
                HealPolicy.choose(input(0.25, 18, true, true, true, true, 6.0, false)));
        assertEquals(
                HealPolicy.Choice.DRINK_HEALING_POTION,
                HealPolicy.choose(input(0.4, 18, true, false, true, true, 6.0, false)));
    }

    @Test
    void healingIsNotStartedInsideMeleeReachOrUnderFire() {
        assertEquals(HealPolicy.Choice.NONE, HealPolicy.choose(input(0.25, 10, true, true, true, true, 2.0, false)));
        assertEquals(HealPolicy.Choice.NONE, HealPolicy.choose(input(0.25, 10, true, true, true, true, 8.0, true)));
    }

    @Test
    void ordinaryFoodCoversHungerOutOfCombat() {
        assertEquals(
                HealPolicy.Choice.EAT_FOOD, HealPolicy.choose(input(0.9, 12, true, false, false, false, 0, false)));
        assertEquals(
                HealPolicy.Choice.EAT_FOOD, HealPolicy.choose(input(0.7, 18, true, false, false, false, 0, false)));
        assertEquals(HealPolicy.Choice.NONE, HealPolicy.choose(input(1.0, 20, true, false, false, false, 0, false)));
    }

    @Test
    void goldenAppleIsReservedForEmergenciesOutOfCombat() {
        assertEquals(HealPolicy.Choice.EAT_FOOD, HealPolicy.choose(input(0.7, 16, true, true, false, false, 0, false)));
        assertEquals(
                HealPolicy.Choice.EAT_GOLDEN_APPLE,
                HealPolicy.choose(input(0.2, 16, true, true, false, false, 0, false)));
    }

    @Test
    void combatFoodHelpsWhenHealthIsLow() {
        assertEquals(
                HealPolicy.Choice.EAT_FOOD, HealPolicy.choose(input(0.45, 10, true, false, false, true, 8.0, false)));
    }
}
