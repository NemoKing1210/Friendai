package dev.friendai.protocol.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.ProtocolView;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class CampfireMusicProtocolCodecTest {
    @Test
    void roundTripsPlayAndStopViewsAndSupportsTheControlOperation() {
        assertTrue(ProtocolFamily.CONTROL.supports(
                dev.friendai.protocol.ProtocolDirection.SERVER_TO_CLIENT, CampfireMusicView.OPERATION));
        CampfireMusicView play = new CampfireMusicView(true, 42, "120_evening.ogg", "evening", 120);
        var decoded = CampfireMusicProtocolCodec.decode(CampfireMusicProtocolCodec.encode(play));
        assertInstanceOf(DecodeResult.Valid.class, decoded);
        @SuppressWarnings("unchecked")
        ProtocolView<CampfireMusicView> view = ((DecodeResult.Valid<ProtocolView<CampfireMusicView>>) decoded).value();
        assertEquals(play, view.value());

        var stopDecoded =
                CampfireMusicProtocolCodec.decode(CampfireMusicProtocolCodec.encode(CampfireMusicView.stop(42)));
        @SuppressWarnings("unchecked")
        ProtocolView<CampfireMusicView> stop =
                ((DecodeResult.Valid<ProtocolView<CampfireMusicView>>) stopDecoded).value();
        assertFalse(stop.value().playing());
        assertEquals(42, stop.value().companionEntityId());
    }

    @Test
    void rejectsAPlayWithoutAPathOrAnOversizedPayload() {
        byte[] emptyPath = CampfireMusicProtocolCodec.encode(new CampfireMusicView(true, 1, "", "", 0));
        assertInstanceOf(DecodeResult.Malformed.class, CampfireMusicProtocolCodec.decode(emptyPath));
        org.junit.jupiter.api.Assertions.assertThrows(
                dev.friendai.protocol.ProtocolDataException.class,
                () -> CampfireMusicProtocolCodec.encode(
                        new CampfireMusicView(true, 1, "a".repeat(CampfireMusicView.MAX_PATH_BYTES + 1), "", 0)));
        String huge = "a".repeat(600);
        byte[] encoded = dev.friendai.protocol.ProtocolViewCodec.encode(
                ProtocolFamily.CONTROL, CampfireMusicView.OPERATION, 0, huge.getBytes(StandardCharsets.UTF_8));
        assertInstanceOf(DecodeResult.Malformed.class, CampfireMusicProtocolCodec.decode(encoded));
    }
}
