package dev.friendai.features.memory;

import java.util.ArrayList;
import java.util.List;

/**
 * One inferred conversational fact waiting for the owner's review, kept outside active memory so it can never reach
 * retrieval or a reply until approved. Source links are transcript entry ids only, bounded and optional; private
 * transcript text is never copied into the pending record.
 */
public record PendingFact(int id, Category category, String text, List<Long> sourceEntryIds, long createdAt) {
    public static final int MAX_SOURCE_LINKS = 4;

    public PendingFact {
        if (id < 1) throw new IllegalArgumentException("a pending fact needs a positive id");
        if (category == null) throw new IllegalArgumentException("a pending fact needs a category");
        text = text == null ? "" : text.strip().replaceAll("\\s+", " ");
        List<Long> links = new ArrayList<>();
        if (sourceEntryIds != null) {
            for (Long link : sourceEntryIds) {
                if (link != null && link > 0 && !links.contains(link) && links.size() < MAX_SOURCE_LINKS)
                    links.add(link);
            }
        }
        sourceEntryIds = List.copyOf(links);
        createdAt = Math.max(0L, createdAt);
    }
}
