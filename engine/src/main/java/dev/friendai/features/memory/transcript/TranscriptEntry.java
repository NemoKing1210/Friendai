package dev.friendai.features.memory.transcript;

import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.conversation.Audience;
import java.util.UUID;

/**
 * One line of a conversation with a player. The id is stable and never reused, so {@code recent_chat} can hand
 * out a continuation id. Text is already redacted when it reaches the book. The audience is who the line was
 * meant for: a private voice line is never part of the broadcast conversation a public turn re-reads. The
 * companion is which companion the line belongs to: a line with no companion predates per-companion transcripts
 * and is read by every companion of that owner, while a line naming one is private to it.
 */
public record TranscriptEntry(
        long id,
        long atMillis,
        UUID playerUuid,
        String playerName,
        Speaker speaker,
        String text,
        Audience audience,
        CompanionId companion) {
    public TranscriptEntry {
        audience = audience == null ? Audience.PUBLIC : audience;
    }

    /** A line whose audience was never recorded: the broadcast conversation for a reader that needs a default. */
    public TranscriptEntry(long id, long atMillis, UUID playerUuid, String playerName, Speaker speaker, String text) {
        this(id, atMillis, playerUuid, playerName, speaker, text, Audience.PUBLIC, null);
    }

    /** A line with an audience but no companion: the owner's single-companion history, read by every companion. */
    public TranscriptEntry(
            long id,
            long atMillis,
            UUID playerUuid,
            String playerName,
            Speaker speaker,
            String text,
            Audience audience) {
        this(id, atMillis, playerUuid, playerName, speaker, text, audience, null);
    }

    /** The same line, tagged with the companion it belongs to. */
    public TranscriptEntry withCompanion(CompanionId id) {
        return new TranscriptEntry(id(), atMillis(), playerUuid(), playerName(), speaker(), text(), audience(), id);
    }
}
