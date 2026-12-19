package dev.friendai.features.navigation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded water-surface route search for a boat. Cells are evaluated by a pure surface probe, searched with a
 * four-neighbour breadth-first expansion under an expansion budget, and trimmed to the first launch point and the
 * last water cell beside land (the dock) so a companion rows along open water and steps out on a bank.
 */
public final class WaterRoute {
    public record Cell(int x, int z) {
        public long key() {
            return ((long) x << 32) ^ (z & 0xFFFFFFFFL);
        }
    }

    /** Answers whether a cell is navigable water and whether the adjacent bank is land. */
    public interface Surface {
        boolean water(int x, int z);

        boolean land(int x, int z);
    }

    public enum Reason {
        START_NOT_WATER,
        GOAL_NOT_WATER,
        NO_WATER_ROUTE,
        BUDGET_EXHAUSTED
    }

    public sealed interface Result permits Found, Refused {}

    public record Found(List<Cell> path, Cell launch, Cell dock, int expanded) implements Result {
        public Found {
            path = List.copyOf(path);
        }
    }

    public record Refused(Reason reason) implements Result {}

    private WaterRoute() {}

    /**
     * Finds a water path from {@code start} to {@code goal}. A path must stay on water four-neighbour cells; the
     * returned path starts at the launch cell beside land and ends at the dock cell beside land nearest the goal.
     */
    public static Result search(Surface surface, Cell start, Cell goal, int maxExpanded) {
        if (surface == null || start == null || goal == null) throw new IllegalArgumentException("arguments required");
        if (!surface.water(start.x(), start.z())) return new Refused(Reason.START_NOT_WATER);
        if (!surface.water(goal.x(), goal.z())) return new Refused(Reason.GOAL_NOT_WATER);
        int budget = Math.max(1, maxExpanded);
        ArrayDeque<Cell> queue = new ArrayDeque<>();
        Map<Long, Cell> parent = new HashMap<>();
        queue.add(start);
        parent.put(start.key(), start);
        Cell reached = null;
        int expanded = 0;
        int[][] steps = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        while (!queue.isEmpty()) {
            Cell current = queue.removeFirst();
            if (++expanded > budget) return new Refused(Reason.BUDGET_EXHAUSTED);
            if (current.equals(goal)) {
                reached = current;
                break;
            }
            for (int[] step : steps) {
                Cell next = new Cell(current.x() + step[0], current.z() + step[1]);
                if (parent.containsKey(next.key()) || !surface.water(next.x(), next.z())) continue;
                parent.put(next.key(), current);
                queue.addLast(next);
            }
        }
        if (reached == null) {
            return queue.isEmpty() ? new Refused(Reason.NO_WATER_ROUTE) : new Refused(Reason.BUDGET_EXHAUSTED);
        }
        List<Cell> full = new ArrayList<>();
        for (Cell at = reached; at != null; at = parent.get(at.key())) {
            full.add(at);
            if (at.equals(start)) break;
        }
        Collections.reverse(full);
        int launch = 0;
        while (launch < full.size() && !besideLand(surface, full.get(launch))) launch++;
        if (launch >= full.size()) return new Refused(Reason.NO_WATER_ROUTE);
        int dock = full.size() - 1;
        while (dock > launch && !besideLand(surface, full.get(dock))) dock--;
        if (!besideLand(surface, full.get(dock))) return new Refused(Reason.NO_WATER_ROUTE);
        List<Cell> path = List.copyOf(full.subList(launch, dock + 1));
        return new Found(path, path.getFirst(), path.getLast(), expanded);
    }

    private static boolean besideLand(Surface surface, Cell cell) {
        return surface.land(cell.x() + 1, cell.z())
                || surface.land(cell.x() - 1, cell.z())
                || surface.land(cell.x(), cell.z() + 1)
                || surface.land(cell.x(), cell.z() - 1);
    }

    /** Launch and retrieve accounting for a boat taken from carried stock and picked up after docking. */
    public record BoatPlan(boolean launchFromStock, boolean retrieveAfterDock) {
        public static BoatPlan plan(boolean emptyBoatNearby, boolean hasCarriedBoat, boolean retrieveOwnBoat) {
            if (emptyBoatNearby) return new BoatPlan(false, retrieveOwnBoat);
            if (hasCarriedBoat) return new BoatPlan(true, retrieveOwnBoat);
            throw new IllegalArgumentException("no boat nearby or in carried stock");
        }
    }
}
