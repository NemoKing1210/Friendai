package dev.friendai.foundation.limits;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.limits.RequestGate.Priority;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * One server's concurrent model-request allowance: bounded in all, bounded per owner, fair between owners, and never
 * idle while an owner that fits is waiting. Each test retries exactly as a brain does, because a waiter is served by
 * its own next ask, not by the release of another turn.
 */
class RequestGateTest {
    private static final UUID A = new UUID(0L, 1);
    private static final UUID B = new UUID(0L, 2);
    private static final UUID C = new UUID(0L, 3);
    private static final UUID D = new UUID(0L, 4);
    private static final UUID E = new UUID(0L, 5);

    /** One brain's retry loop: ask until a lease comes back. */
    private static RequestGate.Lease waitFor(RequestGate gate, UUID owner, Priority priority) {
        for (int attempt = 0; attempt < 8; attempt++) {
            RequestGate.Lease lease = gate.admit(owner, priority);
            if (lease != null) return lease;
        }
        return null;
    }

    /** Fills the whole server allowance from four owners at their own limit. */
    private static List<RequestGate.Lease> fill(RequestGate gate) {
        List<RequestGate.Lease> held = new ArrayList<>();
        for (UUID owner : List.of(A, B, C, D)) {
            held.add(gate.admit(owner));
            held.add(gate.admit(owner));
        }
        assertEquals(RequestGate.MAX_TOTAL, gate.running());
        return held;
    }

    @Test
    void oneOwnerCannotTakeMoreThanItsShare() {
        RequestGate gate = new RequestGate();
        RequestGate.Lease first = gate.admit(A);
        RequestGate.Lease second = gate.admit(A);
        assertNotNull(first);
        assertNotNull(second);
        assertNull(gate.admit(A), "a third request from the same owner waits");
        assertEquals(RequestGate.MAX_PER_OWNER, gate.running(A));
        assertTrue(gate.waiting(A), "the refused owner keeps a place");

        gate.release(first);
        assertEquals(1, gate.running(A), "a release frees exactly one slot");
        RequestGate.Lease third = gate.admit(A);
        assertNotNull(third, "the freed slot is available to the same owner");
        gate.release(second);
        gate.release(second);
        assertEquals(1, gate.running(A), "releasing the same lease twice frees one slot only");
        gate.release(third);
        assertEquals(0, gate.running(A));
    }

    @Test
    void theServerBoundIsSharedAndTheFifthOwnerWaits() {
        RequestGate gate = new RequestGate();
        List<RequestGate.Lease> held = new ArrayList<>();
        for (UUID owner : List.of(A, B, C, D)) {
            held.add(gate.admit(owner));
            held.add(gate.admit(owner));
        }
        assertEquals(RequestGate.MAX_TOTAL, gate.running(), "four owners fill the server's allowance");
        assertNull(gate.admit(E), "the fifth owner is refused, not dropped");
        assertEquals(1, gate.waiting());

        gate.release(held.remove(0));
        RequestGate.Lease e = waitFor(gate, E, Priority.INTERACTIVE);
        assertNotNull(e, "the waiting owner is served first");
        assertEquals(RequestGate.MAX_TOTAL, gate.running());
        gate.release(e);
        for (RequestGate.Lease lease : held) {
            gate.release(lease);
        }
        assertEquals(0, gate.running(), "every held lease releases exactly once");
    }

    @Test
    void aSaturatedWaitingOwnerDoesNotHoldIdleCapacity() {
        RequestGate gate = new RequestGate();
        List<RequestGate.Lease> held = fill(gate);
        // B is at its own limit; its next ask makes it the oldest waiter.
        assertNull(gate.admit(B), "B is at its own limit and starts waiting");
        assertNull(gate.admit(E), "E waits behind B");
        assertEquals(2, gate.waiting());

        // A's slot opens. B still cannot use it; E must not be held behind a saturated owner.
        gate.release(held.get(0));
        assertNull(gate.admit(B), "the saturated owner cannot use the idle slot");
        RequestGate.Lease e = waitFor(gate, E, Priority.INTERACTIVE);
        assertNotNull(e, "the eligible waiting owner uses the idle capacity");
        assertEquals(RequestGate.MAX_TOTAL, gate.running());

        gate.release(e);
        for (RequestGate.Lease lease : held) {
            gate.release(lease);
        }
        RequestGate.Lease b3 = waitFor(gate, B, Priority.INTERACTIVE);
        assertNotNull(b3, "the saturated owner is admitted once its own requests end");
        assertEquals(1, gate.running(B), "its share is still respected");
    }

    @Test
    void aWaitingOwnerIsServedBeforeTheOwnerThatFreedTheSlot() {
        RequestGate gate = new RequestGate();
        List<RequestGate.Lease> held = fill(gate);
        assertNull(gate.admit(E), "E waits at the server bound");

        // Free one of A's two slots; A asks again at once and must stay behind E.
        gate.release(held.get(0));
        assertNull(gate.admit(A), "A stays behind the waiting owner");
        assertNotNull(gate.admit(E), "the waiting owner is served");
        assertNull(gate.admit(A), "A still waits while the server stays full");
        gate.release(held.get(1)); // free A's other slot
        assertNotNull(gate.admit(A), "A is served once its own request ends");
    }

    @Test
    void anInteractiveWaitIsServedBeforeABackgroundOne() {
        RequestGate gate = new RequestGate();
        List<RequestGate.Lease> held = fill(gate);
        assertNull(gate.admit(D, Priority.BACKGROUND), "D waits as background work");
        assertNull(gate.admit(E, Priority.INTERACTIVE), "E waits as interactive work");

        gate.release(held.get(0)); // one global slot, with A still at its own bound

        RequestGate.Lease e = gate.admit(E, Priority.INTERACTIVE);
        assertNotNull(e, "the interactive waiter is served before the older background one");
        assertEquals(Priority.BACKGROUND, gate.waitingAs(D), "the background waiter keeps its place");
    }

    @Test
    void anUpgradedWaiterMovesToTheFrontClass() {
        RequestGate gate = new RequestGate();
        fill(gate);
        assertNull(gate.admit(E, Priority.BACKGROUND), "E waits as background work");
        assertEquals(Priority.BACKGROUND, gate.waitingAs(E));

        gate.admit(E, Priority.INTERACTIVE);
        assertEquals(Priority.INTERACTIVE, gate.waitingAs(E), "a real player line upgrades the wait");
    }

    @Test
    void forgettingAWaitingOwnerReleasesItsPlace() {
        RequestGate gate = new RequestGate();
        for (UUID owner : List.of(A, B, C, D)) {
            gate.admit(owner);
            gate.admit(owner);
        }
        assertNull(gate.admit(E));
        assertEquals(1, gate.waiting());
        gate.forget(E);
        assertEquals(0, gate.waiting(), "a disconnected owner leaves no place behind it");
    }

    @Test
    void resetForgetsEveryAdmission() {
        RequestGate gate = new RequestGate();
        RequestGate.Lease lease = gate.admit(A);
        gate.admit(A);
        assertNull(gate.admit(A));
        gate.reset();
        assertEquals(0, gate.running());
        assertEquals(0, gate.waiting());
        RequestGate.Lease fresh = gate.admit(B);
        assertNotNull(fresh, "the server starts fresh");
        gate.release(fresh);
        gate.release(lease);
        assertEquals(0, gate.running(), "a lease from before the reset releases cleanly");
    }

    @Test
    void theUnboundedGateAdmitsEverything() {
        RequestGate gate = RequestGate.unbounded();
        List<RequestGate.Lease> leases = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            leases.add(gate.admit(A));
        }
        assertTrue(leases.stream().allMatch(java.util.Objects::nonNull));
        for (RequestGate.Lease lease : leases) {
            gate.release(lease);
        }
        assertEquals(0, gate.running(), "every lease releases");
    }
}
