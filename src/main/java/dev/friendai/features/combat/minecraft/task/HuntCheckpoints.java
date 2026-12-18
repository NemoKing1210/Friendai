package dev.friendai.features.combat.minecraft.task;

import java.util.Optional;

/** Versioned checkpoint for a counted hunt: target spec, requested count, confirmed kills, radius and permission. */
public final class HuntCheckpoints {
    private static final String VERSION = "v1";
    private static final int FIELDS = 6;

    private HuntCheckpoints() {}

    public record Saved(String target, int count, int kills, int radius, boolean ownerOrdered) {}

    static String encode(String target, int count, int kills, int radius, boolean ownerOrdered) {
        return VERSION + "|" + target + "|" + count + "|" + kills + "|" + radius + "|" + ownerOrdered;
    }

    public static Optional<Saved> decode(String data) {
        if (data == null || data.isBlank()) return Optional.empty();
        try {
            String[] p = data.split("\\|", -1);
            if (p.length != FIELDS || !VERSION.equals(p[0]) || p[1].isBlank()) return Optional.empty();
            int count = Integer.parseInt(p[2]);
            int kills = Integer.parseInt(p[3]);
            int radius = Integer.parseInt(p[4]);
            if (count < 1 || count > 16 || kills < 0 || kills > count || radius < 1 || radius > 32) {
                return Optional.empty();
            }
            return Optional.of(new Saved(p[1], count, kills, radius, Boolean.parseBoolean(p[5])));
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }
}
