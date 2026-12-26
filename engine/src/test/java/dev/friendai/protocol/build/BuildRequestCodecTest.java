package dev.friendai.protocol.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.friendai.protocol.ClientRequestCodec;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.DecodedClientRequest;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class BuildRequestCodecTest {
    @Test
    void roundTripsCatalogueAndGhostOperationsOnTheBuildFamily() {
        UUID session = UUID.fromString("00000000-0000-0000-0000-000000000123");
        List<BuildRequest> requests = List.of(
                new BuildRequest.Catalogue(" tower "),
                new BuildRequest.GhostStart("generator:house", 10, 64, -20, 2),
                new BuildRequest.GhostUpdate(session, 1, -2, 3, 1),
                new BuildRequest.GhostConfirm(session),
                new BuildRequest.GhostCancel(session),
                new BuildRequest.BasePreviewStart(" Riverside ", 1),
                new BuildRequest.BasePreviewVariant(session, 1),
                new BuildRequest.BasePreviewConfirm(session),
                new BuildRequest.BasePreviewCancel(session));

        long id = 1;
        for (BuildRequest request : requests) {
            DecodeResult<DecodedClientRequest> decoded =
                    ClientRequestCodec.decode(ClientRequestCodec.encode(id, request));
            DecodedClientRequest value = ((DecodeResult.Valid<DecodedClientRequest>) decoded).value();
            assertEquals(id, value.requestId());
            assertEquals(request.family(), dev.friendai.protocol.ProtocolFamily.BUILD);
            assertEquals(request, value.request());
            id++;
        }
    }

    @Test
    void rejectsOutOfBoundsRequestsBeforeEncoding() {
        UUID session = UUID.randomUUID();
        assertThrows(IllegalArgumentException.class, () -> new BuildRequest.Catalogue("x".repeat(65)));
        assertThrows(IllegalArgumentException.class, () -> new BuildRequest.GhostStart("", 0, 64, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new BuildRequest.GhostStart("generator:house", 0, 64, 0, 4));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildRequest.GhostStart("generator:house", 30_000_001, 64, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new BuildRequest.GhostUpdate(session, 17, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new BuildRequest.GhostUpdate(session, 0, 0, 0, 4));
        assertThrows(IllegalArgumentException.class, () -> new BuildRequest.GhostConfirm(null));
        assertThrows(IllegalArgumentException.class, () -> new BuildRequest.BasePreviewStart("x".repeat(65), 0));
        assertThrows(IllegalArgumentException.class, () -> new BuildRequest.BasePreviewStart("base", 16));
        assertThrows(IllegalArgumentException.class, () -> new BuildRequest.BasePreviewVariant(null, 0));
        assertThrows(IllegalArgumentException.class, () -> new BuildRequest.BasePreviewConfirm(null));
    }

    @Test
    void aWrongFamilyOrUnknownOperationIsNotDecodedAsAnotherRequest() {
        assertInstanceOf(
                DecodeResult.Unsupported.class,
                ClientRequestCodec.decode(new byte[] {1, 8, 99, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0}));
    }
}
