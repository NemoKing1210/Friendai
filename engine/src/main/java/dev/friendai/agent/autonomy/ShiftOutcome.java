package dev.friendai.agent.autonomy;

import java.util.Optional;

/** What one finished shift means: its record, what the director should learn, and when its need can return. */
public final class ShiftOutcome {
    /** The queue's summary for a plan that hit its time limit. */
    public static final String TIME_UP = "ran out of time";

    private ShiftOutcome() {}

    /**
     * @param cooldownUntil when the shift's need may come back, for a failed shift
     */
    public record Result(ShiftRecord record, Optional<String> lesson, Optional<Long> cooldownUntil) {}

    /**
     * @param diagnosis the recovery advisor's line for a failure, or empty
     */
    public static Result of(
            Shift shift, boolean success, String summary, String diagnosis, long nowMillis, AutonomySettings s) {
        return of(shift, success, summary, diagnosis, nowMillis, s, ShiftStopWhen.DONE);
    }

    /** As above, recording which stop condition ended the shift. */
    public static Result of(
            Shift shift,
            boolean success,
            String summary,
            String diagnosis,
            long nowMillis,
            AutonomySettings s,
            ShiftStopWhen stopWhen) {
        String text = summary == null ? "" : summary;
        ShiftRecord record =
                new ShiftRecord(shift.id(), shift.goal(), shift.need(), success, text, nowMillis, stopWhen);
        if (success) {
            return new Result(record, Optional.empty(), Optional.empty());
        }
        Optional<Long> cooldown = Optional.of(retryAt(nowMillis, s));
        if (shift.reflex() || text.contains(TIME_UP)) {
            return new Result(record, Optional.empty(), cooldown);
        }
        boolean unknown = diagnosis == null
                || diagnosis.isBlank()
                || diagnosis.startsWith("UNKNOWN ")
                || diagnosis.startsWith("diagnosis: UNKNOWN ");
        String evidence = FreeTime.cut(text, unknown ? FreeTime.MAX_LESSON : 80);
        String why = unknown
                ? evidence
                : evidence.isBlank()
                        ? FreeTime.cut(diagnosis, FreeTime.MAX_LESSON)
                        : "observed: " + evidence + "; " + FreeTime.cut(diagnosis, 64);
        return new Result(record, Optional.of(FreeTime.cut(shift.goal() + ": " + why, FreeTime.MAX_LESSON)), cooldown);
    }

    /** A timeout and an execution failure both wait before repeating the same need. */
    public static long retryAt(long nowMillis, AutonomySettings s) {
        return nowMillis + Math.max(1, s.failCooldownMin()) * 60_000L;
    }
}
