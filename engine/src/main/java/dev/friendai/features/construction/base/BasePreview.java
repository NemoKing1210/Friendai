package dev.friendai.features.construction.base;

import dev.friendai.foundation.spatial.Pos;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded in-world outline for one approved or proposed base layout: facility footprints, entrances, road cells,
 * territory boundary and expansion corners. The outline is pure data so the same selection can be rendered on the
 * client and checked by tests without a world.
 */
public record BasePreview(
        long baseId,
        String baseName,
        String dimension,
        long revision,
        int variant,
        int variantCount,
        List<Cell> cells) {
    public static final int MAX_CELLS = 4096;

    public enum Style {
        SITE,
        ENTRANCE,
        ROUTE,
        BOUNDARY,
        EXPANSION
    }

    /** One outlined world cell; {@code kind} is the facility kind or route/boundary label. */
    public record Cell(int x, int y, int z, Style style, String kind) {
        public Cell {
            style = style == null ? Style.SITE : style;
            kind = kind == null ? "" : kind;
        }
    }

    public BasePreview {
        baseName = baseName == null ? "" : baseName;
        dimension = dimension == null ? "" : dimension;
        variant = Math.max(0, variant);
        variantCount = Math.max(1, variantCount);
        cells = cells == null ? List.of() : List.copyOf(cells);
    }

    public static BasePreview of(BasePlan plan, int variant, int variantCount) {
        if (plan == null) {
            return new BasePreview(0, "", "", 0, 0, 1, List.of());
        }
        Map<String, Cell> cells = new LinkedHashMap<>();
        for (BasePlan.Facility facility : plan.facilities()) {
            String kind = facility.kind().name();
            addFootprint(
                    cells,
                    facility.minX(),
                    facility.maxX(),
                    facility.minZ(),
                    facility.maxZ(),
                    facility.minY(),
                    facility.maxY(),
                    kind);
            add(
                    cells,
                    new Cell(
                            facility.entranceApproach().x(),
                            facility.entranceApproach().y(),
                            facility.entranceApproach().z(),
                            Style.ENTRANCE,
                            kind));
        }
        for (BasePlan.Corridor corridor : plan.corridors()) {
            for (Pos cell : corridor.cells()) {
                add(cells, new Cell(cell.x(), cell.y(), cell.z(), Style.ROUTE, "ROAD"));
            }
        }
        addBoundary(cells, plan);
        return new BasePreview(
                plan.id(),
                plan.name(),
                plan.dimension(),
                plan.revision(),
                variant,
                variantCount,
                List.copyOf(cells.values()));
    }

    private static void addFootprint(
            Map<String, Cell> cells, int minX, int maxX, int minZ, int maxZ, int minY, int maxY, String kind) {
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (x != minX && x != maxX && z != minZ && z != maxZ) continue;
                add(cells, new Cell(x, minY, z, Style.SITE, kind));
                if (maxY != minY) add(cells, new Cell(x, maxY, z, Style.SITE, kind));
            }
        }
    }

    private static void addBoundary(Map<String, Cell> cells, BasePlan plan) {
        int minX = plan.anchor().x() - plan.radius();
        int maxX = plan.anchor().x() + plan.radius();
        int minZ = plan.anchor().z() - plan.radius();
        int maxZ = plan.anchor().z() + plan.radius();
        int y = plan.anchor().y();
        for (int x = minX; x <= maxX; x++) {
            add(cells, new Cell(x, y, minZ, Style.BOUNDARY, "TERRITORY"));
            add(cells, new Cell(x, y, maxZ, Style.BOUNDARY, "TERRITORY"));
        }
        for (int z = minZ; z <= maxZ; z++) {
            add(cells, new Cell(minX, y, z, Style.BOUNDARY, "TERRITORY"));
            add(cells, new Cell(maxX, y, z, Style.BOUNDARY, "TERRITORY"));
        }
        int inner = Math.max(1, plan.radius() - 2);
        int ix1 = plan.anchor().x() - inner;
        int ix2 = plan.anchor().x() + inner;
        int iz1 = plan.anchor().z() - inner;
        int iz2 = plan.anchor().z() + inner;
        for (int dx = 0; dx < 3; dx++) {
            for (int dz = 0; dz < 3; dz++) {
                add(cells, new Cell(ix1 + dx, y, iz1 + dz, Style.EXPANSION, "EXPANSION"));
                add(cells, new Cell(ix2 - dx, y, iz1 + dz, Style.EXPANSION, "EXPANSION"));
                add(cells, new Cell(ix1 + dx, y, iz2 - dz, Style.EXPANSION, "EXPANSION"));
                add(cells, new Cell(ix2 - dx, y, iz2 - dz, Style.EXPANSION, "EXPANSION"));
            }
        }
    }

    private static void add(Map<String, Cell> cells, Cell cell) {
        if (cells.size() >= MAX_CELLS && !cells.containsKey(key(cell))) return;
        cells.putIfAbsent(key(cell), cell);
    }

    private static String key(Cell cell) {
        return cell.x() + "," + cell.y() + "," + cell.z();
    }
}
