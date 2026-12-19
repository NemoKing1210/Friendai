package dev.friendai.agent.perception;

import dev.friendai.foundation.spatial.RelativeDirection;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Nearby dropped items, deduplicated by item id and rendered as one bounded prompt line. Pure data and text: the
 * adapter supplies already-visible sightings and this class decides the wording, ordering and caps.
 */
public final class NearbyDrops {
    /** Most distinct item kinds named on one line; the rest is a remainder count. */
    public static final int MAX_ENTRIES = 5;

    /** Hard character cap for the whole line. */
    public static final int MAX_TEXT = 240;

    /** One visible dropped stack as observed by the adapter, offset from the companion. */
    public record Sighting(String itemId, int count, double dx, double dy, double dz, boolean pickupDelay) {}

    /** One deduplicated item kind: total count, nearest distance and relative direction. */
    public record Drop(String itemId, int count, double distance, String direction, boolean pickupDelay) {
        /** e.g. {@code oak_log×5 3.0 blocks ahead} or {@code wheat_seeds×2 2.0 blocks left (pickup delay)}. */
        public String toPromptText() {
            StringBuilder text = new StringBuilder()
                    .append(itemId)
                    .append('×')
                    .append(count)
                    .append(' ')
                    .append(String.format(Locale.ROOT, "%.1f", distance))
                    .append(" blocks ")
                    .append(direction);
            if (pickupDelay) {
                text.append(" (pickup delay)");
            }
            return text.toString();
        }
    }

    private NearbyDrops() {}

    /**
     * Merges sightings of the same item id, keeps the nearest distance and its relative direction and pickup-delay
     * state, and sorts the result nearest first (ties by item id).
     */
    public static List<Drop> summarize(List<Sighting> sightings, double yawDegrees) {
        if (sightings == null || sightings.isEmpty()) {
            return List.of();
        }
        Map<String, Drop> byItem = new LinkedHashMap<>();
        for (Sighting sighting : sightings) {
            if (sighting == null
                    || sighting.itemId() == null
                    || sighting.itemId().isBlank()
                    || sighting.count() <= 0) {
                continue;
            }
            double distance = Math.sqrt(
                    sighting.dx() * sighting.dx() + sighting.dy() * sighting.dy() + sighting.dz() * sighting.dz());
            String direction = RelativeDirection.relativeTo(yawDegrees, sighting.dx(), sighting.dz());
            Drop existing = byItem.get(sighting.itemId());
            if (existing == null) {
                byItem.put(
                        sighting.itemId(),
                        new Drop(sighting.itemId(), sighting.count(), distance, direction, sighting.pickupDelay()));
                continue;
            }
            boolean nearest = distance < existing.distance();
            byItem.put(
                    sighting.itemId(),
                    new Drop(
                            sighting.itemId(),
                            existing.count() + sighting.count(),
                            nearest ? distance : existing.distance(),
                            nearest ? direction : existing.direction(),
                            nearest ? sighting.pickupDelay() : existing.pickupDelay()));
        }
        List<Drop> sorted = new ArrayList<>(byItem.values());
        sorted.sort(Comparator.comparingDouble(Drop::distance).thenComparing(Drop::itemId));
        return List.copyOf(sorted);
    }

    /** The bounded {@code Drops: ...} line, or the empty string when nothing is nearby. */
    public static String promptLine(List<Drop> drops) {
        if (drops == null || drops.isEmpty()) {
            return "";
        }
        int shown = Math.min(MAX_ENTRIES, drops.size());
        StringBuilder line = new StringBuilder("Drops: ");
        for (int i = 0; i < shown; i++) {
            if (i > 0) {
                line.append("; ");
            }
            line.append(drops.get(i).toPromptText());
        }
        if (drops.size() > shown) {
            line.append(" (+").append(drops.size() - shown).append(" more)");
        }
        if (line.length() > MAX_TEXT) {
            line.setLength(MAX_TEXT - 3);
            line.append("...");
        }
        return line.toString();
    }
}
