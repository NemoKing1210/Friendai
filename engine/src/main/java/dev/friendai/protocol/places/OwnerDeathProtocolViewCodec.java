package dev.friendai.protocol.places;

import dev.friendai.features.survival.OwnerDeathLog;
import dev.friendai.features.survival.OwnerDeathView;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolBodyReader;
import dev.friendai.protocol.ProtocolBodyWriter;
import dev.friendai.protocol.ProtocolDataException;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.ProtocolVersion;
import dev.friendai.protocol.ProtocolView;
import dev.friendai.protocol.ProtocolViewBodies;
import java.util.ArrayList;
import java.util.List;

/**
 * Bounded owner-only recovery view codec. It shares the PLACES protocol family under its own operation id so the
 * capability handshake stays unchanged, and caps every field the same way the store does.
 */
public final class OwnerDeathProtocolViewCodec {
    public static final int OPERATION = 129;
    public static final int MAX_ENTRIES = OwnerDeathLog.MAX_ENTRIES;
    private static final int MAX_DIMENSION_BYTES = 128;
    private static final int MAX_CAUSE_BYTES = 512;
    private static final int MAX_DROP_BYTES = 256;

    private OwnerDeathProtocolViewCodec() {}

    public static byte[] encode(OwnerDeathView view, long requestId) {
        OwnerDeathView bounded = view == null ? new OwnerDeathView(List.of()) : view;
        if (bounded.entries().size() > MAX_ENTRIES) throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        ProtocolBodyWriter out = new ProtocolBodyWriter(ProtocolVersion.ABSOLUTE_MAX_FRAME_BYTES);
        ProtocolViewBodies.writeCount(out, bounded.entries().size(), MAX_ENTRIES);
        for (OwnerDeathView.Row row : bounded.entries()) {
            out.writeInt(row.index());
            out.writeString(row.dimension(), MAX_DIMENSION_BYTES);
            out.writeInt(row.x());
            out.writeInt(row.y());
            out.writeInt(row.z());
            out.writeString(row.cause(), MAX_CAUSE_BYTES);
            out.writeLong(row.atMillis());
            if (row.drops().size() > OwnerDeathLog.MAX_DROPS)
                throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
            ProtocolViewBodies.writeCount(out, row.drops().size(), OwnerDeathLog.MAX_DROPS);
            for (String drop : row.drops()) out.writeString(drop, MAX_DROP_BYTES);
        }
        return ProtocolViewBodies.encode(ProtocolFamily.PLACES, OPERATION, requestId, out.toByteArray());
    }

    public static DecodeResult<ProtocolView<OwnerDeathView>> decode(byte[] encoded) {
        return ProtocolViewBodies.decode(
                encoded, ProtocolFamily.PLACES, OPERATION, OwnerDeathProtocolViewCodec::decodeBody);
    }

    private static OwnerDeathView decodeBody(ProtocolBodyReader in) {
        int count = ProtocolViewBodies.readCount(in, MAX_ENTRIES);
        List<OwnerDeathView.Row> rows = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int index = in.readInt();
            String dimension = in.readString(MAX_DIMENSION_BYTES);
            int x = in.readInt();
            int y = in.readInt();
            int z = in.readInt();
            String cause = in.readString(MAX_CAUSE_BYTES);
            long at = in.readLong();
            int drops = ProtocolViewBodies.readCount(in, OwnerDeathLog.MAX_DROPS);
            List<String> dropList = new ArrayList<>(drops);
            for (int d = 0; d < drops; d++) dropList.add(in.readString(MAX_DROP_BYTES));
            rows.add(new OwnerDeathView.Row(index, dimension, x, y, z, cause, dropList, at));
        }
        return new OwnerDeathView(rows);
    }
}
