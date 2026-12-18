package dev.friendai.foundation.spatial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class TickSearchBudgetTest {
    /** A clock the test advances by hand, so an allowance is measured instead of slept through. */
    private static final class FakeClock {
        final AtomicLong now = new AtomicLong();

        long get() {
            return now.get();
        }

        void advance(long nanos) {
            now.addAndGet(nanos);
        }
    }

    @Test
    void aLoneSearchOnATickReceivesTheWholeSlice() {
        TickSearchBudget budget = new TickSearchBudget();
        FakeClock clock = new FakeClock();

        assertEquals(50_000_000L, budget.open(10, 50_000_000L, clock::get));
    }

    @Test
    void theSecondSearchOnTheSameTickReceivesAtMostHalfOfWhatIsLeft() {
        TickSearchBudget budget = new TickSearchBudget();
        FakeClock clock = new FakeClock();
        budget.open(10, 50_000_000L, clock::get);
        clock.advance(20_000_000L); // the first search spent 20 ms of the slice

        assertEquals(15_000_000L, budget.open(10, 50_000_000L, clock::get), "half of the remaining 30 ms");
    }

    @Test
    void aSearchThatStartsAfterTheSliceIsSpentStillGetsItsMinimum() {
        TickSearchBudget budget = new TickSearchBudget();
        FakeClock clock = new FakeClock();
        budget.open(10, 1_000_000L, clock::get);
        clock.advance(5_000_000L);

        assertEquals(TickSearchBudget.MINIMUM_NANOS, budget.open(10, 1_000_000L, clock::get));
    }

    @Test
    void theNextTickStartsAFreshSlice() {
        TickSearchBudget budget = new TickSearchBudget();
        FakeClock clock = new FakeClock();
        budget.open(10, 50_000_000L, clock::get);
        clock.advance(40_000_000L);
        assertEquals(5_000_000L, budget.open(10, 50_000_000L, clock::get), "half of the remaining 10 ms");

        assertEquals(50_000_000L, budget.open(11, 50_000_000L, clock::get), "a new tick starts over");
    }

    @Test
    void snapshotCountsMinimumAndExhaustedGrantsAndActualUse() {
        TickSearchBudget budget = new TickSearchBudget();
        FakeClock clock = new FakeClock();
        long first = budget.open(10, 1_000_000L, clock::get);
        clock.advance(5_000_000L);
        long second = budget.open(10, 1_000_000L, clock::get);
        budget.spent(300_000L);
        TickSearchBudget.Snapshot snapshot = budget.snapshot();
        assertEquals(TickSearchBudget.MINIMUM_NANOS, second);
        assertEquals(2, snapshot.callers());
        assertEquals(first + second, snapshot.grantedNanos());
        assertEquals(300_000L, snapshot.spentNanos());
        assertTrue(snapshot.exhaustedGrants() >= 1);
        assertTrue(snapshot.minimumGrants() >= 1);
        budget.reset();
        assertEquals(0L, budget.snapshot().grantedNanos());
        assertEquals(0L, budget.snapshot().spentNanos());
    }

    @Test
    void resetForgetsTheSliceEvenInsideTheSameTick() {
        TickSearchBudget budget = new TickSearchBudget();
        FakeClock clock = new FakeClock();
        budget.open(10, 10_000_000L, clock::get);
        clock.advance(9_000_000L);

        budget.reset();

        assertEquals(10_000_000L, budget.open(10, 10_000_000L, clock::get));
        assertTrue(budget.open(10, 10_000_000L, clock::get) < 10_000_000L, "the shared slice is real again");
    }

    @Test
    void attributesRepeatedDeferralsToTheRepeatedCaller() {
        TickSearchBudget budget = new TickSearchBudget();
        FakeClock clock = new FakeClock();
        budget.open(10, 1_000_000L, clock::get, "first");
        clock.advance(5_000_000L);
        budget.open(10, 1_000_000L, clock::get, "second");
        budget.open(10, 1_000_000L, clock::get, "second");
        var snapshot = budget.snapshot();
        assertEquals("second", snapshot.mostDeferredActor());
        assertEquals(2, snapshot.mostDeferredCount());
        budget.reset();
        assertEquals("", budget.snapshot().mostDeferredActor());
    }
}
