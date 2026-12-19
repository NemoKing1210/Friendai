package dev.friendai.agent.verify;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class LoopMetricsTest {
    private static final String EMPTY = "loop: 0 verified, 0 unverified goals; 0 completions refused; "
            + "0 duplicate refusals; 0 interrupts (max 0 ticks, avg 0); 0 repeated remedies; 0 clarifications";

    @Test
    void aFreshWindowNamesEveryCounterAtZero() {
        assertEquals(EMPTY, new LoopMetrics().summary());
    }

    @Test
    void everyCounterAppearsOnceAndInOrder() {
        LoopMetrics metrics = new LoopMetrics();
        metrics.goalVerified();
        metrics.goalUnverified();
        metrics.completionRefused();
        metrics.duplicateWorkRefused();
        metrics.remedyRepeated();
        metrics.clarificationAsked();

        assertEquals(
                "loop: 1 verified, 1 unverified goals; 1 completions refused; 1 duplicate refusals; "
                        + "0 interrupts (max 0 ticks, avg 0); 1 repeated remedies; 1 clarifications",
                metrics.summary());
    }

    @Test
    void interruptsTrackCountWithLongestAndTruncatedAverage() {
        LoopMetrics metrics = new LoopMetrics();
        metrics.interruptIssued();
        metrics.interruptCleared(40);
        metrics.interruptIssued();
        metrics.interruptCleared(81);
        metrics.interruptIssued();
        metrics.interruptCleared(60);

        // (40 + 81 + 60) / 3 = 60 and one third, truncated to 60.
        assertEquals(
                "loop: 0 verified, 0 unverified goals; 0 completions refused; 0 duplicate refusals; "
                        + "3 interrupts (max 81 ticks, avg 60); 0 repeated remedies; 0 clarifications",
                metrics.summary());
    }

    @Test
    void issuedInterruptsWithoutAClearKeepZeroMaxAndAverage() {
        LoopMetrics metrics = new LoopMetrics();
        metrics.interruptIssued();
        metrics.interruptIssued();

        assertEquals(
                "loop: 0 verified, 0 unverified goals; 0 completions refused; 0 duplicate refusals; "
                        + "2 interrupts (max 0 ticks, avg 0); 0 repeated remedies; 0 clarifications",
                metrics.summary());
    }

    @Test
    void negativeWaitCountsAsZeroRatherThanLoweringTheAverage() {
        LoopMetrics metrics = new LoopMetrics();
        metrics.interruptIssued();
        metrics.interruptCleared(-5);
        metrics.interruptIssued();
        metrics.interruptCleared(10);

        assertEquals(
                "loop: 0 verified, 0 unverified goals; 0 completions refused; 0 duplicate refusals; "
                        + "2 interrupts (max 10 ticks, avg 5); 0 repeated remedies; 0 clarifications",
                metrics.summary());
    }

    @Test
    void resetReturnsEveryCounterToZero() {
        LoopMetrics metrics = new LoopMetrics();
        metrics.goalVerified();
        metrics.goalUnverified();
        metrics.completionRefused();
        metrics.duplicateWorkRefused();
        metrics.interruptIssued();
        metrics.interruptCleared(120);
        metrics.remedyRepeated();
        metrics.clarificationAsked();

        metrics.reset();

        assertEquals(EMPTY, metrics.summary());
    }

    @Test
    void structuredFactsReconcileTaskWaitAndGoalCountersAcrossWindows() {
        LoopMetrics metrics = new LoopMetrics(1_000L);
        metrics.taskFinished(
                dev.friendai.execution.TaskDisposition.SUCCESS,
                new dev.friendai.execution.log.ExecutionTiming.Snapshot(100L, 5L, 2L, 50_000L));
        metrics.taskFinished(
                dev.friendai.execution.TaskDisposition.FAILED,
                new dev.friendai.execution.log.ExecutionTiming.Snapshot(200L, 8L, 0L, 90_000L));
        metrics.waitCompleted(300L);
        metrics.goalVerified();

        var facts = metrics.facts(2_000L);
        assertEquals("0", facts.get("window"));
        assertEquals("1000", facts.get("elapsedMs"));
        assertEquals("1", facts.get("tasks.success"));
        assertEquals("1", facts.get("tasks.failed"));
        assertEquals("300", facts.get("taskWallMs"));
        assertEquals("13", facts.get("activeTicks"));
        assertEquals("2", facts.get("heldTicks"));
        assertEquals("300", facts.get("waitMs"));
        assertEquals("1", facts.get("waitIntervals"));
        assertEquals("400", facts.get("unexplainedIdleMs"));
        assertEquals("1", facts.get("goals.verified"));

        metrics.reset();
        var next = metrics.facts(3_000L);
        assertEquals("1", next.get("window"));
        assertEquals("0", next.get("tasks.success"));
        assertEquals("0", next.get("waitMs"));
    }

    @Test
    void preparedPlanCountersAppearInTheWindowAndReset() {
        LoopMetrics metrics = new LoopMetrics(1_000L);
        metrics.preparedPlanHit();
        metrics.preparedPlanMissed();
        metrics.preparedPlanMissed();
        metrics.preparedPlanStale();
        metrics.preparedPlanRefused();

        var facts = metrics.facts(2_000L);
        assertEquals("1", facts.get("preparedPlan.hit"));
        assertEquals("2", facts.get("preparedPlan.missed"));
        assertEquals("1", facts.get("preparedPlan.stale"));
        assertEquals("1", facts.get("preparedPlan.refused"));

        metrics.reset();
        var next = metrics.facts(3_000L);
        assertEquals("0", next.get("preparedPlan.hit"));
        assertEquals("0", next.get("preparedPlan.missed"));
        assertEquals("0", next.get("preparedPlan.stale"));
        assertEquals("0", next.get("preparedPlan.refused"));
    }
}
