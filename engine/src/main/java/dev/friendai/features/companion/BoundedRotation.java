package dev.friendai.features.companion;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Visits at most {@code allowance} keys per call, in a stable order, continuing after the last key it visited.
 *
 * <p>This is the pure half of a bounded per-tick sweep: the caller owns the tickets and the world, while this class
 * owns only the fair rotation, so its bound and progress can be tested without a server. The class is generic so the
 * same rotation can bound a chunk-anchor sweep keyed by companion identity and a terrain sweep keyed by owner; a
 * {@code BoundedRotation<UUID>} keeps the original behaviour, including natural ordering.
 *
 * <p>{@link #next(Collection)} remains safe for arbitrary callers and detects same-size replacements. Callers that
 * already own a membership revision and a cached sorted snapshot use {@link #nextSorted(List, long)}, which does no
 * ordering work or membership scan on unchanged ticks and only selects the bounded batch.
 */
public final class BoundedRotation<K extends Comparable<K>> {
    private static final int UNSET = -1;

    private final int allowance;
    private K cursor;
    private int cursorIndex = UNSET;
    private List<K> cached = List.of();
    private int cachedSize = UNSET;
    private boolean membershipChanged;
    private Object lastInput;
    private boolean explicit;
    private long explicitRevision = Long.MIN_VALUE;

    public BoundedRotation(int allowance) {
        if (allowance <= 0) throw new IllegalArgumentException("allowance must be positive");
        this.allowance = allowance;
    }

    public int allowance() {
        return allowance;
    }

    /**
     * Tells this rotation that membership changed without changing the size (an owner left and another joined). A
     * size change is detected from the collection itself; a same-size change needs this hint or the explicit
     * revision path, or the cached order could name an owner that no longer exists. The next {@code next} rebuilds
     * the order once.
     */
    public void invalidateMembership() {
        membershipChanged = true;
    }

    /** The bounds check plus the visit order for one call: at most {@code allowance} keys, always a subset of {@code keys}. */
    public List<K> next(Collection<K> keys) {
        if (keys.isEmpty()) {
            return resetEmpty();
        }
        if (!explicit && !membershipChanged && lastInput == keys && sameMembership(keys)) {
            return batchFromCache();
        }
        List<K> sorted = new ArrayList<>(keys);
        sorted.sort(Comparator.naturalOrder());
        boolean rebuild = membershipChanged || cachedSize != sorted.size() || !cached.equals(sorted);
        if (rebuild) {
            rebuild(sorted, cursor);
        }
        lastInput = keys;
        explicit = false;
        return batchFromCache();
    }

    /**
     * Advances using a caller-owned sorted snapshot and membership revision. The caller guarantees the snapshot's
     * sorted order and bumps {@code membershipRevision} whenever its contents change; unchanged ticks therefore cost
     * only the bounded batch selection, with no copy, sort or full comparison.
     */
    public List<K> nextSorted(List<K> sortedSnapshot, long membershipRevision) {
        if (sortedSnapshot == null || sortedSnapshot.isEmpty()) {
            return resetEmpty();
        }
        if (!explicit
                || membershipChanged
                || membershipRevision != explicitRevision
                || cachedSize != sortedSnapshot.size()) {
            rebuild(sortedSnapshot, cursor);
            explicit = true;
            explicitRevision = membershipRevision;
            lastInput = null;
        }
        return batchFromCache();
    }

    private List<K> resetEmpty() {
        cached = List.of();
        cachedSize = 0;
        cursor = null;
        cursorIndex = UNSET;
        membershipChanged = false;
        lastInput = null;
        explicit = false;
        explicitRevision = Long.MIN_VALUE;
        return List.of();
    }

    private void rebuild(List<K> sorted, K previousCursor) {
        cached = List.copyOf(sorted);
        cachedSize = cached.size();
        membershipChanged = false;
        cursorIndex = UNSET;
        if (previousCursor != null) {
            // Recover the cursor by key, not by a stored index: the rebuilt order can shift around it.
            for (int index = 0; index < cached.size(); index++) {
                if (cached.get(index).equals(previousCursor)) {
                    cursorIndex = index;
                    break;
                }
            }
            if (cursorIndex == UNSET) {
                // The stored cursor left the set, so restart from the first current key instead of indexing a
                // removed one.
                cursor = null;
            }
        }
    }

    private boolean sameMembership(Collection<K> keys) {
        if (cachedSize != keys.size()) {
            return false;
        }
        if (keys instanceof Set<?> set) {
            return set.containsAll(cached);
        }
        List<K> copy = new ArrayList<>(keys);
        copy.sort(Comparator.naturalOrder());
        return copy.equals(cached);
    }

    private List<K> batchFromCache() {
        if (cached.isEmpty()) {
            cursor = null;
            cursorIndex = UNSET;
            return List.of();
        }
        // A pass runs from the cursor to the end of the order. When the end is reached the next pass starts over, so
        // no key is visited twice inside one pass and a pass never exceeds the allowance.
        int from = cursorIndex == UNSET ? 0 : cursorIndex + 1;
        if (from >= cached.size()) {
            from = 0;
        }
        int count = Math.min(allowance, cached.size() - from);
        List<K> batch = new ArrayList<>(count);
        for (int offset = 0; offset < count; offset++) {
            int index = from + offset;
            batch.add(cached.get(index));
            cursorIndex = index;
        }
        cursor = cached.get(cursorIndex);
        return batch;
    }
}
