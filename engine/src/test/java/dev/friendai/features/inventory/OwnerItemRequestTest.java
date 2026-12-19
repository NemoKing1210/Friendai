package dev.friendai.features.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class OwnerItemRequestTest {
    private static final OwnerItemRequest.Ask ASK = new OwnerItemRequest.Ask("comp-1", "owner-1", "minecraft:bone", 3);

    @Test
    void opensOneRequestAndOnlyOwningPlayerSupplySatisfiesIt() {
        var request = OwnerItemRequest.open(Optional.empty(), "req-1", ASK, 100L, 200L);
        assertEquals(OwnerItemRequest.Status.OPEN, request.status());
        assertEquals(3, request.remaining());
        assertEquals(300L, request.expiresAtTick());
        var second = OwnerItemRequest.open(Optional.of(request), "req-2", ASK, 110L, 200L);
        assertEquals("req-1", second.id(), "one pending request per companion/owner");

        var guest = OwnerItemRequest.accept(
                request, new OwnerItemRequest.Supply("comp-1", "owner-1", "guest-9", "minecraft:bone", 3, 120L));
        assertEquals("not_owner", guest.outcome().reason());
        assertEquals(3, guest.request().remaining());
        var wrong = OwnerItemRequest.accept(
                request, new OwnerItemRequest.Supply("comp-1", "owner-1", "owner-1", "minecraft:cod", 3, 120L));
        assertEquals("wrong_item", wrong.outcome().reason());
        var partial = OwnerItemRequest.accept(
                request, new OwnerItemRequest.Supply("comp-1", "owner-1", "owner-1", "minecraft:bone", 2, 120L));
        assertEquals(OwnerItemRequest.Status.OPEN, partial.outcome().status());
        assertEquals(1, partial.outcome().remaining());
        assertEquals(2, partial.outcome().accepted());
        var done = OwnerItemRequest.accept(
                partial.request(),
                new OwnerItemRequest.Supply("comp-1", "owner-1", "owner-1", "minecraft:bone", 5, 130L));
        assertEquals(OwnerItemRequest.Status.SATISFIED, done.outcome().status());
        assertEquals(1, done.outcome().accepted(), "never accepts more than requested");
        assertEquals(0, done.outcome().remaining());
        assertTrue(!done.request().open());
    }

    @Test
    void expiresCancelsAndIgnoresLateDrops() {
        var request = OwnerItemRequest.open(Optional.empty(), "req-1", ASK, 100L, 50L);
        assertEquals(
                OwnerItemRequest.Status.OPEN,
                OwnerItemRequest.tick(request, 149L, false).status());
        assertEquals(
                OwnerItemRequest.Status.TIMED_OUT,
                OwnerItemRequest.tick(request, 150L, false).status());
        var cancelled = OwnerItemRequest.tick(request, 120L, true);
        assertEquals(OwnerItemRequest.Status.CANCELLED, cancelled.status());
        assertEquals(
                "late_after_terminal",
                OwnerItemRequest.lateSupply(
                                cancelled,
                                new OwnerItemRequest.Supply("comp-1", "owner-1", "owner-1", "minecraft:bone", 3, 121L))
                        .reason());
        var satisfied = OwnerItemRequest.accept(
                        request, new OwnerItemRequest.Supply("comp-1", "owner-1", "owner-1", "minecraft:bone", 3, 110L))
                .request();
        assertEquals(
                "late_after_terminal",
                OwnerItemRequest.lateSupply(
                                satisfied,
                                new OwnerItemRequest.Supply("comp-1", "owner-1", "owner-1", "minecraft:bone", 3, 111L))
                        .reason());
        assertEquals(
                "other_companion",
                OwnerItemRequest.accept(
                                request,
                                new OwnerItemRequest.Supply("comp-2", "owner-1", "owner-1", "minecraft:bone", 1, 111L))
                        .outcome()
                        .reason());
        assertEquals("no_request", OwnerItemRequest.accept(null, null).outcome().reason());
    }
}
