package dev.friendai.agent.coordination;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Bounded multi-item handover policy. Up to {@link #MAX_ENTRIES} concrete item lines travel in one approach; every
 * line is validated together as all-or-nothing, and duplicate item ids are refused so each receipt line has one owner.
 */
public final class HandoffBundle {
    /** The largest number of concrete item lines one handover may carry. */
    public static final int MAX_ENTRIES = 6;
    /** The largest total number of items one bundle may carry. */
    public static final int MAX_TOTAL = MAX_ENTRIES * HandoffEntry.MAX_COUNT;

    private HandoffBundle() {}

    /** One single-item bundle, the legacy handoff shape. */
    public static List<HandoffEntry> single(String item, int count) {
        return List.of(new HandoffEntry(item, count));
    }

    /** Validates and copies a bundle: non-empty, within limits, with no duplicate item ids. */
    public static List<HandoffEntry> checked(List<HandoffEntry> entries) {
        if (entries == null || entries.isEmpty()) throw new IllegalArgumentException("at least one item is required");
        if (entries.size() > MAX_ENTRIES) {
            throw new IllegalArgumentException("at most " + MAX_ENTRIES + " different items fit in one handover");
        }
        Set<String> seen = new LinkedHashSet<>();
        int total = 0;
        List<HandoffEntry> copy = new ArrayList<>(entries.size());
        for (HandoffEntry entry : entries) {
            if (entry == null) throw new IllegalArgumentException("item entry is required");
            if (!seen.add(entry.item())) {
                throw new IllegalArgumentException("duplicate item entry: " + entry.item());
            }
            total += entry.count();
            copy.add(entry);
        }
        if (total > MAX_TOTAL) throw new IllegalArgumentException("too many items for one handover");
        return List.copyOf(copy);
    }

    public static int total(List<HandoffEntry> entries) {
        int total = 0;
        for (HandoffEntry entry : entries) total += entry.count();
        return total;
    }

    /** A compact player/model-facing label for a bundle, keeping the exact item id of a single line. */
    public static String summary(List<HandoffEntry> entries) {
        if (entries == null || entries.isEmpty()) return "";
        if (entries.size() == 1) return entries.getFirst().item();
        return entries.stream().map(entry -> entry.count() + " " + entry.item()).collect(Collectors.joining(", "));
    }

    /**
     * Why the giving bag cannot supply every line right now, or {@code null} when it can. Stock is checked per exact
     * item id; the reserved quantity is the donor's own active work reservation and is never spent on a handover.
     */
    public static String stockRefusal(
            List<HandoffEntry> entries, Map<String, Integer> held, Map<String, Integer> reserved) {
        if (entries == null || entries.isEmpty()) return "at least one item is required";
        for (HandoffEntry entry : entries) {
            int have = held == null ? 0 : held.getOrDefault(entry.item(), 0);
            if (have < entry.count()) {
                return "the giving companion has only " + have + " " + entry.item();
            }
            int keep = reserved == null ? 0 : reserved.getOrDefault(entry.item(), 0);
            int free = Math.max(0, have - keep);
            if (free < entry.count()) {
                return "the giving companion has only " + free + " free " + entry.item()
                        + "; the rest is reserved for its current work";
            }
        }
        return null;
    }
}
