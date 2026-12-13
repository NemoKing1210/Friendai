package dev.friendai.entity;

import dev.friendai.foundation.companion.CompanionId;

/**
 * The outcome of a targeted companion action (call, dismiss, rename), as a typed value with an exhaustive meaning.
 *
 * <p>Every variant states what the world actually did, never what was attempted: a command that reports "coming"
 * while the body sits in another dimension is the failure this type exists to prevent. {@code OK} is the only
 * variant that asserts a successful effect; {@code LOADING} and {@code UNAVAILABLE} are pending facts a caller may
 * retry, and the rest are final refusals.
 */
public sealed interface CompanionControlResult
        permits CompanionControlResult.Ok,
                CompanionControlResult.Loading,
                CompanionControlResult.Unavailable,
                CompanionControlResult.Missing,
                CompanionControlResult.NameTaken,
                CompanionControlResult.InvalidName {

    CompanionId id();

    /** True only when the requested effect has already happened in the world. */
    default boolean succeeded() {
        return this instanceof Ok;
    }

    /** A short, secret-free description for logs and tests. */
    default String describe() {
        return getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
    }

    /** The action had its effect: a call reached the body, a dismiss removed it, a rename is stored. */
    record Ok(CompanionId id) implements CompanionControlResult {}

    /** The selected companion is known but not reachable yet; a bounded anchor restore is under way. */
    record Loading(CompanionId id) implements CompanionControlResult {}

    /** The selected companion exists in the roster but no body can be reached for this action right now. */
    record Unavailable(CompanionId id, String reason) implements CompanionControlResult {}

    /** No live companion of this owner has that identity. Never falls back to another body. */
    record Missing(CompanionId id) implements CompanionControlResult {}

    /** Another slot of the same owner already holds that name. */
    record NameTaken(CompanionId id, String name) implements CompanionControlResult {}

    /** The name cannot be shown on the tag or addressed in chat. */
    record InvalidName(CompanionId id) implements CompanionControlResult {}
}
