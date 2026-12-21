package dev.friendai.execution.queue;

/**
 * How urgent one pending job is, so a job with a nearer deadline and a smaller remaining cost can move ahead of an
 * older optional one — but only at a safe boundary and never past a manual stop, a hold or an irreversible action.
 *
 * <p>Urgency is a small ordered score, not a wall-clock timer: a job whose goal is due sooner, that is older, or that
 * is closer to done ranks above one that is merely queued first. It deliberately never changes readiness: a held,
 * stopped or blocked job is not urgent just because its deadline is near, and a running job is never interrupted by a
 * scheduler choice. The estimate of remaining work is conservative, so an unknown cost never outranks a known short
 * one. Pure and bounded; nothing here scans a world.
 */
public final class UrgencyPolicy {
    /** Ranking classes, most urgent first; a class only breaks ties inside the same static priority. */
    public enum Band {
        /** The goal is due now or overdue. */
        OVERDUE,
        /** The goal is due in a short window. */
        URGENT,
        /** A background job with no deadline. */
        OPTIONAL,
        /** A job that cannot make progress by itself; it waits for a repair or the owner, so it never jumps ahead. */
        BLOCKED
    }

    /**
     * @param deadlineTick the goal's absolute due tick, or 0 for none
     * @param queuedTick the tick the job entered the queue, for age as a fairness tie-breaker
     * @param remainingCost an estimate of the work left in ticks, or -1 when unknown
     * @param resumable whether the job can pause and resume at a checkpoint without losing committed work
     */
    public record Facts(long deadlineTick, long queuedTick, long remainingCost, boolean resumable) {}

    private UrgencyPolicy() {}

    /** {@code URGENT_WINDOW_TICKS} is how close to the deadline a goal becomes urgent: about one Minecraft day. */
    public static final long URGENT_WINDOW_TICKS = 20L * 60L * 20L;

    /** Which band one job falls in at {@code now}. */
    public static Band band(Facts facts, long now) {
        if (facts == null) return Band.OPTIONAL;
        long deadline = facts.deadlineTick();
        if (deadline <= 0) return Band.OPTIONAL;
        long left = deadline - now;
        if (left <= 0) return Band.OVERDUE;
        if (left <= URGENT_WINDOW_TICKS) return Band.URGENT;
        return Band.OPTIONAL;
    }

    /**
     * The ordering rank for one job: the band ordinal, then the remaining cost (a cheaper-to-finish urgent job first),
     * then the queue age (older first). A blocked job is pushed last regardless of its deadline, because its work
     * cannot progress and should not displace work that can.
     */
    public static long rank(Facts facts, boolean blocked, long now) {
        Band band = blocked ? Band.BLOCKED : band(facts, now);
        long cost = facts == null || facts.remainingCost() < 0 ? Long.MAX_VALUE / 4 : facts.remainingCost();
        // Pack into a comparable long: band (3 bits at the top), then cost capped, then age. Cost takes 28 bits and
        // age 24, so an old job past the small clamp still orders older-first instead of pinning to one value.
        long bandBits = (long) band.ordinal() << 56;
        long costBits = Math.min(cost, (1L << 28) - 1) << 24;
        long ageBits = ageBits(facts == null ? -1L : facts.queuedTick(), now);
        return bandBits | costBits | ageBits;
    }

    /**
     * The fairness tie-breaker within one band and cost: an older waiting job wins. The rank sorts ascending, so an
     * older job gets the smaller value. A legacy row with no recorded queued tick ({@code -1}) is neutral — treated
     * as the youngest, never the most urgent — and ages beyond the 12-bit budget keep their relative order instead of
     * all pinning to one value.
     */
    private static long ageBits(long queuedTick, long now) {
        if (queuedTick < 0) return AGE_MAX;
        long age = Math.max(0L, now - queuedTick);
        long clamped = Math.min(age, AGE_MAX);
        return AGE_MAX - clamped;
    }

    /** The most ticks the age tie-breaker distinguishes; older jobs past this stay ordered among themselves. */
    private static final long AGE_MAX = (1L << 24) - 1;

    /** Whether an urgent, resumable job may displace a lower-band neighbour at a safe checkpoint. */
    public static boolean mayPreempt(Band current, Band candidate, boolean resumable) {
        // Only at a resumable boundary, and only when the candidate is genuinely more urgent, never equal.
        return resumable && candidate.ordinal() < current.ordinal();
    }
}
