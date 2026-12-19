package dev.friendai.features.interaction;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure close-behind policy for route-opened wooden doors and fence gates: remembers only entries the route opened
 * itself, closes only a still-open unpowered wooden door/fence gate after the companion has passed and the doorway is
 * clear of players/mobs/companions, skips already-open doors, powered gates, foreign-opened entries and room holds,
 * and forgets an entry after a bounded number of blocked retries.
 */
public final class DoorClosePolicy {
    public static final int MAX_TRACKED = 8;
    public static final int MAX_BLOCKED_RETRIES = 20;

    public record Opened(
            int x,
            int y,
            int z,
            String dimension,
            long openedAtTick,
            boolean openedByRoute,
            boolean woodenDoor,
            boolean fenceGate) {}

    public record Check(
            boolean currentlyOpen,
            boolean redstonePowered,
            boolean doorwayOccupied,
            boolean roomHoldOwnsDoor,
            boolean protectedCell,
            boolean companionPassed,
            boolean withinReach) {}

    public record Entry(Opened opened, int blockedRetries) {
        public Entry {
            blockedRetries = Math.max(0, blockedRetries);
        }
    }

    public enum Decision {
        WAIT,
        CLOSE,
        FORGET
    }

    private DoorClosePolicy() {}

    /** Records one route-opened door/gate, ignoring repeats and bounding the set by oldest eviction. */
    public static List<Entry> remember(List<Entry> current, Opened opened) {
        if (opened == null || !opened.openedByRoute() || (!opened.woodenDoor() && !opened.fenceGate())) {
            return current == null ? List.of() : List.copyOf(current);
        }
        List<Entry> next = new ArrayList<>(current == null ? List.of() : current);
        next.removeIf(e -> e.opened().dimension().equals(opened.dimension())
                && e.opened().x() == opened.x()
                && e.opened().y() == opened.y()
                && e.opened().z() == opened.z());
        next.add(new Entry(opened, 0));
        while (next.size() > MAX_TRACKED) next.removeFirst();
        return List.copyOf(next);
    }

    /** Evaluates one entry; blocked retries increment and eventually forget, while exclusions forget immediately. */
    public record Evaluation(Decision decision, Entry entry) {}

    public static Evaluation evaluate(Entry entry, Check check) {
        if (entry == null) return new Evaluation(Decision.FORGET, null);
        Opened opened = entry.opened();
        if (!opened.openedByRoute() || !check.companionPassed() || check.roomHoldOwnsDoor()) {
            return new Evaluation(Decision.FORGET, entry);
        }
        if (!opened.woodenDoor() && !opened.fenceGate()) return new Evaluation(Decision.FORGET, entry);
        if (!check.currentlyOpen()) return new Evaluation(Decision.FORGET, entry);
        if (opened.fenceGate() && check.redstonePowered()) return new Evaluation(Decision.FORGET, entry);
        if (opened.woodenDoor() && check.redstonePowered()) return new Evaluation(Decision.FORGET, entry);
        if (check.protectedCell() || !check.withinReach()) return new Evaluation(Decision.FORGET, entry);
        if (check.doorwayOccupied()) {
            int retries = entry.blockedRetries() + 1;
            if (retries > MAX_BLOCKED_RETRIES) return new Evaluation(Decision.FORGET, new Entry(opened, retries));
            return new Evaluation(Decision.WAIT, new Entry(opened, retries));
        }
        return new Evaluation(Decision.CLOSE, entry);
    }

    /** A closed entry is removed from the tracked set after a close interaction was issued or forgotten. */
    public static List<Entry> remove(List<Entry> entries, Opened opened) {
        if (entries == null || opened == null) return entries == null ? List.of() : List.copyOf(entries);
        List<Entry> next = new ArrayList<>(entries);
        next.removeIf(e -> e.opened().dimension().equals(opened.dimension())
                && e.opened().x() == opened.x()
                && e.opened().y() == opened.y()
                && e.opened().z() == opened.z());
        return List.copyOf(next);
    }

    public static int size(List<Entry> entries) {
        return entries == null ? 0 : entries.size();
    }
}
