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
    private double verticalTravelled;
    private long brakingTicks;
    private double startX = Double.NaN;
    private double startZ = Double.NaN;
    private double lastX = Double.NaN;
    private double lastY = Double.NaN;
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
        verticalTravelled = 0.0;
        brakingTicks = 0L;
        startX = x;
        startZ = z;
        lastX = x;
        lastY = Double.NaN;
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
        observe(x, Double.NaN, z, routeActive, tick);
    }

    /**
     * The same observation including the body's Y coordinate, so a ladder climb records vertical progress that keeps
     * horizontal telemetry from calling it stationary.
     */
    public void observe(double x, double y, double z, boolean routeActive, long tick) {
        if (startedTick < 0L && routeActive) startedTick = tick;
        if (walking && routeActive && !Double.isNaN(lastX)) {
            double step = Math.hypot(x - lastX, z - lastZ);
            double rise = Double.isNaN(lastY) || Double.isNaN(y) ? 0.0 : Math.abs(y - lastY);
            if (step < 32.0 && Double.isFinite(step)) {
                travelled += step;
            }
            if (rise < 32.0 && Double.isFinite(rise)) {
                verticalTravelled += rise;
            }
            if (firstProgressTick < 0L && travelled + verticalTravelled >= 0.25) firstProgressTick = tick;
        }
        lastX = x;
        lastY = y;
        lastZ = z;
        walking = routeActive;
    }

    /** Opt-in sample of the final-approach braking state, kept bounded to one counter per tick. */
    public void observeBraking(boolean braking, long tick) {
        if (braking && walking) brakingTicks++;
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

    public double verticalTravelled() {
        return verticalTravelled;
    }

    /** Displacement from the goal's start; a repeated loop can travel far while this stays small. */
    public double netProgress() {
        if (Double.isNaN(startX) || Double.isNaN(lastX)) return 0.0;
        return Math.hypot(lastX - startX, lastZ - startZ);
    }

    /** Travel not explained by net displacement: repeated loops and back-and-forth movement. */
    public double wastedTravel() {
        return Math.max(0.0, travelled - netProgress());
    }

    public long brakingTicks() {
        return brakingTicks;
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
        facts.put("vertical", number(verticalTravelled));
        facts.put("netProgress", number(netProgress()));
        facts.put("wasted", number(wastedTravel()));
        facts.put("brakingTicks", Long.toString(brakingTicks));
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
                + " vertical=" + number(verticalTravelled)
                + " net=" + number(netProgress())
                + " wasted=" + number(wastedTravel())
                + " brakingTicks=" + brakingTicks
                + " left=" + number(remaining);
    }

    private static String number(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
