package dev.friendai.agent.autonomy;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Owner-designated minimum stock that autonomous work must leave untouched. A floor is per exact item id; zero or an
 * absent entry means no floor. Explicit owner work, handovers and urgent self-care are not checked here.
 */
public final class SpendingFloors {
    public static final int MAX_ENTRIES = 32;
    public static final int MAX_FLOOR = 4096;

    private SpendingFloors() {}

    /** Cleans and bounds a configured floor map: positive counts only, at most {@link #MAX_ENTRIES}. */
    public static Map<String, Integer> normalize(Map<String, Integer> raw) {
        if (raw == null || raw.isEmpty()) return Map.of();
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : raw.entrySet()) {
            if (out.size() >= MAX_ENTRIES) break;
            if (entry.getKey() == null || entry.getKey().isBlank() || entry.getValue() == null) continue;
            int floor = Math.max(0, Math.min(MAX_FLOOR, entry.getValue()));
            if (floor <= 0) continue;
            out.put(entry.getKey().strip(), floor);
        }
        return Map.copyOf(out);
    }

    public static Map<String, Integer> of(AutonomySettings settings) {
        return settings == null ? Map.of() : normalize(settings.spendFloors());
    }

    public static int floor(Map<String, Integer> floors, String itemId) {
        if (floors == null || itemId == null) return 0;
        Integer value = floors.get(itemId);
        return value == null ? 0 : Math.max(0, value);
    }

    /**
     * How many items may be spent while keeping both the queued work's own claim and the owner's floor: the larger of
     * the two protected quantities is kept, never their sum.
     */
    public static int usable(int held, int queuedReservation, int floor) {
        int keep = Math.max(Math.max(0, queuedReservation), Math.max(0, floor));
        return Math.max(0, held - keep);
    }

    public static int usable(int held, int floor) {
        return usable(held, 0, floor);
    }

    /** Why spending {@code take} of an item at {@code held} violates the floor, or empty when it is allowed. */
    public static String refusal(String itemId, int held, int take, int floor) {
        if (floor <= 0 || take <= 0) return "";
        if (held - take >= floor) return "";
        return "would spend below the owner's floor of " + floor + " " + itemId + " (holding " + held + ", spending "
                + take + ")";
    }

    /**
     * Reduces a carried inventory map to the usable surplus after each item's queued reservation and owner floor,
     * dropping entries with nothing usable left. Used by autonomous admission and planning facts.
     */
    public static Map<String, Integer> usableInventory(
            Map<String, Integer> held, Map<String, Integer> queuedReservation, Map<String, Integer> floors) {
        if (held == null || held.isEmpty()) return Map.of();
        if ((queuedReservation == null || queuedReservation.isEmpty()) && (floors == null || floors.isEmpty())) {
            return Map.copyOf(held);
        }
        Map<String, Integer> usable = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : held.entrySet()) {
            int count = entry.getValue() == null ? 0 : entry.getValue();
            int keep = queuedReservation == null ? 0 : queuedReservation.getOrDefault(entry.getKey(), 0);
            int floor = floor(floors, entry.getKey());
            int left = usable(count, keep, floor);
            if (left > 0) usable.put(entry.getKey(), left);
        }
        return Map.copyOf(usable);
    }
}
