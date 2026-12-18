package dev.friendai.foundation.companion;

/**
 * What a companion's running turn is waiting on. It lives in the shared vocabulary rather than beside the brain
 * because three layers name it: the brain sets it, the control snapshot carries it and the menu draws it, and
 * presentation may not depend on the agent package.
 *
 * <p>The two provider waits are shown apart, because a planner can take minutes while an ordinary reply takes
 * seconds, and an owner watching a long silence should know which one it is. {@link #WORKING} covers the local
 * stretches of a turn (building the prompt, running tools, applying a proposal) and earns no line of its own: the
 * existing "thinking" indicator already covers it.
 */
public enum TurnPhase {
    /** No turn is running. */
    IDLE,
    /** The turn waits for the planner to propose a plan. */
    PLANNING,
    /** The turn waits for the companion model's reply. */
    WAITING_REPLY,
    /** The turn is busy without waiting on a provider. */
    WORKING;

    /** The stable token the control snapshot carries; empty for {@link #IDLE}. */
    public String token() {
        return switch (this) {
            case IDLE -> "";
            case PLANNING -> "planning";
            case WAITING_REPLY -> "waiting_reply";
            case WORKING -> "working";
        };
    }

    /** The phase a stable token names, or {@link #IDLE} for an empty, unknown or malformed token. */
    public static TurnPhase fromToken(String token) {
        return switch (token == null ? "" : token) {
            case "planning" -> PLANNING;
            case "waiting_reply" -> WAITING_REPLY;
            case "working" -> WORKING;
            default -> IDLE;
        };
    }

    /** Whether a token is empty or names one of these phases; the protocol codec refuses anything else. */
    public static boolean isToken(String token) {
        if (token == null) return false;
        return switch (token) {
            case "", "planning", "waiting_reply", "working" -> true;
            default -> false;
        };
    }
}
