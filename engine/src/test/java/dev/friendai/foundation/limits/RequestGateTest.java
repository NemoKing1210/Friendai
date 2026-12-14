package dev.friendai.foundation.limits;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** One server's concurrent model-request allowance: bounded in all, bounded per owner, fair between owners. */
class RequestGateTest {
    private static final UUID A = new UUID(0L, 1);
    private static final UUID B = new UUID(0L, 2);
    private static final UUID C = new UUID(0L, 3);
    private static final UUID D = new UUID(0L, 4);
    private static final UUID E = new UUID(0L, 5);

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
        RequestGate.Lease e = gate.admit(E);
        assertNotNull(e, "the waiting owner is served first");
        assertEquals(RequestGate.MAX_TOTAL, gate.running());
        gate.release(e);
        for (RequestGate.Lease lease : held) {
            gate.release(lease);
        }
        assertEquals(0, gate.running(), "every held lease releases exactly once");
    }

    @Test
    void aWaitingOwnerIsServedBeforeTheOwnerThatFreedTheSlot() {
        RequestGate gate = new RequestGate();
        RequestGate.Lease a1 = gate.admit(A);
        RequestGate.Lease a2 = gate.admit(A);
        gate.admit(B);
        gate.admit(B);
        gate.admit(C);
        gate.admit(C);
        gate.admit(D);
        gate.admit(D);
        assertEquals(RequestGate.MAX_TOTAL, gate.running());
        assertNull(gate.admit(E), "E waits at the server bound");

        gate.release(a1);
        assertNull(gate.admit(A), "A stays behind the waiting owner");
        assertNotNull(gate.admit(E), "the waiting owner is served");
        assertNull(gate.admit(A), "A still waits while the server stays full");
        gate.release(a2);
        assertNotNull(gate.admit(A), "A is served once its own request ends");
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
