package dev.friendai.protocol.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.companion.view.RosterPageView;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.protocol.ClientRequestCodec;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.DecodedClientRequest;
import dev.friendai.protocol.ProtocolDirection;
import dev.friendai.protocol.ProtocolFamily;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class RosterControlRequestCodecTest {
    private static final CompanionId TARGET = new CompanionId(new UUID(0, 7));

    @Test
    void roundTripsTheFirstRosterPage() {
        assertRoundTrip(new ControlRequest.Roster(Optional.empty(), 32));
    }

    @Test
    void roundTripsACursorPage() {
        assertRoundTrip(new ControlRequest.Roster(Optional.of(TARGET), 1));
    }

    @Test
    void roundTripsCreateWithAndWithoutARequestedName() {
        assertRoundTrip(new ControlRequest.Create("Ada"));
        assertRoundTrip(new ControlRequest.Create(""));
    }

    @Test
    void roundTripsEveryTargetedNamedAction() {
        assertRoundTrip(new ControlRequest.Call(TARGET));
        assertRoundTrip(new ControlRequest.DismissNamed(TARGET));
        assertRoundTrip(new ControlRequest.RenameNamed(TARGET, "Bo"));
        assertRoundTrip(new ControlRequest.StopNamed(TARGET));
        assertRoundTrip(new ControlRequest.TeleportNamed(TARGET));
        assertRoundTrip(new ControlRequest.SelectCompanion(TARGET));
        assertRoundTrip(new ControlRequest.Promote(TARGET));
    }

    @Test
    void everyNewOperationIsRegisteredOnTheControlFamilyAndDistinct() {
        int[] operations = {
            new ControlRequest.Roster(Optional.empty(), 1).operationId(),
            new ControlRequest.Create("").operationId(),
            new ControlRequest.Call(TARGET).operationId(),
            new ControlRequest.DismissNamed(TARGET).operationId(),
            new ControlRequest.RenameNamed(TARGET, "Bo").operationId(),
            new ControlRequest.StopNamed(TARGET).operationId(),
            new ControlRequest.TeleportNamed(TARGET).operationId(),
            new ControlRequest.SelectCompanion(TARGET).operationId(),
            new ControlRequest.Promote(TARGET).operationId()
        };
        assertEquals(9, java.util.Arrays.stream(operations).distinct().count());
        for (int operationId : operations) {
            assertTrue(operationId >= 20 && operationId <= 28, "new operations start at 20");
            assertTrue(ProtocolFamily.CONTROL.supports(ProtocolDirection.CLIENT_TO_SERVER, operationId));
        }
        assertTrue(ProtocolFamily.CONTROL.supports(ProtocolDirection.SERVER_TO_CLIENT, 130));
    }

    @Test
    void rejectsOutOfRangeLimitsAndNamesThatAreEmptyOrTooLong() {
        assertThrows(IllegalArgumentException.class, () -> new ControlRequest.Roster(Optional.empty(), 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ControlRequest.Roster(Optional.empty(), RosterPageView.MAX_ENTRIES + 1));
        assertThrows(IllegalArgumentException.class, () -> new ControlRequest.Create("n".repeat(65)));
        assertThrows(IllegalArgumentException.class, () -> new ControlRequest.RenameNamed(TARGET, " "));
        assertThrows(IllegalArgumentException.class, () -> new ControlRequest.RenameNamed(TARGET, "n".repeat(65)));
        assertThrows(IllegalArgumentException.class, () -> new ControlRequest.Call(null));
    }

    private static void assertRoundTrip(ControlRequest request) {
        byte[] encoded = ClientRequestCodec.encode(9, request);
        DecodeResult<DecodedClientRequest> decoded = ClientRequestCodec.decode(encoded);
        assertInstanceOf(DecodeResult.Valid.class, decoded);
        DecodedClientRequest value = ((DecodeResult.Valid<DecodedClientRequest>) decoded).value();
        assertEquals(9, value.requestId());
        assertEquals(request, value.request());
    }
}
