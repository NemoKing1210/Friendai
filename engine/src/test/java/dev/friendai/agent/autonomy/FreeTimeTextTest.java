package dev.friendai.agent.autonomy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FreeTimeTextTest {
    @Test
    void oldAutomaticBlockersStayOutOfConversation() {
        assertTrue(FreeTimeText.retiredNotice("friendai.freetime.stage_reached"));
        assertTrue(FreeTimeText.retiredNotice("friendai.freetime.shift_report.food_not_found"));
        assertTrue(FreeTimeText.retiredNotice("friendai.freetime.storage_full"));
        org.junit.jupiter.api.Assertions.assertFalse(FreeTimeText.retiredNotice("friendai.freetime.idle_start"));
    }

    @Test
    void offSaysNothing() {
        assertEquals("", FreeTimeText.stateLine(FreeTime.OFF, 0));
    }

    @Test
    void onNamesTheActivity() {
        var shift = new Shift(1, "get iron", List.of(), "", 3, 0, 0, false, NeedKind.GEAR);
        var state = new FreeTime(
                true, FreeTime.Origin.COMMAND, "", 60_000, shift, false, 2, List.of(), List.of(), Map.of(), List.of());
        assertEquals(
                "Free time: on for 12 min; current activity: get iron"
                        + " (purpose: gearing up; budget: 1 min; stops when the work finished)",
                FreeTimeText.stateLine(state, 60_000 + 12 * 60_000));
    }

    @Test
    void aShiftThatTheOwnerEndedNamesTheStop() {
        var state = new FreeTime(
                true,
                FreeTime.Origin.IDLE,
                "",
                0,
                null,
                false,
                3,
                List.of(
                        new ShiftRecord(
                                2,
                                "gather",
                                NeedKind.FARM,
                                false,
                                "the owner paused the work",
                                9,
                                ShiftStopWhen.OWNER_PAUSED),
                        new ShiftRecord(1, "chop wood", NeedKind.STOCK, true, "16 logs", 5)),
                List.of(),
                Map.of(),
                List.of());
        assertEquals(
                List.of("gather: failed, the owner paused the work [OWNER_PAUSED]", "chop wood: ok, 16 logs"),
                FreeTimeText.recent(state));
    }

    @Test
    void onBetweenShifts() {
        var state = new FreeTime(
                true, FreeTime.Origin.IDLE, "", 0, null, false, 2, List.of(), List.of(), Map.of(), List.of());
        assertEquals("Free time: on for 0 min; between activities", FreeTimeText.stateLine(state, 30_000));
    }

    @Test
    void theEndReportNamesThePurposeWhatItGotDoneAndTheStopCondition() {
        var shift = new Shift(1, "mine iron", List.of(), "", 42, 1000, 301_000, false, NeedKind.GEAR);
        assertEquals(
                "Free time: gearing up — mined 6 iron ore; the work finished.",
                FreeTimeText.endReport(shift, true, "mined 6 iron ore", ShiftStopWhen.DONE));
        assertEquals(
                "Free time: gearing up — the queue already holds mine_blocks iron_ore;"
                        + " the work no longer fitted the queue.",
                FreeTimeText.endReport(
                        shift, false, "the queue already holds mine_blocks iron_ore", ShiftStopWhen.WORK_CONFLICTS));
        assertEquals(
                "Free time: gearing up — ran out of time; the shift's budget ran out.",
                FreeTimeText.endReport(shift, false, "ran out of time", ShiftStopWhen.BUDGET_SPENT));
    }

    @Test
    void aReportDoesNotRepeatTheStopWhenTheReasonIsTheSame() {
        var shift = new Shift(1, "mine iron", List.of(), "", 42, 1000, 301_000, false, NeedKind.GEAR);
        assertEquals(
                "Free time: gearing up — the owner came back.",
                FreeTimeText.endReport(shift, false, "the owner came back", ShiftStopWhen.OWNER_BACK));
        assertEquals(
                "Free time: gearing up — done; the work finished.",
                FreeTimeText.endReport(shift, true, "", ShiftStopWhen.DONE));
        assertEquals(
                "Free time: gearing up — nothing came of it; the work finished.",
                FreeTimeText.endReport(shift, false, "", ShiftStopWhen.DONE));
    }

    @Test
    void knownFailureNoticesAreSpecificAndTranslated() {
        assertEquals(
                "friendai.freetime.shift_report.scaffold_needed",
                FreeTimeText.shiftFailureMessage(
                                "I need 1 blocks of dirt or cobblestone to climb the oak tree, I have 0 in 1 ticks")
                        .orElseThrow()
                        .key());
        assertEquals(
                "friendai.freetime.shift_report.food_not_found",
                FreeTimeText.shiftFailureMessage("I can't find any food here: no food in chests, no crops, no animals "
                                + "and no way to fish")
                        .orElseThrow()
                        .key());
        assertTrue(FreeTimeText.shiftFailureMessage("unrecognized failure").isEmpty());
    }

    @Test
    void aBuildThatNeededSupportSaysSo() {
        assertEquals(
                "friendai.freetime.shift_report.support_needed",
                FreeTimeText.shiftFailureMessage(
                                "-5 84 31 needs a block at -5 79 31 that the blueprint does not provide in 3 ticks")
                        .orElseThrow()
                        .key());
    }

    @Test
    void aPlaceThatStoppedTheWorkIsNamed() {
        var message = FreeTimeText.shiftFailureMessage("there is no clear side to climb the spruce tree at -1 80 46: "
                        + "the foot of the climb at -2 73 45 is inside the mine place \"mine\" (r=32) in 2 ticks")
                .orElseThrow();
        assertEquals("friendai.freetime.shift_report.place_protected", message.key());
        assertEquals(List.of("mine"), message.args());
    }

    @Test
    void aTreeThatCannotBeClimbedSaysSo() {
        assertEquals(
                "friendai.freetime.shift_report.tree_unreachable",
                FreeTimeText.shiftFailureMessage("there is no clear side to climb the spruce tree at -8 79 42: "
                                + "minecraft:dirt blocks the climb at -7 76 41 in 2 ticks")
                        .orElseThrow()
                        .key());
    }

    @Test
    void legacyAwayLinesBecomeStructuredFactsAndRetiredKeysAreDropped() {
        assertEquals(
                "routine \"morning\" failed: no pickaxe",
                FreeTimeText.awayFact(AwaySummary.addMessage(
                                        FreeTime.OFF,
                                        dev.friendai.foundation.text.UserMessage.of(
                                                "friendai.routine.failed", "morning", "no pickaxe"))
                                .away()
                                .getFirst())
                        .orElseThrow());
        assertEquals(
                "routine \"morning\" finished its run",
                FreeTimeText.awayFact(AwaySummary.addMessage(
                                        FreeTime.OFF,
                                        dev.friendai.foundation.text.UserMessage.of("friendai.routine.done", "morning"))
                                .away()
                                .getFirst())
                        .orElseThrow());
        assertEquals(
                "free-time wish \"build\" could not start",
                FreeTimeText.awayFact("free-time wish \"build\" could not start")
                        .orElseThrow());
        assertTrue(FreeTimeText.awayFact(AwaySummary.addMessage(
                                FreeTime.OFF,
                                dev.friendai.foundation.text.UserMessage.of("friendai.freetime.stage_reached"))
                        .away()
                        .getFirst())
                .isEmpty());
        assertEquals(
                "a literal fact line",
                FreeTimeText.awayFact("a literal fact line").orElseThrow());
        assertTrue(FreeTimeText.awayFact(" ").isEmpty());
        assertTrue(FreeTimeText.awayFact(null).isEmpty());
    }

    @Test
    void recentShiftsAreShortLines() {
        var state = new FreeTime(
                true,
                FreeTime.Origin.IDLE,
                "",
                0,
                null,
                false,
                3,
                List.of(
                        new ShiftRecord(2, "smelt iron", NeedKind.PROCESS, false, "no fuel", 9),
                        new ShiftRecord(1, "chop wood", NeedKind.STOCK, true, "16 logs", 5)),
                List.of(),
                Map.of(),
                List.of());
        assertEquals(List.of("smelt iron: failed, no fuel", "chop wood: ok, 16 logs"), FreeTimeText.recent(state));
    }

    @Test
    void aKnownShiftFailureBecomesAnEnglishAwayFact() {
        var line = FreeTimeText.shiftFailureMessage("a free-time shift stopped because storage is full")
                .orElseThrow();
        assertEquals(
                "a free-time shift stopped because storage was full",
                FreeTimeText.awayFailureFact(line, "storage is full"));
        var food = FreeTimeText.shiftFailureMessage(
                        "I can't find any food here: no food in chests, no crops, no animals and no way to fish")
                .orElseThrow();
        assertEquals(
                "a free-time shift stopped because no food was found nearby",
                FreeTimeText.awayFailureFact(food, "whatever"));
        assertEquals(
                "a free-time shift could not finish: something unexpected happened",
                FreeTimeText.awayFailureFact(
                        dev.friendai.foundation.text.UserMessage.of("unknown"), "something unexpected happened"));
    }

    @Test
    void anUnknownShiftFailureAwayFactStaysBounded() {
        String longSummary = "x".repeat(400);
        String fact = FreeTimeText.awayFailureFact(dev.friendai.foundation.text.UserMessage.of("unknown"), longSummary);
        assertTrue(fact.length() <= 200, "the away fact stays within one model line: " + fact.length());
    }
}
