package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.coordination.TeamAssignment.Assignment;
import dev.friendai.agent.coordination.TeamAssignment.Cell;
import dev.friendai.agent.coordination.TeamAssignment.Decision;
import dev.friendai.agent.coordination.TeamAssignment.Outcome;
import dev.friendai.agent.coordination.TeamAssignment.TeamOrder;
import dev.friendai.agent.coordination.TeamAssignment.WorkTarget;
import dev.friendai.agent.coordination.TeamAssignment.WorkerFacts;
import dev.friendai.agent.coordination.TeamAssignment.Workload;
import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobState;
import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** How one team order is split across eligible workers, and what the split may never do. */
final class TeamAssignmentTest {
    private static final String OW = "minecraft:overworld";

    private static CompanionId id(int n) {
        return new CompanionId(new UUID(0L, n));
    }

    /** A mature tree standing on its base: the trunk column plus its crown, ten logs. */
    private static WorkTarget tree(int x, int z) {
        List<Cell> logs = new ArrayList<>();
        for (int y = 64; y < 72; y++) logs.add(new Cell(x, y, z));
        logs.add(new Cell(x + 1, 72, z));
        logs.add(new Cell(x - 1, 72, z));
        return new WorkTarget(OW, new Cell(x, 64, z), logs);
    }

    private static WorkerFacts idle(int n, double distance) {
        return new WorkerFacts(id(n), true, false, false, distance, n, List.of());
    }

    private static final TeamOrder FELL = new TeamOrder(Workload.TREE_FELLING, 0);

    @Test
    void twoEligibleWorkersReceiveDisjointFootprints() {
        Decision decision =
                TeamAssignment.allocate(FELL, List.of(idle(1, 4), idle(2, 5)), List.of(tree(10, 10), tree(30, 10)));

        assertEquals(Decision.Kind.ASSIGNED, decision.kind());
        assertEquals(2, decision.assignments().size());
        Set<Cell> used = new HashSet<>();
        for (Assignment assignment : decision.assignments()) {
            for (Cell cell : assignment.target().footprint()) {
                assertTrue(used.add(cell), "a footprint block was assigned twice: " + cell);
            }
        }
        assertEquals(
                Set.of(id(1), id(2)),
                Set.of(
                        decision.assignments().get(0).worker(),
                        decision.assignments().get(1).worker()),
                "each worker takes exactly one tree");
        assertTrue(decision.unassigned().isEmpty(), "nothing is left when there are as many targets as workers");
    }

    @Test
    void aMiningTargetIsOneExactBlockAndTwoWorkersSplitTwoBlocks() {
        WorkTarget first = new WorkTarget(OW, new Cell(1, 2, 3), List.of(new Cell(1, 2, 3)));
        WorkTarget second = new WorkTarget(OW, new Cell(1, 2, 4), List.of(new Cell(1, 2, 4)));
        Decision decision = TeamAssignment.allocate(
                new TeamOrder(Workload.BLOCK_MINING, 2), List.of(idle(1, 4), idle(2, 5)), List.of(first, second));
        assertEquals(Decision.Kind.ASSIGNED, decision.kind());
        assertEquals(2, decision.assignments().size());
        assertTrue(!decision.assignments()
                .get(0)
                .target()
                .equals(decision.assignments().get(1).target()));
        assertEquals(
                Set.of(first.footprint().getFirst(), second.footprint().getFirst()),
                Set.of(
                        decision.assignments().get(0).target().footprint().getFirst(),
                        decision.assignments().get(1).target().footprint().getFirst()));
    }

    @Test
    void busyPausedAndDistantWorkersStayOut() {
        List<WorkerFacts> workers = List.of(
                new WorkerFacts(id(1), true, false, true, 3, 1, List.of()),
                new WorkerFacts(id(2), true, true, false, 3, 2, List.of()),
                new WorkerFacts(id(3), true, false, false, TeamAssignment.MAX_DISTANCE + 1, 3, List.of()),
                new WorkerFacts(id(4), false, false, false, 2, 4, List.of()));
        Decision decision = TeamAssignment.allocate(FELL, workers, List.of(tree(10, 10), tree(30, 10)));

        assertEquals(Decision.Kind.BLOCKED, decision.kind(), "an idle companion that stayed out was not idle");
        assertEquals("no-eligible-worker", decision.reason());
        assertEquals(2, decision.unassigned().size(), "both trees wait for an eligible worker");
    }

    @Test
    void anExistingClaimWinsAgainstASecondTeamOrder() {
        WorkTarget claimed = tree(10, 10);
        WorkerFacts first = new WorkerFacts(id(1), true, false, false, 3, 1, List.of(claimed));
        WorkerFacts second = idle(2, 3);

        Decision decision = TeamAssignment.allocate(FELL, List.of(first, second), List.of(claimed, tree(30, 10)));

        assertEquals(Decision.Kind.ASSIGNED, decision.kind());
        assertEquals(1, decision.assignments().size(), "only the unclaimed tree is handed out");
        assertEquals(id(2), decision.assignments().getFirst().worker());
        assertEquals(tree(30, 10), decision.assignments().getFirst().target());
        // The claimed tree is not unassigned: another live worker already holds it.
        assertFalse(decision.unassigned().contains(claimed), "a held target is not offered again");
    }

    @Test
    void unsupportedWorkUsesOneWorker() {
        Decision decision = TeamAssignment.allocate(
                new TeamOrder(Workload.UNSUPPORTED, 0),
                List.of(idle(1, 3), idle(2, 3)),
                List.of(dataTarget(1), dataTarget(2)));

        assertEquals(Decision.Kind.SINGLE_WORKER, decision.kind());
        assertEquals(1, decision.assignments().size(), "undivisible work never runs twice");
        assertEquals(
                dataTarget(2), decision.assignments().getFirst().target(), "the whole order keeps its last target");
        assertEquals(id(1), decision.assignments().getFirst().worker(), "the earliest worker takes the whole order");
    }

    @Test
    void overlappingFootprintsAreSerializedOnOneWorker() {
        WorkTarget left = new WorkTarget(OW, new Cell(0, 64, 0), List.of(new Cell(0, 64, 0), new Cell(1, 64, 0)));
        WorkTarget right = new WorkTarget(OW, new Cell(1, 64, 0), List.of(new Cell(1, 64, 0), new Cell(2, 64, 0)));
        Decision decision = TeamAssignment.allocate(FELL, List.of(idle(1, 3), idle(2, 3)), List.of(left, right));

        assertEquals(Decision.Kind.SINGLE_WORKER, decision.kind(), "touching footprints are never cut in parallel");
        assertEquals(2, decision.assignments().size());
        assertEquals(
                decision.assignments().get(0).worker(),
                decision.assignments().get(1).worker(),
                "the touching pair goes to one worker");
    }

    @Test
    void moreTargetsThanWorkersAreDealtInAStableOrderAndTheRestStaysUnassigned() {
        List<WorkTarget> targets = List.of(tree(10, 10), tree(20, 10), tree(30, 10), tree(40, 10), tree(50, 10));
        Decision decision = TeamAssignment.allocate(FELL, List.of(idle(2, 3), idle(1, 3)), targets);

        assertEquals(Decision.Kind.ASSIGNED, decision.kind());
        assertEquals(2, decision.assignments().size(), "one whole tree per worker, not a share of one");
        assertEquals(id(1), decision.assignments().get(0).worker(), "the earliest worker is dealt first");
        assertEquals(id(2), decision.assignments().get(1).worker());
        assertEquals(3, decision.unassigned().size(), "the targets beyond one per worker wait for a free worker");
    }

    @Test
    void aRepeatedDecisionGivesTheSameAssignmentIds() {
        List<WorkerFacts> workers = List.of(idle(1, 3), idle(2, 3));
        List<WorkTarget> targets = List.of(tree(10, 10), tree(30, 10));

        Decision first = TeamAssignment.allocate(FELL, workers, targets);
        Decision again = TeamAssignment.allocate(FELL, workers, targets);

        assertEquals(
                first.assignments().stream().map(Assignment::assignmentId).toList(),
                again.assignments().stream().map(Assignment::assignmentId).toList(),
                "a recheck after a restart reaches the same tokens");
    }

    @Test
    void summarizeCountsVerifiedOnceAndSeparatesBlockedWork() {
        TeamAssignment.AssignmentRef ref = new TeamAssignment.AssignmentRef(UUID.randomUUID(), id(1), 7);
        TeamAssignment.Report report = TeamAssignment.summarize(List.of(
                new Outcome(ref, "minecraft:oak_log", 10, 6, false),
                new Outcome(
                        new TeamAssignment.AssignmentRef(UUID.randomUUID(), id(2), 8),
                        "minecraft:oak_log",
                        10,
                        4,
                        true)));

        assertEquals(20, report.requested());
        assertEquals(10, report.verified());
        assertEquals(10, report.remaining());
        assertEquals(2, report.workers());
        assertEquals(1, report.blocked());
        assertFalse(report.complete(), "an order with blocked work is not complete");
    }

    @Test
    void aFullyVerifiedReportIsComplete() {
        TeamAssignment.AssignmentRef ref = new TeamAssignment.AssignmentRef(UUID.randomUUID(), id(1), 7);
        TeamAssignment.Report report =
                TeamAssignment.summarize(List.of(new Outcome(ref, "minecraft:oak_log", 10, 10, false)));

        assertTrue(report.complete());
        assertEquals(0, report.remaining());
    }

    @Test
    void successfulUnmeasuredWorkSettlesWithoutInventingAQuantityOrABlocker() {
        TeamAssignment.AssignmentRef ref = new TeamAssignment.AssignmentRef(UUID.randomUUID(), id(1), 7);

        TeamAssignment.Report ordinary =
                TeamAssignment.summarize(TeamAssignment.settled(ref, TaskDisposition.SUCCESS, null, false));
        assertTrue(ordinary.complete());
        assertEquals(0, ordinary.verified());
        assertEquals(1, ordinary.workers());
        assertEquals(0, ordinary.blocked());
        assertFalse(
                TeamAssignment.summarize(TeamAssignment.settled(ref, TaskDisposition.SUCCESS, null, true))
                        .complete(),
                "an exact-target assignment without a receipt cannot be claimed as complete");
    }

    @Test
    void oneBlockedAssignmentKeepsEveryMeasuredEffectButCountsTheBlockerOnce() {
        TeamAssignment.AssignmentRef ref = new TeamAssignment.AssignmentRef(UUID.randomUUID(), id(1), 7);
        TaskWorkResult receipt = new TaskWorkResult(
                List.of(
                        new TaskWorkResult.Line("minecraft:oak_log", 10, 6, TaskWorkResult.Evidence.CARRIED),
                        new TaskWorkResult.Line("minecraft:birch_log", 5, 0, TaskWorkResult.Evidence.HANDED_OVER)),
                "partial",
                "cannot reach the recipient",
                "meet closer to the recipient");

        List<Outcome> outcomes = TeamAssignment.settled(ref, TaskDisposition.FAILED, receipt, false);
        TeamAssignment.Report report = TeamAssignment.summarize(outcomes);
        assertEquals(6, report.verified());
        assertEquals(9, report.remaining());
        assertEquals(1, report.blocked());
        assertEquals(TaskWorkResult.Evidence.CARRIED, outcomes.getFirst().evidence());
        assertEquals(TaskWorkResult.Evidence.HANDED_OVER, outcomes.getLast().evidence());
        assertEquals("cannot reach the recipient", outcomes.getLast().blocker());
    }

    @Test
    void suitableCapableHealthyWorkersWinOverIncapableInjuredOrLoadedSiblings() {
        WorkTarget block = new WorkTarget(OW, new Cell(4, 64, 4), List.of(new Cell(4, 64, 4)));
        WorkerFacts capable = new WorkerFacts(id(2), true, false, false, 18, 2, List.of(), 3, 0, 100, 20, 0);
        WorkerFacts bareHands = new WorkerFacts(id(1), true, false, false, 2, 1, List.of(), 0, 0, 100, 20, 0);
        Decision mined = TeamAssignment.allocate(
                new TeamOrder(Workload.BLOCK_MINING, 1), List.of(bareHands, capable), List.of(block));
        assertEquals(capable.id(), mined.assignments().getFirst().worker(), "the pickaxe carrier gets the mining");

        WorkerFacts healthy = new WorkerFacts(id(3), true, false, false, 20, 3, List.of(), 2, 0, 100, 20, 0);
        WorkerFacts injured = new WorkerFacts(id(2), true, false, false, 2, 2, List.of(), 2, 0, 20, 20, 0);
        Decision healthyWins = TeamAssignment.allocate(
                new TeamOrder(Workload.BLOCK_MINING, 1), List.of(injured, healthy), List.of(block));
        assertEquals(healthy.id(), healthyWins.assignments().getFirst().worker(), "an injured body is deprioritized");

        WorkerFacts loaded = new WorkerFacts(id(1), true, false, false, 2, 1, List.of(), 2, 0, 100, 20, 3);
        WorkerFacts free = new WorkerFacts(id(2), true, false, false, 5, 2, List.of(), 2, 0, 100, 20, 0);
        Decision freeWins =
                TeamAssignment.allocate(new TeamOrder(Workload.BLOCK_MINING, 1), List.of(loaded, free), List.of(block));
        assertEquals(free.id(), freeWins.assignments().getFirst().worker(), "a lighter queue gets the next share");

        // Tree felling looks at the axe tier, not the pickaxe tier.
        WorkerFacts miner = new WorkerFacts(id(1), true, false, false, 2, 1, List.of(), 4, 0, 100, 20, 0);
        WorkerFacts lumberjack = new WorkerFacts(id(2), true, false, false, 6, 2, List.of(), 0, 2, 100, 20, 0);
        Decision felled = TeamAssignment.allocate(FELL, List.of(miner, lumberjack), List.of(tree(10, 10)));
        assertEquals(lumberjack.id(), felled.assignments().getFirst().worker(), "the axe carrier fells the tree");
    }

    @Test
    void partialWorkRecoversOnceOnAnEligibleSiblingOrEndsHonestlyBlocked() {
        TeamAssignment.AssignmentRef first = new TeamAssignment.AssignmentRef(UUID.randomUUID(), id(1), 7);
        TeamAssignment.Report partial = TeamAssignment.summarize(List.of(
                new Outcome(first, "minecraft:oak_log", 10, 6, false),
                new Outcome(first, "minecraft:oak_log", 4, 0, true)));
        List<WorkerFacts> siblings = List.of(idle(1, 4), idle(2, 5));

        TeamAssignment.RecoveryChoice reassign = TeamAssignment.recovery(partial, 1, siblings, id(1), false, 0);
        assertEquals(TeamAssignment.Recovery.REASSIGN, reassign.kind());
        assertEquals(id(2), reassign.worker());
        assertEquals(8, reassign.remaining(), "only the measured remainder is recovered");

        assertEquals(
                TeamAssignment.Recovery.BLOCKED,
                TeamAssignment.recovery(partial, 1, siblings, id(1), false, 1).kind(),
                "one bounded recovery wave");
        assertEquals(
                TeamAssignment.Recovery.BLOCKED,
                TeamAssignment.recovery(partial, 1, siblings, id(1), true, 0).kind(),
                "a stopped order never restarts");
        var onlyFailed = List.of(idle(1, 4));
        assertEquals(
                id(1),
                TeamAssignment.recovery(partial, 1, onlyFailed, id(1), false, 0).worker());
        assertEquals(
                TeamAssignment.Recovery.RETRY,
                TeamAssignment.recovery(partial, 1, onlyFailed, id(1), false, 0).kind());
        var busy = List.of(
                new WorkerFacts(id(1), true, true, false, 4, 1, List.of()),
                new WorkerFacts(id(2), true, false, true, 5, 2, List.of()));
        assertEquals(
                TeamAssignment.Recovery.BLOCKED,
                TeamAssignment.recovery(partial, 1, busy, id(1), false, 0).kind(),
                "no eligible worker keeps the blocker explicit");
        TeamAssignment.Report complete =
                TeamAssignment.summarize(List.of(new Outcome(first, "minecraft:oak_log", 10, 10, false)));
        assertEquals(
                TeamAssignment.Recovery.NONE,
                TeamAssignment.recovery(complete, 0, siblings, id(1), false, 0).kind());

        TeamAssignment.AssignmentRef retryRef = new TeamAssignment.AssignmentRef(UUID.randomUUID(), id(2), 9);
        List<Outcome> merged = TeamAssignment.merged(
                new Outcome(first, "minecraft:oak_log", 10, 6, true),
                new Outcome(retryRef, "minecraft:oak_log", 4, 4, false, TaskWorkResult.Evidence.PICKED_UP, ""));
        TeamAssignment.Report recovered = TeamAssignment.summarize(merged);
        assertEquals(10, recovered.requested(), "the original target stays the denominator");
        assertEquals(10, recovered.verified(), "verified work adds without double counting");
        assertTrue(recovered.complete());
        assertEquals(0, recovered.blocked());
    }

    @Test
    void aJobReceiptBecomesTheAssignmentOutcomeAndWorkersCountOnce() {
        TeamAssignment.AssignmentRef ref = new TeamAssignment.AssignmentRef(UUID.randomUUID(), id(1), 7);
        TaskWorkResult receipt = new TaskWorkResult(
                List.of(
                        new TaskWorkResult.Line("minecraft:oak_log", 10, 6, TaskWorkResult.Evidence.PICKED_UP),
                        new TaskWorkResult.Line("minecraft:birch_log", 5, 5, TaskWorkResult.Evidence.PICKED_UP)),
                "partial",
                "",
                "keep the remaining logs as they are");

        List<Outcome> outcomes = TeamAssignment.receipts(ref, receipt, false);
        TeamAssignment.Report report = TeamAssignment.summarize(outcomes);

        assertEquals(2, outcomes.size(), "one outcome per measured line");
        assertEquals(15, report.requested());
        assertEquals(11, report.verified());
        assertEquals(4, report.remaining());
        assertEquals(1, report.workers(), "one worker with two trees is still one worker");
    }

    @Test
    void onlyAKnownPartitionableToolIsDividedAndAnythingElseStaysWhole() {
        assertEquals(Workload.TREE_FELLING, Workload.ofTool("fell_tree"));
        assertEquals(Workload.TREE_FELLING, Workload.ofTool(" fell_tree "));
        assertEquals(Workload.BLOCK_MINING, Workload.ofTool("mine_block_at"));
        assertEquals(Workload.UNSUPPORTED, Workload.ofTool("mine_blocks"), "bulk mining does not partition targets");
        assertEquals(Workload.UNSUPPORTED, Workload.ofTool(null));

        Decision whole = TeamAssignment.allocate(
                new TeamOrder(Workload.ofTool("build_blueprint"), 0),
                List.of(idle(1, 3), idle(2, 3)),
                List.of(dataTarget(1), dataTarget(2)));
        assertEquals(Decision.Kind.SINGLE_WORKER, whole.kind(), "unknown work runs once, under one worker");
        assertEquals(1, whole.assignments().size());
    }

    /** The reserved target survives as long as the job row does: it is read back from the job's own arguments. */
    @Test
    void aReservedTargetIsRecoveredFromTheJobArgumentsThemselves() {
        WorkTarget original = tree(10, 10);
        Job job = jobWithTarget(original);
        assertEquals(original, TeamAssignment.targetOf(job), "the same token comes back from the same job row");
        assertEquals(
                TeamAssignment.assignmentId(id(1), original),
                TeamAssignment.assignmentId(id(1), TeamAssignment.targetOf(job)),
                "a recheck after a restart computes the assignment token it computed before");

        assertNull(TeamAssignment.targetOf(null));
        assertNull(
                TeamAssignment.targetOf(new Job(
                        1,
                        0,
                        "mine_blocks",
                        new com.google.gson.JsonObject(),
                        0,
                        false,
                        1,
                        dev.friendai.execution.queue.JobState.PENDING,
                        List.of(),
                        dev.friendai.execution.queue.GuardAction.WAIT,
                        dev.friendai.execution.queue.FailurePolicy.ASK,
                        1,
                        0,
                        List.of(),
                        "",
                        0)),
                "another tool carries no reserved target");
        assertNull(TeamAssignment.targetOf(jobWithTarget(null)), "a job without the argument carries nothing");
    }

    @Test
    void theFirstUnreservedTargetSkipsWhatAnyQueueAlreadyNames() {
        WorkTarget first = tree(10, 10);
        WorkTarget second = tree(30, 10);
        WorkTarget third = tree(50, 10);
        List<Job> workerA = List.of(jobWithTarget(first));
        List<Job> workerB = List.of(jobWithTarget(second));

        assertEquals(third, TeamAssignment.nextUnreserved(List.of(first, second, third), List.of(workerA, workerB)));
        assertNull(TeamAssignment.nextUnreserved(List.of(first, second), List.of(workerA, workerB)), "all settled");
        // A finished row still reserves its tree: a restart does not repeat it, and the next tree is the rest.
        assertEquals(third, TeamAssignment.nextUnreserved(List.of(first, second, third), List.of(workerA, workerB)));
        assertNull(TeamAssignment.nextUnreserved(null, List.of(workerA)), "no order carries no target");
    }

    private static Job jobWithTarget(WorkTarget target) {
        com.google.gson.JsonObject args = new com.google.gson.JsonObject();
        if (target != null) {
            com.google.gson.JsonObject t = new com.google.gson.JsonObject();
            t.addProperty("dimension", target.dimension());
            t.addProperty("base_x", target.base().x());
            t.addProperty("base_y", target.base().y());
            t.addProperty("base_z", target.base().z());
            com.google.gson.JsonArray logs = new com.google.gson.JsonArray();
            for (Cell cell : target.footprint()) {
                com.google.gson.JsonObject log = new com.google.gson.JsonObject();
                log.addProperty("x", cell.x());
                log.addProperty("y", cell.y());
                log.addProperty("z", cell.z());
                logs.add(log);
            }
            t.add("logs", logs);
            args.add("target", t);
        }
        return new Job(
                7,
                0,
                "fell_tree",
                args,
                0,
                false,
                1,
                dev.friendai.execution.queue.JobState.PENDING,
                List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                dev.friendai.execution.queue.FailurePolicy.ASK,
                1,
                0,
                List.of(),
                "",
                0);
    }

    @Test
    void theSpeakingCoordinatorIsTheEarliestEligibleBodyNotTheNearest() {
        List<TeamAssignment.Candidate> candidates = List.of(
                new TeamAssignment.Candidate(id(3), true, false, false, 30),
                new TeamAssignment.Candidate(id(1), true, false, false, 10),
                new TeamAssignment.Candidate(id(2), true, true, false, 5),
                new TeamAssignment.Candidate(id(4), false, false, false, 1));
        assertEquals(
                id(1), TeamAssignment.speakingCoordinator(candidates), "paused, down and later bodies do not speak");
        assertEquals(
                id(3),
                TeamAssignment.speakingCoordinator(List.of(candidates.get(0), candidates.get(2))),
                "the next eligible body takes over once the first is paused");
        assertNull(
                TeamAssignment.speakingCoordinator(List.of(candidates.get(2), candidates.get(3))),
                "nobody is eligible");
        assertNull(TeamAssignment.speakingCoordinator(null));
    }

    @Test
    void aSavedReservedJobIsRepeatedOnlyWhenNothingOfItWasMeasured() {
        TeamAssignment.AssignmentRef ref = new TeamAssignment.AssignmentRef(UUID.randomUUID(), id(1), 7);
        Job running = jobWithTarget(tree(10, 10));
        assertEquals(
                TeamAssignment.Resume.PENDING, TeamAssignment.resumeOf(running, List.of()), "the queue carries it");

        Job settled = settledJob(JobState.DONE, "felled 5 of 5 oak logs");
        assertEquals(
                TeamAssignment.Resume.REQUEUE,
                TeamAssignment.resumeOf(settled, List.of()),
                "a settled job that measured nothing may be queued again from its start");
        assertEquals(
                TeamAssignment.Resume.BLOCKED,
                TeamAssignment.resumeOf(settled, List.of(new Outcome(ref, "minecraft:oak_log", 5, 2, false))),
                "part of the work may have landed, so a repeat would harvest twice");
        assertEquals(
                TeamAssignment.Resume.FINISHED,
                TeamAssignment.resumeOf(settled, List.of(new Outcome(ref, "minecraft:oak_log", 5, 5, false))),
                "a fully verified row is proof it finished");
        assertEquals(TeamAssignment.Resume.PENDING, TeamAssignment.resumeOf(null, List.of()), "no row is no dismissal");
        Job stopped = settledJob(JobState.CANCELLED, Job.TEAM_STOPPED);
        assertEquals(
                TeamAssignment.Resume.STOPPED,
                TeamAssignment.resumeOf(stopped, List.of()),
                "the owner's team stop stays closed even when the row measured nothing");
        assertEquals(
                TeamAssignment.Resume.STOPPED,
                TeamAssignment.resumeOf(stopped, List.of(new Outcome(ref, "minecraft:oak_log", 5, 2, false))),
                "a stopped row is never re-queued, whatever it had measured");
    }

    private static Job settledJob(dev.friendai.execution.queue.JobState state, String result) {
        return settledJob(state, result, null);
    }

    private static Job settledJob(dev.friendai.execution.queue.JobState state, String result, WorkTarget target) {
        return new Job(
                8,
                0,
                "fell_tree",
                jobWithTarget(target).args(),
                0,
                false,
                1,
                state,
                List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                dev.friendai.execution.queue.FailurePolicy.ASK,
                1,
                1,
                List.of(),
                result,
                0);
    }

    @Test
    void aTeamStopClosesItsOwnAssignmentsAndLeavesOtherWorkOnTheSameBodyAlone() {
        Assignment mine = new Assignment(UUID.randomUUID(), id(1), tree(10, 10));
        Assignment other = new Assignment(UUID.randomUUID(), id(1), tree(30, 10));
        TeamAssignment.TeamStop stop = new TeamAssignment.TeamStop(List.of(), List.of(), 40).closing(mine);

        assertTrue(stop.closed(mine), "the stopped order is closed");
        assertFalse(stop.closed(other), "another order on the same body stays open");
        assertTrue(stop.touches(id(1)), "its worker is named, so it can be stopped without touching the other order");
        assertFalse(stop.touches(id(2)));
        assertEquals(40, stop.closedAtTick());
        assertEquals(stop, stop.closing(mine), "closing twice is the same fact");
    }

    @Test
    void aStopRequestNamesItsScopeAndAnAssignmentStopNeedsItsId() {
        assertEquals(
                TeamAssignment.StopRequest.Scope.ORDER,
                TeamAssignment.StopRequest.order().scope());
        assertEquals(null, TeamAssignment.StopRequest.order().assignmentId());
        UUID id = UUID.randomUUID();
        assertEquals(id, TeamAssignment.StopRequest.assignment(id).assignmentId());
        assertThrows(
                IllegalArgumentException.class,
                () -> new TeamAssignment.StopRequest(TeamAssignment.StopRequest.Scope.ASSIGNMENT, null),
                "an assignment stop without an assignment would stop nothing");
    }

    @Test
    void aRestartReconcilesAReservedJobAgainstTheWorldBeforeRepeatingIt() {
        WorkTarget target = tree(10, 10);
        java.util.List<Cell> reserved = target.footprint();
        Job queued = jobWithTarget(target);
        assertEquals(
                TeamAssignment.Reconcile.PENDING,
                TeamAssignment.reconcile(queued, list -> reserved, reserved.size()),
                "a queue still carrying the reservation simply keeps it");
        assertEquals(
                TeamAssignment.Reconcile.PARK,
                TeamAssignment.reconcile(queued, list -> List.of(), reserved.size()),
                "a reservation whose tree vanished while it was active is never reclaimed as its own success");
        // Nothing was measured and the whole reserved tree still stands: the reservation starts over.
        assertEquals(
                TeamAssignment.Reconcile.REPEAT,
                TeamAssignment.reconcile(
                        settledJob(JobState.FAILED, "could not reach", target), list -> reserved, reserved.size()),
                "unmeasured work restarts while every reserved log still stands");
        // The world lost one log of the reservation after an unmeasured attempt: a repeat is still safe, the task
        // only cuts what is left.
        assertEquals(
                TeamAssignment.Reconcile.REPEAT,
                TeamAssignment.reconcile(
                        settledJob(JobState.FAILED, "stopped", target),
                        list -> reserved.subList(1, reserved.size()),
                        reserved.size()),
                "an unmeasured attempt repeats safely even after part of the tree was taken by someone else");
        // Nothing of the tree is left standing: finishing it again would harvest nothing twice, so it is reclaimed.
        assertEquals(
                TeamAssignment.Reconcile.RECLAIM,
                TeamAssignment.reconcile(
                        settledJob(JobState.FAILED, "stopped", target), list -> List.of(), reserved.size()),
                "a reservation whose whole tree is gone is reclaimed instead of re-queued");
        // A guest felled an untouched part of a tree the worker never measured: still safe to repeat, the task walks
        // the reserved logs only.
        assertEquals(
                TeamAssignment.Reconcile.REPEAT,
                TeamAssignment.reconcile(
                        settledJob(JobState.CANCELLED, "owner stopped", target),
                        list -> reserved.subList(2, reserved.size()),
                        reserved.size()),
                "an owner's stop of work that measured nothing still repeats what stands");
        // A reserved job that measured a part of its own work is not repeated: it may have already landed.
        Job measured = settledJob(JobState.DONE, "felled 2 of 5 oak logs", target);
        TeamAssignment.AssignmentRef ref = new TeamAssignment.AssignmentRef(UUID.randomUUID(), id(1), measured.id());
        java.util.List<Outcome> partial = List.of(new Outcome(ref, "minecraft:oak_log", reserved.size(), 2, false));
        assertEquals(
                TeamAssignment.Reconcile.PARK,
                TeamAssignment.reconcile(measured, list -> reserved, reserved.size(), partial),
                "part of the work may have landed, so it is parked rather than repeated");
        assertEquals(
                TeamAssignment.Reconcile.FINISHED,
                TeamAssignment.reconcile(
                        measured,
                        list -> List.of(),
                        reserved.size(),
                        List.of(new Outcome(ref, "minecraft:oak_log", reserved.size(), reserved.size(), false))),
                "a fully measured reservation is proof it finished, whatever stands now");
        assertEquals(
                TeamAssignment.Reconcile.PARK,
                TeamAssignment.reconcile(
                        settledJob(JobState.CANCELLED, Job.TEAM_STOPPED, target), list -> reserved, reserved.size()),
                "the owner's team stop is never reopened, however much of the tree stands");
        // An unloaded chunk or another dimension cannot tell whether the tree stands: never reclaimed on a guess.
        assertEquals(
                TeamAssignment.Reconcile.PARK,
                TeamAssignment.reconcile(settledJob(JobState.FAILED, "stopped", target), list -> null, reserved.size()),
                "a world that cannot be read parks the reservation instead of reclaiming a tree nobody looked at");
        assertEquals(
                TeamAssignment.Reconcile.PARK,
                TeamAssignment.reconcile(settledJob(JobState.FAILED, "stopped", target), list -> reserved, 0),
                "a reservation that names no standing log of itself is rejected, not turned into an open search");
    }

    @Test
    void blockerLineNamesTheTeammateItemAndReasonForUnfinishedOutcomes() {
        TeamAssignment.AssignmentRef ref = new TeamAssignment.AssignmentRef(UUID.randomUUID(), id(1), 7L);
        Outcome blocked = new Outcome(ref, "minecraft:stone_axe", 1, 0, true, null, "no stone nearby");
        assertEquals(
                "Jadevale: 0/1 minecraft:stone_axe blocked — no stone nearby",
                TeamAssignment.blockerLine("Jadevale", blocked));
        Outcome partial = new Outcome(ref, "minecraft:oak_log", 4, 2, false);
        assertEquals("Jadevale: 2/4 minecraft:oak_log unfinished", TeamAssignment.blockerLine("Jadevale", partial));
        Outcome finished = new Outcome(ref, "minecraft:oak_log", 4, 4, false);
        assertEquals("", TeamAssignment.blockerLine("Jadevale", finished), "a verified outcome is not a blocker");
    }

    @Test
    void blockerLineIsBoundedForLongReasons() {
        TeamAssignment.AssignmentRef ref = new TeamAssignment.AssignmentRef(UUID.randomUUID(), id(1), 7L);
        Outcome blocked = new Outcome(ref, "minecraft:stone_axe", 1, 0, true, null, "x".repeat(400));
        String line = TeamAssignment.blockerLine("Jadevale", blocked);
        assertTrue(line.length() <= TeamAssignment.MAX_BLOCKER_LINE, "blocker line is bounded: " + line.length());
        assertTrue(line.startsWith("Jadevale: 0/1 minecraft:stone_axe blocked"), line);
    }

    private static WorkTarget dataTarget(int n) {
        return new WorkTarget(OW, new Cell(n, 64, 0), List.of(new Cell(n, 64, 0)));
    }

    @Test
    void theWorkerNearestItsTargetIsChosenFirst() {
        // Worker 1 ranks first by owner distance (0) but stands beside the far tree; worker 2 is further from the owner
        // yet right beside the near tree. Ranking by owner distance alone would give worker 1 the first group in list
        // order (the near tree) and force it to walk; predicted completion must give each worker the tree it can cut
        // soonest, so worker 2 must receive the near tree.
        WorkerFacts first = new WorkerFacts(
                id(1),
                true,
                false,
                false,
                0.0,
                1,
                List.of(),
                3,
                3,
                100,
                20,
                0,
                java.util.Map.of(),
                new Cell(35, 64, 10));
        WorkerFacts second = new WorkerFacts(
                id(2),
                true,
                false,
                false,
                6.0,
                2,
                List.of(),
                3,
                3,
                100,
                20,
                0,
                java.util.Map.of(),
                new Cell(10, 64, 10));

        Decision decision = TeamAssignment.allocate(FELL, List.of(first, second), List.of(tree(10, 10), tree(30, 10)));

        assertEquals(Decision.Kind.ASSIGNED, decision.kind(), decision.reason());
        Assignment toSecond = decision.assignments().stream()
                .filter(assignment -> assignment.worker().equals(id(2)))
                .findFirst()
                .orElseThrow(() -> new AssertionError("worker 2 took nothing: " + decision.assignments()));
        assertEquals(new Cell(10, 64, 10), toSecond.target().base(), "worker 2 takes the tree beside it");
        Assignment toFirst = decision.assignments().stream()
                .filter(assignment -> assignment.worker().equals(id(1)))
                .findFirst()
                .orElseThrow(() -> new AssertionError("worker 1 took nothing: " + decision.assignments()));
        assertEquals(new Cell(30, 64, 10), toFirst.target().base(), "worker 1 takes the tree beside it");
    }
}
