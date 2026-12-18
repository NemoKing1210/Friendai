package dev.friendai.agent.route;

/** How a turn is handled. */
public enum TurnMode {
    /**
     * The lighter reply-only rule set. Routing no longer picks it from the player's words: the model answers in any
     * mode, and this mode stays for explicit prompt rendering.
     */
    CHAT,
    /** Any player message the model handles itself: answer, clarify, call tools or ask for a plan. */
    ACTION,
    /** A failed or blocked plan this turn repairs or answers. */
    RECOVERY,
    /** Task and world events with no player message. */
    EVENT
}
