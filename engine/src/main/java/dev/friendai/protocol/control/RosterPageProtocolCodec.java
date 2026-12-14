package dev.friendai.protocol.control;

import com.google.gson.Gson;
import dev.friendai.features.companion.view.RosterPageView;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolDataException;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.ProtocolJsonViewCodec;
import dev.friendai.protocol.ProtocolVersion;
import dev.friendai.protocol.ProtocolView;
import dev.friendai.protocol.ProtocolViewCodec;
import java.lang.reflect.Type;
import java.util.HashSet;
import java.util.Set;

/** Bounded roster page codec: at most 32 entries and 16 KiB including the frame header. */
public final class RosterPageProtocolCodec {
    public static final int OPERATION_ID = 130;
    public static final int MAX_FRAME_BYTES = 16 * 1024;
    private static final int MAX_NAME_BYTES = 128;
    private static final int MAX_STATUS_BYTES = 32;
    private static final Gson GSON = new Gson();
    private static final Type TYPE = RosterPageView.class;

    private RosterPageProtocolCodec() {}

    public static byte[] encode(RosterPageView page, long requestId) {
        validate(page);
        byte[] body =
                ProtocolJsonViewCodec.encodeBody(page, TYPE, GSON, MAX_FRAME_BYTES - ProtocolVersion.HEADER_BYTES);
        byte[] encoded = ProtocolViewCodec.encode(ProtocolFamily.CONTROL, OPERATION_ID, requestId, body);
        if (encoded.length > MAX_FRAME_BYTES) throw new ProtocolDataException(DecodeResult.Reason.OVERSIZED_FRAME);
        return encoded;
    }

    public static DecodeResult<ProtocolView<RosterPageView>> decode(byte[] encoded) {
        if (encoded == null || encoded.length > MAX_FRAME_BYTES) {
            return new DecodeResult.Malformed<>(DecodeResult.Reason.OVERSIZED_FRAME);
        }
        return ProtocolJsonViewCodec.decode(
                encoded, ProtocolFamily.CONTROL, OPERATION_ID, TYPE, GSON, RosterPageProtocolCodec::validate);
    }

    private static void validate(RosterPageView page) {
        if (page == null
                || page.entries() == null
                || page.entries().size() > RosterPageView.MAX_ENTRIES
                || page.revision() < 0
                || page.counted() < 0
                || page.limit() < 0
                || (page.hasMore() && page.next() == null)) {
            throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        }
        Set<CompanionId> seen = new HashSet<>();
        long previousOrder = Long.MIN_VALUE;
        for (RosterPageView.Entry entry : page.entries()) {
            if (entry == null || entry.id() == null || !seen.add(entry.id())) {
                throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
            }
            text(entry.name(), MAX_NAME_BYTES);
            text(entry.status(), MAX_STATUS_BYTES);
            if (entry.creationOrder() < 0 || entry.creationOrder() <= previousOrder) {
                throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
            }
            previousOrder = entry.creationOrder();
        }
    }

    private static void text(String value, int maxBytes) {
        ProtocolJsonViewCodec.requireUtf8(value, maxBytes);
    }
}
