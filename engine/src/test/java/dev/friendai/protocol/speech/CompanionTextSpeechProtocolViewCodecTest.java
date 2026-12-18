package dev.friendai.protocol.speech;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.friendai.foundation.text.UserMessage;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolDirection;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.ProtocolFrameCodec;
import dev.friendai.protocol.ProtocolView;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class CompanionTextSpeechProtocolViewCodecTest {
    private static final UUID ADDRESSEE = UUID.fromString("00000000-0000-0000-0000-0000000000c2");
    private static final UUID COMPANION = UUID.fromString("00000000-0000-0000-0000-0000000000c1");

    @Test
    void roundTripsAKeyAndItsArgumentsWithTheRequestId() {
        CompanionTextSpeechView view = new CompanionTextSpeechView(
                "Nova", UserMessage.of("friendai.team.assignment_request", "Second"), ADDRESSEE, COMPANION, 16, 4);

        DecodeResult<ProtocolView<CompanionTextSpeechView>> decoded =
                CompanionTextSpeechProtocolViewCodec.decode(CompanionTextSpeechProtocolViewCodec.encode(view, 7));

        var valid = assertInstanceOf(DecodeResult.Valid.class, decoded);
        @SuppressWarnings("unchecked")
        ProtocolView<CompanionTextSpeechView> value =
                ((DecodeResult.Valid<ProtocolView<CompanionTextSpeechView>>) valid).value();
        assertEquals(7L, value.requestId());
        assertEquals("Nova", value.value().companion());
        assertEquals("friendai.team.assignment_request", value.value().message().key());
        assertEquals(List.of("Second"), value.value().message().args());
        assertEquals(ADDRESSEE, value.value().addressee());
        assertEquals(COMPANION, value.value().companionId());
        assertEquals(16, value.value().audibleRange());
        assertEquals(4, value.value().voiceSlot(), "the stable voice slot round-trips");
    }

    @Test
    void theOperationBelongsToTheNegotiatedSpeechFamilyInOneDirectionOnly() {
        byte[] encoded = CompanionTextSpeechProtocolViewCodec.encode(
                new CompanionTextSpeechView("Nova", UserMessage.of("k"), ADDRESSEE, COMPANION, 16));
        assertInstanceOf(
                DecodeResult.Valid.class, ProtocolFrameCodec.decode(ProtocolDirection.SERVER_TO_CLIENT, encoded));
        assertFalse(
                ProtocolFamily.SPEECH.supports(
                        ProtocolDirection.CLIENT_TO_SERVER, CompanionTextSpeechProtocolViewCodec.OPERATION),
                "a client must not send this operation");
    }

    @Test
    void tooManyArgumentsAreRefused() {
        List<Object> args = new ArrayList<>();
        for (int i = 0; i < CompanionTextSpeechProtocolViewCodec.MAX_ARGS + 1; i++) {
            args.add("arg");
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> new CompanionTextSpeechView("Nova", new UserMessage("k", args), ADDRESSEE, COMPANION, 16));
    }
}
