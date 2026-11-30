package dev.friendai.features.acquisition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class WorkAllowanceTest {
    private static ObtainPlan planOfWork(int evaluations, int copies, boolean limited) {
        return new ObtainPlan(
                java.util.List.of(),
                java.util.Map.of(),
                0,
                false,
                new ObtainPlan.Work(evaluations, copies),
                limited,
                0);
    }

    @Test
    void anAllowanceHandsEachPassItsShareAndShrinksByWhatWasSpent() {
        WorkAllowance allowance = WorkAllowance.of(8_000, 16_000);

        assertEquals(8_000, allowance.claim().evaluations(), "the first pass may use the whole allowance");
        allowance.spend(planOfWork(2_000, 4_000, false));

        assertEquals(6_000, allowance.claim().evaluations(), "the next pass sees only what is left");
        assertEquals(2_000, allowance.spentEvaluations());
        assertEquals(4_000, allowance.spentCopies());
    }

    @Test
    void aCachedQuestionCostsNothing() {
        WorkAllowance allowance = WorkAllowance.of(8_000, 16_000);

        allowance.spend(planOfWork(0, 0, false));

        assertEquals(0, allowance.spentEvaluations());
        assertEquals(8_000, allowance.claim().evaluations());
    }

    @Test
    void aSpentAllowanceStillHandsTheMinimumToARepeatedQuestion() {
        WorkAllowance allowance = WorkAllowance.of(1_000, 2_000);
        allowance.spend(planOfWork(5_000, 9_000, false));

        assertEquals(WorkAllowance.MINIMUM_EVALUATIONS, allowance.claim().evaluations());
        assertTrue(allowance.claim().copies() >= WorkAllowance.MINIMUM_EVALUATIONS);
    }

    @Test
    void onePassNeverReceivesMoreThanThePlannerDefault() {
        WorkAllowance allowance = WorkAllowance.standard();

        assertEquals(WorkAllowance.DEFAULT_EVALUATIONS, allowance.claim().evaluations());
        assertEquals(WorkAllowance.DEFAULT_COPIES, allowance.claim().copies());
    }

    @Test
    void aSharingAllowanceReportsItsSpendToTheLedger() {
        dev.friendai.foundation.spatial.TickWorkBudget ledger = new dev.friendai.foundation.spatial.TickWorkBudget();
        ledger.open(3, 60_000);
        WorkAllowance allowance = WorkAllowance.sharing(10_000, 20_000, ledger::spent);

        allowance.spend(planOfWork(4_000, 8_000, false));

        assertEquals(56_000, ledger.remaining(), "the next planner in this tick sees the smaller remainder");
        assertEquals(4_000, allowance.spentEvaluations());
    }

    @Test
    void theDefaultBoundsMatchThePlanner() {
        assertEquals(ObtainPlanner.MAX_PROVIDER_EVALUATIONS, WorkAllowance.DEFAULT_EVALUATIONS);
        assertEquals(ObtainPlanner.MAX_SIMULATION_COPIES, WorkAllowance.DEFAULT_COPIES);
    }
}
