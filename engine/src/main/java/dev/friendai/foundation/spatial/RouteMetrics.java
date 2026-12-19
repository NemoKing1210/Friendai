package dev.friendai.foundation.spatial;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Bounded, typed per-goal route telemetry: searches, replans, budget-suspended ticks, trimmed reuse, distance actually
 * walked and the first productive movement. A newly found route is only a search outcome; travel is measured from the
 * body's horizontal positions while a route is being walked, so a repeated found-but-stationary route is visible as
 * attempts and replans with zero movement and no first-progress tick.
 */
public final class RouteMetrics {
    private int attempts;
    private int replans;
    private int suspended;
    private int trimmed;
    private double travelled;
    private double lastX = Double.NaN;
    private double lastZ = Double.NaN;
    private boolean walking;
    private long startedTick = -1L;
    private long firstProgressTick = -1L;
    private String lastOutcome = "";

    /** Starts a fresh measurement for a new goal at the body's current horizontal position. */
    public void reset(double x, double z, long tick) {
        attempts = 0;
        replans = 0;
        suspended = 0;
        trimmed = 0;
        travelled = 0.0;
        lastX = x;
        lastZ = z;
        walking = false;
        startedTick = tick;
        firstProgressTick = -1L;
        lastOutcome = "";
    }

    /** Records one completed search attempt and its typed outcome. */
    public void attempt(SearchResult.Status status, boolean partial, int nodes, boolean probed) {
        attempts++;
        lastOutcome = status == null ? "unknown" : status.name().toLowerCase(Locale.ROOT);
        if (partial) lastOutcome = "partial";
        if (probed) lastOutcome = lastOutcome + "_probe";
    }

    /** Records one failed route step or partial route that triggers a fresh search. */
    public void replan() {
        replans++;
    }

    /** Records a search tick that only received the minimum slice because the shared budget was exhausted. */
    public void suspended() {
        suspended++;
    }

    /** Records a route whose already-passed leading steps were dropped and reused instead of walking them again. */
    public void trimmed() {
        trimmed++;
    }

    /** Observes one tick's horizontal position while a route is active and measures productive movement. */
    public void observe(double x, double z, boolean routeActive, long tick) {
        if (startedTick < 0L && routeActive) startedTick = tick;
        if (walking && routeActive && !Double.isNaN(lastX)) {
            double step = Math.hypot(x - lastX, z - lastZ);
            if (step < 32.0 && Double.isFinite(step)) {
                travelled += step;
                if (firstProgressTick < 0L && travelled >= 0.25) firstProgressTick = tick;
            }
        }
        lastX = x;
        lastZ = z;
        walking = routeActive;
    }

    public int attempts() {
        return attempts;
    }

    public int replans() {
        return replans;
    }

    public int suspendedCount() {
        return suspended;
    }

    public int trimmedCount() {
        return trimmed;
    }

    public double travelled() {
        return travelled;
    }

    public String lastOutcome() {
        return lastOutcome;
    }

    /**
     * True when the last finished search was a clean first-attempt FOUND: no replan, not partial and not a material
     * probe. Those routine successes stay in the detailed debug line and need no INFO decision record.
     */
    public boolean cleanFound() {
        return attempts == 1 && replans == 0 && "found".equals(lastOutcome);
    }

    /** Ticks from the goal being set until the body first made measurable horizontal progress, or -1. */
    public long firstProgressTicks(long nowTick) {
        if (startedTick < 0L || firstProgressTick < 0L) return -1L;
        return Math.max(0L, firstProgressTick - startedTick);
    }

    /** Elapsed ticks since the goal started, or -1 when no start tick was supplied. */
    public long elapsedTicks(long nowTick) {
        return startedTick < 0L ? -1L : Math.max(0L, nowTick - startedTick);
    }

    /** Bounded facts for the structured navigation decision; unknown values stay explicit. */
    public Map<String, String> facts(String goal, double remaining, long nowTick) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("goal", goal == null ? "" : goal);
        facts.put("attempt", Integer.toString(attempts));
        facts.put("outcome", lastOutcome.isEmpty() ? "none" : lastOutcome);
        facts.put("replans", Integer.toString(replans));
        facts.put("suspended", Integer.toString(suspended));
        facts.put("trimmed", Integer.toString(trimmed));
        facts.put("moved", number(travelled));
        facts.put("remaining", number(remaining));
        long first = firstProgressTicks(nowTick);
        facts.put("firstProgressTicks", Long.toString(first));
        facts.put("elapsedTicks", Long.toString(elapsedTicks(nowTick)));
        return facts;
    }

    /** Compact text shared by the movement debug overlay and task decisions. */
    public String summary(double remaining) {
        return "attempts=" + attempts
                + " replans=" + replans
                + " suspended=" + suspended
                + " outcome=" + (lastOutcome.isEmpty() ? "none" : lastOutcome)
                + " moved=" + number(travelled)
                + " left=" + number(remaining);
    }

    private static String number(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
