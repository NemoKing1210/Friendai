package dev.friendai.protocol.control;

import dev.friendai.features.memory.MenuStatus;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolBodyReader;
import dev.friendai.protocol.ProtocolBodyWriter;
import dev.friendai.protocol.ProtocolDataException;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.ProtocolVersion;
import dev.friendai.protocol.ProtocolView;
import dev.friendai.protocol.ProtocolViewBodies;
import java.util.Optional;

/** Bounded control frame carrying one answer to a menu action, addressed to the row that action named. */
public final class MenuNoticeProtocolCodec {
    private MenuNoticeProtocolCodec() {}

    public static byte[] encode(MenuNoticeView view) {
        if (view == null) throw new IllegalArgumentException("a notice view is required");
        ProtocolBodyWriter out = new ProtocolBodyWriter(MenuNoticeView.MAX_FRAME_BYTES - ProtocolVersion.HEADER_BYTES);
        out.writeLong(view.jobId());
        ProtocolViewBodies.writeStatus(out, Optional.of(view.status()));
        return ProtocolViewBodies.encode(ProtocolFamily.CONTROL, MenuNoticeView.OPERATION, 0, out.toByteArray());
    }

    public static DecodeResult<ProtocolView<MenuNoticeView>> decode(byte[] encoded) {
        return ProtocolViewBodies.decode(
                encoded, ProtocolFamily.CONTROL, MenuNoticeView.OPERATION, MenuNoticeProtocolCodec::readBody);
    }

    private static MenuNoticeView readBody(ProtocolBodyReader in) {
        long jobId = in.readLong();
        Optional<MenuStatus> status = ProtocolViewBodies.readStatus(in);
        if (status.isEmpty()) throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        MenuStatus value = status.get();
        return new MenuNoticeView(jobId, value.ok(), value.message());
    }
}
