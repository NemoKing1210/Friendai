package dev.friendai.features.interaction;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Deterministic, bounded layout policy for a resolved room: places requested furniture inside free room cells while
 * keeping a safe footprint, an approach stance and the remaining room and doorway passage connected.
 */
public final class InteriorFurnishing {
    public enum Kind {
        BED,
        CHEST,
        CRAFTING_TABLE;

        public static Optional<Kind> parse(String raw) {
            if (raw == null) return Optional.empty();
            return switch (raw.strip().toLowerCase(java.util.Locale.ROOT)) {
                case "bed" -> Optional.of(BED);
                case "chest" -> Optional.of(CHEST);
                case "crafting_table" -> Optional.of(CRAFTING_TABLE);
                default -> Optional.empty();
            };
        }

        public String id() {
            return switch (this) {
                case BED -> "bed";
                case CHEST -> "chest";
                case CRAFTING_TABLE -> "crafting_table";
            };
        }
    }

    /** One placed footprint: furniture anchor cell plus the second bed cell when present. */
    public record Placement(Kind kind, BuildingInterior.Cell cell, BuildingInterior.Cell secondCell) {
        public Placement {
            secondCell = secondCell == null ? null : secondCell;
        }
    }

    public record Layout(List<Placement> placements, String blocker) {
        public Layout {
            placements = placements == null ? List.of() : List.copyOf(placements);
        }

        public boolean ok() {
            return blocker.isBlank();
        }
    }

    private InteriorFurnishing() {}

    public static Optional<BuildingInterior.Floor> resolveFloor(
            BuildingInterior.Result interior, String hint, int referenceY) {
        if (interior == null || !interior.known()) return Optional.empty();
        String wanted = hint == null ? "" : hint.strip().toLowerCase(java.util.Locale.ROOT);
        if (wanted.equals("upstairs")) return interior.upstairs();
        if (wanted.equals("downstairs") || wanted.equals("basement")) return interior.downstairs();
        if (wanted.equals("this") || wanted.equals("here") || wanted.equals("auto") || wanted.isEmpty()) {
            return interior.floors().stream()
                    .filter(floor -> !floor.rooms().isEmpty())
                    .filter(floor -> floor.y() <= referenceY)
                    .max(Comparator.comparingInt(BuildingInterior.Floor::y))
                    .or(() -> interior.groundFloor());
        }
        return Optional.empty();
    }

    public static Layout plan(BuildingInterior.Room room, List<Kind> requested) {
        if (room == null || requested == null || requested.isEmpty()) {
            return new Layout(List.of(), "no requested furniture");
        }
        if (room.freeCells().isEmpty()) return new Layout(List.of(), "the room has no free floor space");
        Set<BuildingInterior.Cell> free = new LinkedHashSet<>(room.freeCells());
        List<BuildingInterior.Cell> ordered = free.stream()
                .sorted(Comparator.comparingInt((BuildingInterior.Cell cell) -> distanceToEntrance(room, cell))
                        .reversed()
                        .thenComparingInt(BuildingInterior.Cell::x)
                        .thenComparingInt(BuildingInterior.Cell::z))
                .toList();
        Set<BuildingInterior.Cell> reserved = new LinkedHashSet<>();
        for (BuildingInterior.Cell entrance : room.entrances()) {
            reserved.add(entrance);
            reserved.addAll(neighbours(entrance));
        }
        for (BuildingInterior.Cell stair : room.stairs()) reserved.addAll(neighbours(stair));
        List<Placement> placements = new ArrayList<>();
        for (Kind kind : requested) {
            Placement chosen = null;
            if (kind == Kind.BED) {
                for (BuildingInterior.Cell cell : ordered) {
                    if (!free.contains(cell) || reserved.contains(cell)) continue;
                    for (int[] direction : new int[][] {{0, 1}, {1, 0}}) {
                        BuildingInterior.Cell second = cell.relative(direction[0], 0, direction[1]);
                        if (!free.contains(second)) continue;
                        if (!keepConnected(room, free, Set.of(cell, second))) continue;
                        if (accessAfter(room, free, Set.of(cell, second))) {
                            chosen = new Placement(kind, cell, second);
                            break;
                        }
                    }
                    if (chosen != null) break;
                }
            } else {
                for (BuildingInterior.Cell cell : ordered) {
                    if (!free.contains(cell) || reserved.contains(cell)) continue;
                    Set<BuildingInterior.Cell> used = Set.of(cell);
                    if (!keepConnected(room, free, used)) continue;
                    if (!accessAfter(room, free, used)) continue;
                    chosen = new Placement(kind, cell, null);
                    break;
                }
            }
            if (chosen == null) {
                return new Layout(placements, "no usable floor spot left for " + kind.id());
            }
            placements.add(chosen);
            free.remove(chosen.cell());
            if (chosen.secondCell() != null) free.remove(chosen.secondCell());
        }
        return new Layout(placements, "");
    }

    private static int distanceToEntrance(BuildingInterior.Room room, BuildingInterior.Cell cell) {
        if (room.entrances().isEmpty()) return 0;
        return room.entrances().stream()
                .mapToInt(entrance -> Math.abs(entrance.x() - cell.x()) + Math.abs(entrance.z() - cell.z()))
                .min()
                .orElse(0);
    }

    private static boolean accessAfter(
            BuildingInterior.Room room, Set<BuildingInterior.Cell> free, Set<BuildingInterior.Cell> occupied) {
        if (free.isEmpty()) return true;
        for (BuildingInterior.Cell cell : occupied) {
            boolean reachable = neighbours(cell).stream()
                    .anyMatch(neighbour ->
                            free.contains(neighbour) || room.entrances().contains(neighbour));
            if (!reachable) return false;
        }
        return true;
    }

    /** Every remaining free cell stays reachable from at least one doorway/stair anchor after the footprint. */
    private static boolean keepConnected(
            BuildingInterior.Room room, Set<BuildingInterior.Cell> free, Set<BuildingInterior.Cell> occupied) {
        Set<BuildingInterior.Cell> remaining = new LinkedHashSet<>(free);
        remaining.removeAll(occupied);
        if (remaining.size() <= 1) return true;
        Set<BuildingInterior.Cell> anchors = new LinkedHashSet<>();
        for (BuildingInterior.Cell entrance : room.entrances()) {
            for (BuildingInterior.Cell neighbour : neighbours(entrance)) {
                if (remaining.contains(neighbour)) anchors.add(neighbour);
            }
        }
        for (BuildingInterior.Cell stair : room.stairs()) {
            if (remaining.contains(stair)) anchors.add(stair);
            for (BuildingInterior.Cell neighbour : neighbours(stair)) {
                if (remaining.contains(neighbour)) anchors.add(neighbour);
            }
        }
        if (anchors.isEmpty()) anchors.add(remaining.iterator().next());
        Set<BuildingInterior.Cell> seen = new LinkedHashSet<>();
        java.util.ArrayDeque<BuildingInterior.Cell> queue = new java.util.ArrayDeque<>(anchors);
        seen.addAll(anchors);
        while (!queue.isEmpty()) {
            BuildingInterior.Cell cell = queue.poll();
            for (BuildingInterior.Cell neighbour : neighbours(cell)) {
                if (remaining.contains(neighbour) && seen.add(neighbour)) queue.add(neighbour);
            }
        }
        return seen.containsAll(remaining);
    }

    private static List<BuildingInterior.Cell> neighbours(BuildingInterior.Cell cell) {
        return List.of(
                cell.relative(1, 0, 0), cell.relative(-1, 0, 0), cell.relative(0, 0, 1), cell.relative(0, 0, -1));
    }
}
