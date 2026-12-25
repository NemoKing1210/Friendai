package dev.friendai.agent.recover;

public enum FailureKind {
    MISSING_ITEM,
    UNREACHABLE,
    NO_TOOL,
    DANGER,
    RESOURCE_NOT_FOUND,
    /** The work needs a station or a hunt that is not available here yet (a furnace, an animal). */
    PREREQUISITE,
    /** Exploration was switched off, so an unseen resource counts as missing rather than searchable. */
    EXPLORE_DISABLED,
    /** Exploration was allowed and found no source here. */
    NO_SOURCE,
    /** The world or a protection rule forbids it; only the player can change that. */
    FORBIDDEN,
    /** A temporary obstruction or unavailable chunk may clear on a later attempt. */
    TEMPORARY,
    UNKNOWN
}
