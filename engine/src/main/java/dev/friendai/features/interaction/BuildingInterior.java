package dev.friendai.features.interaction;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Bounded observed building interior: labelled floors, rooms, entrances and stair connections. */
public final class BuildingInterior {
    public enum Certainty {
        INTERIOR,
        EXTERIOR,
        UNKNOWN
    }

    public record Cell(int x, int y, int z) implements Comparable<Cell> {
        public Cell relative(int dx, int dy, int dz) {
            return new Cell(x + dx, y + dy, z + dz);
        }

        @Override
        public int compareTo(Cell other) {
            int byY = Integer.compare(y, other.y);
            if (byY != 0) return byY;
            int byX = Integer.compare(x, other.x);
            return byX != 0 ? byX : Integer.compare(z, other.z);
        }
    }

    public record Room(int floorY, List<Cell> cells, List<Cell> freeCells, List<Cell> entrances, List<Cell> stairs) {
        public Room {
            cells = cells == null ? List.of() : List.copyOf(cells);
            freeCells = freeCells == null ? List.of() : List.copyOf(freeCells);
            entrances = entrances == null ? List.of() : List.copyOf(entrances);
            stairs = stairs == null ? List.of() : List.copyOf(stairs);
        }

        public boolean contains(Cell cell) {
            return cell != null && cells.contains(cell);
        }

        public boolean contains(int x, int y, int z) {
            return y == floorY && contains(new Cell(x, y, z));
        }

        public int size() {
            return cells.size();
        }

        /** The highest connected room cell nearest the requested floor anchor. */
        public Optional<Cell> cellAtOrNear(Cell origin) {
            if (origin == null) return cells.stream().min(Comparator.naturalOrder());
            return cells.stream()
                    .min(Comparator.comparingInt(
                                    (Cell cell) -> Math.abs(cell.x() - origin.x()) + Math.abs(cell.z() - origin.z()))
                            .thenComparingInt(Cell::x)
                            .thenComparingInt(Cell::z));
        }
    }

    public record Floor(int y, String label, List<Room> rooms, boolean connectedToGround) {
        public Floor {
            rooms = rooms == null ? List.of() : List.copyOf(rooms);
        }
    }

    public record Result(
            Certainty certainty,
            String reason,
            int anchorY,
            int minX,
            int minY,
            int minZ,
            int maxX,
            int maxY,
            int maxZ,
            List<Floor> floors,
            List<Cell> doorways,
            List<Cell> stairs) {
        public static Result unknown(int anchorY, String reason) {
            return new Result(
                    Certainty.UNKNOWN,
                    reason == null ? "" : reason,
                    anchorY,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    List.of(),
                    List.of(),
                    List.of());
        }

        public static Result exterior(int anchorY, String reason) {
            return new Result(
                    Certainty.EXTERIOR,
                    reason == null ? "" : reason,
                    anchorY,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    List.of(),
                    List.of(),
                    List.of());
        }

        public Result {
            reason = reason == null ? "" : reason;
            floors = floors == null ? List.of() : List.copyOf(floors);
            doorways = doorways == null ? List.of() : List.copyOf(doorways);
            stairs = stairs == null ? List.of() : List.copyOf(stairs);
        }

        public boolean known() {
            return certainty == Certainty.INTERIOR;
        }

        public Optional<Floor> floorContaining(Cell position) {
            if (position == null) return Optional.empty();
            return floors.stream()
                    .filter(floor -> floor.rooms().stream().anyMatch(room -> room.contains(position)))
                    .findFirst();
        }

        public Optional<Room> roomContaining(Cell position) {
            if (position == null) return Optional.empty();
            return floors.stream()
                    .flatMap(floor -> floor.rooms().stream())
                    .filter(room -> room.contains(position))
                    .findFirst();
        }

        public Optional<Floor> upstairs() {
            Floor ground = groundFloor().orElse(null);
            if (ground == null) return Optional.empty();
            return floors.stream()
                    .filter(floor -> floor.y() > ground.y()
                            && floor.connectedToGround()
                            && !floor.rooms().isEmpty())
                    .max(Comparator.comparingInt(Floor::y));
        }

        public Optional<Floor> downstairs() {
            Floor ground = groundFloor().orElse(null);
            if (ground == null) return Optional.empty();
            return floors.stream()
                    .filter(floor -> floor.y() < ground.y()
                            && floor.connectedToGround()
                            && !floor.rooms().isEmpty())
                    .max(Comparator.comparingInt(Floor::y));
        }

        public Optional<Floor> groundFloor() {
            Floor best = null;
            for (Floor floor : floors) {
                if (floor.rooms().isEmpty()) continue;
                if (best == null
                        || Math.abs(floor.y() - anchorY) < Math.abs(best.y() - anchorY)
                        || (Math.abs(floor.y() - anchorY) == Math.abs(best.y() - anchorY) && floor.y() < best.y())) {
                    best = floor;
                }
            }
            return Optional.ofNullable(best);
        }

        /** A compact bounded line for perception and the inspection tool. */
        public String promptLine() {
            if (certainty != Certainty.INTERIOR) {
                return "Interior: " + certainty.name().toLowerCase(java.util.Locale.ROOT)
                        + (reason.isBlank() ? "" : " (" + reason + ")");
            }
            StringBuilder text = new StringBuilder("Interior at ")
                    .append(minX)
                    .append(' ')
                    .append(minY)
                    .append(' ')
                    .append(minZ)
                    .append("..")
                    .append(maxX)
                    .append(' ')
                    .append(maxY)
                    .append(' ')
                    .append(maxZ);
            for (Floor floor : floors) {
                text.append("; ")
                        .append(floor.label())
                        .append(" y=")
                        .append(floor.y())
                        .append(' ');
                text.append(floor.rooms().size()).append(" room(s)");
                if (!floor.connectedToGround()) text.append(" disconnected");
                int free = floor.rooms().stream()
                        .mapToInt(room -> room.freeCells().size())
                        .sum();
                text.append(", ").append(free).append(" free cell(s)");
            }
            if (!doorways.isEmpty()) text.append("; doorways=").append(doorways.size());
            return text.toString();
        }
    }

    private BuildingInterior() {}

    /** Groups cells into a bounded labelled interior; pure so geometry tests can exercise the rules directly. */
    public static Result assemble(
            int anchorY, List<Cell> interiorCells, List<Cell> freeCells, List<Cell> doors, List<Cell> stairCells) {
        return assemble(anchorY, interiorCells, freeCells, doors, stairCells, List.of());
    }

    public static Result assemble(
            int anchorY,
            List<Cell> interiorCells,
            List<Cell> freeCells,
            List<Cell> doors,
            List<Cell> stairCells,
            List<Cell> openDoors) {
        if (interiorCells == null || interiorCells.isEmpty()) return Result.exterior(anchorY, "no interior cells");
        int minX = interiorCells.stream().mapToInt(Cell::x).min().orElse(0);
        int minY = interiorCells.stream().mapToInt(Cell::y).min().orElse(0);
        int minZ = interiorCells.stream().mapToInt(Cell::z).min().orElse(0);
        int maxX = interiorCells.stream().mapToInt(Cell::x).max().orElse(0);
        int maxY = interiorCells.stream().mapToInt(Cell::y).max().orElse(0);
        int maxZ = interiorCells.stream().mapToInt(Cell::z).max().orElse(0);
        List<Cell> free = freeCells == null ? List.of() : List.copyOf(freeCells);
        List<Cell> stairs = stairCells == null ? List.of() : List.copyOf(stairCells);
        List<Cell> doorsList = doors == null ? List.of() : List.copyOf(doors);
        Map<Integer, List<Cell>> byY = new LinkedHashMap<>();
        for (Cell cell : interiorCells)
            byY.computeIfAbsent(cell.y(), ignored -> new ArrayList<>()).add(cell);
        List<Integer> levels = byY.keySet().stream().sorted().toList();
        int groundIndex = 0;
        for (int i = 0; i < levels.size(); i++) {
            if (levels.get(i) <= anchorY
                    && Math.abs(levels.get(i) - anchorY) <= Math.abs(levels.get(groundIndex) - anchorY)) {
                groundIndex = i;
            }
        }
        // Union same-level cells across open doorways and record per-level rooms.
        Map<Cell, Cell> parent = new LinkedHashMap<>();
        for (Cell cell : interiorCells) parent.put(cell, cell);
        for (Cell cell : interiorCells) {
            for (Cell neighbour : List.of(cell.relative(1, 0, 0), cell.relative(0, 0, 1))) {
                if (parent.containsKey(neighbour)) union(parent, cell, neighbour);
            }
        }
        if (openDoors != null) {
            for (Cell door : openDoors) {
                List<Cell> sides = new ArrayList<>();
                for (Cell neighbour : List.of(
                        door.relative(1, 0, 0),
                        door.relative(-1, 0, 0),
                        door.relative(0, 0, 1),
                        door.relative(0, 0, -1))) {
                    if (parent.containsKey(neighbour)) sides.add(neighbour);
                }
                for (int i = 1; i < sides.size(); i++) union(parent, sides.getFirst(), sides.get(i));
            }
        }
        // Interior stair cells connect levels; rooms stay per level but a floor is connected when a staircase spans.
        List<Floor> floors = new ArrayList<>();
        boolean[] connected = new boolean[levels.size()];
        connected[groundIndex] = true;
        boolean progressed = true;
        while (progressed) {
            progressed = false;
            for (int i = 0; i < levels.size(); i++) {
                if (connected[i]) continue;
                int y = levels.get(i);
                for (int j = 0; j < levels.size(); j++) {
                    if (!connected[j]) continue;
                    int otherY = levels.get(j);
                    if (stairConnects(stairs, Math.min(y, otherY), Math.max(y, otherY))) {
                        connected[i] = true;
                        progressed = true;
                        break;
                    }
                }
            }
        }
        for (int i = 0; i < levels.size(); i++) {
            int y = levels.get(i);
            Map<Cell, List<Cell>> groups = new LinkedHashMap<>();
            for (Cell cell : byY.get(y)) {
                Cell root = find(parent, cell);
                groups.computeIfAbsent(root, ignored -> new ArrayList<>()).add(cell);
            }
            List<Room> rooms = new ArrayList<>();
            for (List<Cell> group : groups.values()) {
                group.sort(Comparator.naturalOrder());
                List<Cell> roomFree = free.stream().filter(group::contains).toList();
                List<Cell> roomDoors = doorsList.stream()
                        .filter(door -> group.stream()
                                .anyMatch(cell -> Math.abs(cell.x() - door.x()) + Math.abs(cell.z() - door.z()) <= 2
                                        && Math.abs(cell.y() - door.y()) <= 1))
                        .toList();
                List<Cell> roomStairs = stairs.stream()
                        .filter(stair -> group.stream()
                                .anyMatch(cell -> Math.abs(cell.x() - stair.x()) + Math.abs(cell.z() - stair.z()) <= 2
                                        && Math.abs(cell.y() - stair.y()) <= 1))
                        .toList();
                rooms.add(new Room(y, group, roomFree, roomDoors, roomStairs));
            }
            rooms.sort(Comparator.comparingInt(Room::size).reversed());
            String label;
            if (i == groundIndex) label = "ground floor";
            else if (i > groundIndex) label = "floor " + (i - groundIndex);
            else label = "basement " + (groundIndex - i);
            floors.add(new Floor(y, label, rooms, connected[i]));
        }
        return new Result(
                Certainty.INTERIOR, "", anchorY, minX, minY, minZ, maxX, maxY, maxZ, floors, doorsList, stairs);
    }

    private static boolean stairConnects(List<Cell> stairs, int lowerY, int upperY) {
        if (stairs.isEmpty() || upperY - lowerY > 24) return false;
        boolean low = false;
        boolean high = false;
        for (Cell stair : stairs) {
            if (Math.abs(stair.y() - lowerY) <= 1) low = true;
            if (Math.abs(stair.y() - upperY) <= 1) high = true;
        }
        return low && high;
    }

    private static Cell find(Map<Cell, Cell> parent, Cell cell) {
        Cell root = cell;
        while (!parent.get(root).equals(root)) root = parent.get(root);
        Cell current = cell;
        while (!parent.get(current).equals(root)) {
            Cell next = parent.get(current);
            parent.put(current, root);
            current = next;
        }
        return root;
    }

    private static void union(Map<Cell, Cell> parent, Cell a, Cell b) {
        Cell rootA = find(parent, a);
        Cell rootB = find(parent, b);
        if (!rootA.equals(rootB)) parent.put(rootB, rootA);
    }
}
