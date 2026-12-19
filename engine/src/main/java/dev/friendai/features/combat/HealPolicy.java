package dev.friendai.features.combat;

/**
 * When and what to eat or drink to recover health. Pure: the adapter reports inventory availability and
 * physical safety, and performs the real consumption.
 */
public final class HealPolicy {
    /** Below this health fraction a golden apple or healing potion is worth using. */
    public static final double HEAL_HEALTH = 0.5;
    /** Below this health fraction a golden apple is preferred when one is carried. */
    public static final double EMERGENCY_HEALTH = 0.3;
    /** A target inside this distance is too close to spend use ticks on a consumable. */
    public static final double SAFE_COMBAT_DISTANCE = 4.0;

    private HealPolicy() {}

    public enum Choice {
        NONE,
        EAT_FOOD,
        EAT_GOLDEN_APPLE,
        DRINK_HEALING_POTION
    }

    /**
     * @param healthFraction current health divided by max health
     * @param foodLevel current hunger points
     * @param maxFood maximum hunger points (normally 20)
     * @param hasFood edible ordinary food in the inventory
     * @param hasGoldenApple a golden apple or enchanted golden apple in the inventory
     * @param hasHealingPotion a beneficial healing potion in the inventory
     * @param inCombat a fight is active
     * @param distance distance to the current target (ignored when not in combat)
     * @param threatenedNow an attacker is close enough to hit before the use finishes
     */
    public record Input(
            double healthFraction,
            int foodLevel,
            int maxFood,
            boolean hasFood,
            boolean hasGoldenApple,
            boolean hasHealingPotion,
            boolean inCombat,
            double distance,
            boolean threatenedNow) {}

    public static Choice choose(Input input) {
        if (input.inCombat()) {
            boolean safe = !input.threatenedNow() && input.distance() >= SAFE_COMBAT_DISTANCE;
            if (!safe) {
                return Choice.NONE;
            }
            if (input.healthFraction() <= EMERGENCY_HEALTH && input.hasGoldenApple()) {
                return Choice.EAT_GOLDEN_APPLE;
            }
            if (input.healthFraction() <= HEAL_HEALTH && input.hasHealingPotion()) {
                return Choice.DRINK_HEALING_POTION;
            }
            if (input.healthFraction() <= HEAL_HEALTH && input.hasGoldenApple()) {
                return Choice.EAT_GOLDEN_APPLE;
            }
            if ((input.healthFraction() <= HEAL_HEALTH || input.foodLevel() <= 14) && input.hasFood()) {
                return Choice.EAT_FOOD;
            }
            return Choice.NONE;
        }
        boolean hungry = input.foodLevel() <= 14
                || (input.healthFraction() < 1.0 && input.foodLevel() < input.maxFood())
                || (input.healthFraction() <= 0.5 && input.foodLevel() < input.maxFood());
        if (!hungry) {
            return Choice.NONE;
        }
        if (input.healthFraction() <= EMERGENCY_HEALTH && input.hasGoldenApple()) {
            return Choice.EAT_GOLDEN_APPLE;
        }
        if (input.hasFood()) {
            return Choice.EAT_FOOD;
        }
        if (input.healthFraction() <= HEAL_HEALTH && input.hasHealingPotion()) {
            return Choice.DRINK_HEALING_POTION;
        }
        return Choice.NONE;
    }
}
