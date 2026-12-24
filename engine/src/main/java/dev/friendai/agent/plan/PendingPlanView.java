package dev.friendai.agent.plan;

import java.util.ArrayList;
import java.util.List;

/**
 * The validated plan a companion is holding for its owner's approval, projected for the menu card. It carries the
 * same proposal identity the typed approval/rejection acts on and the concrete steps that passed validation, never
 * the model's prose alone.
 */
public record PendingPlanView(
        long id, long expiresInSeconds, String goal, List<String> steps, String rationale, String expectedOutcome) {
    public static final int MAX_GOAL = 200;
    public static final int MAX_STEPS = 12;
    public static final int MAX_STEP = 160;
    public static final int MAX_TEXT = 200;
    public static final PendingPlanView NONE = new PendingPlanView(0, 0, "", List.of(), "", "");

    public PendingPlanView {
        id = Math.max(0, id);
        expiresInSeconds = Math.max(0, expiresInSeconds);
        goal = bounded(goal, MAX_GOAL);
        List<String> copy = new ArrayList<>();
        if (steps != null) {
            for (String step : steps) {
                if (copy.size() >= MAX_STEPS) break;
                if (step != null && !step.isBlank()) copy.add(bounded(step, MAX_STEP));
            }
        }
        steps = List.copyOf(copy);
        rationale = bounded(rationale, MAX_TEXT);
        expectedOutcome = bounded(expectedOutcome, MAX_TEXT);
    }

    public boolean present() {
        return id > 0 && !steps.isEmpty();
    }

    private static String bounded(String text, int max) {
        if (text == null) return "";
        String normalized = text.replaceAll("[\\p{Cc}\\s]+", " ").strip();
        return normalized.length() <= max ? normalized : normalized.substring(0, max);
    }
}
