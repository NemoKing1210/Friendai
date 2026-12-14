package dev.friendai.server.agent;

import dev.friendai.foundation.companion.CompanionId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * The agent-session map of one server, keyed by the logical companion rather than the owner.
 *
 * <p>A session is the brain and its runtime state for exactly one companion: two companions of one owner never
 * share a session, so a reply, a planner answer or a private transcript cannot land on the wrong body. Owner-keyed
 * callers stay supported by resolving the owner's roster primary; that is a compatibility adapter, not a second
 * lookup path. A lookup never creates; only {@link #getOrCreate} does.
 */
final class SessionRegistry {
    private final Map<CompanionId, CompanionSession> sessions = new HashMap<>();

    /** One companion's session, created empty when it does not exist yet. */
    CompanionSession getOrCreate(CompanionId id, Function<CompanionId, CompanionSession> factory) {
        return sessions.computeIfAbsent(id, factory);
    }

    Optional<CompanionSession> get(CompanionId id) {
        return Optional.ofNullable(sessions.get(id));
    }

    /** Every session of one owner, for owner-wide work such as revocation and logout. */
    List<CompanionSession> of(UUID owner) {
        return sessions.values().stream().filter(s -> s.owner().equals(owner)).toList();
    }

    /** A stable copy, safe to iterate while a nested call creates or removes a session. */
    List<CompanionSession> snapshot() {
        return List.copyOf(sessions.values());
    }

    /** Drops one companion's session; its brain is cancelled by the caller's invalidate. */
    void remove(CompanionId id) {
        sessions.remove(id);
    }

    /**
     * Merges one settings-only session into the identity its body actually carries.
     *
     * <p>A compatibility caller may prepare a session under the owner's provisional legacy id before the roster has
     * published the body (a test hook, an early observer), and owner-wide bookkeeping may have created an empty
     * session under the real id in between. Whichever row the body attaches to survives — the real one when it
     * exists, because a brain may already be bound to it — and it takes every setting the other row collected but
     * does not already carry. A session that already holds a brain is never displaced: it is bound to whatever it
     * was created with.
     */
    void adopt(CompanionId placeholder, CompanionId actual) {
        if (placeholder.equals(actual)) return;
        CompanionSession prepared = sessions.get(placeholder);
        if (prepared == null || sessions.get(actual) == prepared) return;
        CompanionSession existing = sessions.get(actual);
        if (prepared.brain() != null) return;
        if (existing != null) {
            // The real identity's row is the one the body will attach to, so it absorbs what the provisional row
            // collected instead of being discarded with it; a setting it already carries wins.
            existing.absorbSettingsFrom(prepared);
            sessions.remove(placeholder);
            return;
        }
        // The session answers to its own id, so moving the map entry alone would leave it unreachable from every
        // isCurrent check; the session itself must carry the real identity too.
        prepared.rebind(actual);
        sessions.remove(placeholder);
        sessions.put(actual, prepared);
    }

    void clear() {
        sessions.clear();
    }
}
