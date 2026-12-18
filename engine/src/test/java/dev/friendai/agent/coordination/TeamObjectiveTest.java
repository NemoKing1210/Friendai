package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
    void ownerStopCancelsEveryOpenBranch() {
        TeamObjective objective = new TeamObjective(UUID.randomUUID(), "house");
        objective.add(TeamObjective.Role.BUILD, "build", null, 1);
        objective.stop();
        assertTrue(objective.stopped());
        assertFalse(objective.complete());
        assertTrue(objective.branches().stream().allMatch(b -> b.state() == TeamObjective.State.CANCELLED));
        assertTrue(objective.ready().isEmpty());
    }
}
