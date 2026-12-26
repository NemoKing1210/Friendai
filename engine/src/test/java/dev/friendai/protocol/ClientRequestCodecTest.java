package dev.friendai.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.friendai.protocol.control.ControlRequest;
import org.junit.jupiter.api.Test;

final class ClientRequestCodecTest {
    @Test
    void encodesTypedBooleanRequestWithExplicitFamilyOperationAndRequestId() {
        byte[] encoded = ClientRequestCodec.encode(1, new ControlRequest.SetAutoRespawn(false));

        assertArrayEquals(new byte[] {1, 1, 8, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 1, 0}, encoded);
        DecodeResult<DecodedClientRequest> result = ClientRequestCodec.decode(encoded);
        assertInstanceOf(DecodeResult.Valid.class, result);
        DecodedClientRequest decoded = ((DecodeResult.Valid<DecodedClientRequest>) result).value();
        assertEquals(1, decoded.requestId());
        assertEquals(new ControlRequest.SetAutoRespawn(false), decoded.request());
    }

    @Test
    void roundTripsTheOwnerPauseRequest() {
        byte[] encoded = ClientRequestCodec.encode(2, new ControlRequest.SetPaused(true));

        DecodeResult<DecodedClientRequest> result = ClientRequestCodec.decode(encoded);
        assertInstanceOf(DecodeResult.Valid.class, result);
        DecodedClientRequest decoded = ((DecodeResult.Valid<DecodedClientRequest>) result).value();
        assertEquals(2, decoded.requestId());
        assertEquals(new ControlRequest.SetPaused(true), decoded.request());
    }

    @Test
    void roundTripsTheOwnerRetryRequest() {
        byte[] encoded = ClientRequestCodec.encode(3, new ControlRequest.RetryLast());

        DecodeResult<DecodedClientRequest> result = ClientRequestCodec.decode(encoded);
        assertInstanceOf(DecodeResult.Valid.class, result);
        DecodedClientRequest decoded = ((DecodeResult.Valid<DecodedClientRequest>) result).value();
        assertEquals(3, decoded.requestId());
        assertEquals(new ControlRequest.RetryLast(), decoded.request());
    }

    @Test
    void roundTripsTheOwnerGoalEdit() {
        byte[] encoded = ClientRequestCodec.encode(4, new ControlRequest.UpdateGoal(7L, "bring two stacks of oak"));

        DecodeResult<DecodedClientRequest> result = ClientRequestCodec.decode(encoded);
        assertInstanceOf(DecodeResult.Valid.class, result);
        DecodedClientRequest decoded = ((DecodeResult.Valid<DecodedClientRequest>) result).value();
        assertEquals(4, decoded.requestId());
        assertEquals(new ControlRequest.UpdateGoal(7L, "bring two stacks of oak"), decoded.request());
    }

    @Test
    void roundTripsAPlanPauseFromTheMenu() {
        byte[] encoded = ClientRequestCodec.encode(5, new ControlRequest.QueueEdit("pause", 7L, 0, 0, "owner"));

        DecodeResult<DecodedClientRequest> result = ClientRequestCodec.decode(encoded);
        assertInstanceOf(DecodeResult.Valid.class, result);
        DecodedClientRequest decoded = ((DecodeResult.Valid<DecodedClientRequest>) result).value();
        assertEquals(5, decoded.requestId());
        assertEquals(new ControlRequest.QueueEdit("pause", 7L, 0, 0, "owner"), decoded.request());
    }

    @Test
    void roundTripsTheFollowTargetControlRequest() {
        ControlRequest.SetFollowTarget request = new ControlRequest.SetFollowTarget("companion:1234");
        byte[] encoded = ClientRequestCodec.encode(9, request);

        assertInstanceOf(
                DecodeResult.Valid.class, ProtocolFrameCodec.decode(ProtocolDirection.CLIENT_TO_SERVER, encoded));
        DecodeResult<DecodedClientRequest> decoded = ClientRequestCodec.decode(encoded);
        assertInstanceOf(DecodeResult.Valid.class, decoded);
        DecodedClientRequest value = ((DecodeResult.Valid<DecodedClientRequest>) decoded).value();
        assertEquals(9, value.requestId());
        assertEquals(request, value.request());
    }

    @Test
    void roundTripsTheOutlineToggle() {
        byte[] encoded = ClientRequestCodec.encode(6, new ControlRequest.ToggleOutline());

        DecodeResult<DecodedClientRequest> result = ClientRequestCodec.decode(encoded);
        assertInstanceOf(DecodeResult.Valid.class, result);
        DecodedClientRequest decoded = ((DecodeResult.Valid<DecodedClientRequest>) result).value();
        assertEquals(6, decoded.requestId());
        assertEquals(new ControlRequest.ToggleOutline(), decoded.request());
    }

    @Test
    void roundTripsATargetedRetryBesideTheUntargetedOne() {
        ControlRequest.RetryJob request = new ControlRequest.RetryJob(42L, "timed_out");
        DecodeResult<DecodedClientRequest> decoded = ClientRequestCodec.decode(ClientRequestCodec.encode(7, request));

        assertInstanceOf(DecodeResult.Valid.class, decoded);
        DecodedClientRequest value = ((DecodeResult.Valid<DecodedClientRequest>) decoded).value();
        assertEquals(7, value.requestId());
        assertEquals(new ControlRequest.RetryJob(42L, "TIMED_OUT"), value.request());
        // An old client's empty op-15 body still decodes, and the two operations stay distinct on the wire.
        assertInstanceOf(
                DecodeResult.Valid.class,
                ClientRequestCodec.decode(ClientRequestCodec.encode(8, new ControlRequest.RetryLast())));
        assertThrows(IllegalArgumentException.class, () -> new ControlRequest.RetryJob(0L, "FAILED"));
        assertThrows(IllegalArgumentException.class, () -> new ControlRequest.RetryJob(1L, "x".repeat(17)));
    }

    @Test
    void rejectsNoncanonicalBooleanAndMalformedUtf8BeforeDispatch() {
        byte[] invalidBoolean = {1, 1, 8, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 1, 2};
        byte[] invalidUtf8Rename = {1, 1, 7, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 3, 0, 1, (byte) 0xff};

        assertInstanceOf(DecodeResult.Malformed.class, ClientRequestCodec.decode(invalidBoolean));
        assertInstanceOf(DecodeResult.Malformed.class, ClientRequestCodec.decode(invalidUtf8Rename));
    }

    @Test
    void enforcesRenameAndToolArgumentBoundsInEncodedUtf8Bytes() {
        String maxName = "é".repeat(64);
        byte[] rename = ClientRequestCodec.encode(1, new ControlRequest.Rename(maxName));
        DecodeResult<DecodedClientRequest> decoded = ClientRequestCodec.decode(rename);

        assertInstanceOf(DecodeResult.Valid.class, decoded);
        assertEquals(
                1, ((DecodeResult.Valid<DecodedClientRequest>) decoded).value().requestId());
        assertEquals(
                new ControlRequest.Rename(maxName),
                ((DecodeResult.Valid<DecodedClientRequest>) decoded).value().request());
        assertThrows(
                IllegalArgumentException.class,
                () -> ClientRequestCodec.encode(2, new ControlRequest.Rename(maxName + "é")));
        assertThrows(
                IllegalArgumentException.class,
                () -> ClientRequestCodec.encode(3, new ControlRequest.InvokeTool("tool", "x".repeat(2_001))));
        ControlRequest.InvokeTool maxArgs = new ControlRequest.InvokeTool("tool", "x".repeat(2_000));
        DecodeResult<DecodedClientRequest> maxArgsDecoded =
                ClientRequestCodec.decode(ClientRequestCodec.encode(4, maxArgs));
        assertEquals(
                4,
                ((DecodeResult.Valid<DecodedClientRequest>) maxArgsDecoded)
                        .value()
                        .requestId());
        assertEquals(
                maxArgs,
                ((DecodeResult.Valid<DecodedClientRequest>) maxArgsDecoded)
                        .value()
                        .request());
    }

    @Test
    void pendingPlanDecisionsRoundTripWithTheirExactId() {
        var approve = new ControlRequest.PlanDecision(5L, true);
        var reject = new ControlRequest.PlanDecision(5L, false);
        DecodeResult<DecodedClientRequest> first = ClientRequestCodec.decode(ClientRequestCodec.encode(1, approve));
        assertInstanceOf(DecodeResult.Valid.class, first);
        assertEquals(
                approve,
                ((DecodeResult.Valid<DecodedClientRequest>) first).value().request());
        DecodeResult<DecodedClientRequest> second = ClientRequestCodec.decode(ClientRequestCodec.encode(2, reject));
        assertInstanceOf(DecodeResult.Valid.class, second);
        assertEquals(
                reject,
                ((DecodeResult.Valid<DecodedClientRequest>) second).value().request());
        assertThrows(IllegalArgumentException.class, () -> new ControlRequest.PlanDecision(0L, true));
    }

    @Test
    void identityCheckedJobHoldEditsRoundTripAndRejectAnEmptyIdentity() {
        var edit = new ControlRequest.QueueJobEdit(
                9L, dev.friendai.foundation.companion.CompanionId.create(), "smelt_items", "blocked", "defer", 6000);
        DecodeResult<DecodedClientRequest> result = ClientRequestCodec.decode(ClientRequestCodec.encode(3, edit));
        assertInstanceOf(DecodeResult.Valid.class, result);
        assertEquals(
                edit,
                ((DecodeResult.Valid<DecodedClientRequest>) result).value().request());
        assertThrows(
                IllegalArgumentException.class,
                () -> new ControlRequest.QueueJobEdit(9L, null, "smelt_items", "blocked", "pause", 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ControlRequest.QueueJobEdit(
                        0L,
                        dev.friendai.foundation.companion.CompanionId.create(),
                        "smelt_items",
                        "blocked",
                        "pause",
                        0));
    }
}
