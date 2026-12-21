package dev.friendai.execution.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JobQueueTest {
    private static QueuedStep step(String tool) {
        return new QueuedStep(tool, new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of());
    }

    @Test
    void constructorArgumentsAreCopiedOnceAndViewsAreLive() {
        JsonObject args = new JsonObject();
        args.addProperty("x", 1);
        QueuedStep step =
                new QueuedStep("mine_blocks", args, null, List.of(), GuardAction.WAIT, FailurePolicy.ASK, 1, List.of());
        args.addProperty("x", 2);
        assertEquals(1, step.args().get("x").getAsInt(), "QueuedStep keeps its constructor copy");
        JsonObject copy = step.args();
        copy.addProperty("x", 3);
        assertEquals(1, step.args().get("x").getAsInt(), "an accessor copy cannot mutate the stored step");

        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long planId = queue.addPlan("constructor copy", List.of(step), PlanOptions.DEFAULT)
                .planId();
        Job job = queue.jobsOfPlan(planId).getFirst();
        args.addProperty("x", 4);
        assertEquals(1, job.args().get("x").getAsInt(), "Job keeps its own constructor copy");
        assertTrue(queue.jobsView().contains(job), "the live jobs view sees the stored job");
        assertEquals(job.argsJson(), job.args().toString());
    }

    @Test
    void anIdleQueueHasNoRepairLinksAndNextExpiredPlanDoesNotAllocateAList() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        assertFalse(queue.hasLinkedJobs());
        assertEquals(0L, queue.nextExpiredPlan());
        assertEquals(List.of(), AutomaticRepairs.of(queue));
    }

    @Test
    void addPlanAssignsIdsOrdersAndPlanPriority() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        JobQueue.Added added = q.addPlan(
                "build", List.of(step("mine_blocks"), step("place_block")), new PlanOptions(5, FailurePolicy.ASK, 0));
        assertEquals(List.of(1L, 2L), added.jobIds());
        assertEquals(5, q.job(1).orElseThrow().priority());
        assertEquals(100, q.job(1).orElseThrow().order());
        assertEquals(1, q.planCount());
    }

    @Test
    void directJobHasNoPlanRecordAndNoPlanSlot() {
        JobQueue q = new JobQueue(new QueueLimits(2, 1, 32, 8192, 5));
        q.addPlan("p", List.of(step("a")), PlanOptions.DEFAULT);
        Job direct = q.addDirect(step("b"));
        assertEquals(0, direct.planId());
        assertTrue(q.plan(0).isEmpty());
        assertEquals(1, q.planCount());
        assertEquals(2, q.jobCount());
    }

    @Test
    void afterStepsBecomeEarlierJobIdsAndForwardReferencesFail() {
        QueuedStep second =
                new QueuedStep("place_block", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of(1));
        JobQueue.Added added = new JobQueue(QueueLimits.DEFAULTS)
                .addPlan("p", List.of(step("mine_blocks"), second), PlanOptions.DEFAULT);
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        assertThrows(
                IllegalArgumentException.class,
                () -> q.addPlan(
                        "p",
                        List.of(new QueuedStep(
                                "go_to", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of(1))),
                        PlanOptions.DEFAULT));
        assertEquals(List.of(1L, 2L), added.jobIds());
    }

    @Test
    void limitsRejectWithoutChangingQueue() {
        JobQueue q = new JobQueue(new QueueLimits(2, 1, 2, 8192, 5));
        q.addPlan("p", List.of(step("a"), step("b")), PlanOptions.DEFAULT);
        assertThrows(IllegalArgumentException.class, () -> q.addPlan("q", List.of(step("c")), PlanOptions.DEFAULT));
        assertEquals(2, q.jobCount());
    }

    @Test
    void updatedRuntimeLimitsApplyToNewWorkWithoutDiscardingQueuedJobs() {
        JobQueue q = new JobQueue(new QueueLimits(2, 2, 2, 8192, 5));
        q.addDirect(step("a"));
        q.addDirect(step("b"));

        q.setLimits(new QueueLimits(1, 1, 1, 8192, 3));

        assertEquals(2, q.jobCount());
        assertEquals(1, q.limits().maxJobs());
        assertThrows(IllegalArgumentException.class, () -> q.addDirect(step("c")));
    }

    @Test
    void movePriorityUpdateRetrySkipAndArchiveAreExplicit() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        JobQueue.Added added = q.addPlan("p", List.of(step("a"), step("b")), PlanOptions.DEFAULT);
        long first = added.jobIds().getFirst();
        long second = added.jobIds().get(1);
        assertTrue(q.move(second, first).ok());
        assertTrue(q.setPriority(first, 7).ok());
        assertEquals(7, q.job(first).orElseThrow().priority());
        assertTrue(q.updateArgs(first, new JsonObject()).ok());
        q.markRunning(first);
        q.fail(first, "bad");
        assertTrue(q.retry(first).ok());
        assertTrue(q.skip(first).ok());
        q.markRunning(second);
        q.finish(second, "done");
        q.archivePlan(added.planId());
        assertEquals(0, q.jobCount());
        assertEquals(1, q.archives().size());
    }

    @Test
    void editingPendingJobRebindsItsInitiatorAndCreativeSensitivityAtomically() {
        UUID original = UUID.randomUUID();
        UUID editor = UUID.randomUUID();
        QueuedStep originalStep = new QueuedStep(
                "place_block", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of(), original, true);
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        long id = q.addDirect(originalStep).id();

        assertTrue(q.updateArgs(id, new JsonObject(), editor, false).ok());

        assertEquals(editor, q.job(id).orElseThrow().principal());
        assertTrue(!q.job(id).orElseThrow().creativeSensitive());
    }

    @Test
    void structuredPlanStoresTreeWithoutJobsAndCancellationClosesItsCursor() {
        PlanDefinition definition = new PlanDefinition(List.of(new PlanNode.Conditional(
                new Guard.FluidAhead(), List.of(new PlanNode.Action(step("work"))), List.of())));
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long planId = queue.addStructuredPlan(definition, PlanOptions.DEFAULT);

        assertEquals(1, queue.planCount());
        assertEquals(0, queue.jobCount());
        assertEquals(definition, queue.plan(planId).orElseThrow().definition());
        Job emitted = queue.addJob(planId, step("work"));
        assertEquals(planId, emitted.planId());
        assertEquals(1, queue.jobCount());

        queue.cancelPlan(planId);
        assertThrows(IllegalArgumentException.class, () -> queue.addJob(planId, step("later")));
    }

    private static JobQueue failingJob(int maxAttempts) {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long id = queue.addDirect(new QueuedStep(
                        "mine_blocks",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        maxAttempts,
                        List.of()))
                .id();
        queue.markRunning(id);
        return queue;
    }

    @Test
    void aPermanentRefusalSettlesWithoutRepeatingItsAttempt() {
        JobQueue queue = failingJob(3);
        long id = queue.jobs().getFirst().id();
        var outcome = queue.fail(id, "the target is protected", JobQueue.RetryCause.PERMANENT);
        assertFalse(outcome.retried(), "a permanent refusal is not retried");
        assertEquals(JobState.FAILED, outcome.job().state());
        assertEquals(1, outcome.job().attempts(), "one attempt, not all three");
    }

    @Test
    void aTransientFailureBacksOffExponentiallyAndStopsAtTheCap() {
        // max_attempts is clamped to 3 by the queue schema, so two retries are observed; the growth rule is pinned
        // directly on retryDelayTicks for the later attempts.
        JobQueue queue = failingJob(3);
        long id = queue.jobs().getFirst().id();
        long tick = queue.clock();
        var first = queue.fail(id, "temporary", JobQueue.RetryCause.TRANSIENT);
        assertTrue(first.retried());
        long firstDelay = first.job().retryAtTick() - tick;
        queue.advanceClock();
        queue.markRunning(id);
        tick = queue.clock();
        var second = queue.fail(id, "temporary", JobQueue.RetryCause.TRANSIENT);
        assertTrue(second.retried());
        long secondDelay = second.job().retryAtTick() - tick;
        queue.advanceClock();
        queue.markRunning(id);
        var third = queue.fail(id, "temporary", JobQueue.RetryCause.TRANSIENT);

        assertEquals(20L, firstDelay);
        assertEquals(40L, secondDelay, "the delay doubles");
        assertFalse(third.retried(), "the third attempt reaches max_attempts and settles");
        assertEquals(80L, JobQueue.retryDelayTicks(3), "a third retry would double again");
        assertEquals(JobQueue.MAX_RETRY_DELAY_TICKS, JobQueue.retryDelayTicks(30), "and saturates at its cap");
    }

    @Test
    void aOneAttemptJobNeverRetries() {
        JobQueue queue = failingJob(1);
        long id = queue.jobs().getFirst().id();
        var outcome = queue.fail(id, "anything", JobQueue.RetryCause.TRANSIENT);
        assertFalse(outcome.retried());
        assertEquals(JobState.FAILED, outcome.job().state());
    }
}
