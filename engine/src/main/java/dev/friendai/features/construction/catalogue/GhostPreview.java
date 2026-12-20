package dev.friendai.features.construction.catalogue;

import dev.friendai.features.construction.blueprint.Blueprint;
import dev.friendai.foundation.spatial.Pos;
import java.util.Objects;
import java.util.UUID;

/**
 * One unconfirmed ghost placement session. It belongs to one owner and companion, expires after a bounded time and
 * is confirmed only when the requester is the owner, in the same dimension, within range of the origin and inside the
 * world's vertical bounds. The session is pure; the server stores and expires it.
 */
public record GhostPreview(
        UUID sessionId,
        UUID owner,
        UUID companion,
        String entryId,
        Blueprint blueprint,
        GhostPlacement placement,
        String dimension,
        long expiresAtMillis) {
    public static final long TTL_MILLIS = 120_000L;

    public GhostPreview {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(companion, "companion");
        Objects.requireNonNull(blueprint, "blueprint");
        Objects.requireNonNull(placement, "placement");
        entryId = entryId == null ? "" : entryId;
        dimension = Objects.requireNonNull(dimension, "dimension");
    }

    public boolean expired(long nowMillis) {
        return nowMillis >= expiresAtMillis;
    }

    public GhostPreview move(int dx, int dz, int dy, int turnDelta) {
        GhostPlacement next = placement.nudge(dx, dz).raise(dy);
        int turns = Math.floorMod(next.turns() + turnDelta, 4);
        return new GhostPreview(
                sessionId,
                owner,
                companion,
                entryId,
                blueprint,
                new GhostPlacement(next.origin(), turns, next.lift()),
                dimension,
                expiresAtMillis);
    }

    /**
     * Validates one confirm against the live player and world bounds, without mutating any server state.
     *
     * @param requester the player asking to confirm
     * @param currentDimension the dimension the requester is in
     * @param requesterPos the requester's block position
     * @param maxDistance maximum Euclidean distance from the requester to the footprint center
     * @param minY world minimum build height
     * @param maxY world maximum build height
     */
    public ConfirmResult confirm(
            UUID requester,
            String currentDimension,
            Pos requesterPos,
            int maxDistance,
            int minY,
            int maxY,
            long nowMillis) {
        return validate(requester, currentDimension, requesterPos, maxDistance, minY, maxY, nowMillis);
    }

    /**
     * The full owner, expiry, dimension, world-bounds and range check without consuming the session. Start and update
     * use the same check so a ghost can never exist or move into a state confirm would refuse.
     */
    public ConfirmResult validate(
            UUID requester,
            String currentDimension,
            Pos requesterPos,
            int maxDistance,
            int minY,
            int maxY,
            long nowMillis) {
        if (expired(nowMillis)) return new ConfirmResult.Refused(ConfirmResult.Reason.EXPIRED);
        if (requester == null || !owner.equals(requester)) {
            return new ConfirmResult.Refused(ConfirmResult.Reason.FOREIGN_OWNER);
        }
        if (!dimension.equals(currentDimension)) {
            return new ConfirmResult.Refused(ConfirmResult.Reason.WRONG_DIMENSION);
        }
        Pos base = placement.base();
        if (minY != Integer.MIN_VALUE && maxY != Integer.MAX_VALUE) {
            for (Pos pos : placement.blocks(blueprint)) {
                if (pos.y() < minY || pos.y() > maxY) {
                    return new ConfirmResult.Refused(ConfirmResult.Reason.OUT_OF_BOUNDS);
                }
            }
        }
        int width = placement.rotatedWidth(blueprint);
        int depth = placement.rotatedDepth(blueprint);
        double centreX = base.x() + (width - 1) / 2.0;
        double centreY = base.y() + Math.max(0, blueprint.height() - 1) / 2.0;
        double centreZ = base.z() + (depth - 1) / 2.0;
        double dx = requesterPos.x() - centreX;
        double dy = requesterPos.y() - centreY;
        double dz = requesterPos.z() - centreZ;
        if (maxDistance >= 0 && dx * dx + dy * dy + dz * dz > (double) maxDistance * maxDistance) {
            return new ConfirmResult.Refused(ConfirmResult.Reason.OUT_OF_RANGE);
        }
        return new ConfirmResult.Confirmed(new PreviewSelection(blueprint, base, placement.turns(), dimension));
    }

    /** Confirms a session looked up by id; a missing or already consumed session is {@code STALE}. */
    public static ConfirmResult confirmSession(
            GhostPreview session,
            UUID requester,
            String currentDimension,
            Pos requesterPos,
            int maxDistance,
            int minY,
            int maxY,
            long nowMillis) {
        if (session == null) return new ConfirmResult.Refused(ConfirmResult.Reason.STALE);
        return session.confirm(requester, currentDimension, requesterPos, maxDistance, minY, maxY, nowMillis);
    }

    /** Requested, confirmed or refused outcome of one confirm. */
    public sealed interface ConfirmResult {
        record Confirmed(PreviewSelection selection) implements ConfirmResult {}

        record Refused(Reason reason) implements ConfirmResult {}

        enum Reason {
            STALE,
            EXPIRED,
            FOREIGN_OWNER,
            WRONG_DIMENSION,
            OUT_OF_RANGE,
            OUT_OF_BOUNDS,
            NO_COMPANION,
            NOT_FOUND,
            INVALID
        }
    }

    /** The exact selection a confirm authorized, ready to become a persisted preview intent. */
    public record PreviewSelection(Blueprint blueprint, Pos origin, int turns, String dimension) {
        public PreviewSelection {
            Objects.requireNonNull(blueprint, "blueprint");
            Objects.requireNonNull(origin, "origin");
            if (turns < 0 || turns > 3) throw new IllegalArgumentException("turns must be 0-3");
            Objects.requireNonNull(dimension, "dimension");
        }
    }
}
