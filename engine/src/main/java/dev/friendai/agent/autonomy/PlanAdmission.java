package dev.friendai.agent.autonomy;

import dev.friendai.agent.turn.AgentSettings.Autonomy;

/**
 * Whether a planner answer for one free-time shift may still start work: the settings and the owner's presence can
 * change while the planner thinks, so the answer is admitted by the policy as it is now, not by the one that asked.
 *
 * <p>This is the same two settings the one-second tick reads — {@code autonomy.enabled} with the {@code agent.autonomy}
 * ceiling, and {@code autonomy.whileOffline} against the owner's presence — so an answer can never start work the tick
 * would have refused a second earlier.
 */
public final class PlanAdmission {
    /** The end summary for an answer refused because autonomy was switched off. */
    public static final String DISABLED_SUMMARY = "free time was switched off while the plan was being drafted";
    /** The end summary for an answer refused because the owner is away without offline work allowed. */
    public static final String OWNER_ABSENT_SUMMARY = "the owner left while the plan was being drafted";

    private PlanAdmission() {}

    /** One admission outcome; a refusal carries the reason the audit and the owner line use. */
    public sealed interface Admission permits Allowed, Refused {}

    public record Allowed() implements Admission {}

    public record Refused(Reason reason) implements Admission {}

    /** Why a planner answer may not start work any more. */
    public enum Reason {
        /** {@code autonomy.enabled} is off or {@code agent.autonomy} is passive. */
        DISABLED("disabled", DISABLED_SUMMARY),
        /** The owner is away and offline work is not allowed. */
        OWNER_ABSENT("owner-absent", OWNER_ABSENT_SUMMARY);

        private final String code;
        private final String summary;

        Reason(String code, String summary) {
            this.code = code;
            this.summary = summary;
        }

        /** A stable token for the planner log line. */
        public String code() {
            return code;
        }

        /** The plain English summary the shift's end record carries. */
        public String summary() {
            return summary;
        }
    }

    /**
     * @param state the owner's free-time state the answer is for
     * @param settings the free-time settings as they are now, including {@code autonomy.enabled}
     * @param ceiling {@code agent.autonomy} as it is now
     * @param ownerOnline whether the owner's body is in the world
     */
    public static Admission admit(FreeTime state, AutonomySettings settings, Autonomy ceiling, boolean ownerOnline) {
        if (!state.on() || settings == null || !settings.enabled() || ceiling == Autonomy.PASSIVE) {
            return new Refused(Reason.DISABLED);
        }
        if (!ownerOnline && !settings.whileOffline()) {
            return new Refused(Reason.OWNER_ABSENT);
        }
        return new Allowed();
    }
}
