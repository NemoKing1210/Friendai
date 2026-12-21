package dev.friendai.execution.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.List;
import org.junit.jupiter.api.Test;

class QueuePolicyTest {
    private static final GuardFacts FACTS =
            new FakeGuardFacts(java.util.Map.of(), 10, 1, 0, java.util.Map.of(), "minecraft:overworld");

    private static QueuedStep step(String tool) {
        return new QueuedStep(tool, new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of());
    }

    @Test
    void nextUsesPriorityThenOrder() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        q.addPlan("low", List.of(step("a")), new PlanOptions(0, FailurePolicy.ASK, 0));
        long high = q.addPlan("high", List.of(step("b")), new PlanOptions(5, FailurePolicy.ASK, 0))
                .jobIds()
                .getFirst();
        assertEquals(high, QueuePolicy.next(q, FACTS).orElseThrow().id());
    }

    @Test
    void askFailureNeedsDecisionAndBlocksOnlyThatPlan() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        long failed =
                q.addPlan("a", List.of(step("a")), PlanOptions.DEFAULT).jobIds().getFirst();
        long ready =
                q.addPlan("b", List.of(step("b")), PlanOptions.DEFAULT).jobIds().getFirst();
        q.markRunning(failed);
        q.fail(failed, "nope");
        assertEquals(PlanStatus.NEEDS_DECISION, q.planStatus(1));
        assertEquals(ready, QueuePolicy.next(q, FACTS).orElseThrow().id());
        assertTrue(QueuePolicy.notReadyReason(q, q.job(failed).orElseThrow(), FACTS)
                .contains("decision"));
    }

    @Test
    void aJobWhoseSavedProgressCannotBeReadWaitsForTheOwnerInsteadOfRepeating() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        long job =
                q.addPlan("a", List.of(step("a")), PlanOptions.DEFAULT).jobIds().getFirst();
        long next =
                q.addPlan("b", List.of(step("b")), PlanOptions.DEFAULT).jobIds().getFirst();
        q.markRunning(job);
        q.markNeedsDecision(job, Job.UNREADABLE_PROGRESS_RESULT);

        Job stopped = q.job(job).orElseThrow();
        assertEquals(JobState.CANCELLED, stopped.state());
        assertEquals(Job.UNREADABLE_PROGRESS_RESULT, stopped.result());
        assertTrue(Job.needsDecision(stopped), "the blocker must stay visible to the owner");
        assertEquals(PlanStatus.NEEDS_DECISION, q.planStatus(1));
        // The other plan is untouched: an unreadable checkpoint may not stop unrelated work.
        assertEquals(next, QueuePolicy.next(q, FACTS).orElseThrow().id());
        assertTrue(QueueText.show(q, FACTS, null, 10, false).contains(Job.UNREADABLE_PROGRESS_RESULT));
    }

    @Test
    void aPlainCancellationIsNotAQuestionForTheOwner() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        long job =
                q.addPlan("a", List.of(step("a")), PlanOptions.DEFAULT).jobIds().getFirst();
        q.markRunning(job);
        q.cancel(job, "owner asked");
        assertFalse(Job.needsDecision(q.job(job).orElseThrow()));
        assertEquals(PlanStatus.FAILED, q.planStatus(1));
    }

    @Test
    void aDueDeadlineBreaksATieWithinOnePriority() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        long first = q.addPlan("first", List.of(step("a")), new PlanOptions(0, FailurePolicy.ASK, 0))
                .jobIds()
                .getFirst();
        long second = q.addPlan("second", List.of(step("b")), new PlanOptions(0, FailurePolicy.ASK, 0))
                .jobIds()
                .getFirst();
        // Same priority: without a deadline the older job ranks first; with a near deadline on the newer one it wins.
        assertEquals(first, QueuePolicy.next(q, FACTS).orElseThrow().id());
        long now = q.clock();
        long chosen = QueuePolicy.next(q, FACTS, job -> job.id() == second ? now + 5 : 0L, now)
                .orElseThrow()
                .id();
        assertEquals(second, chosen, "the due goal breaks the same-priority tie");
    }

    @Test
    void urgencyNeverDisplacesAHigherPriority() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        long high = q.addPlan("high", List.of(step("a")), new PlanOptions(5, FailurePolicy.ASK, 0))
                .jobIds()
                .getFirst();
        long low = q.addPlan("low", List.of(step("b")), new PlanOptions(0, FailurePolicy.ASK, 0))
                .jobIds()
                .getFirst();
        long now = q.clock();
        // The low job is overdue, but the higher priority still wins.
        long chosen = QueuePolicy.next(q, FACTS, job -> job.id() == low ? now - 100 : 0L, now)
                .orElseThrow()
                .id();
        assertEquals(high, chosen, "an explicit higher priority is never displaced by a deadline");
    }

    @Test
    void theProductionSelectorUsesThePlanDeadline() {
        // The two-argument next() is what the server's dispatch path calls; a plan with a short time limit must win a
        // same-priority tie against an older plan with no deadline.
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        for (int i = 0; i < 100; i++) q.advanceClock();
        q.addPlan("older", List.of(step("a")), new PlanOptions(0, FailurePolicy.ASK, 0));
        q.addPlan("due", List.of(step("b")), new PlanOptions(0, FailurePolicy.ASK, 50));
        // The deadline plan was created second but is due soon: the production selector must choose it.
        var job = q.jobs().stream().filter(j -> j.planId() == 2).findFirst().orElseThrow();
        assertEquals(job.id(), QueuePolicy.next(q, FACTS).orElseThrow().id());
    }
}
