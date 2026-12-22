package dev.friendai.protocol;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

public final class ProtocolBodyReader {
    private final ByteBuffer in;

    public ProtocolBodyReader(byte[] body) {
        this(body, 0, body == null ? 0 : body.length);
    }

    /** Reads one slice of an already validated frame without copying its body out. */
    ProtocolBodyReader(byte[] source, int offset, int length) {
        if (source == null) throw new IllegalArgumentException("null protocol body");
        if (offset < 0 || length < 0 || offset > source.length - length)
            throw new IllegalArgumentException("invalid protocol body slice");
        in = ByteBuffer.wrap(source, offset, length).order(ByteOrder.BIG_ENDIAN);
    }

    /** The backing array this reader walks; package-internal so codec tests can assert the zero-copy slice. */
    byte[] source() {
        return in.array();
    }

    public boolean readBoolean() {
        int value = readUnsignedByte();
        if (value > 1) throw new ProtocolDataException(DecodeResult.Reason.INVALID_BOOLEAN);
        return value == 1;
    }

    public int readUnsignedByte() {
        requireRemaining(1);
        return Byte.toUnsignedInt(in.get());
    }

    public int readUnsignedShort() {
        requireRemaining(Short.BYTES);
        return Short.toUnsignedInt(in.getShort());
    }

    public int readInt() {
        requireRemaining(Integer.BYTES);
        return in.getInt();
    }

    public long readLong() {
        requireRemaining(Long.BYTES);
        return in.getLong();
    }

    public UUID readUuid() {
        return new UUID(readLong(), readLong());
    }

    public String readString(int maxBytes) {
        requireRemaining(Short.BYTES);
        int length = Short.toUnsignedInt(in.getShort());
        if (length > maxBytes) throw new ProtocolDataException(DecodeResult.Reason.OVERSIZED_FRAME);
        requireRemaining(length);
        ByteBuffer encoded = in.slice();
        encoded.limit(length);
        try {
            String value = StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(encoded)
                    .toString();
            in.position(in.position() + length);
            return value;
        } catch (CharacterCodingException malformed) {
            throw new ProtocolDataException(DecodeResult.Reason.INVALID_UTF8);
        }
    }

    public boolean hasRemaining() {
        return in.hasRemaining();
    }

    public void requireEnd() {
        if (in.hasRemaining()) throw new ProtocolDataException(DecodeResult.Reason.TRAILING_BYTES);
    }

    private void requireRemaining(int length) {
        if (length < 0 || length > in.remaining()) throw new ProtocolDataException(DecodeResult.Reason.TRUNCATED_FRAME);
    }
}
