package dev.friendai.execution.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QueueSaveTest {
    @Test
    void roundTripsQueueAndActiveJobIdentity() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long id = queue.addPlan(
                        "build",
                        List.of(new QueuedStep(
                                "place_block",
                                new JsonObject(),
                                null,
                                List.of(new Guard.HasItem("minecraft:stone", 2)),
                                GuardAction.WAIT,
                                null,
                                1,
                                List.of())),
                        PlanOptions.DEFAULT)
                .jobIds()
                .getFirst();
        queue.markRunning(id);

        QueueSave.Decoded decoded = QueueSave.decode(QueueSave.encode(queue, id), QueueLimits.DEFAULTS)
                .orElseThrow();
        assertEquals("build", decoded.queue().plan(1).orElseThrow().goal());
        assertEquals(id, decoded.activeJobId());
    }

    @Test
    void admissionRequestProvenanceSurvivesTheSave() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long planId = queue.addPlan(
                        "wait",
                        List.of(new QueuedStep(
                                "wait", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of())),
                        PlanOptions.DEFAULT)
                .planId();
        queue.stampPlanSource(planId, 77L);
        long direct = queue.addDirect(
                        new QueuedStep("jump", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of()))
                .id();
        queue.stampJobSource(direct, 88L);

        JobQueue loaded = QueueSave.decode(QueueSave.encode(queue, 0), QueueLimits.DEFAULTS)
                .orElseThrow()
                .queue();

        assertEquals(77L, loaded.sourceOfPlan(planId), "the plan keeps the admitting request after reload");
        assertEquals(77L, loaded.sourceOfJob(queue.jobsOfPlan(planId).getFirst().id()), "plan jobs inherit it");
        assertEquals(88L, loaded.sourceOfJob(direct), "a direct job keeps its own admitting request");
    }

    @Test
    void severalRunningJobsLoadTogetherWithEveryActiveId() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long first = queue.addPlan(
                        "dig",
                        List.of(new QueuedStep(
                                "mine_blocks",
                                new JsonObject(),
                                null,
                                List.of(),
                                GuardAction.WAIT,
                                null,
                                1,
                                List.of())),
                        PlanOptions.DEFAULT)
                .jobIds()
                .getFirst();
        long second = queue.addPlan(
                        "build",
                        List.of(new QueuedStep(
                                "place_block",
                                new JsonObject(),
                                null,
                                List.of(),
                                GuardAction.WAIT,
                                null,
                                1,
                                List.of())),
                        PlanOptions.DEFAULT)
                .jobIds()
                .getFirst();
        queue.markRunning(first);
        queue.markRunning(second);

        QueueSave.Decoded decoded = QueueSave.decode(
                        QueueSave.encode(queue, List.of(first, second)), QueueLimits.DEFAULTS)
                .orElseThrow();

        assertEquals(List.of(first, second), decoded.activeJobIds(), "both live activations are named");
        assertEquals(JobState.RUNNING, decoded.queue().job(second).orElseThrow().state());
    }

    @Test
    void aLegacyDocumentWithOneRunningRowButNoActiveIdStillLoadsThatJob() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long id = queue.addPlan(
                        "dig",
                        List.of(new QueuedStep(
                                "mine_blocks",
                                new JsonObject(),
                                null,
                                List.of(),
                                GuardAction.WAIT,
                                null,
                                1,
                                List.of())),
                        PlanOptions.DEFAULT)
                .jobIds()
                .getFirst();
        queue.markRunning(id);
        JsonObject legacy = QueueSave.encode(queue, 0);
        legacy.remove("running");

        QueueSave.Decoded decoded =
                QueueSave.decode(legacy, QueueLimits.DEFAULTS).orElseThrow();

        assertEquals(List.of(id), decoded.activeJobIds(), "the one running row is the recovery, not a lost queue");
    }

    @Test
    void workAdmittedUnderAHigherJobBoundLoadsAfterTheBoundIsLowered() {
        JobQueue queue = new JobQueue(new QueueLimits(3, 8, 32, 8192, 5));
        for (int i = 0; i < 3; i++)
            queue.addDirect(
                    new QueuedStep("stay", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of()));
        JsonObject encoded = QueueSave.encode(queue, 0);

        // The owner lowers the job bound below what was already admitted: the saved work must not be discarded.
        QueueSave.Decoded decoded =
                QueueSave.decode(encoded, new QueueLimits(1, 8, 32, 8192, 5)).orElseThrow();

        assertEquals(3, decoded.queue().jobCount(), "every admitted job survives a lowered bound");
        // The live queue applies the current settings after restore and admits nothing beyond them.
        decoded.queue().setLimits(new QueueLimits(1, 8, 32, 8192, 5));
        assertTrue(
                !decoded.queue()
                        .insertPrerequisite(
                                decoded.queue().jobs().getFirst().id(),
                                new QueuedStep(
                                        "stay",
                                        new JsonObject(),
                                        null,
                                        List.of(),
                                        GuardAction.WAIT,
                                        null,
                                        1,
                                        List.of()))
                        .ok(),
                "the lowered bound refuses new work while keeping the admitted rows");
    }

    @Test
    void archivesALivePlanStillWaitsOnSurviveTheHistoryBoundAcrossASave() {
        // Five entries is the history bound; a dependent plan keeps six older archives referenced, and the queue
        // holds them above the bound in memory. A save must load that same state instead of dropping the queue.
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long[] archived = new long[6];
        for (int i = 0; i < archived.length; i++) {
            archived[i] = queue.addPlan(
                            "old" + i,
                            List.of(new QueuedStep(
                                    "stay", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of())),
                            PlanOptions.DEFAULT)
                    .planId();
        }
        // The dependent is queued first, so every archive is referenced before the history trim can consider it.
        List<Guard> waits = new ArrayList<>();
        for (long planId : archived) waits.add(new Guard.PlanDone(planId));
        queue.addDirect(new QueuedStep("wait", new JsonObject(), null, waits, GuardAction.WAIT, null, 1, List.of()));
        for (long planId : archived) queue.archivePlan(planId, true, "finished");
        assertEquals(6, queue.archives().size(), "the referenced archives are kept above the history bound");

        QueueSave.Decoded decoded = QueueSave.decode(QueueSave.encode(queue, 0), QueueLimits.DEFAULTS)
                .orElseThrow();

        assertEquals(6, decoded.queue().archives().size(), "every referenced archive survives the round trip");
        assertEquals(1, decoded.queue().jobCount(), "and so does the job that waits on them");
    }

    @Test
    void severalUnreferencedArchivesBeyondTheBoundAreRejected() {
        // The exemption is for evidence a live plan asks about; an old history with nothing referencing it stays
        // bounded, so a hostile save cannot grow the archive list without also naming a live reader.
        JobQueue queue = new JobQueue(new QueueLimits(64, 8, 32, 8192, 6));
        for (int i = 0; i < 6; i++) {
            long planId = queue.addPlan(
                            "old" + i,
                            List.of(new QueuedStep(
                                    "stay", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of())),
                            PlanOptions.DEFAULT)
                    .planId();
            queue.archivePlan(planId, true, "finished");
        }
        JsonObject encoded = QueueSave.encode(queue, 0);
        assertTrue(
                QueueSave.decode(encoded, QueueLimits.DEFAULTS).isEmpty(),
                "unreferenced history past the bound is refused, not silently grown");
    }

    @Test
    void aRelativeDeferralSurvivesReloadWithItsAbsoluteTick() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long planId = queue.addPlan(
                        "p",
                        List.of(new QueuedStep(
                                "wait", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of())),
                        PlanOptions.DEFAULT)
                .planId();
        queue.setHold(HoldKey.plan(planId), QueueHold.defer("later", queue.clock() + 20, null));
        long wakeAt = queue.hold(HoldKey.plan(planId)).orElseThrow().wakeTick();
        QueueHold restored = QueueSave.decode(QueueSave.encode(queue, 0), QueueLimits.DEFAULTS)
                .orElseThrow()
                .queue()
                .hold(HoldKey.plan(planId))
                .orElseThrow();
        assertEquals(wakeAt, restored.wakeTick());
        assertEquals("later", restored.reason());
    }

    @Test
    void rejectsMalformedQueueShapes() {
        assertTrue(QueueSave.decode(null, QueueLimits.DEFAULTS).isEmpty());
        assertTrue(QueueSave.decode(new JsonObject(), QueueLimits.DEFAULTS).isEmpty());
        JsonObject malformed = new JsonObject();
        malformed.addProperty("plans", "not an array");
        malformed.add("jobs", new JsonArray());
        malformed.add("archives", new JsonArray());
        assertTrue(QueueSave.decode(malformed, QueueLimits.DEFAULTS).isEmpty());
    }

    @Test
    void roundTripsInitiatingPrincipalWithoutPersistingAuthority() {
        UUID principal = UUID.fromString("46fab118-0a82-4f7e-9e7b-a9b48bf34827");
        QueuedStep step = new QueuedStep(
                "place_block",
                new JsonObject(),
                null,
                List.of(),
                GuardAction.WAIT,
                FailurePolicy.STOP_PLAN,
                1,
                List.of(),
                principal,
                false);
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        queue.addDirect(step);

        JsonObject saved = QueueSave.encode(queue, 0);
        Job restored = QueueSave.decode(saved, QueueLimits.DEFAULTS)
                .orElseThrow()
                .queue()
                .job(1)
                .orElseThrow();

        assertEquals(principal, restored.principal());
        assertTrue(!restored.creativeSensitive());
        assertTrue(saved.toString().contains(principal.toString()));
        assertTrue(!saved.toString().contains("access"));
    }

    @Test
    void roundTripsTheTeamTokenAcrossStateChangesAndReload() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long jobId = queue.addDirect(new QueuedStep(
                        "mine_blocks",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.STOP_PLAN,
                        1,
                        List.of()))
                .id();
        queue.tagTeam(jobId, "owner-plan-1");
        queue.markRunning(jobId);
        queue.finish(jobId, "mined one log");

        Job restored = QueueSave.decode(QueueSave.encode(queue, 0), QueueLimits.DEFAULTS)
                .orElseThrow()
                .queue()
                .job(jobId)
                .orElseThrow();

        assertEquals("owner-plan-1", restored.team(), "the token survives a state change and a reload");
        assertEquals(JobState.DONE, restored.state());
    }

    @Test
    void anOlderQueueWithoutTeamReadsAsOrdinaryWork() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long jobId = queue.addDirect(new QueuedStep(
                        "mine_blocks",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.STOP_PLAN,
                        1,
                        List.of()))
                .id();
        JsonObject encoded = QueueSave.encode(queue, 0);
        encoded.getAsJsonArray("jobs").get(0).getAsJsonObject().remove("team");

        Job restored = QueueSave.decode(encoded, QueueLimits.DEFAULTS)
                .orElseThrow()
                .queue()
                .job(jobId)
                .orElseThrow();

        assertEquals("", restored.team());
    }

    @Test
    void roundTripsSelectedBranchAndMidLoopCursorWithoutReplayingPendingAction() {
        PlanDefinition definition = new PlanDefinition(List.of(new PlanNode.Conditional(
                new Guard.FluidAhead(),
                List.of(new PlanNode.Repeat(
                        List.of(new PlanNode.Action(new QueuedStep(
                                "go_to", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of()))),
                        new Guard.TimeElapsed(100),
                        3)),
                List.of())));
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long planId = queue.addStructuredPlan(definition, PlanOptions.DEFAULT);
        var transition = PlanInterpreter.advance(
                definition,
                queue.plan(planId).orElseThrow().cursor(),
                new Facts(true),
                new PlanInterpreter.ActionResult.None());
        var emitted = assertInstanceOf(PlanInterpreter.Event.EmitAction.class, transition.event());
        long jobId = queue.addJob(planId, emitted.step()).id();
        queue.updatePlanCursor(planId, transition.cursor().withPendingJob(jobId));

        PlanRecord restored = QueueSave.decode(QueueSave.encode(queue, 0), QueueLimits.DEFAULTS)
                .orElseThrow()
                .queue()
                .plan(planId)
                .orElseThrow();
        assertEquals(Map.of("step 1", true), restored.cursor().selectedBranches());
        assertEquals(Map.of("step 1 → then #1", 1), restored.cursor().repeatIterations());
        assertEquals("step 1 → then #1 → repeat → step 1", restored.cursor().pendingActionPath());
        assertEquals("go_to", restored.cursor().pendingAction().tool());
        assertEquals(jobId, restored.cursor().pendingJobId());
        var resumed = PlanInterpreter.advance(
                restored.definition(), restored.cursor(), new Facts(false), new PlanInterpreter.ActionResult.None());
        assertEquals(
                "step 1 → then #1 → repeat → step 1",
                assertInstanceOf(PlanInterpreter.Event.EmitAction.class, resumed.event())
                        .path());
    }

    @Test
    void anEditedWaitingStepLoadsWithItsArgumentsAndTheRestOfThePlan() {
        PlanDefinition definition = new PlanDefinition(List.of(new PlanNode.Conditional(
                new Guard.FluidAhead(),
                List.of(new PlanNode.Repeat(
                        List.of(new PlanNode.Action(goToStep(1, 2, 3))), new Guard.TimeElapsed(100), 3)),
                List.of(new PlanNode.Action(goToStep(9, 9, 9))))));
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long planId = queue.addStructuredPlan(definition, PlanOptions.DEFAULT);
        var transition = PlanInterpreter.advance(
                definition,
                queue.plan(planId).orElseThrow().cursor(),
                new Facts(true),
                new PlanInterpreter.ActionResult.None());
        long jobId = queue.addJob(
                        planId,
                        assertInstanceOf(PlanInterpreter.Event.EmitAction.class, transition.event())
                                .step())
                .id();
        queue.updatePlanCursor(planId, transition.cursor().withPendingJob(jobId));
        Job other = queue.addDirect(waitStep());

        assertTrue(queue.updateArgs(jobId, goToStep(4, 5, 6).args(), null, true).ok());
        assertEquals(
                goToStep(4, 5, 6).args(),
                queue.plan(planId).orElseThrow().cursor().pendingAction().args());

        JobQueue loaded = QueueSave.decode(QueueSave.encode(queue, 0), QueueLimits.DEFAULTS)
                .orElseThrow()
                .queue();
        PlanCursor cursor = loaded.plan(planId).orElseThrow().cursor();
        assertEquals(goToStep(4, 5, 6).args(), loaded.job(jobId).orElseThrow().args());
        assertEquals(goToStep(4, 5, 6).args(), cursor.pendingAction().args());
        assertEquals("step 1 → then #1 → repeat → step 1", cursor.pendingActionPath());
        assertEquals(Map.of("step 1", true), cursor.selectedBranches());
        assertTrue(loaded.job(other.id()).isPresent(), "an unrelated job survives the edit");
        assertTrue(loaded.holdNotices().isEmpty());

        // The edit reached the admitted step; the next repeat iteration still runs the plan as written.
        var resumed = PlanInterpreter.advance(
                loaded.plan(planId).orElseThrow().definition(),
                cursor,
                new Facts(true),
                new PlanInterpreter.ActionResult.Succeeded());
        assertEquals(
                goToStep(1, 2, 3).args(),
                assertInstanceOf(PlanInterpreter.Event.EmitAction.class, resumed.event())
                        .step()
                        .args());
    }

    @Test
    void aLegacySaveWhoseEditedArgumentsMissedTheCursorLoadsTheJobValues() {
        PlanDefinition definition = oneActionPlan();
        // The cursor as it was written before the edit.
        JobQueue before = new JobQueue(QueueLimits.DEFAULTS);
        long beforePlan = before.addStructuredPlan(definition, PlanOptions.DEFAULT);
        var beforeTransition = emit(before, beforePlan, definition);
        long beforeJob =
                before.addJob(beforePlan, emittedStep(beforeTransition)).id();
        before.updatePlanCursor(beforePlan, beforeTransition.cursor().withPendingJob(beforeJob));
        // The same queue after an edit: the job carries the new arguments, and so does its cursor.
        JobQueue after = new JobQueue(QueueLimits.DEFAULTS);
        long afterPlan = after.addStructuredPlan(definition, PlanOptions.DEFAULT);
        var afterTransition = emit(after, afterPlan, definition);
        long afterJob = after.addJob(afterPlan, emittedStep(afterTransition)).id();
        after.updatePlanCursor(afterPlan, afterTransition.cursor().withPendingJob(afterJob));
        assertTrue(after.updateArgs(afterJob, goToStep(7, 8, 9).args()).ok());

        // Splice the old cursor back in, which is the shape a save written before the fix has.
        JsonObject saved = QueueSave.encode(after, 0);
        JsonObject oldCursor = QueueSave.encode(before, 0)
                .getAsJsonArray("plans")
                .get(0)
                .getAsJsonObject()
                .getAsJsonObject("cursor");
        saved.getAsJsonArray("plans").get(0).getAsJsonObject().add("cursor", oldCursor);

        JobQueue loaded =
                QueueSave.decode(saved, QueueLimits.DEFAULTS).orElseThrow().queue();

        assertEquals(goToStep(7, 8, 9).args(), loaded.job(1).orElseThrow().args());
        assertEquals(
                goToStep(7, 8, 9).args(),
                loaded.plan(1).orElseThrow().cursor().pendingAction().args());
        assertTrue(loaded.holdNotices().isEmpty());
    }

    @Test
    void aSavedContinuationThatNoLongerMatchesItsToolBlocksOnlyThatPlan() {
        PlanDefinition definition = oneActionPlan();
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long planId = queue.addStructuredPlan(definition, PlanOptions.DEFAULT);
        var transition = emit(queue, planId, definition);
        long jobId = queue.addJob(planId, emittedStep(transition)).id();
        queue.updatePlanCursor(planId, transition.cursor().withPendingJob(jobId));
        Job other = queue.addDirect(goToStep(1, 2, 3));

        JsonObject saved = QueueSave.encode(queue, 0);
        saved.getAsJsonArray("plans")
                .get(0)
                .getAsJsonObject()
                .getAsJsonObject("cursor")
                .getAsJsonObject("pendingAction")
                .addProperty("tool", "go_to");

        JobQueue loaded =
                QueueSave.decode(saved, QueueLimits.DEFAULTS).orElseThrow().queue();

        assertTrue(loaded.plan(planId).isEmpty(), "the poisoned plan is withdrawn");
        assertTrue(loaded.archives().stream().anyMatch(a -> a.id() == planId));
        assertTrue(loaded.job(other.id()).isPresent(), "unrelated work is kept");
        assertEquals(1, loaded.holdNotices().size());
        assertTrue(loaded.holdNotices().getFirst().contains("plan #" + planId));
    }

    @Test
    void anEditThatNeverReachedItsCursorStillRoundTripsThroughThePlan() {
        PlanDefinition definition = oneActionPlan();
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long planId = queue.addStructuredPlan(definition, PlanOptions.DEFAULT);
        var transition = emit(queue, planId, definition);
        long jobId = queue.addJob(planId, emittedStep(transition)).id();
        queue.updatePlanCursor(planId, transition.cursor().withPendingJob(jobId));

        JsonObject first = new JsonObject();
        first.addProperty("x", 1);
        JsonObject second = new JsonObject();
        second.addProperty("x", 2);
        assertTrue(queue.updateArgs(jobId, first).ok());
        assertTrue(queue.updateArgs(jobId, second).ok());

        JobQueue loaded = QueueSave.decode(QueueSave.encode(queue, 0), QueueLimits.DEFAULTS)
                .orElseThrow()
                .queue();
        assertEquals(second, loaded.job(jobId).orElseThrow().args());
        assertEquals(
                second,
                loaded.plan(planId).orElseThrow().cursor().pendingAction().args());
    }

    @Test
    void holdsRoundTripUnderTheirOwnScope() {
        JobQueue queue = queueWithConditionalPlanAndDirectJob();
        queue.setHold(HoldKey.plan(1), QueueHold.pause("plan paused"));
        queue.setHold(HoldKey.job(1), QueueHold.defer("job deferred", queue.clock() + 30, null));

        JobQueue loaded = QueueSave.decode(QueueSave.encode(queue, 0), QueueLimits.DEFAULTS)
                .orElseThrow()
                .queue();

        assertEquals("plan paused", loaded.hold(HoldKey.plan(1)).orElseThrow().reason());
        assertEquals("job deferred", loaded.hold(HoldKey.job(1)).orElseThrow().reason());
        assertEquals(2, loaded.holds().size());
        assertTrue(loaded.holdNotices().isEmpty(), "a scoped save needs no notice");
    }

    @Test
    void aLegacyHoldOnANumberOnlyOneTargetOwnsKeepsItsScope() {
        JobQueue jobOnly = new JobQueue(QueueLimits.DEFAULTS);
        jobOnly.addDirect(waitStep());
        jobOnly.setHold(HoldKey.job(1), QueueHold.pause("job paused"));
        JobQueue loadedJob = QueueSave.decode(legacyHolds(QueueSave.encode(jobOnly, 0)), QueueLimits.DEFAULTS)
                .orElseThrow()
                .queue();
        assertEquals("job paused", loadedJob.hold(HoldKey.job(1)).orElseThrow().reason());
        assertTrue(loadedJob.hold(HoldKey.plan(1)).isEmpty());
        assertTrue(loadedJob.holdNotices().isEmpty());

        JobQueue planOnly = new JobQueue(QueueLimits.DEFAULTS);
        planOnly.addStructuredPlan(oneActionPlan(), PlanOptions.DEFAULT);
        planOnly.setHold(HoldKey.plan(1), QueueHold.pause("plan paused"));
        JobQueue loadedPlan = QueueSave.decode(legacyHolds(QueueSave.encode(planOnly, 0)), QueueLimits.DEFAULTS)
                .orElseThrow()
                .queue();
        assertEquals(
                "plan paused", loadedPlan.hold(HoldKey.plan(1)).orElseThrow().reason());
        assertTrue(loadedPlan.hold(HoldKey.job(1)).isEmpty());
        assertTrue(loadedPlan.holdNotices().isEmpty());
    }

    @Test
    void aLegacyHoldOnAnAmbiguousNumberHoldsBothAndTellsTheOwner() {
        JobQueue queue = queueWithConditionalPlanAndDirectJob();
        queue.setHold(HoldKey.job(1), QueueHold.pause("kept"));

        JobQueue loaded = QueueSave.decode(legacyHolds(QueueSave.encode(queue, 0)), QueueLimits.DEFAULTS)
                .orElseThrow()
                .queue();

        assertTrue(loaded.hold(HoldKey.plan(1)).isPresent(), "plan #1 keeps the hold");
        assertTrue(loaded.hold(HoldKey.job(1)).isPresent(), "job #1 keeps the hold too");
        assertEquals(1, loaded.holdNotices().size());
        String notice = loaded.holdNotices().getFirst();
        assertTrue(notice.contains("plan #1") && notice.contains("job #1"), notice);
        assertTrue(QueueText.show(loaded, new Facts(false), null, 10, false).contains("[paused (kept)]"));
    }

    @Test
    void oneCorruptHoldRowDoesNotDiscardTheQueue() {
        // Build the document through the real encoder so the job row is exactly what the queue writes, then break
        // only one hold row: the readable hold and the queue itself must survive.
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long id = queue.addDirect(waitStep()).id();
        queue.setHold(HoldKey.job(id), QueueHold.pause("owner asked"));
        JsonObject saved = QueueSave.encode(queue, 0);
        JsonArray holds = saved.getAsJsonArray("holds");
        JsonObject corrupt = new JsonObject();
        corrupt.addProperty("id", id);
        corrupt.addProperty("kind", "NOT_A_KIND");
        holds.add(corrupt);

        JobQueue loaded =
                QueueSave.decode(saved, QueueLimits.DEFAULTS).orElseThrow().queue();

        assertEquals(1, loaded.holds().size(), "the readable hold survives a corrupt sibling row");
        assertEquals(1, loaded.jobCount(), "the queue itself is not discarded with the bad row");
    }

    @Test
    void aLegacyHoldOnAMissingTargetIsDropped() {
        JsonObject saved = new JsonObject();
        saved.addProperty("clock", 0);
        saved.addProperty("nextJob", 1);
        saved.addProperty("nextPlan", 1);
        saved.addProperty("nextOrder", 100);
        saved.add("plans", new JsonArray());
        saved.add("jobs", new JsonArray());
        saved.add("archives", new JsonArray());
        saved.addProperty("active", 0);
        JsonArray holds = new JsonArray();
        JsonObject hold = new JsonObject();
        hold.addProperty("id", 9);
        hold.addProperty("kind", "PAUSE");
        hold.addProperty("reason", "stale");
        hold.addProperty("remaining", 0);
        holds.add(hold);
        saved.add("holds", holds);

        JobQueue loaded =
                QueueSave.decode(saved, QueueLimits.DEFAULTS).orElseThrow().queue();

        assertTrue(loaded.holds().isEmpty(), "a hold with no live target holds nothing");
        assertTrue(loaded.holdNotices().isEmpty());
    }

    /** Copies one queue document with its holds reset to the pre-scope shape. */
    private static JsonObject legacyHolds(JsonObject saved) {
        for (var e : saved.getAsJsonArray("holds")) e.getAsJsonObject().remove("scope");
        return saved;
    }

    /** A structured plan #1 with no jobs yet and a direct job #1: both counters name one. */
    private static JobQueue queueWithConditionalPlanAndDirectJob() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        queue.addStructuredPlan(oneActionPlan(), PlanOptions.DEFAULT);
        queue.addDirect(waitStep());
        return queue;
    }

    private static PlanDefinition oneActionPlan() {
        return new PlanDefinition(List.of(new PlanNode.Action(waitStep())));
    }

    /** Advances a fresh structured plan to its first emitted action. */
    private static PlanInterpreter.Transition emit(JobQueue queue, long planId, PlanDefinition definition) {
        return PlanInterpreter.advance(
                definition,
                queue.plan(planId).orElseThrow().cursor(),
                new Facts(false),
                new PlanInterpreter.ActionResult.None());
    }

    private static QueuedStep emittedStep(PlanInterpreter.Transition transition) {
        return assertInstanceOf(PlanInterpreter.Event.EmitAction.class, transition.event())
                .step();
    }

    private static QueuedStep goToStep(int x, int y, int z) {
        JsonObject args = new JsonObject();
        args.addProperty("x", x);
        args.addProperty("y", y);
        args.addProperty("z", z);
        return new QueuedStep("go_to", args, null, List.of(), GuardAction.WAIT, null, 1, List.of());
    }

    private static QueuedStep waitStep() {
        return new QueuedStep("wait", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of());
    }

    private record Facts(boolean fluidAhead) implements GuardFacts {
        @Override
        public int countItems(String id) {
            return 0;
        }

        @Override
        public int emptySlots() {
            return 0;
        }

        @Override
        public float healthFraction() {
            return 1;
        }

        @Override
        public int ownerDistance() {
            return 0;
        }

        @Override
        public int countBlocks(String id, int radius) {
            return 0;
        }

        @Override
        public String dimension() {
            return "minecraft:overworld";
        }

        @Override
        public long simulationTick() {
            return 0;
        }

        @Override
        public boolean fluidAhead() {
            return fluidAhead;
        }
    }

    /** A two-plan save whose first plan's cursor is then corrupted, so the second must still load. */
    private static String corruptCursor(JsonObject root, long planId, String field, int value) {
        for (var e : root.getAsJsonArray("plans")) {
            JsonObject plan = e.getAsJsonObject();
            if (plan.get("id").getAsLong() != planId) continue;
            JsonObject cursor = plan.getAsJsonObject("cursor");
            JsonArray stack = cursor.getAsJsonArray("stack");
            stack.get(0).getAsJsonObject().addProperty(field, value);
        }
        return root.toString();
    }

    @Test
    void aMalformedPlanRowDoesNotDiscardTheRest() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        PlanDefinition first = new PlanDefinition(List.of(new PlanNode.Action(
                new QueuedStep("jump", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of()))));
        PlanDefinition second = new PlanDefinition(List.of(new PlanNode.Action(
                new QueuedStep("stay", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of()))));
        long firstId = queue.addStructuredPlan(first, PlanOptions.DEFAULT);
        long secondId = queue.addStructuredPlan(second, PlanOptions.DEFAULT);
        JsonObject root = QueueSave.encode(queue, 0);
        for (var e : root.getAsJsonArray("plans")) {
            JsonObject plan = e.getAsJsonObject();
            if (plan.get("id").getAsLong() == firstId) plan.addProperty("priority", "high");
        }

        QueueSave.Decoded decoded = QueueSave.decode(root, QueueLimits.DEFAULTS).orElseThrow();

        assertTrue(decoded.queue().plan(firstId).isEmpty(), "the corrupt row is dropped alone");
        assertTrue(decoded.queue().plan(secondId).isPresent(), "the other plan still loads");
    }

    @Test
    void aDanglingBranchOrRepeatKeyIsolatesOnlyItsPlan() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        PlanDefinition conditional = new PlanDefinition(List.of(new PlanNode.Conditional(
                new Guard.OwnerOnline(),
                List.of(new PlanNode.Action(new QueuedStep(
                        "jump", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of()))),
                List.of())));
        PlanDefinition repeat = new PlanDefinition(List.of(new PlanNode.Repeat(
                List.of(new PlanNode.Action(new QueuedStep(
                        "stay", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of()))),
                new Guard.OwnerOnline(),
                3)));
        long conditionalId = queue.addStructuredPlan(conditional, PlanOptions.DEFAULT);
        long repeatId = queue.addStructuredPlan(repeat, PlanOptions.DEFAULT);
        JsonObject root = QueueSave.encode(queue, 0);
        for (var e : root.getAsJsonArray("plans")) {
            JsonObject plan = e.getAsJsonObject();
            JsonObject cursor = plan.getAsJsonObject("cursor");
            if (plan.get("id").getAsLong() == conditionalId) {
                cursor.getAsJsonObject("branches").addProperty("garbage", true);
            } else if (plan.get("id").getAsLong() == repeatId) {
                cursor.getAsJsonObject("repeats").addProperty("step 1", 9);
            }
        }

        QueueSave.Decoded decoded = QueueSave.decode(root, QueueLimits.DEFAULTS).orElseThrow();

        assertTrue(decoded.queue().plan(conditionalId).isEmpty(), "a dangling branch key drops its plan only");
        assertTrue(decoded.queue().plan(repeatId).isEmpty(), "a repeat count past its bound drops its plan only");
        assertTrue(
                decoded.queue().holdNotices().stream().anyMatch(notice -> notice.contains("#" + conditionalId)),
                "the owner is told which plan was dropped: " + decoded.queue().holdNotices());
    }

    @Test
    void aCorruptCursorIsolatesOnlyItsPlanAndTheRestOfTheQueueLoads() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        PlanDefinition first = new PlanDefinition(List.of(new PlanNode.Action(
                new QueuedStep("jump", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of()))));
        PlanDefinition second = new PlanDefinition(List.of(new PlanNode.Action(
                new QueuedStep("stay", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of()))));
        long firstId = queue.addStructuredPlan(first, PlanOptions.DEFAULT);
        long secondId = queue.addStructuredPlan(second, PlanOptions.DEFAULT);
        JsonObject root = QueueSave.encode(queue, 0);
        // A nextIndex past the sequence end is a shape no real interpreter produces.
        String corrupted = corruptCursor(root, firstId, "nextIndex", 99);

        QueueSave.Decoded decoded = QueueSave.decode(
                        com.google.gson.JsonParser.parseString(corrupted).getAsJsonObject(), QueueLimits.DEFAULTS)
                .orElseThrow();

        assertTrue(decoded.queue().plan(secondId).isPresent(), "the untouched plan still loads");
        assertTrue(decoded.queue().plan(firstId).isEmpty(), "the poisoned plan is withdrawn");
        assertTrue(
                decoded.queue().holdNotices().stream().anyMatch(notice -> notice.contains("#" + firstId)),
                "the owner is told which plan was dropped: " + decoded.queue().holdNotices());
    }

    @Test
    void aBadFrameRouteInASavedCursorNeverThrows() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        PlanDefinition definition = new PlanDefinition(List.of(new PlanNode.Conditional(
                new Guard.OwnerOnline(),
                List.of(new PlanNode.Action(new QueuedStep(
                        "jump", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of()))),
                List.of())));
        long planId = queue.addStructuredPlan(definition, PlanOptions.DEFAULT);
        JsonObject root = QueueSave.encode(queue, 0);
        for (var e : root.getAsJsonArray("plans")) {
            JsonObject plan = e.getAsJsonObject();
            if (plan.get("id").getAsLong() != planId) continue;
            JsonArray route = plan.getAsJsonObject("cursor")
                    .getAsJsonArray("stack")
                    .get(0)
                    .getAsJsonObject()
                    .getAsJsonArray("route");
            route.add(7);
            route.add(1);
        }

        QueueSave.Decoded decoded = QueueSave.decode(root, QueueLimits.DEFAULTS).orElseThrow();
        assertTrue(decoded.queue().plan(planId).isEmpty(), "a route outside the tree isolates the plan");
    }
}
