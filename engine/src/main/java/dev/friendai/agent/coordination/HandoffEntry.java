package dev.friendai.agent.coordination;

/**
 * One concrete item line of a handover or swap: an exact item id and a positive quantity. A bundle carries a small
 * fixed number of these lines, so a mixed kit travels and is validated as one admission instead of several trips.
 */
public record HandoffEntry(String item, int count) {
    public static final int MAX_COUNT = 64;
    public static final int MAX_TEXT = 64;

    public HandoffEntry {
        if (item == null || item.isBlank()) throw new IllegalArgumentException("item is required");
        item = item.strip();
        if (item.length() > MAX_TEXT) throw new IllegalArgumentException("item is too long");
        if (count < 1 || count > MAX_COUNT) throw new IllegalArgumentException("count must be 1.." + MAX_COUNT);
    }
}
