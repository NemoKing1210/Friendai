package dev.friendai.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.inventory.OwnerItemRequest;

/**
 * Narrow server-side access to the one transient pending owner-item request per companion. Tasks use this port instead
 * of naming the server service; it never persists or creates items.
 */
public interface OwnerItemRequestPort {
    /** Opens or returns the companion's open request for the owning player. */
    OwnerItemRequest.Request open(CompanionEntity companion, String itemId, int count, long timeoutTicks);

    /** Restores a request already opened before a reload, keeping its id, counts and expiry. */
    OwnerItemRequest.Request resume(CompanionEntity companion, OwnerItemRequest.Request request);

    /** The companion's open request, or null when none is open for a live companion and online owner. */
    OwnerItemRequest.Request current(CompanionEntity companion);

    /** Advances expiry/cancellation; returns the updated request or null when no request is stored. */
    OwnerItemRequest.Request tick(CompanionEntity companion, long nowTick, boolean cancelled);

    /** Accepts one real supply through the pure request policy and clears the request once terminal. */
    OwnerItemRequest.Result accept(CompanionEntity companion, OwnerItemRequest.Supply supply);

    /** Drops the companion's pending request on every terminal path. */
    void clear(CompanionEntity companion);

    /** Drops every pending request owned by the player, such as on logout. */
    void clearForOwner(java.util.UUID owner);

    OwnerItemRequestPort UNAVAILABLE = new OwnerItemRequestPort() {
        @Override
        public OwnerItemRequest.Request open(CompanionEntity companion, String itemId, int count, long timeoutTicks) {
            return null;
        }

        @Override
        public OwnerItemRequest.Request resume(CompanionEntity companion, OwnerItemRequest.Request request) {
            return null;
        }

        @Override
        public OwnerItemRequest.Request current(CompanionEntity companion) {
            return null;
        }

        @Override
        public OwnerItemRequest.Request tick(CompanionEntity companion, long nowTick, boolean cancelled) {
            return null;
        }

        @Override
        public OwnerItemRequest.Result accept(CompanionEntity companion, OwnerItemRequest.Supply supply) {
            return new OwnerItemRequest.Result(
                    null, new OwnerItemRequest.Outcome(OwnerItemRequest.Status.CANCELLED, 0, 0, "no_request"));
        }

        @Override
        public void clear(CompanionEntity companion) {}

        @Override
        public void clearForOwner(java.util.UUID owner) {}
    };
}
