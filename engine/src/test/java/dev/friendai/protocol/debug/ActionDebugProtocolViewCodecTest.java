package dev.friendai.protocol.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolBodyWriter;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.ProtocolView;
import dev.friendai.protocol.ProtocolViewBodies;
import java.util.List;
import org.junit.jupiter.api.Test;

final class ActionDebugProtocolViewCodecTest {
    private static ActionDebugView.CompanionActivity activity(int companionId) {
        return new ActionDebugView.CompanionActivity(
                companionId,
                true,
                "waiting_reply",
                "mine four oak logs",
                "Mine 4 oak logs",
                "phase=searching, tries=2",
                40,
                200,
                "manual_pause",
                "queue plan gather wood (mine_blocks)",
                "searching",
                2,
                "oak logs",
                "path oak logs: NO_PATH, 20 nodes, 4 ms",
                1,
                3,
                List.of("mine_block_at", "craft_item"),
                "shift",
                "gather wood",
                "bring 16 logs home",
                "",
                "none",
                "break",
                "Mine minecraft:oak_log",
                "");
    }

    @Test
    void roundTripsEveryCompanionFieldWithItsRequestId() {
        ActionDebugView view = new ActionDebugView(List.of(activity(7), activity(9)));

        byte[] encoded = ActionDebugProtocolViewCodec.encode(view, 31);
        DecodeResult.Valid<ProtocolView<ActionDebugView>> decoded =
                assertInstanceOf(DecodeResult.Valid.class, ActionDebugProtocolViewCodec.decode(encoded));

        assertEquals(31, decoded.value().requestId());
        assertEquals(view, decoded.value().value());
    }

    @Test
    void clipsLongTextWithoutSplittingSurrogatePairs() {
        ActionDebugView.CompanionActivity longActivity = new ActionDebugView.CompanionActivity(
                4,
                false,
                "",
                "",
                "😀".repeat(160),
                "y".repeat(500),
                0,
                0,
                "",
                "",
                "idle",
                0,
                "",
                "",
                0,
                0,
                List.of("mine_blocks", "craft_item", "smelt_items"),
                "",
                "",
                "",
                "",
                "",
                "",
                "",
                "");

        byte[] encoded = ActionDebugProtocolViewCodec.encode(new ActionDebugView(List.of(longActivity)));
        DecodeResult.Valid<ProtocolView<ActionDebugView>> decoded =
                assertInstanceOf(DecodeResult.Valid.class, ActionDebugProtocolViewCodec.decode(encoded));
        ActionDebugView.CompanionActivity back =
                decoded.value().value().companions().getFirst();

        assertEquals(ActionDebugView.MAX_TEXT_CHARS, back.task().length());
        assertEquals(ActionDebugView.MAX_TEXT_CHARS, back.taskStatus().length());
        assertEquals(List.of("mine_blocks", "craft_item"), back.upcomingSteps());
    }

    @Test
    void rejectsTooManyCompanionsAndUnknownOperation() {
        ProtocolBodyWriter out = new ProtocolBodyWriter();
        out.writeUnsignedByte(ActionDebugView.MAX_COMPANIONS + 1);
        byte[] encoded = ProtocolViewBodies.encode(
                ProtocolFamily.DEBUG, ActionDebugProtocolViewCodec.OPERATION, 0, out.toByteArray());
        assertInstanceOf(DecodeResult.Malformed.class, ActionDebugProtocolViewCodec.decode(encoded));

        ActionDebugView view = new ActionDebugView(List.of());
        byte[] valid = ActionDebugProtocolViewCodec.encode(view);
        assertTrue(valid.length > 0);
        assertInstanceOf(
                DecodeResult.Unsupported.class,
                dev.friendai.protocol.debug.MovementDebugProtocolViewCodec.decode(valid));
    }
}
