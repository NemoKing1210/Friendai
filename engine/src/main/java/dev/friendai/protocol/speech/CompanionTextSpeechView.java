package dev.friendai.protocol.speech;

import dev.friendai.foundation.text.UserMessage;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A bounded speech event whose text is a translation key plus arguments, so the client resolves the line in its own
 * language before speaking it. It carries the same audibility fields as {@link CompanionSpeechView}.
 */
public record CompanionTextSpeechView(
        String companion, UserMessage message, UUID addressee, UUID companionId, int audibleRange, int voiceSlot) {
    public CompanionTextSpeechView(
            String companion, UserMessage message, UUID addressee, UUID companionId, int audibleRange) {
        this(companion, message, addressee, companionId, audibleRange, 0);
    }

    public CompanionTextSpeechView {
        Objects.requireNonNull(companion);
        Objects.requireNonNull(message);
        Objects.requireNonNull(addressee);
        Objects.requireNonNull(companionId);
        if (audibleRange < 0 || audibleRange > CompanionSpeechProtocolViewCodec.MAX_AUDIBLE_RANGE)
            throw new IllegalArgumentException("audible range out of protocol bounds");
        if (voiceSlot < 0 || voiceSlot >= CompanionSpeechProtocolViewCodec.MAX_VOICE_SLOTS)
            throw new IllegalArgumentException("voice slot out of protocol bounds");
        if (message.args().size() > CompanionTextSpeechProtocolViewCodec.MAX_ARGS)
            throw new IllegalArgumentException("too many speech message arguments");
        message.args().forEach(Objects::requireNonNull);
        message = new UserMessage(message.key(), List.copyOf(message.args()));
    }
}
