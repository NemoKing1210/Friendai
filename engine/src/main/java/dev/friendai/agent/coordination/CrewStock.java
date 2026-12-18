package dev.friendai.agent.coordination;

import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Verified-availability view for one owner's crew: each body's carried stock and observed shared storage stay distinct
 * from the observer's own bag, reservations are subtracted before a quantity is advertised, and a shared demand is
 * planned only from the real remainder. Facts are pure inputs measured by the world adapter; nothing here scans the
 * world or claims another body's items were delivered.
 */
public final class CrewStock {
    public record BodyStock(CompanionId id, Map<String, Integer> carried, Map<String, Integer> reserved) {
        public BodyStock {
            if (id == null) throw new IllegalArgumentException("id");
            carried = clean(carried);
            reserved = clean(reserved);
        }

        public int free(String item) {
            return Math.max(0, carried.getOrDefault(item, 0) - reserved.getOrDefault(item, 0));
        }
    }

    public record Snapshot(
            List<BodyStock> bodies, Map<String, Integer> storageObserved, Map<String, Integer> storageReserved) {
        public Snapshot {
            bodies = bodies == null ? List.of() : List.copyOf(bodies);
            storageObserved = clean(storageObserved);
            storageReserved = clean(storageReserved);
        }

        public int observedStorage(String item) {
            return Math.max(0, storageObserved.getOrDefault(item, 0) - storageReserved.getOrDefault(item, 0));
        }
    }

    public record Allocation(CompanionId worker, String source, String item, int count) {}

    public record Plan(List<Allocation> allocations, Map<String, Integer> missing) {
        public Plan {
            allocations = List.copyOf(allocations);
            missing = Map.copyOf(missing);
        }

        public int planned(String item) {
            int total = 0;
            for (Allocation allocation : allocations) {
                if (allocation.item().equals(item)) total += allocation.count();
            }
            return total;
        }
    }

    private CrewStock() {}

    /** Available uncommitted quantity across all crew bags and observed shared storage, counted once. */
    public static int available(Snapshot snapshot, String item) {
        if (snapshot == null || item == null) return 0;
        int available = snapshot.observedStorage(item);
        for (BodyStock body : snapshot.bodies) available += body.free(item);
        return available;
    }

    /**
     * Allocates each demand from observed storage first, then crew surplus, never exceeding uncommitted stock and never
     * promising the same unit twice. Missing demand stays explicit rather than being rounded away.
     */
    public static Plan plan(Snapshot snapshot, Map<String, Integer> demand) {
        Map<String, Integer> needed = clean(demand);
        Map<String, Integer> missing = new LinkedHashMap<>();
        List<Allocation> allocations = new ArrayList<>();
        if (snapshot == null) {
            needed.forEach((item, count) -> {
                if (count > 0) missing.put(item, count);
            });
            return new Plan(allocations, missing);
        }
        List<String> items = new ArrayList<>(needed.keySet());
        items.sort(String::compareTo);
        List<Map<String, Integer>> remainingBodies = new ArrayList<>();
        for (BodyStock body : snapshot.bodies) {
            Map<String, Integer> free = new LinkedHashMap<>();
            for (String item : items) free.put(item, body.free(item));
            remainingBodies.add(free);
        }
        Map<String, Integer> storageLeft = new LinkedHashMap<>();
        for (String item : items) storageLeft.put(item, snapshot.observedStorage(item));
        for (String item : items) {
            int want = needed.getOrDefault(item, 0);
            int fromStorage = Math.min(want, storageLeft.getOrDefault(item, 0));
            if (fromStorage > 0) {
                StorageKey key = new StorageKey(snapshot, item);
                key.record(allocations, fromStorage);
                storageLeft.put(item, storageLeft.get(item) - fromStorage);
                want -= fromStorage;
            }
            for (int i = 0; i < snapshot.bodies.size() && want > 0; i++) {
                int take = Math.min(want, remainingBodies.get(i).getOrDefault(item, 0));
                if (take > 0) {
                    allocations.add(new Allocation(snapshot.bodies.get(i).id(), "carried", item, take));
                    remainingBodies.get(i).put(item, remainingBodies.get(i).get(item) - take);
                    want -= take;
                }
            }
            if (want > 0) missing.put(item, want);
        }
        return new Plan(allocations, missing);
    }

    /** The one shared-storage bucket allocation identity is not a body; it stays an owner-scope source token. */
    private static final class StorageKey {
        private final Snapshot snapshot;
        private final String item;

        private StorageKey(Snapshot snapshot, String item) {
            this.snapshot = snapshot;
            this.item = item;
        }

        void record(List<Allocation> allocations, int count) {
            allocations.add(new Allocation(null, "storage", item, count));
        }
    }

    private static Map<String, Integer> clean(Map<String, Integer> map) {
        Map<String, Integer> result = new LinkedHashMap<>();
        if (map != null) {
            map.forEach((key, value) -> {
                if (key != null && !key.isBlank() && value != null && value > 0) {
                    result.put(key, value);
                }
            });
        }
        return result;
    }
}
