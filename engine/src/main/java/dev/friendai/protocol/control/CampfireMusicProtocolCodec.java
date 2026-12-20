package dev.friendai.protocol.control;

import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolBodyReader;
import dev.friendai.protocol.ProtocolBodyWriter;
import dev.friendai.protocol.ProtocolDataException;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.ProtocolVersion;
import dev.friendai.protocol.ProtocolView;
import dev.friendai.protocol.ProtocolViewBodies;
import java.nio.charset.StandardCharsets;

/** Bounded control frame for the positional campfire music state. */
public final class CampfireMusicProtocolCodec {
    private CampfireMusicProtocolCodec() {}

    public static byte[] encode(CampfireMusicView view) {
        if (view == null) throw new IllegalArgumentException("a music view is required");
        ProtocolBodyWriter out =
                new ProtocolBodyWriter(CampfireMusicView.MAX_FRAME_BYTES - ProtocolVersion.HEADER_BYTES);
        out.writeBoolean(view.playing());
        out.writeInt(view.companionEntityId());
        out.writeString(view.path(), CampfireMusicView.MAX_PATH_BYTES);
        out.writeString(view.title(), CampfireMusicView.MAX_TITLE_BYTES);
        out.writeInt(view.mood());
        return ProtocolViewBodies.encode(ProtocolFamily.CONTROL, CampfireMusicView.OPERATION, 0, out.toByteArray());
    }

    public static DecodeResult<ProtocolView<CampfireMusicView>> decode(byte[] encoded) {
        return ProtocolViewBodies.decode(
                encoded, ProtocolFamily.CONTROL, CampfireMusicView.OPERATION, CampfireMusicProtocolCodec::readBody);
    }

    private static CampfireMusicView readBody(ProtocolBodyReader in) {
        boolean playing = in.readBoolean();
        int entityId = in.readInt();
        String path = in.readString(CampfireMusicView.MAX_PATH_BYTES);
        String title = in.readString(CampfireMusicView.MAX_TITLE_BYTES);
        int mood = in.readInt();
        if (mood < 0 || mood > 999) throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        if (path.getBytes(StandardCharsets.UTF_8).length > CampfireMusicView.MAX_PATH_BYTES
                || title.getBytes(StandardCharsets.UTF_8).length > CampfireMusicView.MAX_TITLE_BYTES) {
            throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        }
        if (playing && path.isBlank()) throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        return new CampfireMusicView(playing, entityId, path, title, mood);
    }
}
