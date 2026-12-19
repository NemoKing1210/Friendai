package dev.friendai.protocol;

import java.util.Arrays;
import java.util.Objects;

/** One decoded or outgoing protocol frame. A decoded frame reads its body by slicing the received bytes. */
public final class ProtocolFrame {
    private final int version;
    private final int familyId;
    private final int operationId;
    private final long requestId;
    private final byte[] source;
    private final int bodyOffset;
    private final int bodyLength;

    public ProtocolFrame(int version, int familyId, int operationId, long requestId, byte[] body) {
        this(
                version,
                familyId,
                operationId,
                requestId,
                Objects.requireNonNull(body, "body").clone(),
                0,
                body.length);
    }

    /** Wraps an outgoing body that the encoder copies straight into the frame it allocates. */
    static ProtocolFrame wrap(int version, int familyId, int operationId, long requestId, byte[] body) {
        Objects.requireNonNull(body, "body");
        return new ProtocolFrame(version, familyId, operationId, requestId, body, 0, body.length);
    }

    /** Slices the body out of an already validated encoded frame without copying it. */
    static ProtocolFrame slice(
            int version,
            int familyId,
            int operationId,
            long requestId,
            byte[] encoded,
            int bodyOffset,
            int bodyLength) {
        return new ProtocolFrame(version, familyId, operationId, requestId, encoded, bodyOffset, bodyLength);
    }

    private ProtocolFrame(
            int version, int familyId, int operationId, long requestId, byte[] source, int bodyOffset, int bodyLength) {
        this.version = version;
        this.familyId = familyId;
        this.operationId = operationId;
        this.requestId = requestId;
        this.source = source;
        this.bodyOffset = bodyOffset;
        this.bodyLength = bodyLength;
    }

    public int version() {
        return version;
    }

    public int familyId() {
        return familyId;
    }

    public int operationId() {
        return operationId;
    }

    public long requestId() {
        return requestId;
    }

    /** A defensive copy of this frame's body. */
    public byte[] body() {
        return Arrays.copyOfRange(source, bodyOffset, bodyOffset + bodyLength);
    }

    /** Package-internal zero-copy view of the body backing array; callers must not mutate it. */
    byte[] bodyBacking() {
        return source;
    }

    int bodyOffset() {
        return bodyOffset;
    }

    int bodyLength() {
        return bodyLength;
    }
}
