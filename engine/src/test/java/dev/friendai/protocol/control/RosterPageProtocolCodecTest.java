package dev.friendai.protocol.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.companion.view.RosterPageView;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.companion.CompanionRoster;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolCapabilities;
import dev.friendai.protocol.ProtocolDataException;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.ProtocolView;
import dev.friendai.protocol.ProtocolViewCodec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class RosterPageProtocolCodecTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-0000000000aa");

    @Test
    void roundTripsABoundedPageWithItsCursorAndMembershipRevision() {
        List<RosterPageView.Entry> entries = List.of(
                new RosterPageView.Entry(id(1), "Ada", true, "idle", 0),
                new RosterPageView.Entry(id(2), "Bo", false, "away", 1));
        RosterPageView page = new RosterPageView(7, entries, id(2), true);

        byte[] encoded = RosterPageProtocolCodec.encode(page, 11);
        DecodeResult.Valid<ProtocolView<RosterPageView>> decoded =
                assertInstanceOf(DecodeResult.Valid.class, RosterPageProtocolCodec.decode(encoded));

        assertEquals(11, decoded.value().requestId());
        assertEquals(page, decoded.value().value());
        assertEquals(Optional.of(id(2)), decoded.value().value().nextId());
        assertEquals(2, decoded.value().value().counted(), "a page built without a count carries its own entries");
        assertEquals(0, decoded.value().value().limit());
    }

    @Test
    void roundTripsTheLeaderMarkAndAnOldPageWithoutItReadsFalse() {
        RosterPageView page = new RosterPageView(
                4, List.of(new RosterPageView.Entry(id(1), "Ada", true, "idle", 0, true)), null, false);
        DecodeResult.Valid<ProtocolView<RosterPageView>> decoded = assertInstanceOf(
                DecodeResult.Valid.class, RosterPageProtocolCodec.decode(RosterPageProtocolCodec.encode(page, 1)));
        assertTrue(decoded.value().value().entries().getFirst().leader());

        String old = "{\"revision\":4,\"entries\":[{\"id\":{\"value\":\"" + id(1).value()
                + "\"},\"name\":\"Ada\",\"present\":true,\"status\":\"idle\",\"creationOrder\":0}],"
                + "\"next\":null,\"hasMore\":false}";
        byte[] encoded = ProtocolViewCodec.encode(
                ProtocolFamily.CONTROL, RosterPageProtocolCodec.OPERATION_ID, 1, old.getBytes(StandardCharsets.UTF_8));
        DecodeResult.Valid<ProtocolView<RosterPageView>> legacy =
                assertInstanceOf(DecodeResult.Valid.class, RosterPageProtocolCodec.decode(encoded));
        assertFalse(legacy.value().value().entries().getFirst().leader(), "an old page has no leader mark");
    }

    @Test
    void roundTripsTheOwnersCountAndQuota() {
        RosterPageView page = new RosterPageView(3, List.of(), null, false, 4, 10);
        DecodeResult.Valid<ProtocolView<RosterPageView>> decoded = assertInstanceOf(
                DecodeResult.Valid.class, RosterPageProtocolCodec.decode(RosterPageProtocolCodec.encode(page, 1)));
        assertEquals(4, decoded.value().value().counted());
        assertEquals(10, decoded.value().value().limit());
    }

    @Test
    void rejectsANegativeCountOrQuota() {
        assertThrows(
                ProtocolDataException.class,
                () -> RosterPageProtocolCodec.encode(new RosterPageView(1, List.of(), null, false, -1, 10), 1));
        assertThrows(
                ProtocolDataException.class,
                () -> RosterPageProtocolCodec.encode(new RosterPageView(1, List.of(), null, false, 0, -1), 1));
    }

    @Test
    void rejectsMoreThanThirtyTwoEntriesAndDuplicateIdentities() {
        List<RosterPageView.Entry> tooMany = new ArrayList<>();
        for (int i = 0; i < RosterPageView.MAX_ENTRIES + 1; i++) {
            tooMany.add(new RosterPageView.Entry(id(i), "C" + i, true, "idle", i));
        }
        assertThrows(
                ProtocolDataException.class,
                () -> RosterPageProtocolCodec.encode(new RosterPageView(1, tooMany, null, false), 1));

        RosterPageView duplicate = new RosterPageView(1, List.of(entry(id(1), 0), entry(id(1), 1)), null, false);
        assertThrows(ProtocolDataException.class, () -> RosterPageProtocolCodec.encode(duplicate, 1));
    }

    @Test
    void rejectsAnOverLongNameAndStatusOnEncodeAndDecode() {
        RosterPageView longName = new RosterPageView(
                1, List.of(new RosterPageView.Entry(id(1), "n".repeat(129), true, "idle", 0)), null, false);
        assertThrows(ProtocolDataException.class, () -> RosterPageProtocolCodec.encode(longName, 1));

        RosterPageView longStatus = new RosterPageView(
                1, List.of(new RosterPageView.Entry(id(1), "Ada", true, "s".repeat(33), 0)), null, false);
        assertThrows(ProtocolDataException.class, () -> RosterPageProtocolCodec.encode(longStatus, 1));

        String forged = "{\"revision\":1,\"entries\":[{\"id\":{\"value\":\"" + id(1).value()
                + "\"},\"name\":\"" + "n".repeat(129) + "\",\"present\":true,\"status\":\"idle\","
                + "\"creationOrder\":0}],\"next\":null,\"hasMore\":false}";
        byte[] encoded = ProtocolViewCodec.encode(
                ProtocolFamily.CONTROL,
                RosterPageProtocolCodec.OPERATION_ID,
                1,
                forged.getBytes(StandardCharsets.UTF_8));
        assertInstanceOf(DecodeResult.Malformed.class, RosterPageProtocolCodec.decode(encoded));
    }

    @Test
    void rejectsAFrameAboveTheSixteenKibibyteCap() {
        String padding = "p".repeat(20 * 1024);
        String forged = "{\"revision\":1,\"entries\":[],\"next\":null,\"hasMore\":false,\"pad\":\"" + padding + "\"}";
        byte[] encoded = ProtocolViewCodec.encode(
                ProtocolFamily.CONTROL,
                RosterPageProtocolCodec.OPERATION_ID,
                1,
                forged.getBytes(StandardCharsets.UTF_8));

        assertTrue(encoded.length > RosterPageProtocolCodec.MAX_FRAME_BYTES);
        assertInstanceOf(DecodeResult.Malformed.class, RosterPageProtocolCodec.decode(encoded));
    }

    @Test
    void aCursorPageStartsStrictlyAfterTheLastCreationOrderAlreadyShown() {
        CompanionRoster roster = new CompanionRoster();
        for (int i = 0; i < 3; i++) {
            CompanionId id = CompanionId.create();
            roster.reserve(OWNER, id, "C" + i, CompanionId.create());
            roster.publish(id, UUID.randomUUID());
        }

        CompanionRoster.Page first = roster.page(OWNER, Optional.empty(), 2);
        CompanionRoster.Page second = roster.page(OWNER, first.next(), 2);
        RosterPageView wirePage = new RosterPageView(
                3,
                second.entries().stream()
                        .map(entry ->
                                new RosterPageView.Entry(entry.id(), entry.name(), true, "idle", entry.creationOrder()))
                        .toList(),
                second.next().orElse(null),
                second.hasMore());

        DecodeResult.Valid<ProtocolView<RosterPageView>> decoded = assertInstanceOf(
                DecodeResult.Valid.class, RosterPageProtocolCodec.decode(RosterPageProtocolCodec.encode(wirePage, 2)));

        long lastShown = first.entries().getLast().creationOrder();
        assertFalse(decoded.value().value().entries().isEmpty());
        assertTrue(decoded.value().value().entries().stream().allMatch(entry -> entry.creationOrder() > lastShown));
    }

    @Test
    void anOldPeerThatDoesNotNegotiateTheRosterCapabilityKeepsTheLegacyControlFamily() {
        ProtocolCapabilities oldPeer = ProtocolCapabilities.of("friendai:control");
        ProtocolCapabilities current = ProtocolCapabilities.friendai();

        assertTrue(current.supports("friendai:control.roster"));
        ProtocolCapabilities negotiated = current.negotiatedWith(oldPeer);
        assertTrue(negotiated.supportsFamily(ProtocolFamily.CONTROL));
        assertFalse(negotiated.supports("friendai:control.roster"));

        ProtocolCapabilities bothPeers = current.negotiatedWith(current);
        assertTrue(bothPeers.supports("friendai:control.roster"));
    }

    private static RosterPageView.Entry entry(CompanionId id, long order) {
        return new RosterPageView.Entry(id, "C" + order, true, "idle", order);
    }

    private static CompanionId id(long suffix) {
        return new CompanionId(new UUID(0, suffix));
    }
}
