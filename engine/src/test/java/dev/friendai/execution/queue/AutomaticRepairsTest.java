package dev.friendai.execution.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.List;
import org.junit.jupiter.api.Test;

class AutomaticRepairsTest {
    private static QueuedStep step(String tool) {
        return new QueuedStep(tool, new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of());
    }

    private static JobQueue blockedQueue() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        JobQueue.Added added = queue.addPlan("p", List.of(step("place_block")), PlanOptions.DEFAULT);
        assertTrue(queue.insertPrerequisite(added.jobIds().getFirst(), step("obtain_item"))
                .ok());
        return queue;
    }

    private static long remedyOf(JobQueue queue) {
        return queue.jobs().stream()
                .filter(job -> job.planId() == 0)
                .mapToLong(Job::id)
                .findFirst()
                .orElseThrow();
    }

    @Test
    void anInsertedPrerequisiteIsLinkedToItsStep() {
        JobQueue queue = blockedQueue();
        long blocked = queue.jobsOfPlan(1).getFirst().id();

        assertEquals(List.of(new AutomaticRepairs.Repair(remedyOf(queue), blocked)), AutomaticRepairs.of(queue));
    }

    @Test
    void theLinkSurvivesTheSaveAndItsHoldSurvivesAsRows() {
        JobQueue queue = blockedQueue();
        long blocked = queue.jobsOfPlan(1).getFirst().id();
        queue.setHold(HoldKey.job(blocked), QueueHold.pause("paused by the owner"));

        JobQueue loaded = QueueSave.decode(QueueSave.encode(queue, 0), QueueLimits.DEFAULTS)
                .orElseThrow()
                .queue();

        assertEquals(
                List.of(new AutomaticRepairs.Repair(remedyOf(queue), blocked)),
                AutomaticRepairs.of(loaded),
                "the dependency rows are the link, so a reload needs no separate record");
    }

    @Test
    void aDependencyBetweenTwoDirectJobsIsNotARemedy() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        queue.addDirect(step("obtain_item"));
        JobQueue.Added plan = queue.addPlan("p", List.of(step("place_block")), PlanOptions.DEFAULT);
        queue.addDirect(step("mine_blocks"));

        assertTrue(AutomaticRepairs.of(queue).isEmpty(), "only the insert shapes a remedy link");
        assertTrue(queue.plan(plan.planId()).isPresent());
    }

    @Test
    void aSettledStepStillNamesItsRemedy() {
        JobQueue queue = blockedQueue();
        long blocked = queue.jobsOfPlan(1).getFirst().id();
        long remedy = remedyOf(queue);
        queue.cancelPlan(1);

        assertEquals(
                List.of(new AutomaticRepairs.Repair(remedy, blocked)),
                AutomaticRepairs.of(queue),
                "a cancelled step is exactly when its remedy must be settled too");
    }

    @Test
    void aPlanWithOrdinaryAfterDependenciesHasNoRemedyCandidate() {
        // A flat plan whose steps depend on each other has non-empty after lists, but no plan-less remedy row, so the
        // tick-path gate must not let the O(n²) scan run.
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        QueuedStep first = step("mine_blocks");
        QueuedStep second =
                new QueuedStep("craft_item", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of(1));
        queue.addPlan("p", List.of(first, second), PlanOptions.DEFAULT);

        assertTrue(queue.hasLinkedJobs(), "the dependency edge exists");
        assertTrue(
                AutomaticRepairs.of(queue).isEmpty(),
                "no link shapes a remedy unless a plan-less row names exactly one dependent");
    }

    @Test
    void anInsertedRemedyMakesTheTicketGateOpen() {
        JobQueue queue = blockedQueue();
        assertTrue(
                queue.mayHaveLinkedPendingJob(),
                "a pending dependent plus its plan-less remedy is exactly what the gate admits");
    }

    @Test
    void aQueueWithoutDependenciesKeepsTheGateClosed() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        queue.addPlan("p", List.of(step("mine_blocks")), PlanOptions.DEFAULT);
        assertTrue(!queue.mayHaveLinkedPendingJob(), "no dependency edge means no remedy can exist");
        assertTrue(!queue.hasStructuredPlan());
    }
}
