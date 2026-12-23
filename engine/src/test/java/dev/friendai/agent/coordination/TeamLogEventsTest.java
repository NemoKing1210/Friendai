package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.diagnostics.LogEvents;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TeamLogEventsTest {
    @Test
    void refusedOfferAdmissionAndReceiptStayDistinct() {
        UUID owner = UUID.randomUUID();
        UUID worker = UUID.randomUUID();
        UUID assignment = UUID.randomUUID();
        CompanionId id = CompanionId.create();
        var refused = TeamLogEvents.assignment(
                owner, worker, "s", "team-1", "refused", assignment, id, 0L, "tree/1,2,3", "no_room", 4, 4);
        var admitted = TeamLogEvents.assignment(
                owner, worker, "s", "team-1", "admitted", assignment, id, 7L, "tree/1,2,3", "", 4, 4);
        var outcome = TeamLogEvents.outcome(owner, worker, "s", "team-1", assignment, id, 7L, "SUCCESS", 4, 3, 1, true);

        assertEquals(LogEvents.TEAM_ASSIGNMENT, refused.event());
        assertEquals("refused", refused.data().get("phase"));
        assertEquals("no_room", refused.data().get("reason"));
        assertEquals("admitted", admitted.data().get("phase"));
        assertEquals("7", admitted.data().get("job"));
        assertEquals(LogEvents.TEAM_OUTCOME, outcome.event());
        assertEquals("3", outcome.data().get("verified"));
        assertEquals("1", outcome.data().get("remaining"));
        assertEquals("true", outcome.data().get("blocked"));
        assertTrue(outcome.message().contains("3/4 verified"));
    }

    @Test
    void multiLineOutcomesNameTheirMeasuredItem() {
        UUID owner = UUID.randomUUID();
        UUID worker = UUID.randomUUID();
        UUID assignment = UUID.randomUUID();
        CompanionId id = CompanionId.create();

        var pickaxe = TeamLogEvents.outcome(
                owner,
                worker,
                "s",
                "team-1",
                assignment,
                id,
                13L,
                "success",
                1,
                1,
                0,
                false,
                "minecraft:stone_pickaxe");
        var axe = TeamLogEvents.outcome(
                owner, worker, "s", "team-1", assignment, id, 13L, "success", 1, 1, 0, false, "minecraft:stone_axe");

        assertEquals("minecraft:stone_pickaxe", pickaxe.data().get("item"));
        assertEquals("minecraft:stone_axe", axe.data().get("item"));
        assertTrue(pickaxe.message().contains("minecraft:stone_pickaxe"));
        assertNotEquals(pickaxe.message(), axe.message());
    }

    @Test
    void anOutcomeWithoutARequestedQuantityOmitsTheRatio() {
        UUID owner = UUID.randomUUID();
        UUID worker = UUID.randomUUID();
        UUID assignment = UUID.randomUUID();
        CompanionId id = CompanionId.create();
        var verifiedOnly =
                TeamLogEvents.outcome(owner, worker, "s", "team-1", assignment, id, 7L, "success", 0, 1, 0, false);
        var blockedNone =
                TeamLogEvents.outcome(owner, worker, "s", "team-1", assignment, id, 7L, "failed", 0, 0, 0, true);

        assertTrue(verifiedOnly.message().contains("1 verified"), verifiedOnly.message());
        assertTrue(!verifiedOnly.message().contains("/0"), verifiedOnly.message());
        assertTrue(blockedNone.message().contains("blocked"), blockedNone.message());
        assertTrue(!blockedNone.message().contains("verified"), blockedNone.message());
        assertTrue(!blockedNone.message().contains("0/0"), blockedNone.message());
    }

    @Test
    void handoffAndDependencyCarryBoundedIdentity() {
        UUID owner = UUID.randomUUID();
        UUID source = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        var handoff = TeamLogEvents.handoff(owner, source, target, "s", "team-2", "offered", "minecraft:bread", 3, "");
        var dependency = TeamLogEvents.dependency(
                owner, target, "s", "team-2", UUID.randomUUID(), "handoff:" + source, "waiting for delivery");
        assertEquals(source.toString(), handoff.data().get("from"));
        assertEquals(target.toString(), handoff.data().get("to"));
        assertEquals("3", handoff.data().get("count"));
        assertEquals("waiting", dependency.data().get("phase"));
        assertEquals("waiting for delivery", dependency.data().get("reason"));
    }
}
