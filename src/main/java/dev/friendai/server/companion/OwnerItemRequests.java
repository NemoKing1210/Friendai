package dev.friendai.server.companion;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.inventory.OwnerItemRequest;
import dev.friendai.task.OwnerItemRequestPort;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Server-owned transient pending requests for items the owning player must supply. One request per companion; the
 * map is cleared on every terminal path, owner logout and companion unload, so a late drop cannot satisfy a new order.
 * Server thread only.
 */
public final class OwnerItemRequests implements OwnerItemRequestPort {
    private final Map<UUID, OwnerItemRequest.Request> pending = new HashMap<>();

    @Override
    public synchronized OwnerItemRequest.Request open(
            CompanionEntity companion, String itemId, int count, long timeoutTicks) {
        OwnerItemRequest.Request existing = current(companion);
        if (existing != null) return existing;
        if (companion == null || companion.ownerUuid() == null || itemId == null || itemId.isBlank()) return null;
        if (companion.owner().isEmpty()) return null;
        UUID companionKey = companion.getUUID();
        OwnerItemRequest.Ask ask = new OwnerItemRequest.Ask(
                companionKey.toString(), companion.ownerUuid().toString(), itemId.strip(), count);
        OwnerItemRequest.Request opened = OwnerItemRequest.open(
                Optional.empty(), UUID.randomUUID().toString(), ask, now(companion), timeoutTicks);
        pending.put(companionKey, opened);
        return opened;
    }

    @Override
    public synchronized OwnerItemRequest.Request resume(CompanionEntity companion, OwnerItemRequest.Request request) {
        if (companion == null || request == null || companion.ownerUuid() == null) return null;
        OwnerItemRequest.Request next = new OwnerItemRequest.Request(
                request.id(),
                companion.getUUID().toString(),
                companion.ownerUuid().toString(),
                request.itemId(),
                request.requested(),
                request.received(),
                request.expiresAtTick(),
                request.status());
        pending.put(companion.getUUID(), next);
        return next;
    }

    @Override
    public synchronized OwnerItemRequest.Request current(CompanionEntity companion) {
        if (companion == null) return null;
        UUID key = companion.getUUID();
        OwnerItemRequest.Request request = pending.get(key);
        if (request == null) return null;
        // A removed or dead companion, or an offline owner, cannot take a handover.
        if (companion.isRemoved() || !companion.isAlive() || companion.owner().isEmpty()) {
            pending.remove(key);
            return null;
        }
        if (!request.open()) {
            pending.remove(key);
            return null;
        }
        return request;
    }

    @Override
    public synchronized OwnerItemRequest.Request tick(CompanionEntity companion, long nowTick, boolean cancelled) {
        if (companion == null) return null;
        UUID key = companion.getUUID();
        OwnerItemRequest.Request request = pending.get(key);
        if (request == null) return null;
        if (!request.open()) {
            pending.remove(key);
            return request;
        }
        OwnerItemRequest.Request next = OwnerItemRequest.tick(request, nowTick, cancelled);
        if (!next.open()) pending.remove(key);
        else pending.put(key, next);
        return next;
    }

    @Override
    public synchronized OwnerItemRequest.Result accept(CompanionEntity companion, OwnerItemRequest.Supply supply) {
        if (companion == null) {
            return new OwnerItemRequest.Result(
                    null, new OwnerItemRequest.Outcome(OwnerItemRequest.Status.CANCELLED, 0, 0, "no_request"));
        }
        UUID key = companion.getUUID();
        OwnerItemRequest.Request request = pending.get(key);
        if (request == null) {
            return new OwnerItemRequest.Result(
                    null, new OwnerItemRequest.Outcome(OwnerItemRequest.Status.CANCELLED, 0, 0, "no_request"));
        }
        OwnerItemRequest.Result result = OwnerItemRequest.accept(request, supply);
        if (result.request() == null || !result.request().open()) pending.remove(key);
        else pending.put(key, result.request());
        return result;
    }

    /** The open request for one companion, for diagnostics and tests; never creates one. */
    public synchronized OwnerItemRequest.Request active(CompanionEntity companion) {
        return current(companion);
    }

    @Override
    public synchronized void clear(CompanionEntity companion) {
        if (companion != null) pending.remove(companion.getUUID());
    }

    @Override
    public synchronized void clearForOwner(UUID owner) {
        if (owner == null) return;
        String id = owner.toString();
        pending.values().removeIf(request -> id.equals(request.ownerId()));
    }

    private static long now(CompanionEntity companion) {
        return companion.level() == null ? 0L : companion.level().getGameTime();
    }
}
