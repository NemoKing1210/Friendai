package dev.friendai.agent.coordination;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The shared, server-thread state of one authorized handover while its two bodies act it out: the giving companion
 * walks over and places the offered bundle in the world, and the receiving companion collects exactly those drops.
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

    /** One committed line of a bundle throw: the entry index, its drops and how many items were placed. */
    public record ThrownEntry(int index, List<UUID> dropIds, int thrown) {}

    /** The verified receipt of one bundle line. */
    public record Receipt(String item, int requested, int thrown, int received) {}

    /** One recorded drop still on the ground after a collection round, with its exact location and dimension. */
    public record Leftover(UUID dropId, String item, int count, double x, double y, double z, String dimension) {
        public Leftover(UUID dropId, String item, int count, double x, double y, double z) {
            this(dropId, item, count, x, y, z, "");
        }

        public Leftover {
            dimension = dimension == null ? "" : dimension.strip();
        }
    }

    private static final int MAX_REASON = 160;

    private static final class Line {
        final HandoffEntry entry;
        int thrown;
        int received;
        List<UUID> drops = List.of();

        Line(HandoffEntry entry) {
            this.entry = entry;
        }
    }

    private final UUID fromOwner;
    private final UUID toOwner;
    private final String item;
    private final int count;
    private final UUID sourceId;
    private final UUID targetId;
    private final List<Line> lines;

    private State state = State.PENDING;
    private String reason = "";
    private long progressTick = -1;
    private int thrown;
    private double originX;
    private double originY;
    private double originZ;
    private List<UUID> drops = List.of();
    private boolean settled;
    private List<Leftover> leftovers = List.of();
    private long settledTick = -1;

    public HandoffRun(HandoffRequest offer, UUID sourceId, UUID targetId) {
        this(offer.fromOwner(), offer.toOwner(), offer.entries(), sourceId, targetId);
    }

    /** The owner directed both companions, so this run needs no offer in the two-owner consent book. */
    public static HandoffRun forTeammates(UUID owner, String item, int count, UUID sourceId, UUID targetId) {
        return forTeammates(owner, HandoffBundle.single(item, count), sourceId, targetId);
    }

    /** The owner directed both companions, so this run needs no offer in the two-owner consent book. */
    public static HandoffRun forTeammates(UUID owner, List<HandoffEntry> entries, UUID sourceId, UUID targetId) {
        return new HandoffRun(owner, owner, entries, sourceId, targetId);
    }

    /** A two-owner accepted offer or any other explicit owner pairing carrying a concrete bundle. */
    public static HandoffRun forBundle(
            UUID fromOwner, UUID toOwner, List<HandoffEntry> entries, UUID sourceId, UUID targetId) {
        return new HandoffRun(fromOwner, toOwner, entries, sourceId, targetId);
    }

    private HandoffRun(UUID fromOwner, UUID toOwner, List<HandoffEntry> entries, UUID sourceId, UUID targetId) {
        if (fromOwner == null || toOwner == null) throw new IllegalArgumentException("handoff owners are required");
        if (sourceId == null || targetId == null || sourceId.equals(targetId)) {
            throw new IllegalArgumentException("a handoff needs two different companions");
        }
        List<HandoffEntry> checked = HandoffBundle.checked(entries);
        this.fromOwner = fromOwner;
        this.toOwner = toOwner;
        this.lines = new ArrayList<>(checked.size());
        for (HandoffEntry entry : checked) lines.add(new Line(entry));
        this.item = HandoffBundle.summary(checked);
        this.count = HandoffBundle.total(checked);
        this.sourceId = sourceId;
        this.targetId = targetId;
    }

    /**
     * Records the commit of one legacy single-item throw: the exact drops now in the world, how many items they hold
     * and where they were placed. Refused unless the run is still pending, so a later attempt cannot replace the
     * evidence of the first.
     */
    public boolean commitThrow(List<UUID> dropIds, int thrown, double originX, double originY, double originZ) {
        if (state != State.PENDING || dropIds == null || dropIds.isEmpty() || thrown <= 0) return false;
        return commitBundleThrow(List.of(new ThrownEntry(0, dropIds, thrown)), originX, originY, originZ);
    }

    /**
     * Records the commit of one bundle throw: every line's exact drops, item count and the shared throw origin.
     * Refused unless the run is still pending and every line has positive evidenced drops.
     */
    public boolean commitBundleThrow(List<ThrownEntry> thrownEntries, double originX, double originY, double originZ) {
        if (state != State.PENDING || thrownEntries == null || thrownEntries.size() != lines.size()) return false;
        boolean[] seen = new boolean[lines.size()];
        int[] counts = new int[lines.size()];
        List<List<UUID>> dropLists = new ArrayList<>(lines.size());
        for (int i = 0; i < lines.size(); i++) dropLists.add(null);
        for (ThrownEntry entry : thrownEntries) {
            if (entry == null || entry.index() < 0 || entry.index() >= lines.size() || seen[entry.index()])
                return false;
            if (entry.dropIds() == null || entry.dropIds().isEmpty() || entry.thrown() <= 0) return false;
            seen[entry.index()] = true;
            int capped = Math.min(entry.thrown(), lines.get(entry.index()).entry.count());
            counts[entry.index()] = capped;
            dropLists.set(entry.index(), List.copyOf(entry.dropIds()));
        }
        for (boolean each : seen) {
            if (!each) return false;
        }
        int total = 0;
        List<UUID> flat = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            Line line = lines.get(i);
            line.thrown = counts[i];
            line.drops = dropLists.get(i);
            total += line.thrown;
            flat.addAll(line.drops);
        }
        if (total <= 0) return false;
        this.drops = List.copyOf(flat);
        this.thrown = total;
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

    /**
     * Records the receiver's final verified receipt for every line and the drops still lying in the world. Only the
     * first settlement counts, so a retried or stopped body cannot overwrite the evidence.
     */
    public boolean settle(List<Integer> receivedByLine, List<Leftover> leftovers, long gameTime) {
        if (state != State.THROWN || settled || receivedByLine == null || receivedByLine.size() != lines.size()) {
            return false;
        }
        for (int i = 0; i < lines.size(); i++) {
            Integer received = receivedByLine.get(i);
            if (received == null || received < 0) return false;
        }
        for (int i = 0; i < lines.size(); i++) {
            Line line = lines.get(i);
            line.received = Math.min(Math.max(0, receivedByLine.get(i)), line.thrown);
        }
        this.leftovers = leftovers == null ? List.of() : List.copyOf(leftovers);
        this.settled = true;
        this.settledTick = gameTime;
        return true;
    }

    /** Replaces the recorded leftovers after a bounded follow-up collection. */
    public void replaceLeftovers(List<Leftover> remaining) {
        if (!settled) return;
        this.leftovers = remaining == null ? List.of() : List.copyOf(remaining);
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

    public boolean settled() {
        return settled;
    }

    public long settledTick() {
        return settledTick;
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

    /** The exact drops recorded for one bundle line. */
    public List<UUID> dropsFor(int index) {
        return index < 0 || index >= lines.size() ? List.of() : lines.get(index).drops;
    }

    /** How many items the committed throw placed, never more than the offered quantity. */
    public int thrownCount() {
        return thrown;
    }

    public int thrownFor(int index) {
        return index < 0 || index >= lines.size() ? 0 : lines.get(index).thrown;
    }

    public int receivedFor(int index) {
        return index < 0 || index >= lines.size() ? 0 : lines.get(index).received;
    }

    public int receivedCount() {
        int total = 0;
        for (Line line : lines) total += line.received;
        return total;
    }

    public boolean fullyReceived() {
        if (!settled || thrown <= 0) return false;
        for (Line line : lines) {
            if (line.received < line.thrown) return false;
        }
        return true;
    }

    /** Per-item receipts after settlement, or the current zero-received shape before it. */
    public List<Receipt> receipts() {
        List<Receipt> result = new ArrayList<>(lines.size());
        for (Line line : lines) {
            result.add(new Receipt(line.entry.item(), line.entry.count(), line.thrown, line.received));
        }
        return List.copyOf(result);
    }

    /** The exact drops still on the ground after the last settlement or follow-up collection. */
    public List<Leftover> leftovers() {
        return leftovers;
    }

    public List<HandoffEntry> entries() {
        List<HandoffEntry> result = new ArrayList<>(lines.size());
        for (Line line : lines) result.add(line.entry);
        return List.copyOf(result);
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

    /** A compact label for logs and summaries; the exact item id for a single-line handoff. */
    public String item() {
        return item;
    }

    /** The requested item total across every line. */
    public int count() {
        return count;
    }
}
