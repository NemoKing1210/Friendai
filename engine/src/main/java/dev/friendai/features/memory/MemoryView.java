package dev.friendai.features.memory;

import java.util.List;
import java.util.Optional;

/** What the memory tab shows: the groups, the facts, the companion's personality and the last action's result. */
public record MemoryView(
        boolean enabled,
        MemoryLimits limits,
        List<Group> groups,
        List<FactRow> facts,
        Optional<MenuStatus> status,
        PersonaView persona,
        List<TranscriptRow> transcript,
        List<PendingRow> pending) {
    public MemoryView {
        transcript = transcript == null ? List.of() : List.copyOf(transcript);
        pending = pending == null ? List.of() : List.copyOf(pending);
    }

    /** A view with no pending review rows, for callers built before inferred review existed. */
    public MemoryView(
            boolean enabled,
            MemoryLimits limits,
            List<Group> groups,
            List<FactRow> facts,
            Optional<MenuStatus> status,
            PersonaView persona,
            List<TranscriptRow> transcript) {
        this(enabled, limits, groups, facts, status, persona, transcript, List.of());
    }

    /** A view with no transcript, for callers that do not show it. */
    public MemoryView(
            boolean enabled,
            MemoryLimits limits,
            List<Group> groups,
            List<FactRow> facts,
            Optional<MenuStatus> status,
            PersonaView persona) {
        this(enabled, limits, groups, facts, status, persona, List.of());
    }

    /** A view with no personality information, for callers that do not show it. */
    public MemoryView(
            boolean enabled,
            MemoryLimits limits,
            List<Group> groups,
            List<FactRow> facts,
            Optional<MenuStatus> status) {
        this(enabled, limits, groups, facts, status, new PersonaView("", false), List.of());
    }

    public enum Role {
        OWNER,
        WORLD,
        TRUSTED,
        GUEST
    }

    /** One group of facts: the owner, the world or another player. {@code key} is a UUID string or {@code world}. */
    public record Group(String key, String name, Role role, int count, boolean online) {}

    /** One fact row. {@code authorName} is empty when the owner wrote it. */
    public record FactRow(int id, String groupKey, Category category, String text, String authorName) {}

    /** One inferred fact waiting for the owner's review; only transcript ids travel, never source text. */
    public record PendingRow(int id, Category category, String text, List<Long> sourceEntryIds) {
        public PendingRow {
            sourceEntryIds = sourceEntryIds == null ? List.of() : List.copyOf(sourceEntryIds);
        }
    }

    /** One recent chat line shown in the memory tab; {@code playerKey} is the speaking player's UUID. */
    public record TranscriptRow(
            long id, String playerKey, String playerName, boolean companion, String text, long atMillis) {}

    /** The personality in effect: the owner's own when {@code custom}, otherwise the server default. */
    public record PersonaView(String text, boolean custom) {}
}
