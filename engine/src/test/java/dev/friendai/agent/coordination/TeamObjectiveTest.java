package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.companion.CompanionId;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TeamObjectiveTest {
    @Test
    void complementaryBranchesWaitForVerifiedPrerequisitesAndNeverDoubleCredit() {
        TeamObjective objective = new TeamObjective(UUID.randomUUID(), "build a shelter");
        var gather = objective.add(TeamObjective.Role.GATHER, "gather 8 oak planks", null, 8);
        var build = objective.add(TeamObjective.Role.BUILD, "build the shelter", gather.id(), 4);
        CompanionId builder = CompanionId.create();
        var blocked = objective.admit(build.id(), builder, 9L);
        assertEquals(TeamObjective.State.BLOCKED, blocked.state());
        assertTrue(objective.ready().stream().anyMatch(b -> b.id().equals(gather.id())));
        assertTrue(objective.ready().stream().noneMatch(b -> b.id().equals(build.id())));

        objective.admit(gather.id(), CompanionId.create(), 8L);
        objective.verify(gather.id(), 5);
        objective.verify(gather.id(), 8);
        assertEquals(
                TeamObjective.State.VERIFIED, objective.verify(gather.id(), 8).state());
        assertTrue(objective.ready().stream().anyMatch(b -> b.id().equals(build.id())));

        objective.admit(build.id(), builder, 9L);
        assertEquals(1, objective.verifiedByRole().get(TeamObjective.Role.GATHER));
        objective.verify(build.id(), 4);
        assertTrue(objective.complete());
    }

    @Test
    void restoredBoardKeepsDependenciesProgressAndWorkers() {
        UUID owner = UUID.randomUUID();
        TeamObjective first = new TeamObjective(owner, "planks then build");
        var gather = first.add(TeamObjective.Role.GATHER, "gather logs", null, 2);
        var build = first.add(TeamObjective.Role.BUILD, "build", gather.id(), 1);
        CompanionId worker = CompanionId.create();
        first.admit(build.id(), worker, 9L);
        first.admit(gather.id(), CompanionId.create(), 8L);
        first.verify(gather.id(), 2);
        first.admit(build.id(), worker, 9L);

        TeamObjective restored = TeamObjective.restore(owner, "planks then build", first.branches());

        assertEquals(owner, restored.owner());
        assertEquals(2, restored.branches().size());
        var restoredGather = restored.branches().getFirst();
        var restoredBuild = restored.branches().get(1);
        assertEquals(TeamObjective.State.VERIFIED, restoredGather.state());
        assertEquals(2, restoredGather.verified());
        assertEquals(gather.id(), restoredBuild.prerequisite());
        assertEquals(worker, restoredBuild.worker());
        assertEquals(TeamObjective.State.ADMITTED, restoredBuild.state());
        assertFalse(restored.ready().stream().anyMatch(branch -> branch.id().equals(build.id())));
        assertEquals(
                TeamObjective.State.PENDING,
                restored.requeue(build.id()).state(),
                "an interrupted admitted branch returns to dispatch");
        assertTrue(restored.ready().stream().anyMatch(branch -> branch.id().equals(build.id())));
        assertThrows(
                IllegalArgumentException.class,
                () -> TeamObjective.restore(owner, "broken", java.util.List.of(restoredBuild)),
                "a restored prerequisite must exist earlier on the board");
    }

    @Test
    void externalAdmissionWaitsForPrerequisitesAndBindsTheWorker() {
        TeamObjective objective = new TeamObjective(UUID.randomUUID(), "hand over then place");
        var obtain = objective.add(TeamObjective.Role.CRAFT, "obtain", null, 2);
        var handover = objective.add(TeamObjective.Role.DELIVER, "hand over", obtain.id(), 2);
        CompanionId giver = CompanionId.create();
        assertEquals(
                TeamObjective.State.BLOCKED,
                objective.admitExternal(handover.id(), giver).state());
        objective.admit(obtain.id(), giver, 7L);
        objective.verify(obtain.id(), 2);
        var admitted = objective.admitExternal(handover.id(), giver);
        assertEquals(TeamObjective.State.ADMITTED, admitted.state());
        assertEquals(giver, admitted.worker());
        assertEquals(0L, admitted.jobId(), "an external branch has no local job id");
        objective.verify(handover.id(), 2);
        assertEquals(TeamObjective.State.VERIFIED, objective.branches().get(1).state());
    }

    @Test
    void ownerStopCancelsEveryOpenBranch() {
        TeamObjective objective = new TeamObjective(UUID.randomUUID(), "house");
        objective.add(TeamObjective.Role.BUILD, "build", null, 1);
        objective.stop();
        assertTrue(objective.stopped());
        assertFalse(objective.complete());
        assertTrue(objective.branches().stream().allMatch(b -> b.state() == TeamObjective.State.CANCELLED));
        assertTrue(objective.ready().isEmpty());
    }

    @Test
    void aPartialBranchStaysIncompleteAndHoldsItsDependent() {
        TeamObjective objective = new TeamObjective(UUID.randomUUID(), "logs then sticks");
        var gather = objective.add(TeamObjective.Role.GATHER, "gather 8 logs", null, 8);
        var craft = objective.add(TeamObjective.Role.CRAFT, "craft sticks", gather.id(), 4);
        CompanionId worker = CompanionId.create();
        objective.admit(gather.id(), worker, 8L);
        objective.admit(craft.id(), CompanionId.create(), 9L);

        // Only half of the requested logs were proven, so the branch is admitted, not verified.
        objective.verify(gather.id(), 4);

        assertEquals(
                TeamObjective.State.ADMITTED, objective.branches().getFirst().state());
        assertFalse(objective.complete(), "a partial branch cannot complete the objective");
        assertTrue(
                objective.ready().stream().noneMatch(b -> b.id().equals(craft.id())),
                "the dependent branch never becomes ready on an unverified quantity");
        assertEquals(TeamObjective.State.BLOCKED, objective.branches().get(1).state());
    }

    @Test
    void aBranchWithSeveralPredecessorsWaitsForEveryOne() {
        TeamObjective objective = new TeamObjective(UUID.randomUUID(), "gather, scout, then build");
        var gather = objective.add(TeamObjective.Role.GATHER, "gather logs", null, 8);
        var scout = objective.add(TeamObjective.Role.GATHER, "scout the site", null, 0);
        // Assembly joins both independent branches: it may start only after both verified.
        var build = objective.add(
                TeamObjective.Role.BUILD, "assemble", null, 1, java.util.List.of(gather.id(), scout.id()));

        CompanionId builder = CompanionId.create();
        objective.admit(gather.id(), CompanionId.create(), 1L);
        objective.admit(scout.id(), CompanionId.create(), 2L);

        // Only the gather branch is verified: the join must stay blocked.
        objective.verify(gather.id(), 8);
        assertEquals(
                TeamObjective.State.BLOCKED,
                objective.admit(build.id(), builder, 3L).state(),
                "the join waits for the second predecessor");

        // The scout branch verifies: now the join becomes ready.
        objective.verify(scout.id(), 1);
        assertTrue(
                objective.ready().stream().anyMatch(branch -> branch.id().equals(build.id())),
                "the join is ready once every predecessor verified");
        assertEquals(
                TeamObjective.State.ADMITTED,
                objective.admit(build.id(), builder, 3L).state());
    }

    @Test
    void malformedPrerequisitesAreRefusedInsteadOfLeavingABlockedBranch() {
        TeamObjective objective = new TeamObjective(UUID.randomUUID(), "build a shelter");
        var gather = objective.add(TeamObjective.Role.GATHER, "gather", null, 8);
        assertThrows(
                IllegalArgumentException.class,
                () -> objective.add(
                        TeamObjective.Role.BUILD, "build", null, 4, java.util.Arrays.asList(gather.id(), null)),
                "a null prerequisite would block the branch forever");
        assertThrows(
                IllegalArgumentException.class,
                () -> objective.add(
                        TeamObjective.Role.BUILD, "build", null, 4, java.util.List.of(gather.id(), gather.id())),
                "a duplicate prerequisite is refused");
        assertThrows(
                IllegalArgumentException.class,
                () -> objective.add(TeamObjective.Role.BUILD, "build", null, 4, java.util.List.of(UUID.randomUUID())),
                "an unknown prerequisite is refused");
    }

    @Test
    void aValidMultiJoinIsAccepted() {
        TeamObjective objective = new TeamObjective(UUID.randomUUID(), "assemble");
        var gather = objective.add(TeamObjective.Role.GATHER, "gather", null, 8);
        var craft = objective.add(TeamObjective.Role.CRAFT, "craft", null, 2);
        var build =
                objective.add(TeamObjective.Role.BUILD, "build", null, 1, java.util.List.of(gather.id(), craft.id()));
        assertEquals(java.util.List.of(gather.id(), craft.id()), build.prerequisites());
    }
}
