package dev.friendai.features.survival.selfcare;

import java.util.List;
import java.util.Optional;

/**
 * Pure routine auto-meal policy: pick one safe carried food when hunger is below the threshold or food is needed for
 * natural regeneration, respecting vanilla-style thresholds (food above 17/18), inventory-open/reserved-item/combat
 * gates, a cooldown and emergency-only golden apples. Consumption goes through the vanilla use path; this policy only
 * decides what is allowed and reports the remainder item (for example a bowl).
 */
public final class AutoMealPolicy {
    public static final int EAT_BELOW_FOOD = 18;
    public static final int REGEN_FOOD = 18;
    public static final float INJURED_FRACTION = 0.75f;
    public static final long COOLDOWN_TICKS = 40L;

    public enum Action {
        NONE,
        EAT_SAFE,
        EAT_GOLDEN_EMERGENCY
    }

    public record Facts(
            int food,
            float saturation,
            float healthFraction,
            boolean safeFoodCarried,
            boolean goldenFoodCarried,
            boolean inventoryOpen,
            boolean itemReservedOrProtected,
            boolean inCombat,
            boolean dangerWait,
            boolean criticalEmergency,
            long nowTicks,
            long lastMealTick) {
        public boolean hungryOrNeedsRegen() {
            return food < EAT_BELOW_FOOD || (healthFraction < 1.0f && food < REGEN_FOOD);
        }

        public boolean gated() {
            return inventoryOpen
                    || itemReservedOrProtected
                    || dangerWait
                    || (inCombat && !criticalEmergency)
                    || nowTicks - lastMealTick < COOLDOWN_TICKS;
        }
    }

    public record Meal(String foodId, boolean bowlRemainder) {}

    public record Consumption(int newFood, int nutrition, String remainderItem) {}

    private AutoMealPolicy() {}

    public static Action decide(Facts facts) {
        if (facts == null || facts.gated()) return Action.NONE;
        if (facts.criticalEmergency() && facts.goldenFoodCarried() && facts.healthFraction() <= 0.15f) {
            return Action.EAT_GOLDEN_EMERGENCY;
        }
        if (!facts.hungryOrNeedsRegen()) return Action.NONE;
        if (facts.healthFraction() < INJURED_FRACTION && facts.food < REGEN_FOOD && !facts.safeFoodCarried()) {
            return Action.NONE;
        }
        return facts.safeFoodCarried() ? Action.EAT_SAFE : Action.NONE;
    }

    /** Chooses the first safe carried food by bounded preference order; never chooses a golden apple as a routine meal. */
    public static Optional<Meal> choose(boolean safeAvailable, String safeFoodId, List<String> carried, int room) {
        if (!safeAvailable || safeFoodId == null || safeFoodId.isBlank() || carried == null || room <= 0) {
            return Optional.empty();
        }
        String id = safeFoodId.strip();
        if (!carried.contains(id)) return Optional.empty();
        String lower = id.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("golden_apple")) return Optional.empty();
        boolean bowl = lower.contains("stew") || lower.contains("soup") || lower.contains("rabbit_stew");
        return Optional.of(new Meal(id, bowl));
    }

    /** Applies a meal's nutrition capped at 20 and returns the vanilla remainder item, if any. */
    public static Consumption apply(int food, int nutrition, boolean bowlRemainder, String bowlId) {
        int next = Math.max(0, Math.min(20, food + Math.max(0, nutrition)));
        return new Consumption(next, Math.max(0, nutrition), bowlRemainder && bowlId != null ? bowlId : "");
    }
}
