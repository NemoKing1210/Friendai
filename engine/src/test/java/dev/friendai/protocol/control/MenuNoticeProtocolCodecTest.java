package dev.friendai.protocol.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.friendai.foundation.text.UserMessage;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolDirection;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.ProtocolFrame;
import dev.friendai.protocol.ProtocolFrameCodec;
import dev.friendai.protocol.ProtocolView;
import org.junit.jupiter.api.Test;

final class MenuNoticeProtocolCodecTest {
    @Test
    void roundTripsAnAnswerAddressedToAHistoryRow() {
        MenuNoticeView view = new MenuNoticeView(42, false, UserMessage.of("friendai.menu.retry.stale"));

        DecodeResult<ProtocolView<MenuNoticeView>> decoded =
                MenuNoticeProtocolCodec.decode(MenuNoticeProtocolCodec.encode(view));

        DecodeResult.Valid<ProtocolView<MenuNoticeView>> valid = assertInstanceOf(DecodeResult.Valid.class, decoded);
        assertEquals(0, valid.value().requestId(), "a notice is unsolicited, so it carries no request id");
        assertEquals(42, valid.value().value().jobId());
        assertFalse(valid.value().value().ok());
        assertEquals(
                "friendai.menu.retry.stale", valid.value().value().message().key());
    }

    @Test
    void carriesTheArgumentsOfANamedRefusal() {
        MenuNoticeView view =
                new MenuNoticeView(7, false, UserMessage.of("friendai.menu.retry.succeeded", "Move items"));

        MenuNoticeView decoded = ((DecodeResult.Valid<ProtocolView<MenuNoticeView>>)
                        MenuNoticeProtocolCodec.decode(MenuNoticeProtocolCodec.encode(view)))
                .value()
                .value();

        assertEquals(7, decoded.jobId());
        assertEquals("Move items", decoded.message().args().getFirst());
    }

    @Test
    void theFrameIsAControlViewOnItsOwnOperation() {
        byte[] encoded = MenuNoticeProtocolCodec.encode(new MenuNoticeView(3, false, UserMessage.of("k")));

        DecodeResult<ProtocolFrame> frame = ProtocolFrameCodec.decode(ProtocolDirection.SERVER_TO_CLIENT, encoded);

        DecodeResult.Valid<ProtocolFrame> valid = assertInstanceOf(DecodeResult.Valid.class, frame);
        assertEquals(MenuNoticeView.OPERATION, valid.value().operationId());
        assertEquals(ProtocolFamily.CONTROL.id(), valid.value().familyId());
    }

    @Test
    void aNegativeRowAndAnEmptyMessageAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> new MenuNoticeView(-1, false, UserMessage.of("k")));
        assertThrows(IllegalArgumentException.class, () -> new MenuNoticeView(1, true, null));
    }
}
