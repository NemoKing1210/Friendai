package dev.friendai.agent.coordination;

import java.util.List;
import java.util.UUID;

/**
 * The shared, server-thread state of one authorized handoff while its two bodies act it out: the giving companion walks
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

    private final UUID fromOwner;
    private final UUID toOwner;
    private final String item;
    private final int count;
    private final UUID sourceId;
    private final UUID targetId;

    private State state = State.PENDING;
    private String reason = "";
    private long progressTick = -1;
    private int thrown;
    private double originX;
    private double originY;
    private double originZ;
    private List<UUID> drops = List.of();

    public HandoffRun(HandoffRequest offer, UUID sourceId, UUID targetId) {
        this(offer.fromOwner(), offer.toOwner(), offer.item(), offer.count(), sourceId, targetId);
    }

    /** The owner directed both companions, so this run needs no offer in the two-owner consent book. */
    public static HandoffRun forTeammates(UUID owner, String item, int count, UUID sourceId, UUID targetId) {
        return new HandoffRun(owner, owner, item, count, sourceId, targetId);
    }

    private HandoffRun(UUID fromOwner, UUID toOwner, String item, int count, UUID sourceId, UUID targetId) {
        if (fromOwner == null || toOwner == null) throw new IllegalArgumentException("handoff owners are required");
        if (sourceId == null || targetId == null || sourceId.equals(targetId)) {
            throw new IllegalArgumentException("a handoff needs two different companions");
        }
        if (item == null || item.isBlank() || count < 1 || count > HandoffRequest.MAX_COUNT) {
            throw new IllegalArgumentException("a handoff needs a valid item and count");
        }
        this.fromOwner = fromOwner;
        this.toOwner = toOwner;
        this.item = item;
        this.count = count;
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
        this.thrown = Math.min(thrown, count);
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.state = State.THROWN;
        return true;
    }

    /** The giving body moved closer: the receiver may keep waiting instead of expiring its fixed window. */
    public void noteProgress(long gameTime) {
        if (state == State.PENDING) progressTick = gameTime;
    }

    /** The last game time the giving body reported progress, or -1 before it started walking. */
    public long progressTick() {
        return progressTick;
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

    public boolean betweenTeammates() {
        return fromOwner.equals(toOwner);
    }

    public UUID sourceId() {
        return sourceId;
    }

    public UUID targetId() {
        return targetId;
    }

    public UUID fromOwner() {
        return fromOwner;
    }

    public UUID toOwner() {
        return toOwner;
    }

    public String item() {
        return item;
    }

    public int count() {
        return count;
    }
}
