package dev.friendai.agent.perception;

import dev.friendai.foundation.body.HungerModel;

/**
 * The companion's natural-regeneration state derived from its hunger, health and the world's regeneration rule.
 * Mirrors the thresholds in {@link HungerModel}: fast regeneration needs full food with saturation, slow
 * regeneration needs at least 18 food. Pure text, no Minecraft types.
 */
public final class HungerStatus {
    /** Slow natural regeneration heals from this food level up. */
    public static final int SLOW_REGENERATION_FOOD = 18;

    private HungerStatus() {}

    /**
     * One short state word for the perception prompt: {@code regenerating}, {@code saturated},
     * {@code can regenerate}, {@code needs food}, or {@code natural regeneration off} when the rule is disabled.
     */
    public static String state(int food, float saturation, float health, float maxHealth, boolean naturalRegeneration) {
        if (!naturalRegeneration) {
            return "natural regeneration off";
        }
        boolean hurt = health < maxHealth;
        boolean fastFood = food >= HungerModel.MAX_FOOD && saturation > 0.0F;
        boolean slowFood = food >= SLOW_REGENERATION_FOOD;
        if (hurt && (fastFood || slowFood)) {
            return "regenerating";
        }
        if (fastFood) {
            return "saturated";
        }
        if (slowFood) {
            return "can regenerate";
        }
        return "needs food";
    }
}
