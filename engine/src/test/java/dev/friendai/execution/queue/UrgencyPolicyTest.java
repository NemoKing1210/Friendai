package dev.friendai.execution.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** A nearer deadline outranks an optional job of equal priority, but never a higher priority or a blocked job. */
class UrgencyPolicyTest {
    private static UrgencyPolicy.Facts facts(long deadline, long queued, long cost) {
        return new UrgencyPolicy.Facts(deadline, queued, cost, true);
    }

    @Test
    void aDueGoalIsMoreUrgentThanAnOptionalOne() {
        long now = 1_000;
        long urgent = UrgencyPolicy.rank(facts(now + 100, 0, 10), false, now);
        long optional = UrgencyPolicy.rank(facts(0, 0, 10), false, now);

        assertTrue(urgent < optional, "the due goal ranks ahead: urgent=" + urgent + " optional=" + optional);
    }

    @Test
    void anOverdueGoalOutranksAMerelyUrgentOne() {
        long now = 1_000;
        long overdue = UrgencyPolicy.rank(facts(now - 5, 0, 10), false, now);
        long urgent = UrgencyPolicy.rank(facts(now + 1, 0, 10), false, now);

        assertTrue(overdue < urgent, "overdue is the most urgent band");
        assertEquals(UrgencyPolicy.Band.OVERDUE, UrgencyPolicy.band(facts(now - 5, 0, 10), now));
    }

    @Test
    void aBlockedJobNeverJumpsAheadHoweverNearItsDeadline() {
        long now = 1_000;
        long blocked = UrgencyPolicy.rank(facts(now - 100, 0, 10), true, now);
        long optional = UrgencyPolicy.rank(facts(0, 0, 10), false, now);

        assertTrue(blocked > optional, "blocked work cannot progress and does not displace work that can");
    }

    @Test
    void aCheaperUrgentJobRanksBeforeACostlierOne() {
        long now = 1_000;
        long cheap = UrgencyPolicy.rank(facts(now + 100, 0, 5), false, now);
        long costly = UrgencyPolicy.rank(facts(now + 100, 0, 500), false, now);

        assertTrue(cheap < costly, "the shorter remaining cost finishes first");
    }

    @Test
    void preemptionOnlyAtAResumableBoundaryAndOnlyForARealIncrease() {
        assertTrue(
                UrgencyPolicy.mayPreempt(UrgencyPolicy.Band.OPTIONAL, UrgencyPolicy.Band.URGENT, true),
                "a resumable optional job yields to an urgent one");
        assertFalse(
                UrgencyPolicy.mayPreempt(UrgencyPolicy.Band.OPTIONAL, UrgencyPolicy.Band.URGENT, false),
                "an irreversible step is never interrupted");
        assertFalse(
                UrgencyPolicy.mayPreempt(UrgencyPolicy.Band.URGENT, UrgencyPolicy.Band.URGENT, true),
                "equal urgency does not preempt");
    }

    @Test
    void aLegacyRowWithNoQueuedTickIsNotTreatedAsMostUrgent() {
        long now = 10_000;
        // -1 is the legacy "unknown queue tick" marker; it must be neutral, not outrank a real older job.
        long legacy = UrgencyPolicy.rank(new UrgencyPolicy.Facts(0, -1, -1, true), false, now);
        long older = UrgencyPolicy.rank(new UrgencyPolicy.Facts(0, now - 100, -1, true), false, now);
        assertTrue(older < legacy, "a genuinely older job ranks ahead of an unknown-tick row");
    }

    @Test
    void agesBeyondTheBitBudgetStillOrderOlderFirst() {
        long now = 100_000;
        long veryOld = UrgencyPolicy.rank(new UrgencyPolicy.Facts(0, 0, -1, true), false, now);
        long lessOld = UrgencyPolicy.rank(new UrgencyPolicy.Facts(0, now - 5_000, -1, true), false, now);
        assertTrue(veryOld < lessOld, "both past 4095 ticks, the older still ranks first");
    }

    @Test
    void anOlderJobWinsATieOnBandAndCost() {
        long now = 10_000;
        long older = UrgencyPolicy.rank(new UrgencyPolicy.Facts(0, 1_000, -1, true), false, now);
        long younger = UrgencyPolicy.rank(new UrgencyPolicy.Facts(0, 9_000, -1, true), false, now);
        assertTrue(older < younger, "the older queued job is the fairness winner within a tie");
    }
}
