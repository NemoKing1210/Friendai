package dev.friendai.client.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.protocol.debug.ActionDebugView;
import java.util.List;
import org.junit.jupiter.api.Test;

class ActionDebugFormatterTest {
    private static final DebugLabelKeys.Translator TR = (key, args) -> {
        StringBuilder text = new StringBuilder(shortKey(key));
        for (Object arg : args) {
            text.append('|').append(arg);
        }
        return text.toString();
    };

    private static String shortKey(String key) {
        return key.replace("friendai.action_debug.", "a:")
                .replace("friendai.menu.", "m:")
                .replace("friendai.debug.", "d:");
    }

    private static List<String> texts(ActionDebugView.CompanionActivity a) {
        return ActionDebugFormatter.format(a, TR).stream()
                .map(ActionDebugFormatter.Line::text)
                .toList();
    }

    private static ActionDebugView.CompanionActivity activity(
            boolean thinking,
            String turnPhase,
            String task,
            String taskStatus,
            int waitingTicks,
            int waitingLimitTicks,
            String holdReason,
            String navState,
            int failedPlans,
            int routeStep,
            int routeTotal,
            List<String> upcoming,
            String freeTimeState,
            String freeTimeText,
            String combatAction,
            String combatReason,
            String targetAction,
            String targetDetail) {
        return new ActionDebugView.CompanionActivity(
                1,
                thinking,
                turnPhase,
                "",
                task,
                taskStatus,
                waitingTicks,
                waitingLimitTicks,
                holdReason,
                "",
                navState,
                failedPlans,
                "",
                "",
                routeStep,
                routeTotal,
                upcoming,
                freeTimeState,
                freeTimeText,
                "",
                combatAction,
                combatReason,
                targetAction,
                targetDetail,
                "");
    }

    @Test
    void showsIdleWhenNothingIsRunningOrExpected() {
        var idle = activity(false, "", "", "", -1, 0, "", "idle", 0, 0, 0, List.of(), "", "", "", "", "", "");

        List<ActionDebugFormatter.Line> lines = ActionDebugFormatter.format(idle, TR);

        assertEquals(1, lines.size());
        assertEquals("a:idle", lines.getFirst().text());
        assertEquals(ActionDebugFormatter.COLOR_DIM, lines.getFirst().color());
    }

    @Test
    void formatsTaskThinkingWaitAndTargetInPriorityOrder() {
        var a = new ActionDebugView.CompanionActivity(
                1,
                true,
                "waiting_reply",
                "mine four oak logs",
                "Mine 4 oak logs",
                "phase=searching",
                40,
                200,
                "manual_pause",
                "",
                "searching",
                2,
                "oak logs",
                "path oak logs: NO_PATH",
                0,
                0,
                List.of("mine_block_at"),
                "",
                "",
                "",
                "",
                "",
                "break",
                "Cut log",
                "");

        List<String> lines = texts(a);

        assertEquals(8, lines.size());
        assertEquals("a:task|Mine 4 oak logs", lines.get(0));
        assertEquals("a:thinking.waiting_reply", lines.get(1));
        assertEquals("a:request|mine four oak logs", lines.get(2));
        assertEquals("a:hold|m:hold.manual_pause", lines.get(3));
        assertEquals("a:waiting|2|10", lines.get(4));
        assertEquals("a:status|phase=searching", lines.get(5));
        assertEquals("a:target|d:action.break · d:detail.cut_log", lines.get(6));
        assertEquals("a:nav_failed|d:navigation.searching|2", lines.get(7));
    }

    @Test
    void combatReplacesTheHeaderAndFreeTimeStillShows() {
        var a = activity(
                false,
                "",
                "",
                "",
                -1,
                0,
                "",
                "idle",
                0,
                0,
                0,
                List.of(),
                "shift",
                "gather wood",
                "attack",
                "guard",
                "",
                "");

        List<String> lines = texts(a);

        assertEquals("a:combat|m:action.attack|m:reason.guard", lines.get(0));
        assertEquals("a:free_time_shift|gather wood", lines.get(1));
    }

    @Test
    void freeTimeExplainsChoosingAndWish() {
        var choosing =
                activity(false, "", "", "", -1, 0, "", "idle", 0, 0, 0, List.of(), "choosing", "", "", "", "", "");
        var wish =
                activity(false, "", "", "", -1, 0, "", "idle", 0, 0, 0, List.of(), "wish", "explore", "", "", "", "");

        assertEquals(List.of("a:free_time_choosing"), texts(choosing));
        assertEquals(List.of("a:free_time_wish|explore"), texts(wish));
    }

    @Test
    void showsNavProgressAndDetailOnlyWhenAWaitOrFailureExplainsIt() {
        var moving = new ActionDebugView.CompanionActivity(
                1, false, "", "", "", "", -1, 0, "", "", "moving", 0, "", "path ok", 1, 4, List.of(), "", "", "", "",
                "", "", "", "");
        assertEquals(List.of("a:nav_step|d:navigation.moving|1|4"), texts(moving));

        var unreachable = new ActionDebugView.CompanionActivity(
                1,
                false,
                "",
                "",
                "",
                "",
                -1,
                0,
                "",
                "",
                "unreachable",
                3,
                "",
                "path: NO_PATH",
                0,
                0,
                List.of(),
                "",
                "",
                "",
                "",
                "",
                "",
                "",
                "");
        assertEquals(
                List.of("a:nav_failed|d:navigation.unreachable|3", "a:nav_detail|path: NO_PATH"), texts(unreachable));
    }

    @Test
    void joinsNextStepsAndShowsWorkingThinking() {
        var a = activity(
                true,
                "working",
                "",
                "",
                -1,
                0,
                "",
                "idle",
                0,
                0,
                0,
                List.of("mine_block_at", "craft_item"),
                "",
                "",
                "",
                "",
                "",
                "");

        List<String> lines = texts(a);

        assertEquals("a:thinking.working", lines.get(0));
        assertEquals("a:next|d:step.mine_block_at  ›  d:step.craft_item", lines.get(1));
    }

    @Test
    void clipsLongLinesAndCapsTheStackHeight() {
        var a = new ActionDebugView.CompanionActivity(
                1,
                true,
                "planning",
                "p".repeat(120),
                "t".repeat(120),
                "s".repeat(120),
                20,
                40,
                "manual_pause",
                "queue plan x (mine_blocks)",
                "searching",
                1,
                "g".repeat(120),
                "d".repeat(120),
                0,
                0,
                List.of("mine_blocks", "craft_item"),
                "shift",
                "w".repeat(120),
                "goal".repeat(40),
                "",
                "",
                "",
                "",
                "debug: task status unavailable");

        List<ActionDebugFormatter.Line> lines = ActionDebugFormatter.format(a, TR);

        assertEquals(ActionDebugFormatter.MAX_LINES, lines.size());
        for (ActionDebugFormatter.Line line : lines) {
            assertTrue(line.text().length() <= ActionDebugFormatter.MAX_LINE_CHARS, line.text());
        }
        assertTrue(lines.get(0).text().endsWith("…"), "a clipped line names the cut");
        assertFalse(
                lines.stream().anyMatch(line -> line.text().contains("debug: task status")), "the cap trims the stack");
    }

    @Test
    void nullActivityFormatsToNothing() {
        assertEquals(List.of(), ActionDebugFormatter.format(null, TR));
    }
}
