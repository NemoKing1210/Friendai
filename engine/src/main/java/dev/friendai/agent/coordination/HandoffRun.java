package dev.friendai.agent.coordination;

import java.util.List;
import java.util.UUID;

/**
 * The shared, server-thread state of one accepted handoff while its two bodies act it out: the giving companion walks
 * over and places the offered quantity in the world, and the receiving companion collects exactly those drops.
 *
 * <p>The run is never persisted. Before {@link State#THROWN} nothing has left the giving bag through this path, so an
 * abandoned run leaves both bags as they were; after it, the recorded drops are the source of truth and a reload,
 * cancel or retry leaves them where they lie. Nothing here recreates or refunds them.
 */
public final class HandoffRun {
    public enum State {
        /** Neither body has acted yet: the giving companion is still walking over. */
        PENDING,
        /** The offered stacks exist as ordinary world drops; their UUIDs are the receipt the receiver matches. */
        THROWN,
        /** The exchange stopped before the throw; nothing left the giving bag. */
        ABANDONED
    }

    private static final int MAX_REASON = 160;

    private final HandoffRequest offer;
    private final UUID sourceId;
    private final UUID targetId;

    private State state = State.PENDING;
    private String reason = "";
    private int thrown;
    private double originX;
    private double originY;
    private double originZ;
    private List<UUID> drops = List.of();

    public HandoffRun(HandoffRequest offer, UUID sourceId, UUID targetId) {
        if (offer == null) throw new IllegalArgumentException("offer is required");
        if (sourceId == null || targetId == null || sourceId.equals(targetId)) {
            throw new IllegalArgumentException("a handoff needs two different companions");
        }
        this.offer = offer;
        this.sourceId = sourceId;
        this.targetId = targetId;
    }

    /**
     * Records the commit of one throw: the exact drops now in the world, how many items they hold and where they were
     * placed. Refused unless the run is still pending, so a later attempt cannot replace the evidence of the first.
     */
    public boolean commitThrow(List<UUID> dropIds, int thrown, double originX, double originY, double originZ) {
        if (state != State.PENDING || dropIds == null || dropIds.isEmpty() || thrown <= 0) return false;
        this.drops = List.copyOf(dropIds);
        this.thrown = Math.min(thrown, offer.count());
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.state = State.THROWN;
        return true;
    }

    /** Stops the exchange before the throw, with the one line the receiver and the owners can quote. */
    public void abandon(String reason) {
        if (state != State.PENDING) return;
        state = State.ABANDONED;
        this.reason = bounded(reason);
    }

    private static String bounded(String text) {
        if (text == null) return "";
        String normalized = text.replaceAll("[\\p{Cc}\\s]+", " ").strip();
        return normalized.length() <= MAX_REASON ? normalized : normalized.substring(0, MAX_REASON);
    }

    public boolean pending() {
        return state == State.PENDING;
    }

    public boolean thrown() {
        return state == State.THROWN;
    }

    public boolean abandoned() {
        return state == State.ABANDONED;
    }

    public State state() {
        return state;
    }

    /** Why the attempt stopped before the throw, empty otherwise. */
    public String reason() {
        return reason;
    }

    /** The exact drops the giving companion placed in the world, empty until the throw commits. */
    public List<UUID> drops() {
        return drops;
    }

    /** How many items the committed throw placed, never more than the offered quantity. */
    public int thrownCount() {
        return thrown;
    }

    public double originX() {
        return originX;
    }

    public double originY() {
        return originY;
    }

    public double originZ() {
        return originZ;
    }

    /** The owner-authorized offer this run acts out; it also carries the expiry the attempt started with. */
    public HandoffRequest offer() {
        return offer;
    }

    public UUID offerId() {
        return offer.id();
    }

    public UUID sourceId() {
        return sourceId;
    }

    public UUID targetId() {
        return targetId;
    }

    public UUID fromOwner() {
        return offer.fromOwner();
    }

    public UUID toOwner() {
        return offer.toOwner();
    }

    public String item() {
        return offer.item();
    }

    public int count() {
        return offer.count();
    }

    public String dimension() {
        return offer.dimension();
    }

    public int x() {
        return offer.x();
    }

    public int y() {
        return offer.y();
    }

    public int z() {
        return offer.z();
    }
}
