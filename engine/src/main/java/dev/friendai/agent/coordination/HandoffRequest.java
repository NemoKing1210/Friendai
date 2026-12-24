package dev.friendai.agent.coordination;

import java.util.List;
import java.util.UUID;

/**
 * One owner-authorized offer to move an exact item bundle to another owner's companion. It carries no access level
 * and authorizes only the named bundle; acceptance is not authority over the recipient's other work. Coordinates are
 * an optional reference point; the giving companion walks to the receiving companion's live position.
 */
public record HandoffRequest(
        UUID fromOwner,
        UUID toOwner,
        String item,
        int count,
        String dimension,
        int x,
        int y,
        int z,
        long expiresAtTick,
        UUID id,
        List<HandoffEntry> entries) {
    public static final int MAX_COUNT = HandoffEntry.MAX_COUNT;
    public static final int MAX_TEXT = HandoffEntry.MAX_TEXT;
    public static final int COORDINATE_MAX = 30_000_000;

    public HandoffRequest(
            UUID fromOwner,
            UUID toOwner,
            String item,
            int count,
            String dimension,
            int x,
            int y,
            int z,
            long expiresAtTick,
            UUID id) {
        this(fromOwner, toOwner, item, count, dimension, x, y, z, expiresAtTick, id, HandoffBundle.single(item, count));
    }

    public HandoffRequest(
            UUID fromOwner,
            UUID toOwner,
            String item,
            int count,
            String dimension,
            int x,
            int y,
            int z,
            long expiresAtTick) {
        this(fromOwner, toOwner, item, count, dimension, x, y, z, expiresAtTick, UUID.randomUUID());
    }

    /** A bundle offer carrying concrete item lines; the legacy item/count fields summarize it. */
    public static HandoffRequest bundle(
            UUID fromOwner,
            UUID toOwner,
            List<HandoffEntry> entries,
            String dimension,
            int x,
            int y,
            int z,
            long expiresAtTick) {
        List<HandoffEntry> checked = HandoffBundle.checked(entries);
        return new HandoffRequest(
                fromOwner,
                toOwner,
                HandoffBundle.summary(checked),
                HandoffBundle.total(checked),
                dimension,
                x,
                y,
                z,
                expiresAtTick,
                UUID.randomUUID(),
                checked);
    }

    public HandoffRequest {
        if (fromOwner == null || toOwner == null || id == null)
            throw new IllegalArgumentException("owners and offer identity are required");
        if (fromOwner.equals(toOwner)) throw new IllegalArgumentException("a handoff needs two owners");
        if (item == null || item.isBlank()) throw new IllegalArgumentException("item is required");
        item = item.strip();
        List<HandoffEntry> lines = entries == null || entries.isEmpty()
                ? HandoffBundle.single(item, count)
                : HandoffBundle.checked(entries);
        if (lines.size() == 1) {
            if (count < 1 || count > MAX_COUNT) {
                throw new IllegalArgumentException("count must be 1.." + MAX_COUNT);
            }
        } else {
            int total = HandoffBundle.total(lines);
            if (count < 1 || count > HandoffBundle.MAX_TOTAL) count = total;
            if (count != total) count = total;
        }
        if (lines.size() == 1 && item.length() > MAX_TEXT) throw new IllegalArgumentException("item is too long");
        if (lines.size() > 1 && item.length() > 512) throw new IllegalArgumentException("item summary is too long");
        if (dimension == null || dimension.isBlank()) throw new IllegalArgumentException("dimension is required");
        dimension = dimension.strip();
        if (Math.abs((long) x) > COORDINATE_MAX || Math.abs((long) y) > 1_000 || Math.abs((long) z) > COORDINATE_MAX) {
            throw new IllegalArgumentException("meeting point is outside the world");
        }
        if (expiresAtTick <= 0) throw new IllegalArgumentException("expiry is required");
        entries = lines;
    }

    public boolean expired(long now) {
        return now >= expiresAtTick;
    }
}
