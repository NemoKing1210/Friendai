package dev.friendai.agent.route;

/** How a turn is handled. */
public enum TurnMode {
    /**
     * A plain conversational message (a greeting or thanks): the lighter reply-only rule set, the read-only catalogue
     * and early streamed speech. Any work order uses {@link #ACTION} with the full prompt.
     */
    CHAT,
    /** Any player message the model handles itself: answer, clarify, call tools or ask for a plan. */
    ACTION,
    /** A failed or blocked plan this turn repairs or answers. */
    RECOVERY,
    /** Task and world events with no player message. */
    EVENT
}
