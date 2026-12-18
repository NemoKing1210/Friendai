package dev.friendai.protocol.speech;

import dev.friendai.foundation.text.UserMessage;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolBodyReader;
import dev.friendai.protocol.ProtocolBodyWriter;
import dev.friendai.protocol.ProtocolDataException;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.ProtocolView;
import dev.friendai.protocol.ProtocolViewBodies;
import java.util.ArrayList;
import java.util.List;

/** Bounded speech event carrying a translatable line for clients that advertise {@code friendai:speech.localized}. */
public final class CompanionTextSpeechProtocolViewCodec {
    /** Operation 131 inside the speech family, beside the complete (128), streamed (129) and acknowledgement (130) views. */
    public static final int OPERATION = 131;

    public static final int MAX_KEY_BYTES = 256;
    public static final int MAX_ARGS = 8;
    public static final int MAX_ARG_BYTES = 512;

    private CompanionTextSpeechProtocolViewCodec() {}

    public static byte[] encode(CompanionTextSpeechView view) {
        return encode(view, 0);
    }

    public static byte[] encode(CompanionTextSpeechView view, long requestId) {
        if (view.audibleRange() > CompanionSpeechProtocolViewCodec.MAX_AUDIBLE_RANGE)
            throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        List<Object> args = view.message().args();
        if (args.size() > MAX_ARGS) throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        ProtocolBodyWriter body = new ProtocolBodyWriter(CompanionSpeechProtocolViewCodec.MAX_FRAME_BYTES - 15);
        body.writeString(view.companion(), CompanionSpeechProtocolViewCodec.MAX_COMPANION_BYTES);
        body.writeString(view.message().key(), MAX_KEY_BYTES);
        body.writeUnsignedByte(args.size());
        for (Object arg : args) body.writeString(String.valueOf(arg), MAX_ARG_BYTES);
        body.writeUuid(view.addressee());
        body.writeUuid(view.companionId());
        body.writeInt(view.audibleRange());
        body.writeUnsignedByte(view.voiceSlot());
        return ProtocolViewBodies.encode(ProtocolFamily.SPEECH, OPERATION, requestId, body.toByteArray());
    }

    public static DecodeResult<ProtocolView<CompanionTextSpeechView>> decode(byte[] encoded) {
        return ProtocolViewBodies.decode(
                encoded, ProtocolFamily.SPEECH, OPERATION, CompanionTextSpeechProtocolViewCodec::decodeBody);
    }

    private static CompanionTextSpeechView decodeBody(ProtocolBodyReader body) {
        String companion = body.readString(CompanionSpeechProtocolViewCodec.MAX_COMPANION_BYTES);
        String key = body.readString(MAX_KEY_BYTES);
        int count = body.readUnsignedByte();
        if (count > MAX_ARGS) throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        List<Object> args = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            args.add(body.readString(MAX_ARG_BYTES));
        }
        var addressee = body.readUuid();
        var companionId = body.readUuid();
        int range = body.readInt();
        if (range < 0 || range > CompanionSpeechProtocolViewCodec.MAX_AUDIBLE_RANGE)
            throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        int voiceSlot = body.readUnsignedByte();
        if (voiceSlot >= CompanionSpeechProtocolViewCodec.MAX_VOICE_SLOTS)
            throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        return new CompanionTextSpeechView(
                companion, new UserMessage(key, List.copyOf(args)), addressee, companionId, range, voiceSlot);
    }
}
