package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import dev.friendai.execution.TaskWorkResult;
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

    private static WorkTarget dataTarget(int n) {
        return new WorkTarget(OW, new Cell(n, 64, 0), List.of(new Cell(n, 64, 0)));
    }
}
