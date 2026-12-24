package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HandoffRelayTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID COURIER = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final UUID DONOR = UUID.fromString("00000000-0000-0000-0000-0000000000c2");
    private static final UUID DESTINATION = UUID.fromString("00000000-0000-0000-0000-0000000000c3");

    private static HandoffRelay relay(UUID destination) {
        return new HandoffRelay(
                OWNER,
                COURIER,
                DONOR,
                destination,
                List.of(new HandoffEntry("minecraft:oak_log", 3), new HandoffEntry("minecraft:stone", 2)));
    }

    @Test
    void onlyTheVerifiedReceivedAmountBecomesDeliverable() {
        var relay = relay(DESTINATION);
        assertEquals(HandoffRelay.State.RECEIVING, relay.state());
        assertTrue(relay.onReceipt(List.of(
                new HandoffRelay.ReceiptLine("minecraft:oak_log", 3),
                new HandoffRelay.ReceiptLine("minecraft:stone", 1))));
        assertEquals(HandoffRelay.State.DELIVERING, relay.state());
        assertEquals(
                List.of(new HandoffEntry("minecraft:oak_log", 3), new HandoffEntry("minecraft:stone", 1)),
                relay.deliverableEntries());
        assertTrue(relay.markDelivered());
        assertEquals(HandoffRelay.State.DELIVERED, relay.state());
        assertFalse(relay.onReceipt(List.of(new HandoffRelay.ReceiptLine("minecraft:oak_log", 3))));
    }

    @Test
    void anEmptyOrMissingReceiptFailsWithoutStartingADelivery() {
        var empty = relay(null);
        assertFalse(empty.onReceipt(List.of(new HandoffRelay.ReceiptLine("minecraft:oak_log", 0))));
        assertEquals(HandoffRelay.State.FAILED, empty.state());
        assertTrue(empty.deliverableEntries().isEmpty());
        assertTrue(empty.reason().contains("nothing was received"));

        var missing = relay(null);
        assertFalse(missing.onReceipt(List.of()));
        assertEquals(HandoffRelay.State.FAILED, missing.state());
        assertTrue(missing.destinationIsOwner());
    }

    @Test
    void aReceiptNeverExceedsTheRequestedLine() {
        var relay = relay(DESTINATION);
        assertTrue(relay.onReceipt(List.of(
                new HandoffRelay.ReceiptLine("minecraft:oak_log", 9),
                new HandoffRelay.ReceiptLine("minecraft:stone", 9))));
        assertEquals(relay.requested(), relay.deliverableEntries());
    }
}
