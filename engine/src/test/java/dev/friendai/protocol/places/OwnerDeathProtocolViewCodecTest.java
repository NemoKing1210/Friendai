package dev.friendai.protocol.places;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.friendai.features.survival.OwnerDeathLog;
import dev.friendai.features.survival.OwnerDeathView;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.ProtocolView;
import java.util.List;
import org.junit.jupiter.api.Test;

class OwnerDeathProtocolViewCodecTest {
    private static OwnerDeathView view(int entries) {
        OwnerDeathLog.Entry[] stored = new OwnerDeathLog.Entry[entries];
        for (int i = 0; i < entries; i++) {
            stored[i] = new OwnerDeathLog.Entry(
                    "minecraft:overworld", i, 64, -i, "fell from a high place", List.of("torch x4"), 100L + i);
        }
        return OwnerDeathView.from(List.of(stored));
    }

    @Test
    void roundTripsRowsUnderThePlacesFamilyRecoveryOperation() {
        OwnerDeathView original = view(3);
        byte[] encoded = OwnerDeathProtocolViewCodec.encode(original, 42);
        DecodeResult<ProtocolView<OwnerDeathView>> decoded = OwnerDeathProtocolViewCodec.decode(encoded);

        ProtocolView<OwnerDeathView> value = ((DecodeResult.Valid<ProtocolView<OwnerDeathView>>) decoded).value();
        assertEquals(42L, value.requestId());
        assertEquals(original, value.value());
        assertEquals(OwnerDeathProtocolViewCodec.OPERATION, 129);
        assertEquals(
                true, ProtocolFamily.PLACES.supports(dev.friendai.protocol.ProtocolDirection.SERVER_TO_CLIENT, 129));
    }

    @Test
    void limitsEntriesAndRejectsMalformedFrames() {
        OwnerDeathView tooMany =
                new OwnerDeathView(java.util.stream.IntStream.rangeClosed(1, OwnerDeathLog.MAX_ENTRIES + 1)
                        .mapToObj(i -> new OwnerDeathView.Row(i, "minecraft:overworld", i, 64, 0, "", List.of(), 1L))
                        .toList());
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class, () -> OwnerDeathProtocolViewCodec.encode(tooMany, 1));
        byte[] truncated = java.util.Arrays.copyOf(
                OwnerDeathProtocolViewCodec.encode(view(2), 1),
                OwnerDeathProtocolViewCodec.encode(view(2), 1).length / 2);
        org.junit.jupiter.api.Assertions.assertTrue(
                OwnerDeathProtocolViewCodec.decode(truncated) instanceof DecodeResult.Malformed<?>);
        assertEquals(
                DecodeResult.Reason.UNKNOWN_OPERATION,
                ((DecodeResult.Unsupported<?>)
                                OwnerDeathProtocolViewCodec.decode(dev.friendai.protocol.ProtocolViewCodec.encode(
                                        ProtocolFamily.PLACES, 128, 1, new byte[0])))
                        .reason());
    }
}
