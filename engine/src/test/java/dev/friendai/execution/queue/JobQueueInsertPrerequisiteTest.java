package dev.friendai.execution.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JobQueueInsertPrerequisiteTest {
    private static final GuardFacts FACTS = new FakeGuardFacts(Map.of(), 4, 1f, 0, Map.of(), "minecraft:overworld");

    private static QueuedStep step(String tool) {
        return new QueuedStep(tool, new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of());
    }

    @Test
    void aPrerequisiteRunsBeforeTheBlockedJobAndTheJobKeepsItsIdentity() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        JobQueue.Added added = queue.addPlan("p", List.of(step("place_block")), PlanOptions.DEFAULT);
        long blocked = added.jobIds().getFirst();

        JobQueue.Result result = queue.insertPrerequisite(blocked, step("obtain_item"));
        assertTrue(result.ok(), result.text());
        Job remedy = queue.jobs().stream()
                .filter(job -> job.planId() == 0 && job.tool().equals("obtain_item"))
                .findFirst()
                .orElseThrow();
        Job updated = queue.job(blocked).orElseThrow();
        assertEquals(JobState.PENDING, updated.state());
        assertTrue(updated.after().contains(remedy.id()), "the blocked job depends on the prerequisite");
        assertEquals(remedy.id(), QueuePolicy.next(queue, FACTS).orElseThrow().id());

        queue.finish(remedy.id(), "done");
        assertEquals(blocked, QueuePolicy.next(queue, FACTS).orElseThrow().id());
    }

    @Test
    void aRunningJobCannotBeRewritten() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long job = queue.addDirect(step("place_block")).id();
        queue.markRunning(job);
        assertTrue(queue.insertPrerequisite(job, step("obtain_item")).text().contains("running"));
        assertEquals(1, queue.jobCount());
    }

    private static long insert(JobQueue queue, long blocked) {
        assertTrue(queue.insertPrerequisite(blocked, step("obtain_item")).ok());
        return queue.jobs().stream()
                .filter(job -> job.planId() == 0 && job.tool().equals("obtain_item"))
                .mapToLong(Job::id)
                .findFirst()
                .orElseThrow();
    }

    @Test
    void aSuccessfulPrerequisiteReleasesItsDependentWhenItLeaves() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        JobQueue.Added added = queue.addPlan("p", List.of(step("place_block")), PlanOptions.DEFAULT);
        long blocked = added.jobIds().getFirst();
        long remedy = insert(queue, blocked);

        queue.markRunning(remedy);
        queue.finish(remedy, "done");
        assertTrue(queue.remove(remedy).ok());

        assertTrue(queue.job(remedy).isEmpty(), "a successful prerequisite leaves the queue");
        assertTrue(queue.job(blocked).orElseThrow().after().isEmpty(), "the satisfied edge is released");
        assertEquals(PlanStatus.ACTIVE, queue.planStatus(added.planId()));
        assertEquals(blocked, QueuePolicy.next(queue, FACTS).orElseThrow().id());
    }

    @Test
    void aFailedPrerequisiteStaysAsTheNamedBlocker() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        JobQueue.Added added = queue.addPlan("p", List.of(step("place_block")), PlanOptions.DEFAULT);
        long blocked = added.jobIds().getFirst();
        long remedy = insert(queue, blocked);

        queue.markRunning(remedy);
        queue.failPermanently(remedy, "nothing nearby");
        assertTrue(queue.remove(remedy).ok(), "the driver asks to drop the settled remedy");

        Job kept = queue.job(remedy).orElseThrow();
        assertEquals(JobState.FAILED, kept.state(), "a failed remedy keeps the row the dependent names");
        assertTrue(kept.result().contains("nothing nearby"));
        assertEquals(PlanStatus.NEEDS_DECISION, queue.planStatus(added.planId()));
        assertEquals(
                "depends on #" + remedy + ", which failed",
                QueuePolicy.notReadyReason(queue, queue.job(blocked).orElseThrow(), FACTS));
    }

    @Test
    void aCancelledPrerequisiteKeepsItsBlockerUntilThePlanEnds() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        JobQueue.Added added = queue.addPlan("p", List.of(step("place_block")), PlanOptions.DEFAULT);
        long blocked = added.jobIds().getFirst();
        long remedy = insert(queue, blocked);

        queue.cancel(remedy, "stopped by the owner");
        assertTrue(queue.remove(remedy).ok());
        assertEquals(JobState.CANCELLED, queue.job(remedy).orElseThrow().state());
        assertEquals(PlanStatus.NEEDS_DECISION, queue.planStatus(added.planId()));
        assertEquals(
                "depends on #" + remedy + ", which was cancelled",
                QueuePolicy.notReadyReason(queue, queue.job(blocked).orElseThrow(), FACTS));

        queue.archivePlan(added.planId(), false, "abandoned");
        assertTrue(queue.job(remedy).isEmpty(), "the blocker leaves with the plan that named it");
    }

    @Test
    void aFullQueueReportsTheRefusalInsteadOfThrowing() {
        JobQueue queue = new JobQueue(new QueueLimits(1, 8, 32, 8192, 5));
        JobQueue.Added added = queue.addPlan("p", List.of(step("place_block")), PlanOptions.DEFAULT);
        long blocked = added.jobIds().getFirst();

        JobQueue.Result refused = queue.insertPrerequisite(blocked, step("obtain_item"));

        assertFalse(refused.ok());
        assertEquals("queue is full", refused.text());
        assertEquals(1, queue.jobCount(), "the refusal adds no row");
        Job kept = queue.job(blocked).orElseThrow();
        assertEquals(JobState.PENDING, kept.state(), "the blocked step keeps its place");
        assertTrue(kept.after().isEmpty(), "and gains no dependency on a remedy that does not exist");
    }

    @Test
    void aRepairRetriesOnceTheQueueHasRoom() {
        JobQueue queue = new JobQueue(new QueueLimits(2, 8, 32, 8192, 5));
        long other = queue.addDirect(step("mine_blocks")).id();
        JobQueue.Added blockedPlan = queue.addPlan("p", List.of(step("place_block")), PlanOptions.DEFAULT);
        long blocked = blockedPlan.jobIds().getFirst();
        assertFalse(queue.insertPrerequisite(blocked, step("obtain_item")).ok(), "two jobs already fill the table");

        assertTrue(queue.remove(other).ok());

        assertTrue(
                queue.insertPrerequisite(blocked, step("obtain_item")).ok(),
                "the same prerequisite fits once the queue has room");
    }

    @Test
    void anExhaustedArgumentBudgetIsAlsoATypedRefusal() {
        JobQueue queue = new JobQueue(new QueueLimits(8, 8, 32, 8192, 5, 49152, 40));
        JsonObject filling = new JsonObject();
        filling.addProperty("block", "x".repeat(27));
        long blocked = queue.addDirect(
                        new QueuedStep("place_block", filling, null, List.of(), GuardAction.WAIT, null, 1, List.of()))
                .id();

        JobQueue.Result refused = queue.insertPrerequisite(blocked, step("obtain_item"));

        assertFalse(refused.ok());
        assertEquals("queue arguments are too large", refused.text());
        assertEquals(1, queue.jobCount(), "the refusal adds no row");
        assertTrue(queue.job(blocked).orElseThrow().after().isEmpty());
    }

    @Test
    void aMissingDependencyIsNamedAsSuch() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        Job orphan = new Job(
                1,
                1,
                "place_block",
                new JsonObject(),
                0,
                false,
                100,
                JobState.PENDING,
                List.of(),
                GuardAction.WAIT,
                FailurePolicy.ASK,
                1,
                0,
                List.of(99L),
                "",
                0);
        assertEquals("depends on #99, which is missing", QueuePolicy.notReadyReason(queue, orphan, FACTS));
    }
}
