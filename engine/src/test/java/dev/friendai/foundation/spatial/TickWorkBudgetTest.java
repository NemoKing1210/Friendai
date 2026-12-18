package dev.friendai.foundation.spatial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TickWorkBudgetTest {
    @Test
    void aLonePlanningPathReceivesTheWholeTick() {
        TickWorkBudget budget = new TickWorkBudget();

        assertEquals(60_000, budget.open(10, 60_000));
    }

    @Test
    void aSecondPlanningPathInTheSameTickSeesOnlyWhatIsLeft() {
        TickWorkBudget budget = new TickWorkBudget();
        budget.open(10, 60_000);
        budget.spent(40_000);

        assertEquals(20_000, budget.open(10, 60_000), "the second planner sees the remainder, not another share");
    }

    @Test
    void aSpentTickStillHandsTheNextPlannerAMinimum() {
        TickWorkBudget budget = new TickWorkBudget();
        budget.open(10, 5_000);
        budget.spent(9_000);

        assertEquals(TickWorkBudget.MINIMUM_UNITS, budget.open(10, 5_000));
    }

    @Test
    void theNextTickStartsAFreshAllowance() {
        TickWorkBudget budget = new TickWorkBudget();
        budget.open(10, 60_000);
        budget.spent(60_000);
        assertEquals(TickWorkBudget.MINIMUM_UNITS, budget.open(10, 60_000));

        assertEquals(60_000, budget.open(11, 60_000), "a new tick starts over");
    }

    @Test
    void reportingNothingSpentKeepsTheAllowance() {
        TickWorkBudget budget = new TickWorkBudget();
        budget.open(10, 60_000);
        budget.spent(0);
        budget.spent(-5);

        assertEquals(60_000, budget.remaining());
    }

    @Test
    void snapshotReportsGrantsSpendAndSaturation() {
        TickWorkBudget budget = new TickWorkBudget();
        int first = budget.open(10, 5_000);
        budget.spent(9_000);
        int second = budget.open(10, 5_000);
        TickWorkBudget.Snapshot snapshot = budget.snapshot();
        assertEquals(TickWorkBudget.MINIMUM_UNITS, second);
        assertEquals(2, snapshot.callers());
        assertEquals(first + second, snapshot.grantedUnits());
        assertEquals(9_000, snapshot.spentUnits());
        assertTrue(snapshot.exhaustedGrants() >= 1);
        assertTrue(snapshot.overrunUnits() > 0);
        budget.reset();
        assertEquals(0, budget.snapshot().callers());
        assertEquals(0, budget.snapshot().spentUnits());
    }

    @Test
    void resetForgetsTheTickEvenItsOwnId() {
        TickWorkBudget budget = new TickWorkBudget();
        budget.open(10, 60_000);
        budget.spent(60_000);

        budget.reset();

        assertEquals(60_000, budget.open(10, 60_000));
        assertTrue(budget.remaining() > 0);
    }

    @Test
    void attributesRepeatedDeferralsToTheRepeatedCaller() {
        TickWorkBudget budget = new TickWorkBudget();
        budget.open(10, 5_000, "first");
        budget.spent(9_000);
        budget.open(10, 5_000, "second");
        budget.open(10, 5_000, "second");
        var snapshot = budget.snapshot();
        assertEquals("second", snapshot.mostDeferredActor());
        assertEquals(2, snapshot.mostDeferredCount());
        budget.reset();
        assertEquals("", budget.snapshot().mostDeferredActor());
    }
}
