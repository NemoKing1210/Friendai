package dev.friendai.agent.turn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ReplyGuardTest {
    private static final Set<String> TOOLS = Set.of("run_plan", "mine_block_at", "stay");

    private static String filter(String reply, boolean coordinatesAllowed, String lastSpoken) {
        return ReplyGuard.filter(reply, coordinatesAllowed, lastSpoken, TOOLS).orElse(null);
    }

    private static ReplyGuard.Filtered detailed(String reply, boolean coordinatesAllowed, String lastSpoken) {
        return ReplyGuard.filterDetailed(
                reply, coordinatesAllowed, lastSpoken == null ? List.of() : List.of(lastSpoken), TOOLS);
    }

    @Test
    void silenceNamesItsReason() {
        assertEquals(
                ReplyGuard.Silence.SENTINEL, detailed("[silent]", false, null).silence());
        assertEquals(
                ReplyGuard.Silence.TOOL_MARKUP,
                detailed("<tool_calls><invoke name=\"stay\"></invoke></tool_calls>", false, null)
                        .silence());
        assertEquals(ReplyGuard.Silence.EMPTY, detailed("   ", false, null).silence());
        assertEquals(
                ReplyGuard.Silence.REPEAT, detailed("Done.", false, "Done.").silence());
        assertEquals(
                java.util.Optional.of("Done."), detailed("Done.", false, null).text());
        assertNull(detailed("Done.", false, null).silence(), "a spoken line has no silence reason");
    }

    @Test
    void sentinelMeansSilence() {
        assertNull(filter("[silent]", false, null));
        assertNull(filter("  [SILENT]  ", false, null));
        assertNull(filter("`[silent]`", false, null));
    }

    @Test
    void sentinelInsideTextIsRemoved() {
        assertEquals("Done.", filter("Done. [silent]", false, null));
    }

    @Test
    void blankReplyIsSilence() {
        assertNull(filter("", false, null));
        assertNull(filter("   ", false, null));
    }

    @Test
    void parenthesisedCoordinatesAreStrippedWhenNotAsked() {
        assertEquals("The hive is nearby.", filter("The hive is nearby (1279 68 358).", false, null));
    }

    @Test
    void contextualCoordinatesAreStrippedWhenNotAsked() {
        assertEquals("The hive is nearby.", filter("The hive is nearby at 1279 68 358.", false, null));
        assertEquals("Улей рядом.", filter("Улей рядом на 1279 68 358.", false, null));
    }

    @Test
    void xyzCoordinatesAreStrippedWhenNotAsked() {
        assertEquals("The hive is nearby.", filter("The hive is nearby x=1279 y=68 z=358.", false, null));
    }

    @Test
    void coordinatesStayWhenThePlayerAsked() {
        assertEquals("The hive is at 1279 68 358.", filter("The hive is at 1279 68 358.", true, null));
        assertEquals("Coordinates: 1279 68 358.", filter("Coordinates: 1279 68 358.", true, null));
    }

    @Test
    void bareTripleIsNotTreatedAsCoordinates() {
        assertEquals("Wait 5 10 15 seconds.", filter("Wait 5 10 15 seconds.", false, null));
    }

    @Test
    void labelledCoordinatesAreStrippedWhenNotAsked() {
        assertEquals("Hive found.", filter("Hive found. Coordinates: 1279 68 358.", false, null));
        assertEquals("Hive found.", filter("Hive found. Location is 1279 68 358.", false, null));
        assertEquals("Found it.", filter("Found it. Your position is 1279 68 358.", false, null));
        assertEquals("Улей рядом.", filter("Улей рядом. Координаты: 1279 68 358.", false, null));
        assertNull(filter("Coordinates: 1279 68 358.", false, null));
    }

    @Test
    void coordinateQuestionsAreDetected() {
        assertTrue(ReplyGuard.playerAskedForCoordinates("where is the hive?"));
        assertTrue(ReplyGuard.playerAskedForCoordinates("где улей?"));
        assertTrue(ReplyGuard.playerAskedForCoordinates("give me the coordinates"));
        assertFalse(ReplyGuard.playerAskedForCoordinates("куда идём?"));
        assertFalse(ReplyGuard.playerAskedForCoordinates("привет"));
        assertFalse(ReplyGuard.playerAskedForCoordinates(null));
    }

    @Test
    void exactRepeatIsSilence() {
        assertNull(filter("Done.", false, "done"));
        assertEquals("Done again.", filter("Done again.", false, "Done."));
    }

    @Test
    void paraphraseOfARecentLineIsSilence() {
        assertNull(ReplyGuard.filter(
                        "Держи, три котлеты твои.",
                        false,
                        List.of("Даю тебе три жареные котлеты — три оставлю себе."),
                        TOOLS)
                .orElse(null));
        assertNull(ReplyGuard.filter(
                        "Here, the three cutlets are yours.",
                        false,
                        List.of("Something else first.", "I'm giving you three cutlets."),
                        TOOLS)
                .orElse(null));
    }

    @Test
    void aReplyWithNewInformationIsKept() {
        assertEquals(
                "Топливо закончилось, пять котлет остались в печи.",
                ReplyGuard.filter(
                                "Топливо закончилось, пять котлет остались в печи.",
                                false,
                                List.of("Жарю пять котлет на досках."),
                                TOOLS)
                        .orElse(null));
    }

    @Test
    void nullLastSpokenNeverSuppresses() {
        assertEquals("Done.", filter("Done.", false, null));
    }

    @Test
    void taskNumbersAndNamespacesAreRemoved() {
        assertEquals("mined oak_log.", filter("Task #47 mined minecraft:oak_log.", false, null));
    }

    @Test
    void underscoredToolNamesAreRemovedButOrdinaryWordsAreNot() {
        assertEquals("Calling now.", filter("Calling run_plan now.", false, null));
        assertEquals("I will stay here.", filter("I will stay here.", false, null));
    }

    @Test
    void cleanupLeavesNoDoubleSpacesOrDanglingPunctuation() {
        assertEquals("The hive is nearby.", filter("The hive is  nearby  (1279 68 358) .", false, null));
    }

    @Test
    void aToolCallTypedIntoTheMessageIsSilence() {
        String leaked = "\n\n<tool_calls>\n<invoke name=\"find_trees\">\n<parameter name=\"radius\">32</parameter>\n"
                + "<parameter name=\"limit\">5</parameter>\n</invoke>\n</tool_calls>";
        assertNull(filter(leaked, false, null));
    }

    @Test
    void textBesideALeakedToolCallSurvives() {
        assertEquals(
                "I'll look for trees.",
                filter(
                        "I'll look for trees.\n<tool_calls><invoke name=\"find_trees\">"
                                + "<parameter name=\"radius\">32</parameter></invoke></tool_calls>",
                        false,
                        null));
    }

    @Test
    void anUnterminatedLeakedCallTakesOnlyWhatFollowsIt() {
        assertEquals("No idea.", filter("No idea.<tool_call>\n{\"name\": \"stay\"}", false, null));
    }

    @Test
    void everyMeasuredToolCallDialectIsDropped() {
        assertNull(filter("<function=stay>{}</function>", false, null));
        assertNull(filter("<tool_call>{\"name\": \"stay\"}</tool_call>", false, null));
        assertNull(filter("<antml:invoke name=\"stay\"></antml:invoke>", false, null));
        assertNull(filter("<function_calls><invoke name=\"stay\"></invoke></function_calls>", false, null));
    }

    @Test
    void internalMachinerySentencesAreDroppedAndPlainOnesKept() {
        assertEquals(
                "I am gathering charcoal myself.",
                filter("The planner failed to repair plan #2. I am gathering charcoal myself.", false, null));
        assertEquals(
                "Собираю уголь сам.",
                filter("Планировщик не смог перепланировать план #7. Собираю уголь сам.", false, null));
        assertNull(filter("The planner repaired plan #9.", false, null));
        assertNull(filter("Работа с queue_edit не удалась.", false, null));
        assertEquals(
                ReplyGuard.Silence.INTERNAL,
                detailed("Планировщик ошибся.", false, null).silence());
    }

    @Test
    void ordinaryTalkAboutAPlanOrRepairIsKept() {
        assertEquals("I made a plan for the house.", filter("I made a plan for the house.", false, null));
        assertEquals(
                "I will repair the fence and plan the roof.",
                filter("I will repair the fence and plan the roof.", false, null));
    }

    @Test
    void chatTemplateTokensAreDropped() {
        assertEquals("Done.", filter("Done. <|im_end|>", false, null));
    }
}
