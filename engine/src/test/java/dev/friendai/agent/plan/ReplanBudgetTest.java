package dev.friendai.agent.plan;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ReplanBudgetTest {
    @Test
    void allowsTheConfiguredNumberOfAttempts() {
        ReplanBudget budget = new ReplanBudget();
        assertFalse(budget.exhausted(7, 2), "a fresh plan may be replanned");
        budget.attempt(7);
        assertFalse(budget.exhausted(7, 2));
        budget.attempt(7);
        assertTrue(budget.exhausted(7, 2), "the second attempt spends the budget");
    }

    @Test
    void settlingThePlanClearsItsBudget() {
        ReplanBudget budget = new ReplanBudget();
        budget.attempt(7);
        budget.attempt(7);
        budget.settled(7);
        assertFalse(budget.exhausted(7, 2));
    }

    @Test
    void eachPlanHasItsOwnBudget() {
        ReplanBudget budget = new ReplanBudget();
        budget.attempt(7);
        budget.attempt(7);
        assertTrue(budget.exhausted(7, 2));
        assertFalse(budget.exhausted(8, 2));
    }

    @Test
    void trackedPlansStayBounded() {
        ReplanBudget budget = new ReplanBudget();
        for (long plan = 0; plan < 200; plan++) {
            budget.attempt(plan);
        }
        assertTrue(budget.tracked() <= ReplanBudget.MAX_TRACKED_PLANS);
    }

    @Test
    void evictionKeepsAnOlderExhaustedPlanExhausted() {
        ReplanBudget budget = new ReplanBudget();
        budget.attempt(1);
        for (long plan = 2; plan <= ReplanBudget.MAX_TRACKED_PLANS; plan++) budget.attempt(plan);
        budget.attempt(2);
        budget.attempt(2);
        assertTrue(budget.exhausted(2, 2));
        budget.attempt(ReplanBudget.MAX_TRACKED_PLANS + 1L);

        assertTrue(budget.exhausted(2, 2), "evicting a new id must not erase the exhausted plan's count");
        assertTrue(budget.tracked() <= ReplanBudget.MAX_TRACKED_PLANS);
    }

    @Test
    void theOldestPlanIsTheOneEvictedAndAFreshPlanSpendsItsOwnBudget() {
        ReplanBudget budget = new ReplanBudget();
        budget.attempt(1);
        for (long plan = 2; plan <= ReplanBudget.MAX_TRACKED_PLANS; plan++) budget.attempt(plan);
        budget.attempt(ReplanBudget.MAX_TRACKED_PLANS + 1L);

        assertFalse(budget.exhausted(1, 1), "the oldest entry is evicted, so its count is forgotten");
        assertFalse(budget.exhausted(ReplanBudget.MAX_TRACKED_PLANS + 1L, 2));
        budget.attempt(ReplanBudget.MAX_TRACKED_PLANS + 1L);
        assertTrue(budget.exhausted(ReplanBudget.MAX_TRACKED_PLANS + 1L, 2), "a fresh plan can still spend its budget");
    }

    @Test
    void settlingAFreedPlanLetsItBeTrackedAgain() {
        ReplanBudget budget = new ReplanBudget();
        budget.attempt(7);
        budget.attempt(7);
        budget.settled(7);
        assertFalse(budget.exhausted(7, 2));
        budget.attempt(7);
        assertFalse(budget.exhausted(7, 2), "a settled plan starts fresh");
    }
}
