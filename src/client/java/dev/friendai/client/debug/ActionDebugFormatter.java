package dev.friendai.client.debug;

import dev.friendai.protocol.debug.ActionDebugView;
import java.util.ArrayList;
import java.util.List;

/** Turns one companion's action-debug snapshot into short, translated lines drawn above its head. */
public final class ActionDebugFormatter {
    public static final int MAX_LINES = 8;
    public static final int MAX_LINE_CHARS = 56;

    public static final int COLOR_HEADER = 0xFFD7C8FF;
    public static final int COLOR_TEXT = 0xFFE8E8E8;
    public static final int COLOR_DIM = 0xFFB8B8B8;
    public static final int COLOR_ACCENT = 0xFF7FE0FF;
    public static final int COLOR_WARN = 0xFFFFC857;
    public static final int COLOR_BAD = 0xFFFF6B6B;

    private ActionDebugFormatter() {}

    public record Line(String text, int color) {}

    public static List<Line> format(ActionDebugView.CompanionActivity a, DebugLabelKeys.Translator tr) {
        List<Line> lines = new ArrayList<>(MAX_LINES);
        if (a == null) {
            return List.of();
        }
        boolean combat = !blank(a.combatAction()) && !"none".equals(a.combatAction());
        boolean task = !blank(a.task());
        String freeTime = freeTimeLine(a, tr);
        boolean freeTimeHeader = !combat && !task && freeTime != null;

        if (combat) {
            lines.add(line(
                    tr.translate(
                            "friendai.action_debug.combat",
                            tr.translate(DebugLabelKeys.actionKey(a.combatAction())),
                            tr.translate(DebugLabelKeys.reasonKey(a.combatReason()))),
                    COLOR_BAD));
        } else if (task) {
            lines.add(line(tr.translate("friendai.action_debug.task", a.task()), COLOR_HEADER));
        } else if (freeTimeHeader) {
            lines.add(line(freeTime, COLOR_HEADER));
        } else if (!a.thinking() && (blank(a.navState()) || "idle".equals(a.navState()))) {
            lines.add(line(tr.translate("friendai.action_debug.idle"), COLOR_DIM));
        }

        if (a.thinking()) {
            lines.add(line(tr.translate(thinkingKey(a.turnPhase())), COLOR_ACCENT));
            if (!blank(a.playerText())) {
                lines.add(line(tr.translate("friendai.action_debug.request", a.playerText()), COLOR_TEXT));
            }
        }

        if (!blank(a.holdReason())) {
            lines.add(line(
                    tr.translate("friendai.action_debug.hold", tr.translate(DebugLabelKeys.holdKey(a.holdReason()))),
                    COLOR_WARN));
        }
        if (a.waitingTicks() >= 0) {
            int seconds = Math.max(0, a.waitingTicks() / 20);
            int limit = a.waitingLimitTicks() > 0 ? Math.max(0, a.waitingLimitTicks() / 20) : 0;
            lines.add(line(
                    limit > 0
                            ? tr.translate("friendai.action_debug.waiting", seconds, limit)
                            : tr.translate("friendai.action_debug.waiting_indefinite", seconds),
                    COLOR_WARN));
        }
        if (!blank(a.taskStatus())) {
            lines.add(line(tr.translate("friendai.action_debug.status", a.taskStatus()), COLOR_TEXT));
        }
        if (!blank(a.targetAction())) {
            String actionKey = DebugLabelKeys.debugActionKey(a.targetAction());
            String action = actionKey == null ? a.targetAction() : tr.translate(actionKey);
            String detail = blank(a.targetDetail()) ? "" : " · " + DebugLabelKeys.detailLabel(a.targetDetail(), tr);
            lines.add(line(tr.translate("friendai.action_debug.target", action + detail), COLOR_TEXT));
        }

        String nav = navLine(a, tr);
        if (!blank(nav)) {
            lines.add(line(nav, navColor(a.navState())));
        }
        if (!blank(a.navGoal()) && !"idle".equals(a.navState())) {
            lines.add(line(tr.translate("friendai.action_debug.nav_goal", a.navGoal()), COLOR_DIM));
        }
        if (!blank(a.navDetail()) && showNavDetail(a)) {
            lines.add(line(tr.translate("friendai.action_debug.nav_detail", a.navDetail()), COLOR_DIM));
        }

        if (!a.upcomingSteps().isEmpty()) {
            String steps = String.join(
                    "  ›  ",
                    a.upcomingSteps().stream()
                            .map(step -> tr.translate(DebugLabelKeys.stepKey(step)))
                            .toList());
            lines.add(line(tr.translate("friendai.action_debug.next", steps), COLOR_DIM));
        }
        if (!blank(a.intent())) {
            lines.add(line(tr.translate("friendai.action_debug.intent", a.intent()), COLOR_DIM));
        }
        if (freeTime != null && !freeTimeHeader) {
            lines.add(line(freeTime, COLOR_ACCENT));
        }
        if (!blank(a.goal())) {
            lines.add(line(tr.translate("friendai.action_debug.goal", a.goal()), COLOR_DIM));
        }
        if (!blank(a.error())) {
            lines.add(line(tr.translate("friendai.action_debug.error", a.error()), COLOR_BAD));
        }

        return lines.size() <= MAX_LINES ? List.copyOf(lines) : List.copyOf(lines.subList(0, MAX_LINES));
    }

    private static String freeTimeLine(ActionDebugView.CompanionActivity a, DebugLabelKeys.Translator tr) {
        return switch (a.freeTimeState()) {
            case "shift" ->
                blank(a.freeTimeText())
                        ? null
                        : tr.translate("friendai.action_debug.free_time_shift", a.freeTimeText());
            case "choosing" -> tr.translate("friendai.action_debug.free_time_choosing");
            case "wish" ->
                blank(a.freeTimeText()) ? null : tr.translate("friendai.action_debug.free_time_wish", a.freeTimeText());
            default -> null;
        };
    }

    private static String thinkingKey(String phase) {
        return switch (phase == null ? "" : phase) {
            case "planning" -> "friendai.action_debug.thinking.planning";
            case "waiting_reply" -> "friendai.action_debug.thinking.waiting_reply";
            default -> "friendai.action_debug.thinking.working";
        };
    }

    private static String navLine(ActionDebugView.CompanionActivity a, DebugLabelKeys.Translator tr) {
        String state = a.navState();
        if (blank(state) || "idle".equals(state)) {
            return "";
        }
        String label = tr.translate(DebugLabelKeys.navKey(state));
        if (a.routeTotal() > 0) {
            return tr.translate("friendai.action_debug.nav_step", label, Math.max(0, a.routeStep()), a.routeTotal());
        }
        if (a.failedPlans() > 0) {
            return tr.translate("friendai.action_debug.nav_failed", label, a.failedPlans());
        }
        return tr.translate("friendai.action_debug.nav", label);
    }

    private static boolean showNavDetail(ActionDebugView.CompanionActivity a) {
        return "unreachable".equals(a.navState()) || a.failedPlans() > 0;
    }

    private static int navColor(String state) {
        return switch (state == null ? "" : state) {
            case "unreachable" -> COLOR_BAD;
            case "searching", "gathering" -> COLOR_WARN;
            case "moving" -> COLOR_ACCENT;
            default -> COLOR_TEXT;
        };
    }

    private static Line line(String text, int color) {
        return new Line(clip(text), color);
    }

    private static String clip(String text) {
        if (text == null) {
            return "";
        }
        if (text.length() <= MAX_LINE_CHARS) {
            return text;
        }
        int end = MAX_LINE_CHARS - 1;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end) + "…";
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
