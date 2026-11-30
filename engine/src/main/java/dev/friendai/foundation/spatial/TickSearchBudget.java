package dev.friendai.foundation.spatial;

import java.util.function.LongSupplier;

/**
 * One server tick's shared allowance for route search, so several companions searching in the same tick cost the
 * server one search budget instead of one each.
 *
 * <p>The budget is a time slice, not a promise. The first search of a tick receives the whole allowance, and every
 * later one receives at most half of what is left, so no single companion can spend the tick on its own route while
 * another waits. A search that starts when almost nothing is left still receives {@link #MINIMUM_NANOS}: it polls the
 * clock and expands a few nodes, which is what lets a queued search make progress on every tick until it is its turn.
 * The clock is read here, once per caller, rather than by each search.
 */
public final class TickSearchBudget {
    /**
     * The smallest allowance a search receives. A tick with more searching companions than its budget can share can
     * therefore spend this much beyond the slice, which stays bounded by the number of companions on one server.
     */
    public static final long MINIMUM_NANOS = 250_000L;

    private long tick = Long.MIN_VALUE;
    private long deadline;
    private int callers;

    /**
     * Opens one tick: the first call of a tick starts a fresh slice, and a repeated call in the same tick, by the
     * same or another companion, returns the share of what that slice still has.
     *
     * @param tickId      the game tick this call belongs to
     * @param nanosBudget the whole allowance one tick may spend on searches
     * @param nanoClock   the clock the remaining allowance is measured with
     * @return nanos a search may spend now, never below {@link #MINIMUM_NANOS}
     */
    public long open(long tickId, long nanosBudget, LongSupplier nanoClock) {
        long now = nanoClock.getAsLong();
        if (tickId != tick) {
            tick = tickId;
            callers = 0;
            deadline = now + Math.max(0L, nanosBudget);
        }
        long remaining = Math.max(0L, deadline - now);
        long share = callers == 0 ? remaining : remaining / 2;
        callers++;
        return Math.max(MINIMUM_NANOS, share);
    }

    /** Forgets the current slice, so the next call starts from a fresh allowance whatever its tick id. */
    public void reset() {
        tick = Long.MIN_VALUE;
        callers = 0;
        deadline = 0L;
    }
}
