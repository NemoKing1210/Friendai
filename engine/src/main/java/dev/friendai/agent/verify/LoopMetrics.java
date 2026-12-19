package dev.friendai.agent.verify;

import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.log.ExecutionTiming;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What the agent loop decided in one window, as plain int counters: nothing player-facing, only a way for an
 * operator's debug log to answer whether goal claims are being checked, whether work is being repeated, and how long
 * an owner's stop takes to clear. Pure, so it needs no Minecraft and costs an int per event. One instance belongs to
 * one companion's execution coordinator and is reset when its window is written out.
 *
 * <p>A done goal ends in one of three ways and each is counted: the world confirmed the criteria
 * ({@link #goalVerified()}), the goal had nothing the world could check ({@link #goalUnverified()}), or the model's
 * completion claim was refused because a criterion did not hold ({@link #completionRefused()}). The other counters
 * are refusals and interruptions, not outcomes.
 */
public final class LoopMetrics {
    private int verifiedGoals;
    private int unverifiedGoals;
    private int completionsRefused;
    private int duplicateRefusals;
    private int interrupts;
    private int interruptsCleared;
    private int maxInterruptTicks;
    private int totalInterruptTicks;
    private int repeatedRemedies;
    private int clarifications;
    private int preparedPlanHits;
    private int preparedPlanMissed;
    private int preparedPlanStale;
    private int preparedPlanRefused;
    private int tasksSucceeded;
    private int tasksFailed;
    private int tasksTimedOut;
    private int tasksCancelled;
    private long taskWallMs;
    private long activeTicks;
    private long heldTicks;
    private long waitMs;
    private int waitIntervals;
    private long windowStartedMillis;
    private long windowId;

    public LoopMetrics() {
        this(System.currentTimeMillis());
    }

    /** Test seam: the window's wall origin is supplied instead of read from the system clock. */
    public LoopMetrics(long windowStartedMillis) {
        this.windowStartedMillis = windowStartedMillis;
    }

    /** A done goal whose checkable criteria the world confirmed. */
    public void goalVerified() {
        verifiedGoals++;
    }

    /** A done goal the world could not check at all, so the model's word ended it. */
    public void goalUnverified() {
        unverifiedGoals++;
    }

    /** A done claim the world contradicted: the goal stays active and the model is told what is missing. */
    public void completionRefused() {
        completionsRefused++;
    }

    /** Autonomous work was refused because the queue already held an equivalent step. */
    public void duplicateWorkRefused() {
        duplicateRefusals++;
    }

    /** An interrupt was issued: an owner stop that had work to cancel. Its ticks follow once the queue is idle. */
    public void interruptIssued() {
        interrupts++;
    }

    /** The queue was idle again after an issued interrupt: how long that took, in game ticks. */
    public void interruptCleared(int ticks) {
        int waited = Math.max(0, ticks);
        interruptsCleared++;
        totalInterruptTicks += waited;
        if (waited > maxInterruptTicks) {
            maxInterruptTicks = waited;
        }
    }

    /**
     * A remedy the companion already tried was offered again.
     *
     * <p>TODO(37.12): no single site owns this report yet. {@code RecoveryAdvisor} drops already-tried remedies
     * silently, so wiring this would need that filter to report what it dropped; until then the counter stays zero.
     */
    public void remedyRepeated() {
        repeatedRemedies++;
    }

    /**
     * The companion asked the owner a clarifying question.
     *
     * <p>TODO(37.12): nothing in the loop asks one yet, so no site owns this counter; it stays zero until one does.
     */
    public void clarificationAsked() {
        clarifications++;
    }

    /** One task activation reached a terminal state, with its measured runner wall time and tick counters. */
    public void taskFinished(TaskDisposition disposition, ExecutionTiming.Snapshot timing) {
        if (disposition == null) return;
        switch (disposition) {
            case SUCCESS -> tasksSucceeded++;
            case FAILED -> tasksFailed++;
            case TIMED_OUT -> tasksTimedOut++;
            case CANCELLED -> tasksCancelled++;
        }
        if (timing != null) {
            taskWallMs += Math.max(0L, timing.wallMs());
            activeTicks += Math.max(0L, timing.activeTicks());
            heldTicks += Math.max(0L, timing.heldTicks());
        }
    }

    /** One measured waiting interval ended; the reason is diagnostic only and never leaves this window. */
    public void waitCompleted(long elapsedMs) {
        waitMs += Math.max(0L, elapsedMs);
        waitIntervals++;
    }

    /** A prepared lookahead proposal was admitted at its plan boundary. */
    public void preparedPlanHit() {
        preparedPlanHits++;
    }

    /** A plan boundary passed without a ready proposal and fell back to the existing path. */
    public void preparedPlanMissed() {
        preparedPlanMissed++;
    }

    /** A prepared proposal or in-flight lookahead answer was discarded because its inputs changed. */
    public void preparedPlanStale() {
        preparedPlanStale++;
    }

    /** A prepared proposal was refused by the queue or admission policy at its boundary. */
    public void preparedPlanRefused() {
        preparedPlanRefused++;
    }

    /** Durable structured facts for this companion node's window, with unknowns explicitly separated. */
    public Map<String, String> facts(long nowMillis) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("window", Long.toString(windowId));
        facts.put("elapsedMs", Long.toString(Math.max(0L, nowMillis - windowStartedMillis)));
        facts.put("tasks.success", Integer.toString(tasksSucceeded));
        facts.put("tasks.failed", Integer.toString(tasksFailed));
        facts.put("tasks.timedOut", Integer.toString(tasksTimedOut));
        facts.put("tasks.cancelled", Integer.toString(tasksCancelled));
        facts.put("taskWallMs", Long.toString(taskWallMs));
        facts.put("activeTicks", Long.toString(activeTicks));
        facts.put("heldTicks", Long.toString(heldTicks));
        facts.put("waitMs", Long.toString(waitMs));
        facts.put("waitIntervals", Integer.toString(waitIntervals));
        facts.put("goals.verified", Integer.toString(verifiedGoals));
        facts.put("goals.unverified", Integer.toString(unverifiedGoals));
        facts.put("completions.refused", Integer.toString(completionsRefused));
        facts.put("duplicates.refused", Integer.toString(duplicateRefusals));
        facts.put("interrupts", Integer.toString(interrupts));
        facts.put("interrupts.cleared", Integer.toString(interruptsCleared));
        facts.put("interrupt.maxTicks", Integer.toString(maxInterruptTicks));
        facts.put("interrupt.avgTicks", Integer.toString(averageInterruptTicks()));
        facts.put("remedies.repeated", Integer.toString(repeatedRemedies));
        facts.put("clarifications", Integer.toString(clarifications));
        facts.put("preparedPlan.hit", Integer.toString(preparedPlanHits));
        facts.put("preparedPlan.missed", Integer.toString(preparedPlanMissed));
        facts.put("preparedPlan.stale", Integer.toString(preparedPlanStale));
        facts.put("preparedPlan.refused", Integer.toString(preparedPlanRefused));
        long elapsed = Math.max(0L, nowMillis - windowStartedMillis);
        facts.put("unexplainedIdleMs", Long.toString(Math.max(0L, elapsed - taskWallMs - waitMs)));
        facts.put("evidence", "measured");
        return facts;
    }

    /** Integer average wait per cleared interrupt, or zero when none has cleared: never a float, never a guess. */
    private int averageInterruptTicks() {
        return interruptsCleared == 0 ? 0 : totalInterruptTicks / interruptsCleared;
    }

    /** One stable line for the debug log: every counter named, no ratio and no invented number. */
    public String summary() {
        return "loop: " + verifiedGoals + " verified, " + unverifiedGoals + " unverified goals; "
                + completionsRefused + " completions refused; " + duplicateRefusals + " duplicate refusals; "
                + interrupts + " interrupts (max " + maxInterruptTicks + " ticks, avg " + averageInterruptTicks()
                + "); " + repeatedRemedies + " repeated remedies; " + clarifications + " clarifications";
    }

    /** Starts a fresh window: every counter returns to zero and the window identity advances. */
    public void reset() {
        verifiedGoals = 0;
        unverifiedGoals = 0;
        completionsRefused = 0;
        duplicateRefusals = 0;
        interrupts = 0;
        interruptsCleared = 0;
        maxInterruptTicks = 0;
        totalInterruptTicks = 0;
        repeatedRemedies = 0;
        clarifications = 0;
        preparedPlanHits = 0;
        preparedPlanMissed = 0;
        preparedPlanStale = 0;
        preparedPlanRefused = 0;
        tasksSucceeded = 0;
        tasksFailed = 0;
        tasksTimedOut = 0;
        tasksCancelled = 0;
        taskWallMs = 0;
        activeTicks = 0;
        heldTicks = 0;
        waitMs = 0;
        waitIntervals = 0;
        windowId++;
        windowStartedMillis = System.currentTimeMillis();
    }
}
