package dev.friendai.execution.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.google.gson.JsonObject;
import java.util.List;
import org.junit.jupiter.api.Test;

class QueueEpochTest {
    private static QueuedStep step(String tool) {
        return new QueuedStep(
                tool, new JsonObject(), null, List.of(), GuardAction.WAIT, FailurePolicy.ASK, 1, List.of());
    }

    @Test
    void theTargetPlansOwnProgressAndArchiveDoNotChangeTheEpoch() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        var plan = queue.addPlan(
                "target", List.of(step("wait"), step("wait")), new PlanOptions(0, FailurePolicy.ASK, 0, true));
        String before = QueueEpoch.of(queue, plan.planId());
        queue.markRunning(plan.jobIds().getFirst());
        queue.finish(plan.jobIds().getFirst(), "done");
        assertEquals(before, QueueEpoch.of(queue, plan.planId()));
        queue.archivePlan(plan.planId(), true, "done");
        assertEquals(before, QueueEpoch.of(queue, plan.planId()), "archiving the target plan leaves the epoch stable");
    }

    @Test
    void aJobEmittedForTheTargetStructuredPlanDoesNotChangeTheEpoch() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        var plan = queue.addStructuredPlan(
                "target",
                new PlanDefinition(List.of(new PlanNode.Action(step("wait")), new PlanNode.Action(step("wait")))),
                new PlanOptions(0, FailurePolicy.ASK, 0, true));
        String before = QueueEpoch.of(queue, plan);
        queue.addJob(plan, step("wait"));
        assertEquals(before, QueueEpoch.of(queue, plan));
    }

    @Test
    void anotherPlanOrJobChangesTheEpoch() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        var target = queue.addPlan("target", List.of(step("wait")), new PlanOptions(0, FailurePolicy.ASK, 0, true));
        String before = QueueEpoch.of(queue, target.planId());
        queue.addPlan("owner order", List.of(step("jump")), new PlanOptions(0, FailurePolicy.ASK, 0, true));
        assertNotEquals(before, QueueEpoch.of(queue, target.planId()));
    }

    @Test
    void theTokenIsStableWhenNothingElseChanges() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        var target = queue.addPlan("target", List.of(step("wait")), new PlanOptions(0, FailurePolicy.ASK, 0, true));
        String token = QueueEpoch.of(queue, target.planId());
        assertEquals(QueueEpoch.LENGTH, token.length());
        assertEquals(token, QueueEpoch.of(queue, target.planId()));
    }
}
