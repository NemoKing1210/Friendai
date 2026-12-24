package dev.friendai.agent.coordination;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Pure state of one relay order: a courier receives a requested bundle from a donor, then delivers only the verified
 * received amounts to the destination (the owner when {@code destinationId} is null, or another companion). Nothing
 * is credited before the donor's receipt settles, and a zero receipt ends the relay without a delivery run.
 */
public final class HandoffRelay {
    public enum State {
        RECEIVING,
        DELIVERING,
        DELIVERED,
        FAILED
    }

    private final UUID owner;
    private final UUID courierId;
    private final UUID donorId;
    private final UUID destinationId;
    private final List<HandoffEntry> requested;
    private List<HandoffEntry> received = List.of();
    private State state = State.RECEIVING;
    private String reason = "";

    public HandoffRelay(UUID owner, UUID courierId, UUID donorId, UUID destinationId, List<HandoffEntry> requested) {
        if (owner == null || courierId == null || donorId == null) {
            throw new IllegalArgumentException("owner, courier and donor are required");
        }
        if (courierId.equals(donorId)) throw new IllegalArgumentException("the courier cannot be its own donor");
        if (destinationId != null && destinationId.equals(courierId)) {
            throw new IllegalArgumentException("the courier cannot be the destination");
        }
        this.owner = owner;
        this.courierId = courierId;
        this.donorId = donorId;
        this.destinationId = destinationId;
        this.requested = HandoffBundle.checked(requested);
    }

    /**
     * Applies the donor handoff's per-item receipt. Only what was actually picked up becomes deliverable, capped at
     * the requested line; receiving nothing is an honest terminal failure.
     */
    public boolean onReceipt(List<ReceiptLine> lines) {
        if (state != State.RECEIVING) return false;
        if (lines == null || lines.isEmpty()) {
            state = State.FAILED;
            reason = "nothing was received from the donor";
            return false;
        }
        List<HandoffEntry> deliver = new ArrayList<>();
        for (HandoffEntry entry : requested) {
            int got = 0;
            for (ReceiptLine line : lines) {
                if (line != null && entry.item().equals(line.item())) got += Math.max(0, line.received());
            }
            got = Math.min(got, entry.count());
            if (got > 0) deliver.add(new HandoffEntry(entry.item(), got));
        }
        if (deliver.isEmpty()) {
            state = State.FAILED;
            reason = "nothing was received from the donor";
            return false;
        }
        this.received = List.copyOf(deliver);
        this.state = State.DELIVERING;
        return true;
    }

    /** One line of the donor receipt as the engine sees it, without raw item stacks. */
    public record ReceiptLine(String item, int received) {}

    public List<HandoffEntry> deliverableEntries() {
        return received;
    }

    public boolean markDelivered() {
        if (state != State.DELIVERING) return false;
        state = State.DELIVERED;
        return true;
    }

    public boolean markFailed(String reason) {
        if (state == State.DELIVERED || state == State.FAILED) return false;
        state = State.FAILED;
        this.reason = reason == null ? "" : reason.strip();
        return true;
    }

    public State state() {
        return state;
    }

    public String reason() {
        return reason;
    }

    public UUID owner() {
        return owner;
    }

    public UUID courierId() {
        return courierId;
    }

    public UUID donorId() {
        return donorId;
    }

    public UUID destinationId() {
        return destinationId;
    }

    public boolean destinationIsOwner() {
        return destinationId == null;
    }

    public List<HandoffEntry> requested() {
        return requested;
    }
}
