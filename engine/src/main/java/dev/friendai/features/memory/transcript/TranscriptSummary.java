package dev.friendai.features.memory.transcript;

import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.conversation.Audience;
import java.util.Objects;
import java.util.UUID;

/**
 * One bounded rolling summary of delivered exchanges for a principal, audience class and companion. It holds
 * context only: no tool call, tool result or unspoken draft, and it is cleared with the owner's transcript.
 */
public record TranscriptSummary(UUID playerUuid, Audience audience, CompanionId companion, String text, long atMillis) {
    public TranscriptSummary {
        Objects.requireNonNull(playerUuid, "playerUuid");
        audience = audience == null ? Audience.PUBLIC : audience;
        text = text == null ? "" : text;
    }
}
