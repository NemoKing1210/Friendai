package dev.friendai.foundation.spatial;

/**
 * One server tick's shared allowance for acquisition planning, in planner work units, so several planning paths in the
 * same tick cost the server one allowance instead of one each.
 *
 * <p>The unit is what {@code ObtainPlanner} already counts — a provider evaluation — not time: the planning path
 * performs no clock reads, which keeps it cheap on every tick (rule 12) and makes the bound deterministic in a test.
 * A caller receives whatever this tick has left, and reports the work it really spent, so an allowance is only used up
 * by work that happened. The planner still caps a single pass at its own default; this budget only bounds the sum, so
 * a batch that asks several questions in one tick — a station check, an allocation, a reserve refresh — cannot spend
 * a full allowance for each. A caller that arrives after the budget is spent still receives {@link #MINIMUM_UNITS},
 * which lets one repeated question be answered from a bounded search without the cost growing with the request.
 */
public final class TickWorkBudget {
    /** The whole allowance one server tick may spend on acquisition planning. */
    public static final int DEFAULT_UNITS = 60_000;

    /** The smallest allowance any caller receives, so a late question is still answered from a bounded search. */
    public static final int MINIMUM_UNITS = 400;

    /** Bounded counters for one ledger window; units are planner work units, never wall time. */
    public record Snapshot(
            long tick,
            int callers,
            int grantedUnits,
            int spentUnits,
            int remainingUnits,
            int minimumGrants,
            int exhaustedGrants,
            int overrunUnits,
            String mostDeferredActor,
            int mostDeferredCount) {}

    private long tick = Long.MIN_VALUE;
    private int remaining;
    private int grantedUnits;
    private int spentUnits;
    private int tickGranted;
    private int tickSpent;
    private int callers;
    private int totalCallers;
    private int minimumGrants;
    private int exhaustedGrants;
    private final java.util.Map<String, Integer> deferredByActor = new java.util.LinkedHashMap<>();

    private static final int ACTOR_LIMIT = 16;
    private static final int ACTOR_CHARS = 64;

    /**
     * Opens one tick: the first call of a tick starts a fresh allowance, and a repeated call in the same tick, by the
     * same or another task, returns what that allowance still has.
     *
     * @param tickId     the game tick this call belongs to
     * @param tickBudget the whole allowance one tick may spend on planning
     * @return units the caller may spend now, never below {@link #MINIMUM_UNITS}
     */
    public int open(long tickId, int tickBudget) {
        return open(tickId, tickBudget, "");
    }

    /** Opens an allowance for one identified caller; the actor label only points at repeated deferrals. */
    public int open(long tickId, int tickBudget, String actor) {
        if (tickId != tick) {
            tick = tickId;
            remaining = Math.max(0, tickBudget);
            tickGranted = 0;
            tickSpent = 0;
            callers = 0;
        }
        callers++;
        totalCallers++;
        if (remaining <= 0) {
            exhaustedGrants++;
            noteDeferred(actor);
        }
        int grant = Math.max(MINIMUM_UNITS, remaining);
        if (grant == MINIMUM_UNITS) minimumGrants++;
        grantedUnits += grant;
        tickGranted += grant;
        return grant;
    }

    /**
     * Opens a grant for a decision that can safely wait until the next tick: unlike {@link #open}, a spent allowance
     * returns 0 instead of a minimum floor, so the caller defers rather than spending past the server-wide target.
     */
    public int openDeferrable(long tickId, int tickBudget, String actor) {
        if (tickId != tick) {
            tick = tickId;
            remaining = Math.max(0, tickBudget);
            tickGranted = 0;
            tickSpent = 0;
            callers = 0;
        }
        callers++;
        totalCallers++;
        if (remaining <= 0) {
            exhaustedGrants++;
            noteDeferred(actor);
            return 0;
        }
        int grant = Math.max(MINIMUM_UNITS, remaining);
        grantedUnits += grant;
        tickGranted += grant;
        return grant;
    }

    /** Debits the work one caller really spent, so the next caller sees what this tick has left. */
    public void spent(int units) {
        if (units > 0) {
            remaining = Math.max(0, remaining - units);
            spentUnits += units;
            tickSpent += units;
        }
    }

    /** Current counters; the remaining allowance and actual spend reconcile with every opened grant. */
    public Snapshot snapshot() {
        return new Snapshot(
                tick,
                totalCallers,
                grantedUnits,
                spentUnits,
                remaining,
                minimumGrants,
                exhaustedGrants,
                Math.max(0, tickSpent - tickGranted),
                mostDeferredActor(),
                mostDeferredCount());
    }

    /** The share still unclaimed on this tick; for diagnostics and tests. */
    public int remaining() {
        return remaining;
    }

    /** Forgets the current allowance, so the next call starts fresh whatever its tick id. */
    public void reset() {
        tick = Long.MIN_VALUE;
        remaining = 0;
        grantedUnits = 0;
        spentUnits = 0;
        tickGranted = 0;
        tickSpent = 0;
        callers = 0;
        totalCallers = 0;
        minimumGrants = 0;
        exhaustedGrants = 0;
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
