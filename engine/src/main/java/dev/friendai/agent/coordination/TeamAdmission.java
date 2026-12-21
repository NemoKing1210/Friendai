package dev.friendai.agent.coordination;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One shared per-tick allowance for starting team work, fair across owners.
 *
 * <p>A team order asks a server tick for several bodies at once. The tick admits at most {@link #MAX_PER_TICK}
 * assignment jobs across every owner, taking owners in rotation so a busy owner cannot spend another owner's share
 * turn after turn. A request that does not fit stays queued and keeps its place; it is offered again on a later tick
 * instead of being dropped. All state is server-thread state: this class makes no allocation in the common path and
 * no clock reads of its own.
 */
public final class TeamAdmission {
    /** The most assignment jobs one server tick starts, across every owner. */
    public static final int MAX_PER_TICK = 4;

    private long tick = Long.MIN_VALUE;
    private int used;
    private final LinkedList<UUID> rotation = new LinkedList<>();
    private final Map<UUID, Integer> waiting = new LinkedHashMap<>();

    /**
     * Offers {@code count} admissions for one owner on {@code tickId}.
     *
     * @return how many of them may start now; a request that cannot start keeps its place in the rotation
     */
    public int admit(UUID owner, int count, long tickId) {
        if (owner == null || count <= 0) return 0;
        if (tickId != tick) {
            tick = tickId;
            used = 0;
        }
        // The head of the line is served first, and only the head. An owner that is already in line does not
        // overtake whoever was turned away before it just because it asks again; the caller re-asks every tick for
        // the work it still has pending, so a repeat request while waiting adds nothing.
        if (!waiting.isEmpty() && !rotation.getFirst().equals(owner)) {
            remember(owner, count);
            return 0;
        }
        int granted = Math.min(count, MAX_PER_TICK - used);
        if (granted <= 0) {
            remember(owner, count);
            return 0;
        }
        used += granted;
        int left = count - granted;
        if (left > 0) {
            waiting.put(owner, left);
            if (!rotation.contains(owner)) rotation.add(owner);
        } else {
            waiting.remove(owner);
            rotation.remove(owner);
        }
        return granted;
    }

    /** The number of admissions a waiting owner still has queued, in rotation order. */
    public List<Integer> waitingCounts() {
        List<Integer> counts = new ArrayList<>(waiting.size());
        for (UUID owner : rotation) {
            counts.add(waiting.getOrDefault(owner, 0));
        }
        return List.copyOf(counts);
    }

    /** Forgets one owner's waiting request, when it timed out or its team run was stopped. */
    public void cancel(UUID owner) {
        if (owner == null) return;
        waiting.remove(owner);
        rotation.remove(owner);
    }

    /** Forgets waiting requests, for a shutdown or a test. */
    public void reset() {
        tick = Long.MIN_VALUE;
        used = 0;
        rotation.clear();
        waiting.clear();
    }

    /**
     * Records what an owner still has queued. A repeat request from an owner already waiting does not add its own
     * count again: the waiting number is that owner's whole remaining batch, so asking twice cannot inflate it.
     */
    private void remember(UUID owner, int count) {
        // The caller re-asks every tick for what it still has pending, so a repeat request never adds to the place
        // the owner already holds; only the first request creates one.
        if (!waiting.containsKey(owner)) {
            waiting.put(owner, count);
            rotation.add(owner);
        }
    }
}
