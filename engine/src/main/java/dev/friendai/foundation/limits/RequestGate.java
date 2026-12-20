package dev.friendai.foundation.limits;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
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
 * <p>Admission is work-conserving: a waiting owner that has already reached its own limit cannot hold the server's
 * idle capacity hostage, because every other waiting owner that fits is served in its place while the saturated owner
 * keeps its position. An owner turned away keeps its place in a waiting line, and an owner that frees a slot cannot
 * take it while another owner that fits still waits. Player and recovery turns wait in their own queue ahead of
 * optional background work, so an interactive order is admitted before a free-time draft; each class is otherwise
 * served first-come first-served. All calls are expected on the thread that owns the brains; nothing here is
 * synchronized.
 */
public final class RequestGate {
    /** The most model requests this server runs at once, across every owner. */
    public static final int MAX_TOTAL = 8;
    /** The most model requests one owner runs at once, however many bodies the owner has. */
    public static final int MAX_PER_OWNER = 2;

    /** Why a turn asks for a slot: an answer someone is waiting for, or optional work that may wait longer. */
    public enum Priority {
        /** A player's own order and a recovery turn: admitted before background work whenever both fit. */
        INTERACTIVE,
        /** Optional work such as a free-time draft or a lookahead plan. */
        BACKGROUND
    }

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

    /** One owner waiting for a slot, with the class it was first seen in; a later interactive ask upgrades it. */
    private static final class Waiter {
        private final UUID owner;
        private Priority priority;

        private Waiter(UUID owner, Priority priority) {
            this.owner = owner;
            this.priority = priority;
        }
    }

    /** Every waiter in arrival order; the class decides service order, this order breaks ties inside a class. */
    private final Map<UUID, Waiter> waiting = new LinkedHashMap<>();

    private final Map<UUID, Integer> admitted = new HashMap<>();
    private int total;

    /** Asks for one request slot for {@code owner}; null when this owner has to wait for one. */
    public Lease admit(UUID owner) {
        return admit(owner, Priority.BACKGROUND);
    }

    /**
     * Asks for one slot in an explicit class. The caller must keep retrying while it gets null; a slot that is never
     * held during the wait is what keeps an abandoned wait from reserving capacity.
     */
    public Lease admit(UUID owner, Priority priority) {
        if (owner == null) return null;
        if (unbounded) {
            total++;
            return new Lease(owner);
        }
        Priority asked = priority == null ? Priority.BACKGROUND : priority;
        Waiter waiter = waiting.get(owner);
        if (waiter != null) {
            // A turn upgraded from background to interactive keeps its arrival order but moves to the front class.
            if (asked == Priority.INTERACTIVE) waiter.priority = Priority.INTERACTIVE;
        } else {
            waiting.put(owner, new Waiter(owner, asked));
        }
        Waiter next = nextEligible();
        if (next == null) {
            // Nothing waiting fits. Staying in the line is what makes the retry fair; a request that fits later is
            // served by its own retry, which finds itself as the next eligible waiter.
            return null;
        }
        if (!next.owner.equals(owner)) {
            // Capacity is free for somebody else, but not for this owner yet: it keeps waiting in order.
            return null;
        }
        waiting.remove(owner);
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

    /** How many owners wait for a slot. */
    public int waiting() {
        return waiting.size();
    }

    /** True when this owner is waiting for a slot and must be retried later. */
    public boolean waiting(UUID owner) {
        return waiting.containsKey(owner);
    }

    /** The class this owner waits in, or null when it is not waiting. */
    public Priority waitingAs(UUID owner) {
        Waiter waiter = waiting.get(owner);
        return waiter == null ? null : waiter.priority;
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

    /**
     * The earliest waiter that can be served right now: every interactive waiter ahead of every background one, and
     * within a class in arrival order. A waiters whose own per-owner limit is reached does not fit, so it cannot hold
     * capacity other owners could use; when its own request ends it becomes eligible again at its original place.
     */
    private Waiter nextEligible() {
        if (total >= MAX_TOTAL) return null;
        List<UUID> order = new ArrayList<>(waiting.keySet());
        for (Priority priority : Priority.values()) {
            for (Iterator<UUID> it = order.iterator(); it.hasNext(); ) {
                Waiter candidate = waiting.get(it.next());
                if (candidate.priority != priority) continue;
                if (running(candidate.owner) < MAX_PER_OWNER) return candidate;
            }
        }
        return null;
    }

    private Lease take(UUID owner) {
        total++;
        admitted.merge(owner, 1, Integer::sum);
        return new Lease(owner);
    }
}
