package dev.friendai.features.construction.blueprint;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * The order in which a companion places blueprint blocks. Without dependencies it is the old order: bottom layer
 * first; within a layer the air specs (which clear the ground) go first, then the blocks that stand on their own,
 * then the attachments that need a neighbour; each group is walked in a serpentine path from the side nearest the
 * companion.
 *
 * <p>A block whose state needs a solid neighbour ({@link Support#cell()}) is placed only after that neighbour, even
 * when the neighbour is in a higher layer — a wall torch waits for its wall, a hanging lantern for its beam. A cycle,
 * or a dependency the plan cannot satisfy, falls back to the plain priority order so the runtime deferral in
 * {@code BuildTask} still gets its chance.
 *
 * <p>The upper halves of double blocks (doors, beds' heads, tall plants) are dropped: placing the lower part creates
 * them.
 */
public final class BuildOrder {
    private BuildOrder() {}

    /**
     * What a planned block needs. {@code cell} is the planned cell that has to be placed first, or null when the
     * plan does not hold the support; {@code required} marks a block that cannot stand on its own, which is tried
     * after the free blocks even when {@code cell} is null.
     */
    public record Support(BlockSpec cell, boolean required) {
        public static final Support NONE = new Support(null, false);

        /** The block needs support that the blueprint does not contain. */
        public static Support needed() {
            return new Support(null, true);
        }

        /** The block needs {@code cell} to be solid first. */
        public static Support on(BlockSpec cell) {
            return new Support(cell, true);
        }
    }

    private record Cell(int x, int y, int z) {
        Cell(BlockSpec spec) {
            this(spec.x(), spec.y(), spec.z());
        }
    }

    public static List<BlockSpec> order(
            Blueprint blueprint, Function<BlockSpec, Support> support, int startX, int startZ) {
        return order(blueprint, support, startX, startZ, Set.of());
    }

    /**
     * @param avoid cells the companion's body covers when the order is computed; they keep their relative place but
     *     go last within their group, so the build walks around the body while reach allows and only fills an
     *     occupied cell once everything else in the pass is done
     */
    public static List<BlockSpec> order(
            Blueprint blueprint,
            Function<BlockSpec, Support> support,
            int startX,
            int startZ,
            Set<dev.friendai.foundation.spatial.Pos> avoid) {
        Map<BlockSpec, Support> supports = new HashMap<>();
        for (BlockSpec spec : blueprint.blocks()) {
            Support found = support.apply(spec);
            supports.put(spec, found == null ? Support.NONE : found);
        }

        List<BlockSpec> priority = priority(blueprint, supports, startX, startZ, avoid);
        Map<BlockSpec, Integer> unmet = new HashMap<>();
        Map<Cell, List<BlockSpec>> dependents = new HashMap<>();
        Map<Cell, BlockSpec> placedCells = new HashMap<>();
        for (BlockSpec spec : priority) {
            if (!isAir(spec.state())) {
                placedCells.put(new Cell(spec), spec);
            }
        }
        for (BlockSpec spec : priority) {
            BlockSpec cell = supports.get(spec).cell();
            if (cell == null || isAir(cell.state())) {
                continue;
            }
            BlockSpec holder = placedCells.get(new Cell(cell));
            if (holder == null || holder.equals(spec)) {
                continue;
            }
            dependents.computeIfAbsent(new Cell(holder), c -> new ArrayList<>()).add(spec);
            unmet.merge(spec, 1, Integer::sum);
        }

        Map<BlockSpec, Integer> rank = new HashMap<>();
        for (int i = 0; i < priority.size(); i++) {
            rank.put(priority.get(i), i);
        }
        Comparator<BlockSpec> byRank = Comparator.comparingInt(rank::get);
        TreeSet<BlockSpec> ready = new TreeSet<>(byRank);
        for (BlockSpec spec : priority) {
            if (unmet.getOrDefault(spec, 0) == 0) {
                ready.add(spec);
            }
        }
        List<BlockSpec> ordered = new ArrayList<>(priority.size());
        Set<BlockSpec> emitted = new LinkedHashSet<>();
        while (emitted.size() < priority.size()) {
            if (ready.isEmpty()) {
                // A dependency cycle or an unreachable support: the lowest-priority remaining block goes next and
                // the placement loop defers it instead.
                for (BlockSpec spec : priority) {
                    if (!emitted.contains(spec) && ready.add(spec)) {
                        break;
                    }
                }
                if (ready.isEmpty()) {
                    break;
                }
            }
            BlockSpec next = ready.pollFirst();
            if (!emitted.add(next)) {
                continue;
            }
            ordered.add(next);
            for (BlockSpec dependent : dependents.getOrDefault(new Cell(next), List.of())) {
                if (unmet.merge(dependent, -1, Integer::sum) <= 0) {
                    ready.add(dependent);
                }
            }
        }
        return List.copyOf(ordered);
    }

    /** The order before dependencies: layer, then air / free / attachment, then the serpentine walk. */
    private static List<BlockSpec> priority(
            Blueprint blueprint,
            Map<BlockSpec, Support> supports,
            int startX,
            int startZ,
            Set<dev.friendai.foundation.spatial.Pos> avoid) {
        Map<Integer, List<BlockSpec>> layers = new TreeMap<>();
        for (BlockSpec spec : blueprint.blocks()) {
            // A paired upper door half or bed head is placed by its lower/foot cell; a lone one with no base in the
            // blueprint has to be ordered itself, or it would silently never be built.
            if (isUpperHalf(spec.state()) && hasBase(blueprint, spec)) {
                continue;
            }
            layers.computeIfAbsent(spec.y(), y -> new ArrayList<>()).add(spec);
        }
        List<BlockSpec> priority = new ArrayList<>(blueprint.blocks().size());
        for (List<BlockSpec> layer : layers.values()) {
            Comparator<BlockSpec> walk = serpentine(layer, startX, startZ);
            List<BlockSpec> air = new ArrayList<>();
            List<BlockSpec> free = new ArrayList<>();
            List<BlockSpec> attachments = new ArrayList<>();
            for (BlockSpec spec : layer) {
                if (isAir(spec.state())) {
                    air.add(spec);
                } else if (supports.get(spec).required()) {
                    attachments.add(spec);
                } else {
                    free.add(spec);
                }
            }
            Comparator<BlockSpec> bodyLast = Comparator.comparingInt(spec ->
                    avoid.contains(new dev.friendai.foundation.spatial.Pos(spec.x(), spec.y(), spec.z())) ? 1 : 0);
            air.sort(bodyLast.thenComparing(walk));
            free.sort(bodyLast.thenComparing(walk));
            attachments.sort(bodyLast.thenComparing(walk));
            priority.addAll(air);
            priority.addAll(free);
            priority.addAll(attachments);
        }
        return priority;
    }

    /** Positions ordered by a serpentine walk over the layer, starting at the corner nearest the given point. */
    private static Comparator<BlockSpec> serpentine(List<BlockSpec> layer, int startX, int startZ) {
        int minX = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (BlockSpec spec : layer) {
            minX = Math.min(minX, spec.x());
            maxX = Math.max(maxX, spec.x());
            minZ = Math.min(minZ, spec.z());
            maxZ = Math.max(maxZ, spec.z());
        }
        boolean zAscending = Math.abs(startZ - minZ) <= Math.abs(startZ - maxZ);
        boolean firstRowFromWest = Math.abs(startX - minX) <= Math.abs(startX - maxX);
        List<Integer> rows = new ArrayList<>();
        for (int z = minZ; z <= maxZ; z++) {
            rows.add(z);
        }
        if (!zAscending) {
            rows = rows.reversed();
        }
        Map<Integer, Integer> rowIndex = new LinkedHashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            rowIndex.put(rows.get(i), i);
        }
        Map<Integer, Boolean> rowFromWest = new LinkedHashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            rowFromWest.put(rows.get(i), i % 2 == 0 ? firstRowFromWest : !firstRowFromWest);
        }
        boolean westFirst = firstRowFromWest;
        return Comparator.<BlockSpec>comparingInt(spec -> rowIndex.getOrDefault(spec.z(), 0))
                .thenComparingInt(spec -> rowFromWest.getOrDefault(spec.z(), westFirst) ? spec.x() : -spec.x());
    }

    /** True when the blueprint holds the lower door half or bed foot that places {@code spec} as its partner. */
    private static boolean hasBase(Blueprint blueprint, BlockSpec spec) {
        String state = spec.state();
        String block = blockId(state);
        int baseX = spec.x();
        int baseY = spec.y();
        int baseZ = spec.z();
        boolean upper = state.contains("half=upper");
        boolean bedHead = state.contains("part=head");
        if (upper) {
            baseY -= 1;
        } else if (bedHead) {
            String facing = property(state, "facing");
            if (facing == null) return false;
            switch (facing) {
                case "north" -> baseZ += 1;
                case "south" -> baseZ -= 1;
                case "west" -> baseX += 1;
                case "east" -> baseX -= 1;
                default -> {
                    return false;
                }
            }
        } else {
            return false;
        }
        for (BlockSpec other : blueprint.blocks()) {
            if (other.x() != baseX || other.y() != baseY || other.z() != baseZ) continue;
            if (!block.equals(blockId(other.state()))) continue;
            return upper ? other.state().contains("half=lower") : other.state().contains("part=foot");
        }
        return false;
    }

    private static String blockId(String state) {
        int bracket = state.indexOf('[');
        return bracket < 0 ? state : state.substring(0, bracket);
    }

    private static String property(String state, String name) {
        int bracket = state.indexOf('[');
        int end = state.lastIndexOf(']');
        if (bracket < 0 || end <= bracket) return null;
        for (String pair : state.substring(bracket + 1, end).split(",")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).trim().equals(name)) {
                return pair.substring(eq + 1).trim();
            }
        }
        return null;
    }

    private static boolean isUpperHalf(String state) {
        return state.contains("half=upper") || state.contains("part=head");
    }

    private static boolean isAir(String state) {
        int bracket = state.indexOf('[');
        return (bracket < 0 ? state : state.substring(0, bracket)).equals("minecraft:air");
    }
}
