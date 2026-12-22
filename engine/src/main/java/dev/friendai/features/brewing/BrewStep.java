package dev.friendai.features.brewing;

import java.util.Locale;

/**
 * One vanilla brewing operation: a bottle of {@code fromPotion} (carried as {@code fromBottle}) plus
 * {@code ingredient} becomes {@code toPotion} in a {@code toBottle}. Item and potion ids are data, resolved against
 * the registry by the adapter; the pure planner never hard-codes a Java constant for them.
 */
public record BrewStep(String fromPotion, String ingredient, String toPotion, String fromBottle, String toBottle) {
    /** Longest accepted id, so a malformed catalog entry cannot grow the record without bound. */
    public static final int MAX_ID = 120;

    public static final String DRINKABLE = "minecraft:potion";
    public static final String SPLASH = "minecraft:splash_potion";
    public static final String LINGERING = "minecraft:lingering_potion";

    public BrewStep(String fromPotion, String ingredient, String toPotion) {
        this(fromPotion, ingredient, toPotion, DRINKABLE, DRINKABLE);
    }

    public BrewStep {
        fromPotion = id(fromPotion, "fromPotion");
        ingredient = id(ingredient, "ingredient");
        toPotion = id(toPotion, "toPotion");
        fromBottle = id(fromBottle, "fromBottle");
        toBottle = id(toBottle, "toBottle");
    }

    private static String id(String raw, String name) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        String value = raw.strip().toLowerCase(Locale.ROOT);
        if (value.length() > MAX_ID) {
            throw new IllegalArgumentException(name + " is too long");
        }
        return value;
    }
}
