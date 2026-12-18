package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class TeamDependencyTest {
    @Test
    void aDeliveryReleasesOnlyItsVerifiedDependentAndCyclesAreRefused() {
        UUID owner = UUID.randomUUID();
        UUID gather = UUID.randomUUID();
        UUID craft = UUID.randomUUID();
        UUID build = UUID.randomUUID();
        TeamDependency graph = new TeamDependency();
        graph.add(gather, owner, "gather planks");
        graph.add(craft, owner, "craft pickaxe");
        graph.add(build, owner, "build shelter");
        graph.require(craft, gather);
        graph.require(build, craft);
        assertEquals(TeamDependency.State.WAITING, graph.state(build));
        assertThrows(IllegalArgumentException.class, () -> graph.require(gather, build));

        graph.markVerified(gather);
        assertTrue(graph.ready(craft));
        assertFalse(graph.ready(build));
        graph.markVerified(craft);
        assertEquals(TeamDependency.State.READY, graph.state(build));
    }

    @Test
    void failedPrerequisiteKeepsTheCausalBlockedRemainder() {
        UUID owner = UUID.randomUUID();
        UUID supplier = UUID.randomUUID();
        UUID dependent = UUID.randomUUID();
        TeamDependency graph = new TeamDependency();
        graph.add(supplier, owner, "deliver pickaxe");
        graph.add(dependent, owner, "mine iron");
        graph.require(dependent, supplier);
        graph.markBlocked(supplier, "donor had no pickaxe");
        assertEquals(TeamDependency.State.BLOCKED, graph.state(dependent));
        assertTrue(graph.nodes().stream().anyMatch(n -> n.blocker().contains("donor had no pickaxe")));
    }
}
