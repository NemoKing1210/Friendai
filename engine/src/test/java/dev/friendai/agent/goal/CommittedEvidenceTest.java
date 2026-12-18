package dev.friendai.agent.goal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.queue.CommittedEvent;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.GuardFacts;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CommittedEvidenceTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final CommittedEvent PORTAL =
            new CommittedEvent(CommittedEvent.Kind.PORTAL_ACTIVATED, OVERWORLD, 12, 64, -4, 100);

    private static final class Facts implements GuardFacts {
        final GoalBoard board;

        Facts(GoalBoard board) {
            this.board = board;
        }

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
            return OVERWORLD;
        }

        @Override
        public boolean committedEvent(String kind, String dimension, int x, int y, int z) {
            return board.hasCommitted(CommittedEvent.Kind.valueOf(kind), dimension, x, y, z);
        }
    }

    private static GoalBoard boardWithGoal() {
        GoalBoard board = new GoalBoard(3, 1);
        board.set("reactivate the End portal", List.of(), false, 0);
        return board;
    }

    @Test
    void anEventMatchesItsExactDimensionAndPointOnly() {
        GoalBoard board = boardWithGoal();
        long goal = board.primary().orElseThrow().id();
        assertTrue(board.recordCommitted(goal, PORTAL));
        assertTrue(board.hasCommitted(CommittedEvent.Kind.PORTAL_ACTIVATED, OVERWORLD, 12, 64, -4));
        assertFalse(board.hasCommitted(CommittedEvent.Kind.PORTAL_ACTIVATED, "minecraft:the_nether", 12, 64, -4));
        assertFalse(board.hasCommitted(CommittedEvent.Kind.PORTAL_ACTIVATED, OVERWORLD, 13, 64, -4));
        assertFalse(board.hasCommitted(CommittedEvent.Kind.DRAGON_DEFEATED, OVERWORLD, 12, 64, -4));
        assertTrue(board.recordCommitted(
                goal, new CommittedEvent(CommittedEvent.Kind.DRAGON_DEFEATED, "minecraft:the_end", 0, 0, 0, 9)));
        assertTrue(board.hasCommitted(CommittedEvent.Kind.DRAGON_DEFEATED, "minecraft:the_end", 0, 0, 0));
        assertFalse(board.hasCommitted(CommittedEvent.Kind.DRAGON_DEFEATED, OVERWORLD, 0, 0, 0));
    }

    @Test
    void theGuardParsesAndReadsTheRecordedEvent() {
        Guard guard = Guard.parse(
                        new Guard.Committed(CommittedEvent.Kind.PORTAL_ACTIVATED, OVERWORLD, 12, 64, -4).toJson())
                .orElseThrow();
        GoalBoard board = boardWithGoal();
        long goal = board.primary().orElseThrow().id();
        board.recordCommitted(goal, PORTAL);
        Facts facts = new Facts(board);

        assertTrue(guard.holds(facts));
        assertFalse(new Guard.Committed(CommittedEvent.Kind.PORTAL_ACTIVATED, "minecraft:the_nether", 12, 64, -4)
                .holds(facts));

        JsonObject json = new JsonObject();
        json.addProperty("type", "committed");
        json.addProperty("kind", "PORTAL_ACTIVATED");
        json.addProperty("dimension", OVERWORLD);
        json.addProperty("x", 12);
        json.addProperty("y", 64);
        json.addProperty("z", -4);
        assertTrue(Guard.parse(json).orElseThrow().holds(facts));
    }

    @Test
    void theRecordSurvivesAReloadAndExpiresWithItsGoalOrStage() {
        GoalBoard board = boardWithGoal();
        long goal = board.primary().orElseThrow().id();
        board.setStage(
                goal,
                new GoalStage(
                        "light the portal",
                        new Guard.Committed(CommittedEvent.Kind.PORTAL_ACTIVATED, OVERWORLD, 12, 64, -4)));
        board.recordCommitted(goal, PORTAL);

        GoalBoard reloaded = GoalSave.decode(GoalSave.encode(board), 3, 1).orElseThrow();
        assertTrue(reloaded.hasCommitted(CommittedEvent.Kind.PORTAL_ACTIVATED, OVERWORLD, 12, 64, -4));
        assertTrue(reloaded.find(goal).orElseThrow().stage() != null);

        // A stage that advances consumes the old stage's evidence.
        assertTrue(reloaded.advanceStage(goal, new Facts(reloaded)));
        assertFalse(reloaded.hasCommitted(CommittedEvent.Kind.PORTAL_ACTIVATED, OVERWORLD, 12, 64, -4));

        reloaded.recordCommitted(goal, PORTAL);
        assertTrue(reloaded.finish(goal, true, "done").ok());
        assertFalse(reloaded.hasCommitted(CommittedEvent.Kind.PORTAL_ACTIVATED, OVERWORLD, 12, 64, -4));
        GoalBoard afterFinish = GoalSave.decode(GoalSave.encode(reloaded), 3, 1).orElseThrow();
        assertFalse(afterFinish.hasCommitted(CommittedEvent.Kind.PORTAL_ACTIVATED, OVERWORLD, 12, 64, -4));
    }

    @Test
    void theSavedEvidenceStaysBounded() {
        GoalBoard board = new GoalBoard(3, 1);
        board.set("main", List.of(), false, 0);
        board.set("background", List.of(), true, 0);
        GoalBoard reloaded = GoalSave.decode(GoalSave.encode(board), 3, 1).orElseThrow();
        long goal = reloaded.primary().orElseThrow().id();
        for (int i = 0; i < 50; i++) {
            reloaded.recordCommitted(
                    goal, new CommittedEvent(CommittedEvent.Kind.PORTAL_ACTIVATED, OVERWORLD, i, 64, 0, i));
        }
        GoalBoard saved = GoalSave.decode(GoalSave.encode(reloaded), 3, 1).orElseThrow();
        assertTrue(
                saved.committedEvents().values().stream().mapToInt(List::size).sum() <= 8);
        assertEquals(Optional.of(1L), Optional.of((long) saved.committedEvents().size()));
    }

    @Test
    void aWorkResultCarriesExplicitEventsAndRejectsTooMany() {
        TaskWorkResult result = new TaskWorkResult(List.of(), "completed", "", "continue", List.of(PORTAL));
        assertEquals(List.of(PORTAL), result.committedEvents());
        assertThrows(
                IllegalArgumentException.class,
                () -> new TaskWorkResult(
                        List.of(), "completed", "", "continue", java.util.Collections.nCopies(17, PORTAL)));
        assertEquals(List.of(), new TaskWorkResult(List.of(), "completed", "", "continue").committedEvents());
        JsonObject parsed = JsonParser.parseString(PORTAL.toJson().toString()).getAsJsonObject();
        assertEquals(PORTAL, CommittedEvent.fromJson(parsed));
    }
}
