package dev.friendai.agent.perception;

import dev.friendai.features.knowledge.search.StructureMarkers;
import dev.friendai.features.knowledge.search.StructurePolicy;
import java.util.Set;

/**
 * One conservative {@code Structure: <name>} line when the observed block markers prove a catalogued structure in the
 * current dimension. Reuses {@link StructureMarkers} and {@link StructurePolicy}; pure data and text, no world access.
 */
public final class StructureHint {

    private StructureHint() {}

    /**
     * The hint line for the visible block ids (full registry ids), or the empty string when no catalogued structure
     * reaches its minimum marker count. When several match, the one with the most distinct markers wins, ties broken
     * by the sorted structure id.
     */
    public static String promptLine(Set<String> visibleBlockIds, String dimension) {
        if (visibleBlockIds == null || visibleBlockIds.isEmpty()) {
            return "";
        }
        String bestId = null;
        int bestSeen = 0;
        for (String id : StructureMarkers.ids()) {
            StructureMarkers.Entry entry = StructureMarkers.get(id).orElse(null);
            if (entry == null || !StructurePolicy.eligible(id, dimension)) {
                continue;
            }
            int seen = 0;
            for (String marker : entry.markers()) {
                if (visibleBlockIds.contains(marker)) {
                    seen++;
                }
            }
            if (seen >= entry.minimum() && seen > bestSeen) {
                bestSeen = seen;
                bestId = id;
            }
        }
        if (bestId == null) {
            return "";
        }
        String name = bestId.startsWith("minecraft:") ? bestId.substring("minecraft:".length()) : bestId;
        return "Structure: " + name;
    }
}
