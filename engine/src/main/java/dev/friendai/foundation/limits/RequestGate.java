package dev.friendai.foundation.limits;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * A bounded number of concurrent model requests across a whole server, and a fair share per owner.
 *
 * <p>One brain turn spends at least one provider request, and a turn may need several. With several bodies per owner,
 * three owners each giving a two-body order used to start six requests at once: nothing counted them, so a rented
 * provider saw a burst and a slow provider could stack turns for minutes. This gate counts them instead. It admits at
 * most {@link #MAX_TOTAL} at once and at most {@link #MAX_PER_OWNER} per owner, so one owner with ten companions
 * cannot take the server's whole allowance. A turn that cannot start is retried by its brain after a short delay,
 * which delays work rather than dropping it.
 *
 * <p>An owner turned away keeps its place in a waiting line, and an owner that frees a slot cannot take it while
 * another owner still waits; that is what stops a busy owner from re-taking its own share turn after turn while
 * another owner waits forever. All calls are expected on the thread that owns the brains; nothing here is
 * synchronized.
 */
public final class RequestGate {
    /** The most model requests this server runs at once, across every owner. */
    public static final int MAX_TOTAL = 8;
    /** The most model requests one owner runs at once, however many bodies the owner has. */
    public static final int MAX_PER_OWNER = 2;

    private final boolean unbounded;

    /** The server-wide allowance: {@link #MAX_TOTAL} in all, {@link #MAX_PER_OWNER} per owner. */
    public RequestGate() {
        this(false);
    }

    private RequestGate(boolean unbounded) {
        this.unbounded = unbounded;
    }

    /** A gate that admits everything, for a brain that shares no allowance: a standalone brain or a unit test. */
    public static RequestGate unbounded() {
        return new RequestGate(true);
    }

    /** A slot one request holds until it ends; it knows its owner, and releasing it twice is a no-op. */
    public static final class Lease {
        private final UUID owner;
        private boolean released;

        private Lease(UUID owner) {
            this.owner = owner;
        }

        public UUID owner() {
            return owner;
        }

        public boolean released() {
            return released;
        }
    }

    private final Map<UUID, Integer> admitted = new HashMap<>();
    private final Deque<UUID> waiting = new ArrayDeque<>();
    private int total;

    /** Asks for one request slot for {@code owner}; null when this owner has to wait for one. */
    public Lease admit(UUID owner) {
        if (owner == null) return null;
        if (unbounded) {
            total++;
            return new Lease(owner);
        }
        if (!waiting.isEmpty()) {
            // Owners turned away earlier go first: an owner that is not at the head waits even when a slot is free.
            if (!waiting.peekFirst().equals(owner)) {
                remember(owner);
                return null;
            }
            if (!fits(owner)) {
                return null; // keep its place; its own requests must end before it can start more
            }
            waiting.pollFirst();
            return take(owner);
        }
        if (!fits(owner)) {
            remember(owner);
            return null;
        }
        return take(owner);
    }

    /** How many requests one owner currently runs. */
    public int running(UUID owner) {
        return admitted.getOrDefault(owner, 0);
    }

    /** How many requests this gate runs in all. */
    public int running() {
        return total;
    }

    /** How many owners wait for a slot, in the order they will be served. */
    public int waiting() {
        return waiting.size();
    }

    /** True when this owner is waiting for a slot and must be retried later. */
    public boolean waiting(UUID owner) {
        return waiting.contains(owner);
    }

    /** Releases a lease back to the gate; a second release of the same lease does nothing. */
    public void release(Lease lease) {
        if (lease == null || lease.released) return;
        lease.released = true;
        total = Math.max(0, total - 1);
        if (unbounded) return; // no per-owner tally to maintain
        admitted.computeIfPresent(lease.owner, (ignored, count) -> count <= 1 ? null : count - 1);
    }

    /** Forgets a disconnected owner's waiting place; its held leases still release through their own callbacks. */
    public void forget(UUID owner) {
        if (!unbounded) waiting.remove(owner);
    }

    /** Forgets every admission, for a shutdown or a test. */
    public void reset() {
        admitted.clear();
        waiting.clear();
        total = 0;
    }

    private boolean fits(UUID owner) {
        return total < MAX_TOTAL && running(owner) < MAX_PER_OWNER;
    }

    private Lease take(UUID owner) {
        total++;
        admitted.merge(owner, 1, Integer::sum);
        return new Lease(owner);
    }

    /** Records an owner that was turned away; it waits once, however often it asks. */
    private void remember(UUID owner) {
        if (!waiting.contains(owner)) {
            waiting.addLast(owner);
        }
    }
}
