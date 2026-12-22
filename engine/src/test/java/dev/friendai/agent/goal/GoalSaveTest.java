package dev.friendai.agent.goal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.execution.queue.Guard;
import dev.friendai.foundation.companion.CompanionId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class GoalSaveTest {
    @Test
    void roundTripKeepsGoalsCriteriaGuardsAndLessons() {
        GoalBoard board = new GoalBoard(3, 3);
        long id = board.set(
                        "wood",
                        List.of(
                                new Criterion("12 logs", Optional.of(new Guard.HasItem("minecraft:oak_log", 12))),
                                new Criterion("tell the owner", Optional.empty())),
                        false,
                        7)
                .value()
                .id();
        board.linkPlan(id, 42);
        board.addLesson(id, "no axe");
        board.recordReplan(id);
        board.set("bg", List.of(), true, 8);

        GoalBoard back = GoalSave.decode(GoalSave.encode(board), 3, 3).orElseThrow();
        Goal goal = back.primary().orElseThrow();
        assertEquals("wood", goal.text());
        assertEquals(42, goal.planId());
        assertEquals(1, goal.replans());
        assertEquals(List.of("no axe"), goal.lessons());
        assertEquals(
                new Guard.HasItem("minecraft:oak_log", 12),
                goal.criteria().get(0).check().orElseThrow());
        assertTrue(goal.criteria().get(1).check().isEmpty());
        assertEquals(1, back.background().size());
        assertTrue(back.set("later", List.of(), true, 9).ok(), "ids and counters survive");
    }

    @Test
    void aBoardAtItsBoundsStillFitsWhatDecodeAccepts() {
        GoalBoard board = new GoalBoard(3, 3);
        for (int g = 0; g < 3; g++) {
            List<Criterion> criteria = new java.util.ArrayList<>();
            for (int c = 0; c < GoalBoard.MAX_CRITERIA; c++) {
                criteria.add(new Criterion("c".repeat(GoalBoard.MAX_TEXT), Optional.empty()));
            }
            long id = board.set("g".repeat(GoalBoard.MAX_TEXT), criteria, g > 0, g)
                    .value()
                    .id();
            for (int l = 0; l < GoalBoard.MAX_LESSONS; l++) {
                board.addLesson(id, "l".repeat(GoalBoard.MAX_LESSON_TEXT));
            }
        }
        for (int f = 0; f < GoalBoard.MAX_FINISHED; f++) {
            long id = board.set("f".repeat(GoalBoard.MAX_TEXT), List.of(), true, 100 + f)
                    .value()
                    .id();
            board.finish(id, true, "done");
        }

        String encoded = GoalSave.encode(board);

        assertTrue(encoded.length() <= 32 * 1024, "a board at its bounds must fit the decode cap: " + encoded.length());
        assertTrue(GoalSave.decode(encoded, 3, 3).isPresent(), "an encoded max board must decode");
    }

    @Test
    void aMalformedRetainedIdOrCounterDropsOnlyItself() {
        String saved = "{\"nextId\":\"many\",\"retained\":[\"bad\",5],\"goals\":["
                + "{\"id\":1,\"text\":\"wood\",\"status\":\"ACTIVE\",\"plan\":0,\"replans\":0,"
                + "\"created\":7,\"background\":false,\"lessons\":[],\"criteria\":[]}]}";

        GoalBoard back = GoalSave.decode(saved, 3, 3).orElseThrow();

        assertEquals("wood", back.primary().orElseThrow().text());
        assertTrue(back.retainedGoalIds().contains(5L), "the good retained id survives");
        assertTrue(back.set("later", List.of(), true, 9).ok(), "a broken counter cannot block new ids");
    }

    @Test
    void stageRoundTripsAndOlderOrBrokenStagesAreSimplyAbsent() {
        GoalBoard board = new GoalBoard(3, 3);
        long id = board.set("get iron", List.of(), false, 7).value().id();
        GoalStage stage = new GoalStage("carry 3 iron ingots", new Guard.HasItem("minecraft:iron_ingot", 3));
        board.setStage(id, stage);

        GoalBoard back = GoalSave.decode(GoalSave.encode(board), 3, 3).orElseThrow();
        assertEquals(stage, back.primary().orElseThrow().stage());
        assertTrue(GoalSave.encode(board).contains("\"stage\""));

        String old = "{\"nextId\":2,\"goals\":["
                + "{\"id\":1,\"text\":\"wood\",\"status\":\"ACTIVE\",\"plan\":0,\"replans\":0,"
                + "\"created\":7,\"background\":false,\"lessons\":[],\"criteria\":[{\"text\":\"12 logs\"}]}]}";
        assertNull(
                GoalSave.decode(old, 3, 3).orElseThrow().primary().orElseThrow().stage());

        String broken = old.replace(
                "\"created\":7,",
                "\"created\":7,\"stage\":{\"objective\":\"x\",\"done_when\":{\"type\":\"plan_done\",\"plan\":1}},");
        GoalBoard kept = GoalSave.decode(broken, 3, 3).orElseThrow();
        assertEquals("wood", kept.primary().orElseThrow().text(), "a broken stage must not discard the goal");
        assertNull(kept.primary().orElseThrow().stage());
    }

    @Test
    void brokenJsonDecodesToEmpty() {
        assertTrue(GoalSave.decode("{", 3, 3).isEmpty());
        assertTrue(GoalSave.decode(null, 3, 3).isEmpty());
        assertTrue(GoalSave.decode("not a save", 3, 3).isEmpty());
    }

    @Test
    void unknownVersionDecodesToEmpty() {
        assertTrue(GoalSave.decode("{\"version\":9}", 3, 3).isEmpty());
    }

    @Test
    void oversizedInputDecodesToEmpty() {
        String big = "{\"goals\":[],\"pad\":\"" + "x".repeat(40_000) + "\"}";
        assertTrue(GoalSave.decode(big, 3, 3).isEmpty());
    }

    @Test
    void roundTripKeepsTheDeadlineAndDefaultsItToZero() {
        GoalBoard board = new GoalBoard(3, 3);
        long due = 4_000 + 30 * GoalDeadline.TICKS_PER_MINUTE;
        board.set("wood", List.of(), false, 4_000, due);
        board.set("bg", List.of(), true, 4_000);

        GoalBoard back = GoalSave.decode(GoalSave.encode(board), 3, 3).orElseThrow();
        assertEquals(due, back.primary().orElseThrow().deadlineTick());
        assertEquals(0L, back.background().get(0).deadlineTick());
        assertTrue(GoalSave.encode(board).contains("\"deadline\":" + due));
        assertTrue(GoalSave.encode(board).contains("\"deadline\":0"), "a goal without a deadline still writes it");
    }

    @Test
    void aSaveFromBeforeTheDeadlineExistedDecodesToNoDeadline() {
        String old = "{\"nextId\":2,\"goals\":["
                + "{\"id\":1,\"text\":\"wood\",\"status\":\"ACTIVE\",\"plan\":0,\"replans\":0,"
                + "\"created\":7,\"background\":false,\"lessons\":[],\"criteria\":[{\"text\":\"12 logs\"}]}]}";
        GoalBoard back = GoalSave.decode(old, 3, 3).orElseThrow();
        assertEquals("wood", back.primary().orElseThrow().text());
        assertEquals(0L, back.primary().orElseThrow().deadlineTick());

        String negative = old.replace("\"created\":7,", "\"created\":7,\"deadline\":-50,");
        assertEquals(
                0L,
                GoalSave.decode(negative, 3, 3)
                        .orElseThrow()
                        .primary()
                        .orElseThrow()
                        .deadlineTick(),
                "a broken deadline never becomes a due date");
    }

    @Test
    void theOwnerOrderRoundTripsAndOlderSavesHaveNone() {
        GoalBoard board = new GoalBoard(3, 3);
        board.set("bring logs", List.of(), false, 7, 0, "give me 4 oak logs");

        GoalBoard back = GoalSave.decode(GoalSave.encode(board), 3, 3).orElseThrow();
        assertEquals("give me 4 oak logs", back.primary().orElseThrow().order());

        // A goal record written before the order field existed is still readable and simply carries no contract.
        String old = "{\"nextId\":2,\"goals\":["
                + "{\"id\":1,\"text\":\"wood\",\"status\":\"ACTIVE\",\"plan\":0,\"replans\":0,"
                + "\"created\":7,\"background\":false,\"lessons\":[],\"criteria\":[{\"text\":\"12 logs\"}]}]}";
        assertEquals(
                "",
                GoalSave.decode(old, 3, 3).orElseThrow().primary().orElseThrow().order());
    }

    @Test
    void buildSitesRoundTripAndOlderSavesHaveNone() {
        GoalBoard board = new GoalBoard(3, 3);
        long id = board.set("build a house", List.of(), false, 7, 0, "build a house")
                .value()
                .id();
        var site = new OrderIntent.BuildNeed("house", java.util.Set.of("floor", "walls"), 10, 64, -3);
        board.linkPlan(id, 42, List.of(site));

        GoalBoard back = GoalSave.decode(GoalSave.encode(board), 3, 3).orElseThrow();
        assertEquals(List.of(site), back.primary().orElseThrow().sites());

        String old = "{\"nextId\":2,\"goals\":["
                + "{\"id\":1,\"text\":\"wood\",\"status\":\"ACTIVE\",\"plan\":0,\"replans\":0,"
                + "\"created\":7,\"background\":false,\"lessons\":[],\"criteria\":[{\"text\":\"12 logs\"}]}]}";
        assertTrue(
                GoalSave.decode(old, 3, 3)
                        .orElseThrow()
                        .primary()
                        .orElseThrow()
                        .sites()
                        .isEmpty(),
                "a goal saved before build sites were kept has none");
    }

    @Test
    void theOwningCompanionOfThePlanRoundTripsAndOlderSavesHaveNone() {
        GoalBoard board = new GoalBoard(3, 3);
        long id = board.set("bring logs", List.of(), false, 7).value().id();
        CompanionId owner = CompanionId.create();
        board.linkPlan(id, 42, List.of(), owner);

        GoalBoard back = GoalSave.decode(GoalSave.encode(board), 3, 3).orElseThrow();
        assertEquals(owner, back.primary().orElseThrow().planOwner());
        assertTrue(GoalSave.encode(board).contains("\"planOwner\":\"" + owner + "\""));

        String old = "{\"nextId\":2,\"goals\":["
                + "{\"id\":1,\"text\":\"wood\",\"status\":\"ACTIVE\",\"plan\":42,\"replans\":0,"
                + "\"created\":7,\"background\":false,\"lessons\":[],\"criteria\":[{\"text\":\"12 logs\"}]}]}";
        assertNull(
                GoalSave.decode(old, 3, 3).orElseThrow().primary().orElseThrow().planOwner(),
                "a goal saved before the plan owner was kept names no body");
    }

    @Test
    void aBuildSiteKeepsTheWorldItWasMeasuredIn() {
        GoalBoard board = new GoalBoard(3, 3);
        long id = board.set("build a house", List.of(), false, 7, 0, "build a house")
                .value()
                .id();
        var site = new OrderIntent.BuildNeed("house", java.util.Set.of("floor"), 10, 64, -3, "minecraft:the_nether");
        board.linkPlan(id, 42, List.of(site));

        GoalBoard back = GoalSave.decode(GoalSave.encode(board), 3, 3).orElseThrow();
        assertEquals(
                List.of(site),
                back.primary().orElseThrow().sites(),
                "the world travels with the build site, so the same XYZ elsewhere proves nothing");
        assertTrue(GoalSave.encode(board).contains("\"dimension\":\"minecraft:the_nether\""));
        // A site written before the world was kept loads with no world and keeps the coordinate-only rule.
        String legacy = GoalSave.encode(board).replace(",\"dimension\":\"minecraft:the_nether\"", "");
        assertFalse(
                GoalSave.decode(legacy, 3, 3)
                        .orElseThrow()
                        .primary()
                        .orElseThrow()
                        .sites()
                        .getFirst()
                        .bindsDimension(),
                "a site saved before worlds were recorded reads as unbound");
    }

    @Test
    void aFinishedGoalIsSavedAndReadBackAsKeptEvidence() {
        GoalBoard board = new GoalBoard(3, 3);
        long id = board.set("wood", List.of(), false, 7).value().id();
        board.finish(id, true, "delivered");

        GoalBoard back = GoalSave.decode(GoalSave.encode(board), 3, 3).orElseThrow();
        assertTrue(back.all().isEmpty(), "a finished goal is not active after reload");
        assertEquals(List.of(id), back.finished().stream().map(Goal::id).toList());
        assertEquals(GoalStatus.DONE, back.finished().getFirst().status());
        // The id stays spent: a reloaded board must not hand the same number to new work.
        assertTrue(back.set("next", List.of(), false, 8).value().id() > id);
    }

    @Test
    void aRecordWrittenBeforeFinishedGoalsWereKeptStillLoads() {
        String old = "{\"nextId\":2,\"goals\":["
                + "{\"id\":1,\"text\":\"wood\",\"status\":\"DONE\",\"plan\":0,\"replans\":0,"
                + "\"created\":7,\"background\":false,\"lessons\":[],\"criteria\":[{\"text\":\"12 logs\"}]}]}";
        GoalBoard back = GoalSave.decode(old, 3, 3).orElseThrow();
        assertTrue(back.all().isEmpty());
        assertEquals(1, back.finished().size());
    }

    @Test
    void oneMalformedGoalOrSiteDoesNotDropTheWholeBoard() {
        GoalBoard board = new GoalBoard(3, 3);
        board.set("wood", List.of(), false, 7);
        board.set("bg", List.of(), true, 8);
        String good = GoalSave.encode(board);
        // Corrupt the first goal's status into a value the enum cannot hold; the second goal must still load.
        String corrupted = good.replaceFirst("\"status\":\"ACTIVE\"", "\"status\":\"NONSENSE\"");
        GoalBoard back = GoalSave.decode(corrupted, 3, 3).orElseThrow();
        assertTrue(
                back.background().size() >= 1 || back.primary().isPresent(),
                "at least one valid goal survives a corrupt sibling: " + corrupted);

        // A malformed site row is skipped without dropping the goal or the board.
        GoalBoard withSite = new GoalBoard(3, 3);
        long id = withSite.set("build", List.of(), false, 4).value().id();
        withSite.linkPlan(id, 7, List.of(new OrderIntent.BuildNeed("house", java.util.Set.of(), 1, 2, 3)));
        String sites = GoalSave.encode(withSite).replaceFirst("\"x\":1", "\"x\":\"bad\"");
        GoalBoard siteBack = GoalSave.decode(sites, 3, 3).orElseThrow();
        assertTrue(siteBack.primary().isPresent(), "a malformed site does not drop the goal or the board");
    }
}
