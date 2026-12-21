package dev.friendai.agent.coordination;

/**
 * The giving companion's progress toward the meeting point. A handoff walk is bounded by lack of progress, not by a
 * fixed total: a long approach that keeps closing the distance must finish, while a body that has stopped making
 * headway is released after the same interval instead of waiting out an absolute cap.
 */
public final class HandoffPace {
    /** How many ticks without closing the distance before the walk is declared stuck. */
    public static final int MAX_TICKS_WITHOUT_PROGRESS = 400;
    /** How much closer, in blocks, counts as real progress rather than path noise. */
    private static final double PROGRESS_EPSILON = 0.05;

    private double best = Double.POSITIVE_INFINITY;
    private int lastProgressTick;
    private boolean seen;

    /** Records the current distance to the receiver and answers whether it is closer than before. */
    public boolean observed(double distance, int tick) {
        if (!seen || distance < best - PROGRESS_EPSILON) {
            seen = true;
            best = distance;
            lastProgressTick = tick;
            return true;
        }
        return false;
    }

    /** The tick of the last real progress toward the receiver. */
    public int lastProgressTick() {
        return lastProgressTick;
    }

    /** True once the interval without progress has run out. */
    public boolean stalled(int tick) {
        return seen && tick - lastProgressTick > MAX_TICKS_WITHOUT_PROGRESS;
    }
}
