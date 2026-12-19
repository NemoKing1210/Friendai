package dev.friendai.features.inventory;

import java.util.Optional;

/**
 * One bounded pending request from a companion/owner task for a named item and count. The owner asks through the
 * normal speech/chat path (model-authored; no hardcoded diagnostic line) and supplies items by real drop pickup or
 * inventory transfer only from the owning player; other players, guests, unrelated items and late/duplicate drops
 * cannot satisfy it. The request expires or cancels cleanly and is transient, never creating or teleporting items.
 */
public final class OwnerItemRequest {
    public static final int MAX_COUNT = 64;

    public enum Status {
        OPEN,
        SATISFIED,
        TIMED_OUT,
        CANCELLED
    }

    public record Request(
            String id,
            String companionId,
            String ownerId,
            String itemId,
            int requested,
            int received,
            long expiresAtTick,
            Status status) {
        public Request {
            if (id == null
                    || id.isBlank()
                    || companionId == null
                    || ownerId == null
                    || itemId == null
                    || itemId.isBlank()) {
                throw new IllegalArgumentException("id, companion, owner and item are required");
            }
            requested = Math.max(1, Math.min(MAX_COUNT, requested));
            received = Math.max(0, Math.min(requested, received));
            status = status == null ? Status.OPEN : status;
        }

        public int remaining() {
            return Math.max(0, requested - received);
        }

        public boolean open() {
            return status == Status.OPEN;
        }
    }

    public record Ask(String companionId, String ownerId, String itemId, int count) {}

    public record Supply(
            String companionId, String ownerId, String sourcePlayerId, String itemId, int count, long tick) {}

    public record Outcome(Status status, int accepted, int remaining, String reason) {}

    private OwnerItemRequest() {}

    /** Opens one request for this companion/owner; an existing open request is returned instead of opening a second. */
    public static Request open(Optional<Request> existing, String id, Ask ask, long nowTick, long timeoutTicks) {
        if (ask == null) throw new IllegalArgumentException("ask required");
        if (existing != null && existing.isPresent() && existing.get().open()) return existing.get();
        long expires = nowTick + Math.max(1L, timeoutTicks);
        return new Request(
                id,
                ask.companionId(),
                ask.ownerId(),
                ask.itemId(),
                Math.max(1, Math.min(MAX_COUNT, ask.count())),
                0,
                expires,
                Status.OPEN);
    }

    /** Marks an expired or cancelled request terminal; a satisfied request stays satisfied. */
    public static Request tick(Request request, long nowTick, boolean cancelled) {
        if (request == null) return null;
        if (!request.open()) return request;
        if (cancelled) {
            return new Request(
                    request.id(),
                    request.companionId(),
                    request.ownerId(),
                    request.itemId(),
                    request.requested(),
                    request.received(),
                    request.expiresAtTick(),
                    Status.CANCELLED);
        }
        if (nowTick >= request.expiresAtTick()) {
            return new Request(
                    request.id(),
                    request.companionId(),
                    request.ownerId(),
                    request.itemId(),
                    request.requested(),
                    request.received(),
                    request.expiresAtTick(),
                    Status.TIMED_OUT);
        }
        return request;
    }

    /** Accepts only an owning-player supply of the requested item; returns the updated request and outcome. */
    public static Result accept(Request request, Supply supply) {
        if (request == null) return new Result(null, new Outcome(Status.CANCELLED, 0, 0, "no_request"));
        if (!request.open())
            return new Result(request, new Outcome(request.status(), 0, request.remaining(), "not_open"));
        if (supply == null)
            return new Result(request, new Outcome(request.status(), 0, request.remaining(), "missing_supply"));
        if (!request.companionId().equals(supply.companionId())) {
            return new Result(request, new Outcome(request.status(), 0, request.remaining(), "other_companion"));
        }
        if (!request.ownerId().equals(supply.sourcePlayerId())) {
            return new Result(request, new Outcome(request.status(), 0, request.remaining(), "not_owner"));
        }
        if (!request.itemId().equals(supply.itemId())) {
            return new Result(request, new Outcome(request.status(), 0, request.remaining(), "wrong_item"));
        }
        if (supply.count() <= 0) {
            return new Result(request, new Outcome(request.status(), 0, request.remaining(), "empty_supply"));
        }
        int accepted = Math.min(supply.count(), request.remaining());
        int received = request.received() + accepted;
        Status status = received >= request.requested() ? Status.SATISFIED : request.status();
        Request next = new Request(
                request.id(),
                request.companionId(),
                request.ownerId(),
                request.itemId(),
                request.requested(),
                received,
                request.expiresAtTick(),
                status);
        return new Result(
                next,
                new Outcome(status, accepted, next.remaining(), status == Status.SATISFIED ? "satisfied" : "partial"));
    }

    public record Result(Request request, Outcome outcome) {}

    /** A cancelled/expired/satisfied request ignores a late drop, so it can never satisfy a new order. */
    public static Outcome lateSupply(Request request, Supply supply) {
        if (request == null) return new Outcome(Status.CANCELLED, 0, 0, "no_request");
        if (!request.open()) return new Outcome(request.status(), 0, request.remaining(), "late_after_terminal");
        return accept(request, supply).outcome();
    }
}
