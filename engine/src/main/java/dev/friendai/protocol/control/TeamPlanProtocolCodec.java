package dev.friendai.protocol.control;

import com.google.gson.Gson;
import dev.friendai.features.companion.view.TeamPlanView;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolDataException;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.ProtocolJsonViewCodec;
import dev.friendai.protocol.ProtocolVersion;
import dev.friendai.protocol.ProtocolView;
import dev.friendai.protocol.ProtocolViewCodec;
import java.lang.reflect.Type;
import java.util.List;

/** Bounded crew plan view codec: at most sixteen rows and 16 KiB including the frame header. */
public final class TeamPlanProtocolCodec {
    public static final int OPERATION_ID = 132;
    public static final int MAX_FRAME_BYTES = 16 * 1024;
    private static final int MAX_STATE_BYTES = 16;
    private static final int MAX_EVIDENCE_BYTES = 32;
    private static final List<String> STATES = List.of("running", "queued", "done", "partial", "blocked");
    private static final Gson GSON = new Gson();
    private static final Type TYPE = TeamPlanView.class;

    private TeamPlanProtocolCodec() {}

    public static byte[] encode(TeamPlanView view, long requestId) {
        validate(view);
        byte[] body =
                ProtocolJsonViewCodec.encodeBody(view, TYPE, GSON, MAX_FRAME_BYTES - ProtocolVersion.HEADER_BYTES);
        byte[] encoded = ProtocolViewCodec.encode(ProtocolFamily.CONTROL, OPERATION_ID, requestId, body);
        if (encoded.length > MAX_FRAME_BYTES) throw new ProtocolDataException(DecodeResult.Reason.OVERSIZED_FRAME);
        return encoded;
    }

    public static DecodeResult<ProtocolView<TeamPlanView>> decode(byte[] encoded) {
        if (encoded == null || encoded.length > MAX_FRAME_BYTES) {
            return new DecodeResult.Malformed<>(DecodeResult.Reason.OVERSIZED_FRAME);
        }
        return ProtocolJsonViewCodec.decode(
                encoded, ProtocolFamily.CONTROL, OPERATION_ID, TYPE, GSON, TeamPlanProtocolCodec::validate);
    }

    private static void validate(TeamPlanView view) {
        if (view == null
                || view.rows() == null
                || view.rows().size() > TeamPlanView.MAX_ROWS
                || view.workers() < 0
                || view.requested() < 0
                || view.verified() < 0
                || view.remaining() < 0
                || view.blocked() < 0
                || view.verified() > view.requested()) {
            throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        }
        for (TeamPlanView.Row row : view.rows()) {
            if (row == null
                    || row.worker() == null
                    || row.itemId() == null
                    || row.evidence() == null
                    || row.state() == null
                    || !STATES.contains(row.state())
                    || row.requested() < 0
                    || row.verified() < 0
                    || row.verified() > row.requested()) {
                throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
            }
            ProtocolJsonViewCodec.requireUtf8(row.worker(), TeamPlanView.MAX_TEXT_BYTES);
            ProtocolJsonViewCodec.requireUtf8(row.itemId(), TeamPlanView.MAX_TEXT_BYTES);
            ProtocolJsonViewCodec.requireUtf8(row.evidence(), MAX_EVIDENCE_BYTES);
            ProtocolJsonViewCodec.requireUtf8(row.state(), MAX_STATE_BYTES);
        }
    }
}
