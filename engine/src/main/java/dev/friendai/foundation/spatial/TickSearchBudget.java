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

    /** Bounded cumulative counters for one ledger window; reset clears them with the slice. */
    public record Snapshot(
            long tick,
            int callers,
            long grantedNanos,
            long spentNanos,
            long remainingNanos,
            int minimumGrants,
            int exhaustedGrants,
            long overrunNanos,
            String mostDeferredActor,
            int mostDeferredCount) {}

    private long tick = Long.MIN_VALUE;
    private long deadline;
    private int callers;
    private long grantedNanos;
    private long spentNanos;
    private long tickGrantedNanos;
    private long tickSpentNanos;
    private int minimumGrants;
    private int exhaustedGrants;
    private int totalCallers;
    private long lastNow;
    private final java.util.Map<String, Integer> deferredByActor = new java.util.LinkedHashMap<>();

    private static final int ACTOR_LIMIT = 16;
    private static final int ACTOR_CHARS = 64;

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
        return open(tickId, nanosBudget, nanoClock, "");
    }

    /**
     * Opens a slice for one identified caller. The counters are shared; the actor label is only used to point at a
     * body that repeatedly receives the minimum share, capped so a long session cannot grow the ledger.
     */
    public long open(long tickId, long nanosBudget, LongSupplier nanoClock, String actor) {
        long now = nanoClock.getAsLong();
        lastNow = now;
        if (tickId != tick) {
            tick = tickId;
            callers = 0;
            tickGrantedNanos = 0L;
            tickSpentNanos = 0L;
            deadline = now + Math.max(0L, nanosBudget);
        }
        long remaining = Math.max(0L, deadline - now);
        long share = callers == 0 ? remaining : remaining / 2;
        callers++;
        totalCallers++;
        long grant = Math.max(MINIMUM_NANOS, share);
        grantedNanos += grant;
        tickGrantedNanos += grant;
        if (remaining <= 0L) {
            exhaustedGrants++;
            noteDeferred(actor);
        }
        if (grant == MINIMUM_NANOS) minimumGrants++;
        return grant;
    }

    /** Reports the route-search time one caller actually spent against its grant. */
    public void spent(long nanos) {
        long used = Math.max(0L, nanos);
        spentNanos += used;
        tickSpentNanos += used;
    }

    /** Current counters; all durations are monotonic nanoseconds and grants reconcile with actual usage. */
    public Snapshot snapshot() {
        long remaining = tick == Long.MIN_VALUE ? 0L : Math.max(0L, deadline - lastNow);
        return new Snapshot(
                tick,
                totalCallers,
                grantedNanos,
                spentNanos,
                remaining,
                minimumGrants,
                exhaustedGrants,
                Math.max(0L, tickSpentNanos - tickGrantedNanos),
                mostDeferredActor(),
                mostDeferredCount());
    }

    /** Forgets the current slice, so the next call starts from a fresh allowance whatever its tick id. */
    public void reset() {
        tick = Long.MIN_VALUE;
        callers = 0;
        deadline = 0L;
        grantedNanos = 0L;
        spentNanos = 0L;
        tickGrantedNanos = 0L;
        tickSpentNanos = 0L;
        minimumGrants = 0;
        exhaustedGrants = 0;
        totalCallers = 0;
        lastNow = 0L;
        deferredByActor.clear();
    }

    private void noteDeferred(String actor) {
        if (actor == null || actor.isBlank()) return;
        String key = actor.length() <= ACTOR_CHARS ? actor : actor.substring(0, ACTOR_CHARS);
        Integer current = deferredByActor.get(key);
        if (current == null && deferredByActor.size() >= ACTOR_LIMIT) return;
        deferredByActor.put(key, current == null ? 1 : Math.min(Integer.MAX_VALUE, current + 1));
    }

    private String mostDeferredActor() {
        String best = "";
        int count = 0;
        for (java.util.Map.Entry<String, Integer> entry : deferredByActor.entrySet()) {
            if (entry.getValue() > count) {
                best = entry.getKey();
                count = entry.getValue();
            }
        }
        return best;
    }

    private int mostDeferredCount() {
        int count = 0;
        for (int value : deferredByActor.values()) count = Math.max(count, value);
        return count;
    }
}
