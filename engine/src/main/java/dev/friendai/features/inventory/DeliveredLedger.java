package dev.friendai.features.inventory;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * The hand-overs one companion performed itself, newest last and bounded: what it dropped for its owner, how many,
 * when, and which item entity now carries it.
 *
 * <p>A delivery is evidence, not proof: the owner's own inventory is still the confirmation. An entry counts only
 * while its drop entity is still in the world, so a stack that despawned, fell into lava or was picked up and then
 * lost stops propping up a criterion that claims the owner has it.
 */
public final class DeliveredLedger {
    /** How many hand-overs one companion remembers as recent history; older ones need a live reference. */
    public static final int MAX_ENTRIES = 32;
    /**
     * The most hand-overs one ledger carries in total: the recent window plus the entries a live goal criterion
     * still names. Bounded so a backlog of referenced deliveries can never grow without limit.
     */
    public static final int MAX_REFERENCED_ENTRIES = 128;
    /** How long a hand-over stays evidence: long enough for the owner to pick it up, short enough to expire. */
    public static final long WINDOW_TICKS = 600;

    public static final DeliveredLedger EMPTY = new DeliveredLedger(List.of());

    /**
     * One dropped stack.
     *
     * @param itemId registry id of what left the companion
     * @param count  how many items the drop carries
     * @param tick   game time of the hand-over
     * @param drop   the item entity that now carries it
     * @param ownerBefore how many matching items the owner held when the hand-over was recorded
     */
    public record Entry(String itemId, int count, long tick, UUID drop, int ownerBefore) {
        public Entry {
            itemId = itemId == null ? "" : itemId.strip();
            drop = Objects.requireNonNull(drop, "drop");
            ownerBefore = Math.max(0, ownerBefore);
        }

        /** Entries written before the owner snapshot existed read as "the owner held none". */
        public Entry(String itemId, int count, long tick, UUID drop) {
            this(itemId, count, tick, drop, 0);
        }

        public boolean carriesAnything() {
            return !itemId.isEmpty() && count > 0;
        }
    }

    private final List<Entry> entries;

    private DeliveredLedger(List<Entry> entries) {
        this.entries = entries;
    }

    /** The ledger plus one hand-over; an entry that carries nothing is not recorded, and the oldest falls off. */
    public DeliveredLedger record(Entry entry) {
        return record(entry, null);
    }

    /**
     * The ledger plus one hand-over. The newest {@link #MAX_ENTRIES} always stay, because that recent window is what
     * a {@code delivered} read answers from. An older entry stays while {@code referenced} accepts it, so a live goal
     * criterion can still find a hand-over that a later backlog pushed out of the recent window. Entries over
     * {@link #MAX_REFERENCED_ENTRIES} in total fall off oldest first regardless.
     */
    public DeliveredLedger record(Entry entry, Predicate<Entry> referenced) {
        if (entry == null || !entry.carriesAnything()) {
            return this;
        }
        List<Entry> next = new ArrayList<>(entries);
        next.add(entry);
        return new DeliveredLedger(retain(next, referenced));
    }

    /**
     * Drops entries that are neither recent nor referenced, so evidence whose last goal ended leaves on the next
     * write. A look-alike delivery recorded before the goal is not referenced and ages out like any other.
     */
    public DeliveredLedger prune(Predicate<Entry> referenced) {
        if (entries.isEmpty()) {
            return this;
        }
        List<Entry> next = retain(new ArrayList<>(entries), referenced);
        return next.size() == entries.size() ? this : new DeliveredLedger(List.copyOf(next));
    }

    /** Whether any entry would survive {@link #prune} with this predicate. */
    public boolean hasReferenced(Predicate<Entry> referenced) {
        if (entries.isEmpty() || referenced == null) return false;
        for (Entry entry : entries) {
            if (referenced.test(entry)) return true;
        }
        return false;
    }

    private static List<Entry> retain(List<Entry> oldestFirst, Predicate<Entry> referenced) {
        if (oldestFirst.size() <= MAX_ENTRIES) {
            return List.copyOf(oldestFirst);
        }
        List<Entry> kept = new ArrayList<>(Math.min(oldestFirst.size(), MAX_REFERENCED_ENTRIES));
        int recentFrom = oldestFirst.size() - MAX_ENTRIES;
        for (int i = 0; i < oldestFirst.size(); i++) {
            Entry entry = oldestFirst.get(i);
            boolean recent = i >= recentFrom;
            if (recent || (referenced != null && referenced.test(entry))) {
                kept.add(entry);
            }
        }
        // The total bound bites only on a referenced backlog; the oldest go first.
        while (kept.size() > MAX_REFERENCED_ENTRIES) {
            kept.remove(0);
        }
        return List.copyOf(kept);
    }

    /**
     * Rebuilds a ledger from saved entries, oldest first. Every entry the record carries is kept — a save already
     * pruned to its own references — up to the total bound; the caller prunes against live references afterwards.
     */
    public static DeliveredLedger restore(List<Entry> saved) {
        if (saved == null || saved.isEmpty()) return EMPTY;
        List<Entry> entries = new ArrayList<>();
        for (Entry entry : saved) {
            if (entry != null && entry.carriesAnything()) {
                entries.add(entry);
            }
        }
        while (entries.size() > MAX_REFERENCED_ENTRIES) {
            entries.remove(0);
        }
        return new DeliveredLedger(List.copyOf(entries));
    }

    /**
     * How many of this item the companion handed over recently and whose drop is still in the world.
     *
     * @param nowTick      current game time
     * @param stillInWorld whether the drop entity is still alive and still carries the item
     */
    public int count(String itemId, long nowTick, Predicate<UUID> stillInWorld) {
        String wanted = itemId == null ? "" : itemId.strip();
        if (wanted.isEmpty() || entries.isEmpty()) {
            return 0;
        }
        long oldest = nowTick - WINDOW_TICKS;
        int total = 0;
        for (Entry entry : entries) {
            if (!entry.itemId().equals(wanted) || entry.tick() < oldest || entry.tick() > nowTick) {
                continue;
            }
            if (stillInWorld.test(entry.drop())) {
                total += entry.count();
            }
        }
        return total;
    }

    /**
     * What the companion handed over after {@code afterTick}, whether or not the drop was later picked up.
     *
     * @param nowTick current game time; entries newer than the current tick are ignored
     */
    public int handedOver(String itemId, long afterTick, long nowTick) {
        return sum(itemId, afterTick, nowTick);
    }

    /**
     * What the owner picked up after {@code afterTick}: how far their stock has grown beyond the lowest count they
     * held at any qualifying hand-over, capped by what the companion actually handed over. A partial pickup counts
     * only the gained items; stock the owner already had counts for nothing.
     *
     * @param ownerCount how many matching items the owner holds now
     */
    public int pickedUp(String itemId, long afterTick, long nowTick, int ownerCount) {
        String wanted = itemId == null ? "" : itemId.strip();
        if (wanted.isEmpty() || entries.isEmpty()) return 0;
        int baseline = Integer.MAX_VALUE;
        int handed = 0;
        for (Entry entry : entries) {
            if (!entry.itemId().equals(wanted) || entry.tick() < afterTick || entry.tick() > nowTick) continue;
            baseline = Math.min(baseline, entry.ownerBefore());
            handed += entry.count();
        }
        if (baseline == Integer.MAX_VALUE) return 0;
        return Math.min(handed, Math.max(0, ownerCount - baseline));
    }

    private int sum(String itemId, long afterTick, long nowTick) {
        String wanted = itemId == null ? "" : itemId.strip();
        if (wanted.isEmpty() || entries.isEmpty()) return 0;
        int total = 0;
        for (Entry entry : entries) {
            if (!entry.itemId().equals(wanted) || entry.tick() < afterTick || entry.tick() > nowTick) continue;
            total += entry.count();
        }
        return total;
    }

    public List<Entry> entries() {
        return entries;
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }
}
