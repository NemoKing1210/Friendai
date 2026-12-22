package dev.friendai.features.survival.selfcare;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class AutoMealPolicyTest {
    private static AutoMealPolicy.Facts facts(
            int food,
            float health,
            boolean safe,
            boolean golden,
            boolean invOpen,
            boolean reserved,
            boolean combat,
            boolean danger,
            boolean critical) {
        return new AutoMealPolicy.Facts(
                food, 5f, health, safe, golden, invOpen, reserved, combat, danger, critical, 100L, 0L);
    }

    @Test
    void eatsWhenHungryOrNeedsRegenAndRespectsAllGates() {
        assertEquals(
                AutoMealPolicy.Action.EAT_SAFE,
                AutoMealPolicy.decide(facts(17, 1f, true, false, false, false, false, false, false)));
        assertEquals(
                AutoMealPolicy.Action.EAT_SAFE,
                AutoMealPolicy.decide(facts(17, 0.6f, true, false, false, false, false, false, false)),
                "injured with food below 18 still needs regeneration");
        assertEquals(
                AutoMealPolicy.Action.NONE,
                AutoMealPolicy.decide(facts(20, 1f, true, false, false, false, false, false, false)),
                "full companion leaves food alone");
        assertEquals(
                AutoMealPolicy.Action.NONE,
                AutoMealPolicy.decide(facts(17, 1f, true, false, true, false, false, false, false)),
                "inventory open");
        assertEquals(
                AutoMealPolicy.Action.NONE,
                AutoMealPolicy.decide(facts(17, 1f, true, false, false, true, false, false, false)),
                "reserved/protected item");
        assertEquals(
                AutoMealPolicy.Action.NONE,
                AutoMealPolicy.decide(facts(17, 1f, true, false, false, false, true, false, false)),
                "combat wait");
        assertEquals(
                AutoMealPolicy.Action.NONE,
                AutoMealPolicy.decide(facts(17, 1f, true, false, false, false, false, true, false)),
                "danger wait");
        assertEquals(
                AutoMealPolicy.Action.NONE,
                AutoMealPolicy.decide(
                        new AutoMealPolicy.Facts(17, 5f, 1f, true, false, false, false, false, false, false, 50L, 40L)),
                "cooldown suppresses an immediate repeat");
    }

    @Test
    void anInjuredCompanionWithFoodEatsForRegenerationEvenAtAHungerBarItCouldFill() {
        // Health below 75% and food under 18 needs regeneration: eating is the only way back to natural healing.
        assertEquals(
                AutoMealPolicy.Action.EAT_SAFE,
                AutoMealPolicy.decide(facts(16, 0.7f, true, false, false, false, false, false, false)));
        // A healthy but hungry companion eats too; neither case is gated by the other.
        assertEquals(
                AutoMealPolicy.Action.EAT_SAFE,
                AutoMealPolicy.decide(facts(12, 1f, true, false, false, false, false, false, false)));
        // Injured, hungry and empty-bagged: nothing to do until food arrives, and no golden apple as a routine meal.
        assertEquals(
                AutoMealPolicy.Action.NONE,
                AutoMealPolicy.decide(facts(10, 0.5f, false, false, false, false, false, false, false)));
    }

    @Test
    void goldenAppleIsEmergencyOnlyAndMealHandlesRemainderAndCap() {
        assertEquals(
                AutoMealPolicy.Action.NONE,
                AutoMealPolicy.decide(facts(17, 1f, false, true, false, false, false, false, false)),
                "golden apple is not a routine meal");
        assertEquals(
                AutoMealPolicy.Action.EAT_GOLDEN_EMERGENCY,
                AutoMealPolicy.decide(facts(17, 0.1f, true, true, false, false, true, false, true)));
        assertTrue(AutoMealPolicy.choose(true, "minecraft:golden_apple", List.of("minecraft:golden_apple"), 10)
                .isEmpty());
        assertTrue(AutoMealPolicy.choose(true, "minecraft:bread", List.of("minecraft:bread"), 0)
                .isEmpty());
        var stew = AutoMealPolicy.choose(true, "minecraft:rabbit_stew", List.of("minecraft:rabbit_stew"), 10)
                .orElseThrow();
        assertTrue(stew.bowlRemainder());
        var eaten = AutoMealPolicy.apply(14, 8, stew.bowlRemainder(), "minecraft:bowl");
        assertEquals(20, eaten.newFood());
        assertEquals("minecraft:bowl", eaten.remainderItem());
        assertEquals("", AutoMealPolicy.apply(14, 4, false, "minecraft:bowl").remainderItem());
    }
}
