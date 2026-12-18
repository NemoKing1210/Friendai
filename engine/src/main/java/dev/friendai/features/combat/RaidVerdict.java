package dev.friendai.features.combat;

/**
 * Typed classification of a live raid settlement. A victory only belongs to the companion when the same raid was
 * observed and the companion actually joined its defence; ordinary kills elsewhere prove nothing about the raid.
 */
public final class RaidVerdict {
    public enum Outcome {
        WAITING,
        VICTORY,
        LOST,
        STOPPED,
        NOT_ATTRIBUTED
    }

    private RaidVerdict() {}

    public static Outcome decide(
            boolean sameRaid, boolean victory, boolean loss, boolean stopped, boolean companionEngaged) {
        if (!sameRaid) return Outcome.NOT_ATTRIBUTED;
        if (loss) return Outcome.LOST;
        if (stopped) return Outcome.STOPPED;
        if (!victory) return Outcome.WAITING;
        return companionEngaged ? Outcome.VICTORY : Outcome.NOT_ATTRIBUTED;
    }
}
