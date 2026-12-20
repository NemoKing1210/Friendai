package dev.friendai.protocol.places;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.friendai.protocol.ClientRequestCodec;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.DecodedClientRequest;
import dev.friendai.protocol.ProtocolDirection;
import dev.friendai.protocol.ProtocolFamily;
import org.junit.jupiter.api.Test;

class RecoveryPlaceRequestCodecTest {
    private static PlaceRequest decode(PlaceRequest request) {
        DecodeResult<DecodedClientRequest> decoded = ClientRequestCodec.decode(ClientRequestCodec.encode(7, request));
        assertInstanceOf(DecodeResult.Valid.class, decoded);
        return (PlaceRequest)
                ((DecodeResult.Valid<DecodedClientRequest>) decoded).value().request();
    }

    @Test
    void encodesAndDecodesRecoveryRequests() {
        assertEquals(new PlaceRequest.RecoveryOpen(), decode(new PlaceRequest.RecoveryOpen()));
        assertEquals(new PlaceRequest.RecoveryClose(), decode(new PlaceRequest.RecoveryClose()));
        assertEquals(new PlaceRequest.RecoveryForget(3), decode(new PlaceRequest.RecoveryForget(3)));
        for (int operation = 5; operation <= 7; operation++) {
            assertEquals(true, ProtocolFamily.PLACES.supports(ProtocolDirection.CLIENT_TO_SERVER, operation));
        }
    }

    @Test
    void refusesANonPositiveForgetIndexAndUnknownOperation() {
        assertThrows(IllegalArgumentException.class, () -> new PlaceRequest.RecoveryForget(0));
        assertThrows(
                IllegalArgumentException.class, () -> ClientRequestCodec.encode(1, new PlaceRequest.RecoveryForget(0)));
    }
}
