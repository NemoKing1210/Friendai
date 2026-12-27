package dev.friendai.features.construction.base;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure routing policy for supplying committed base projects from verified stock: matches item categories and
 * project deficits to an ordered primary warehouse and fallback, keeps a protected stock floor, and produces a
 * truthful plan that includes leftovers when no warehouse can take the goods.
 */
public final class BaseSupplyPolicy {
    public record Warehouse(String name, String category, int freeSlots, int priority) {
        public boolean accepts(String item) {
            if (category == null || category.isBlank() || category.equalsIgnoreCase("any")) return true;
            return item != null && item.toLowerCase(Locale.ROOT).contains(category.toLowerCase(Locale.ROOT));
        }
    }

    public record Deficit(String project, String item, int count, int priority) {}

    public record Delivery(String project, String item, int count, String warehouse, boolean fallback) {}

    public record Plan(List<Delivery> deliveries, int unassigned) {}

    private BaseSupplyPolicy() {}

    /**
     * Assigns deficits against verified stock and warehouse room, highest priority first. At most
     * {@code available - protectedFloor} of each item may move, one active claim per deficit, and a full primary
     * uses the next matching warehouse as an explicit fallback.
     */
    public static Plan plan(
            List<Deficit> deficits,
            List<Warehouse> warehouses,
            java.util.Map<String, Integer> verifiedStock,
            int protectedFloor) {
        if (deficits == null || warehouses == null || verifiedStock == null) return new Plan(List.of(), 0);
        List<Deficit> ordered = new ArrayList<>(deficits);
        ordered.sort((a, b) -> Integer.compare(b.priority(), a.priority()));
        java.util.Map<String, Integer> stock = new java.util.LinkedHashMap<>(verifiedStock);
        java.util.Map<String, Integer> room = new java.util.LinkedHashMap<>();
        List<Warehouse> sorted = new ArrayList<>(warehouses);
        sorted.sort((a, b) -> Integer.compare(b.priority(), a.priority()));
        for (Warehouse w : sorted) room.put(w.name(), Math.max(0, w.freeSlots()));
        List<Delivery> deliveries = new ArrayList<>();
        int unassigned = 0;
        for (Deficit d : ordered) {
            int movable = Math.max(0, stock.getOrDefault(d.item(), 0) - Math.max(0, protectedFloor));
            int need = Math.min(Math.max(0, d.count()), movable);
            unassigned += Math.max(0, d.count()) - need;
            boolean first = true;
            for (Warehouse w : sorted) {
                if (need <= 0) break;
                if (!w.accepts(d.item())) continue;
                int space = room.getOrDefault(w.name(), 0);
                if (space <= 0) continue;
                int take = Math.min(need, space);
                deliveries.add(new Delivery(d.project(), d.item(), take, w.name(), !first));
                first = false;
                need -= take;
                room.put(w.name(), space - take);
                stock.put(d.item(), stock.getOrDefault(d.item(), 0) - take);
            }
            if (need > 0) unassigned += need;
        }
        return new Plan(List.copyOf(deliveries), unassigned);
    }
}
