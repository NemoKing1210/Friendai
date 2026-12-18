package dev.friendai.agent.plan;

/**
 * The bounded text planner instructions are selected from: the goal, the current stage, the pending action and the
 * failure that caused a repair. It carries facts the planner already sees, never provider prose or another owner's
 * data, so a recovery instruction reaches the planner even when only the failure names the problem.
 */
public final class PlannerInstructionTrigger {
    public static final int MAX_CHARS = 2_000;

    private PlannerInstructionTrigger() {}

    public static String text(PlannerInput input) {
        if (input == null) return "";
        StringBuilder out = new StringBuilder();
        if (input.goal() != null) {
            append(out, input.goal().text());
            if (input.goal().stage() != null) {
                append(out, "stage: " + input.goal().stage().objective());
                append(out, "done when: " + input.goal().stage().doneWhen().describe());
            }
        }
        if (!input.pendingNodePath().isBlank()) {
            append(out, "pending action: " + input.pendingNodePath());
        }
        if (!input.failure().isBlank()) {
            append(out, "problem: " + input.failure());
        }
        return out.length() <= MAX_CHARS ? out.toString() : out.substring(0, MAX_CHARS);
    }

    private static void append(StringBuilder out, String line) {
        if (line == null || line.isBlank()) return;
        if (!out.isEmpty()) out.append('\n');
        out.append(line.strip());
    }
}
