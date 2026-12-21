package dev.friendai.execution.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.List;
import org.junit.jupiter.api.Test;

class QueueHoldTest {
    private static final class Facts implements GuardFacts {
        Boolean online;

        @Override
        public int countItems(String idOrTag) {
            return 0;
        }

        @Override
        public int emptySlots() {
            return 0;
        }

        @Override
        public float healthFraction() {
            return 1f;
        }

        @Override
        public int ownerDistance() {
            return 0;
        }

        @Override
        public int countBlocks(String idOrTag, int radius) {
            return 0;
        }

        @Override
        public String dimension() {
            return "minecraft:overworld";
        }

        @Override
        public Boolean ownerOnline() {
            return online;
        }
    }

    private static JobQueue queueWithOneJob() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        queue.addPlan(
                "test",
                List.of(new QueuedStep(
                        "wait", new JsonObject(), 0, List.of(), GuardAction.WAIT, FailurePolicy.ASK, 1, List.of())),
                PlanOptions.DEFAULT);
        return queue;
    }

    @Test
    void aManualPauseNeverWakes() {
        QueueHold hold = QueueHold.pause("owner asked");
        Facts facts = new Facts();
        for (long clock = 0; clock < 10_000; clock += 500) {
            assertFalse(hold.satisfied(clock, facts), "pause at " + clock);
        }
        assertTrue(hold.describe(0).contains("paused"));
        assertTrue(hold.describe(0).contains("owner asked"));
    }

    @Test
    void aDeferNeedsBothTheDelayAndTheGuard() {
        Facts facts = new Facts();
        facts.online = true;
        QueueHold hold = QueueHold.defer("waiting", 100, new Guard.OwnerOnline());

        assertFalse(hold.satisfied(99, facts), "before the delay");
        assertTrue(hold.satisfied(100, facts), "delay and guard both hold");

        facts.online = false;
        assertFalse(hold.satisfied(100, facts), "guard false after the delay");
        facts.online = null;
        assertFalse(hold.satisfied(100, facts), "unknown is not true");

        QueueHold delayOnly = QueueHold.defer("", 50, null);
        assertTrue(delayOnly.satisfied(50, facts));
        QueueHold guardOnly = QueueHold.defer("", 0, new Guard.OwnerOnline());
        facts.online = true;
        assertTrue(guardOnly.satisfied(0, facts));
        assertFalse(guardOnly.satisfied(0, new Facts()));
    }

    @Test
    void malformedDeferIsRejectedAndReasonIsBounded() {
        assertThrows(IllegalArgumentException.class, () -> QueueHold.defer("", 0, null));
        String reason = "x".repeat(QueueHold.MAX_REASON + 50);
        assertEquals(QueueHold.MAX_REASON, QueueHold.pause(reason).reason().length());
    }

    @Test
    void theHoldMapIsBoundedAndReleasable() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        for (int i = 1; i <= JobQueue.MAX_HOLDS; i++) {
            queue.setHold(HoldKey.job(i), QueueHold.pause("x"));
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> queue.setHold(HoldKey.job(JobQueue.MAX_HOLDS + 1), QueueHold.pause("x")));
        assertTrue(queue.release(HoldKey.job(1)));
        assertFalse(queue.release(HoldKey.job(1)));
        queue.setHold(HoldKey.job(JobQueue.MAX_HOLDS + 1), QueueHold.pause("x"));
        assertTrue(queue.hold(HoldKey.job(JobQueue.MAX_HOLDS + 1)).isPresent());
    }

    @Test
    void holdsRoundTripWithRemainingTicksRebasedOnTheClock() {
        JobQueue queue = queueWithOneJob();
        long jobId = queue.jobs().getFirst().id();
        queue.setHold(HoldKey.job(jobId), QueueHold.defer("soon", queue.clock() + 50, null));
        for (int i = 0; i < 10; i++) {
            queue.advanceClock();
        }
        JsonObject saved = QueueSave.encode(queue, 0);
        JobQueue loaded =
                QueueSave.decode(saved, QueueLimits.DEFAULTS).orElseThrow().queue();
        QueueHold hold = loaded.hold(HoldKey.job(jobId)).orElseThrow();

        assertEquals(40, hold.remaining(loaded.clock()), "10 ticks elapsed, 40 remain");
        assertFalse(hold.satisfied(loaded.clock(), new Facts()), "the delay is still running");
    }

    @Test
    void planAndJobHoldsBlockReadinessAndShowAReason() {
        JobQueue queue = queueWithOneJob();
        long planId = queue.plans().getFirst().id();
        Job job = queue.jobs().getFirst();
        Facts facts = new Facts();

        assertTrue(QueuePolicy.ready(queue, job, facts));
        queue.setHold(HoldKey.plan(planId), QueueHold.pause("owner asked"));
        assertFalse(QueuePolicy.ready(queue, job, facts));
        assertTrue(QueuePolicy.notReadyReason(queue, job, facts).contains("paused"));

        queue.release(HoldKey.plan(planId));
        assertTrue(QueuePolicy.ready(queue, job, facts));

        queue.setHold(HoldKey.job(job.id()), QueueHold.defer("later", queue.clock() + 20, null));
        assertFalse(QueuePolicy.ready(queue, job, facts));
        for (int i = 0; i < 20; i++) {
            queue.advanceClock();
        }
        assertTrue(QueuePolicy.ready(queue, job, facts), "the delay elapsed");
    }

    /**
     * A deferral waits on its condition after the held work is archived: the prerequisite archive must outlive the
     * history bound while the hold names it, or the held job waits on an answer nothing can give.
     */
    @Test
    void aDeferralsPrerequisiteArchiveOutlivesTheHistoryBound() {
        JobQueue queue = new JobQueue(new QueueLimits(64, 8, 32, 8192, 2));
        long prerequisite = queue.addPlan(
                        "gather",
                        List.of(new QueuedStep(
                                "stay", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of())),
                        PlanOptions.DEFAULT)
                .planId();
        queue.archivePlan(prerequisite, true, "finished");
        Job held = queue.addDirect(
                new QueuedStep("wait", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of()));
        queue.setHold(
                HoldKey.job(held.id()),
                QueueHold.defer("after the gathering", queue.clock() + 40, new Guard.PlanDone(prerequisite)));

        // Newer plans settle while the deferral waits; they are ordinary history and must not evict the prerequisite.
        for (int i = 0; i < 5; i++) {
            long later = queue.addPlan(
                            "later" + i,
                            List.of(new QueuedStep(
                                    "stay", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of())),
                            PlanOptions.DEFAULT)
                    .planId();
            queue.archivePlan(later, true, "finished");
        }

        assertTrue(
                queue.archives().stream().anyMatch(archive -> archive.id() == prerequisite),
                "the archive answering the deferral's condition is kept: " + queue.archives());

        queue.release(HoldKey.job(held.id()));
        long newest = queue.addPlan(
                        "newest",
                        List.of(new QueuedStep(
                                "stay", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of())),
                        PlanOptions.DEFAULT)
                .planId();
        queue.archivePlan(newest, true, "finished");
        assertTrue(
                queue.archives().stream().noneMatch(archive -> archive.id() == prerequisite),
                "releasing the hold releases the archive: " + queue.archives());
    }

    /** A save keeps the same reference: the archives saved deferrals name survive the load and the bound. */
    @Test
    void aSavedDeferralKeepsItsPrerequisiteArchiveLoadable() {
        // Two deferrals each wait on their own prerequisite. The queue is written while both archives are live, and
        // the load is limited to one unreferenced archive, so it can keep both only by reading the holds as references.
        JobQueue queue = new JobQueue(new QueueLimits(64, 8, 32, 8192, 8));
        long firstPrerequisite = queue.addPlan(
                        "gather",
                        List.of(new QueuedStep(
                                "stay", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of())),
                        PlanOptions.DEFAULT)
                .planId();
        long secondPrerequisite = queue.addPlan(
                        "cook",
                        List.of(new QueuedStep(
                                "stay", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of())),
                        PlanOptions.DEFAULT)
                .planId();
        queue.archivePlan(firstPrerequisite, true, "finished");
        queue.archivePlan(secondPrerequisite, true, "finished");
        Job firstWaiting = queue.addDirect(
                new QueuedStep("wait", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of()));
        Job secondWaiting = queue.addDirect(
                new QueuedStep("wait", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of()));
        queue.setHold(
                HoldKey.job(firstWaiting.id()),
                QueueHold.defer("after the gathering", queue.clock() + 40, new Guard.PlanDone(firstPrerequisite)));
        queue.setHold(
                HoldKey.job(secondWaiting.id()),
                QueueHold.defer("after the cooking", queue.clock() + 40, new Guard.PlanDone(secondPrerequisite)));

        JobQueue loaded = QueueSave.decode(QueueSave.encode(queue, 0), new QueueLimits(64, 4, 32, 8192, 1))
                .orElseThrow()
                .queue();

        assertTrue(
                loaded.archives().stream().anyMatch(archive -> archive.id() == firstPrerequisite)
                        && loaded.archives().stream().anyMatch(archive -> archive.id() == secondPrerequisite),
                "both deferrals still name an archive the load kept: " + loaded.archives());
        assertTrue(loaded.hold(HoldKey.job(firstWaiting.id())).isPresent(), "the first deferral survives");
        assertTrue(loaded.hold(HoldKey.job(secondWaiting.id())).isPresent(), "the second deferral survives");
    }

    @Test
    void aHoldWithoutAConditionReferencesNoArchive() {
        assertTrue(QueueHold.pause("owner asked").referencedPlanIds().isEmpty());
        assertTrue(QueueHold.defer("later", 50, null).referencedPlanIds().isEmpty());
        assertEquals(
                java.util.Set.of(7L),
                QueueHold.defer("later", 50, new Guard.PlanDone(7)).referencedPlanIds());
    }

    @Test
    void aDeferralUntilAGoalPinsThatGoalUntilTheHoldSettles() {
        JobQueue queue = queueWithTwoIndependentJobs();
        long jobId = queue.jobsOfPlan(queue.plans().getFirst().id()).get(0).id();
        assertFalse(queue.referencedGoalIds().contains(9L), "nothing asks about the goal yet");

        queue.setHold(
                HoldKey.job(jobId), QueueHold.defer("wait for the goal", queue.clock() + 100, new Guard.GoalMet(9)));
        assertTrue(
                queue.referencedGoalIds().contains(9L),
                "a deferral until goal_met must keep the goal record alive while it waits: "
                        + queue.referencedGoalIds());

        queue.release(HoldKey.job(jobId));
        assertFalse(queue.referencedGoalIds().contains(9L), "releasing the hold releases the goal too");
    }

    @Test
    void aJobHoldDoesNotHoldItsOwnPlanOrAnotherJob() {
        JobQueue queue = queueWithTwoIndependentJobs();
        long planId = queue.plans().getFirst().id();
        long first = queue.jobsOfPlan(planId).get(0).id();
        long second = queue.jobsOfPlan(planId).get(1).id();
        Job firstJob = queue.job(first).orElseThrow();
        Job secondJob = queue.job(second).orElseThrow();
        Facts facts = new Facts();

        queue.setHold(HoldKey.job(first), QueueHold.pause("first paused"));
        assertFalse(QueuePolicy.ready(queue, firstJob, facts), "the paused job waits");
        assertTrue(QueuePolicy.ready(queue, secondJob, facts), "its plan and its neighbour keep running");
        assertTrue(queue.hold(HoldKey.plan(planId)).isEmpty(), "no plan hold was created");

        queue.setHold(HoldKey.plan(planId), QueueHold.pause("plan paused"));
        assertFalse(QueuePolicy.ready(queue, secondJob, facts), "the plan hold reaches every step");
        assertTrue(QueuePolicy.notReadyReason(queue, secondJob, facts).contains("plan paused"));

        assertTrue(queue.release(HoldKey.job(first)));
        assertFalse(QueuePolicy.ready(queue, firstJob, facts), "the plan still holds the first job");

        queue.release(HoldKey.plan(planId));
        assertTrue(QueuePolicy.ready(queue, firstJob, facts));
        assertTrue(QueuePolicy.ready(queue, secondJob, facts));
    }

    @Test
    void aFinishedJobDropsItsOwnHoldAndACancelledPlanDropsItsWholeScope() {
        JobQueue queue = queueWithTwoIndependentJobs();
        long planId = queue.plans().getFirst().id();
        long first = queue.jobsOfPlan(planId).get(0).id();
        long second = queue.jobsOfPlan(planId).get(1).id();

        queue.setHold(HoldKey.plan(planId), QueueHold.pause("waiting on the owner"));
        queue.setHold(HoldKey.job(first), QueueHold.pause("held"));
        queue.finish(first, "done");
        assertTrue(queue.hold(HoldKey.job(first)).isEmpty(), "a terminal job keeps no hold");
        assertTrue(queue.hold(HoldKey.plan(planId)).isPresent(), "finishing one job leaves the plan hold");

        queue.setHold(HoldKey.job(second), QueueHold.pause("held"));
        queue.cancelPlan(planId);
        assertTrue(queue.hold(HoldKey.plan(planId)).isEmpty(), "cancelling a plan drops the plan hold");
        assertTrue(queue.hold(HoldKey.job(second)).isEmpty(), "and the holds of the jobs it cancels");
    }

    @Test
    void aHeldJobIsNotSkippedByAnUnmetGuardAndADeferralKeepsItsDisposition() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        Job job = queue.addDirect(new QueuedStep(
                "mine_blocks",
                new JsonObject(),
                null,
                List.of(new Guard.HasItem("minecraft:iron_pickaxe", 1)),
                GuardAction.SKIP,
                FailurePolicy.ASK,
                1,
                List.of()));
        Facts facts = new Facts();
        assertTrue(QueuePolicy.blockingHold(queue, job, facts).isEmpty(), "no hold yet");

        queue.setHold(HoldKey.job(job.id()), QueueHold.defer("later", queue.clock() + 5, null));
        assertTrue(QueuePolicy.held(queue, job, facts), "a live deferral stops the job");
        assertTrue(QueuePolicy.blockingHold(queue, job, facts)
                .orElseThrow()
                .describe(queue.clock())
                .contains("deferred"));
        for (int i = 0; i < 5; i++) queue.advanceClock();
        assertFalse(QueuePolicy.held(queue, job, facts), "the wake tick ends the deferral on its own");
        assertTrue(QueuePolicy.blockingHold(queue, job, facts).isEmpty());
    }

    @Test
    void aPlanHoldBlocksItsOwnCursorBeforeAnyJobExists() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long planId = queue.addStructuredPlan(
                new PlanDefinition(List.of(new PlanNode.Action(new QueuedStep(
                        "go_to",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of())))),
                PlanOptions.DEFAULT);
        Facts facts = new Facts();
        assertFalse(QueuePolicy.planHeld(queue, planId, facts));

        queue.setHold(HoldKey.plan(planId), QueueHold.pause("owner"));
        assertTrue(QueuePolicy.planHeld(queue, planId, facts), "a paused plan emits no action");
        queue.release(HoldKey.plan(planId));
        assertFalse(QueuePolicy.planHeld(queue, planId, facts));
    }

    /** A plan whose two steps depend on nothing, so either can be ready on its own. */
    private static JobQueue queueWithTwoIndependentJobs() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        queue.addPlan(
                "two steps",
                List.of(
                        new QueuedStep(
                                "wait",
                                new JsonObject(),
                                null,
                                List.of(),
                                GuardAction.WAIT,
                                FailurePolicy.ASK,
                                1,
                                List.of()),
                        new QueuedStep(
                                "wait",
                                new JsonObject(),
                                null,
                                List.of(),
                                GuardAction.WAIT,
                                FailurePolicy.ASK,
                                1,
                                List.of())),
                PlanOptions.DEFAULT);
        return queue;
    }
}
