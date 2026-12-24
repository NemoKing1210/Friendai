package dev.friendai.agent.autonomy;

/** What free time is doing, why, what it will decide next, and what the budget allows. Shown to the owner. */
public record FreeTimeStatus(
        boolean on,
        String activity,
        String why,
        String next,
        String budget,
        String last,
        String plannerModel,
        String milestone,
        String developmentNext,
        String blocker,
        String preference,
        String preferenceNote) {

    public static final int MAX_ACTIVITY = 200;
    public static final int MAX_TEXT = 160;
    public static final int MAX_MODEL = 120;

    public FreeTimeStatus {
        activity = cut(activity, MAX_ACTIVITY);
        why = cut(why, MAX_ACTIVITY);
        next = cut(next, MAX_TEXT);
        budget = cut(budget, 80);
        last = cut(last, MAX_ACTIVITY);
        plannerModel = cut(plannerModel, MAX_MODEL);
        milestone = cut(milestone, MAX_TEXT);
        developmentNext = cut(developmentNext, MAX_TEXT);
        blocker = cut(blocker, MAX_TEXT);
        preference = cut(preference, MAX_TEXT);
        preferenceNote = cut(preferenceNote, MAX_ACTIVITY);
    }

    public FreeTimeStatus(
            boolean on, String activity, String why, String next, String budget, String last, String plannerModel) {
        this(on, activity, why, next, budget, last, plannerModel, "", "", "", "", "");
    }

    public FreeTimeStatus(boolean on, String activity, String why, String next, String budget, String last) {
        this(on, activity, why, next, budget, last, "", "", "", "", "", "");
    }

    public static FreeTimeStatus off() {
        return new FreeTimeStatus(false, "", "", "", "", "", "", "", "", "", "", "");
    }

    public static FreeTimeStatus off(String plannerModel) {
        return new FreeTimeStatus(false, "", "", "", "", "", plannerModel, "", "", "", "", "");
    }

    /**
     * @param used director turns in the rolling hour
     * @param perHour the cap for the owner's online state
     * @param failStreak unanswered director turns, which back the next one off
     */
    public static FreeTimeStatus of(FreeTime state, String next, int used, int perHour, int failStreak) {
        return of(state, next, used, perHour, failStreak, "");
    }

    public static FreeTimeStatus of(
            FreeTime state, String next, int used, int perHour, int failStreak, String plannerModel) {
        if (!state.on()) {
            return off();
        }
        Shift shift = state.shift();
        String activity = shift == null ? "" : shift.goal();
        String why = shift == null ? "" : shift.why();
        String last = state.history().isEmpty() ? "" : lastLine(state.history().getFirst());
        String budget = used + "/" + Math.max(1, perHour) + " director turns this hour"
                + (failStreak > 0 ? ", backoff " + failStreak : "");
        DevelopmentPlan.State development = state.activeDevelopment();
        String milestone = development == null ? "" : DevelopmentPlan.goal(development.milestoneId());
        String developmentNext = development == null ? "" : development.nextStep();
        String blocker = development == null ? "" : development.blocker();
        String preference = state.priority().active() ? state.priority().label() : "";
        String preferenceNote = preferenceNote(state, shift, blocker);
        return new FreeTimeStatus(
                state.on(),
                activity,
                why,
                next,
                budget,
                last,
                plannerModel,
                milestone,
                developmentNext,
                blocker,
                preference,
                preferenceNote);
    }

    private static String preferenceNote(FreeTime state, Shift shift, String blocker) {
        if (!state.priority().active()) return "";
        if (shift != null && !state.priority().favors(shift.need())) {
            return ShiftPolicy.cancelsRunningShift(shift.need())
                    ? "urgent need first: " + shift.need()
                    : "active shift first: " + shift.need();
        }
        if (!blocker.isBlank()) return blocker;
        return "";
    }

    private static String lastLine(ShiftRecord record) {
        return record.goal() + ": " + (record.success() ? "ok" : "failed")
                + (record.summary().isBlank() ? "" : " (" + record.summary() + ")")
                + FreeTimeText.stopNote(record);
    }

    private static String cut(String text, int max) {
        String value = text == null ? "" : text.strip();
        return value.length() <= max ? value : value.substring(0, max);
    }
}
