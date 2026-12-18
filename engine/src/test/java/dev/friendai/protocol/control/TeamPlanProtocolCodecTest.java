package dev.friendai.protocol.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.companion.view.TeamPlanView;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolDataException;
import dev.friendai.protocol.ProtocolDirection;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.ProtocolView;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

final class TeamPlanProtocolCodecTest {
    private static TeamPlanView activeView() {
        return new TeamPlanView(
                true,
                true,
                false,
                2,
                4,
                2,
                2,
                0,
                List.of(
                        new TeamPlanView.Row("Ada", "minecraft:iron_ore", 1, 1, false, "picked_up", "done"),
                        new TeamPlanView.Row("Bo", "", 0, 0, false, "", "running")));
    }

    @Test
    void roundTripsTheActivePlanAndItsClaimedOperations() {
        byte[] encoded = TeamPlanProtocolCodec.encode(activeView(), 9);
        DecodeResult.Valid<ProtocolView<TeamPlanView>> decoded =
                assertInstanceOf(DecodeResult.Valid.class, TeamPlanProtocolCodec.decode(encoded));
        assertEquals(9, decoded.value().requestId());
        assertEquals(activeView(), decoded.value().value());
        assertTrue(ProtocolFamily.CONTROL.supports(ProtocolDirection.CLIENT_TO_SERVER, 29));
        assertTrue(ProtocolFamily.CONTROL.supports(ProtocolDirection.CLIENT_TO_SERVER, 30));
        assertTrue(ProtocolFamily.CONTROL.supports(ProtocolDirection.SERVER_TO_CLIENT, 132));
    }

    @Test
    void rejectsMoreRowsThanTheBoundAndInvalidRows() {
        List<TeamPlanView.Row> rows = new ArrayList<>();
        for (int i = 0; i <= TeamPlanView.MAX_ROWS; i++) {
            rows.add(new TeamPlanView.Row("W" + i, "", 0, 0, false, "", "running"));
        }
        assertThrows(
                ProtocolDataException.class,
                () -> TeamPlanProtocolCodec.encode(new TeamPlanView(true, true, false, 1, 0, 0, 0, 0, rows), 1));
        assertThrows(
                ProtocolDataException.class,
                () -> TeamPlanProtocolCodec.encode(
                        new TeamPlanView(
                                true,
                                false,
                                true,
                                1,
                                1,
                                1,
                                0,
                                0,
                                List.of(new TeamPlanView.Row("Ada", "", 1, 2, false, "", "done"))),
                        1));
        assertThrows(
                ProtocolDataException.class,
                () -> TeamPlanProtocolCodec.encode(
                        new TeamPlanView(
                                true,
                                false,
                                true,
                                1,
                                0,
                                0,
                                0,
                                0,
                                List.of(new TeamPlanView.Row("Ada", "", 0, 0, false, "", "arbitrary"))),
                        1));
        assertThrows(
                ProtocolDataException.class,
                () -> TeamPlanProtocolCodec.encode(
                        new TeamPlanView(
                                true,
                                false,
                                true,
                                1,
                                0,
                                0,
                                0,
                                0,
                                List.of(new TeamPlanView.Row("w".repeat(129), "", 0, 0, false, "", "running"))),
                        1));
    }

    @Test
    void rejectsAnOversizedFrame() {
        String padding = "p".repeat(20 * 1024);
        TeamPlanView oversized = new TeamPlanView(
                true, false, true, 1, 1, 1, 0, 0, List.of(new TeamPlanView.Row(padding, "", 1, 1, false, "", "done")));
        assertThrows(ProtocolDataException.class, () -> TeamPlanProtocolCodec.encode(oversized, 1));
    }
}
