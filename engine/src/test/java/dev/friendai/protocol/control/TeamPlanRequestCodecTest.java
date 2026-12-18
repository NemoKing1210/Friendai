package dev.friendai.protocol.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import dev.friendai.protocol.ClientRequestCodec;
import dev.friendai.protocol.DecodeResult;
import org.junit.jupiter.api.Test;

final class TeamPlanRequestCodecTest {
    @Test
    void roundTripsTheCrewPlanReadAndStopRequests() {
        DecodeResult.Valid<dev.friendai.protocol.DecodedClientRequest> read = assertInstanceOf(
                DecodeResult.Valid.class,
                ClientRequestCodec.decode(ClientRequestCodec.encode(7, new ControlRequest.Team())));
        assertEquals(7, read.value().requestId());
        assertEquals(new ControlRequest.Team(), read.value().request());
        DecodeResult.Valid<dev.friendai.protocol.DecodedClientRequest> stop = assertInstanceOf(
                DecodeResult.Valid.class,
                ClientRequestCodec.decode(ClientRequestCodec.encode(8, new ControlRequest.StopTeam())));
        assertEquals(8, stop.value().requestId());
        assertEquals(new ControlRequest.StopTeam(), stop.value().request());
    }
}
