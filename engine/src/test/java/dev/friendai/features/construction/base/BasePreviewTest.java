package dev.friendai.features.construction.base;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.spatial.Pos;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

final class BasePreviewTest {
    @Test
    void outlinesSitesEntrancesRoutesBoundaryAndExpansion() {
        BasePlan.Facility home = new BasePlan.Facility(
                "home",
                BasePlan.FacilityKind.HOME,
                new Pos(0, 64, 0),
                5,
                5,
                5,
                "south",
                BasePlan.Stage.PLANNED,
                "house",
                "");
        BasePlan.Facility farm = new BasePlan.Facility(
                "farm",
                BasePlan.FacilityKind.FARM,
                new Pos(8, 64, 0),
                5,
                5,
                2,
                "west",
                BasePlan.Stage.PLANNED,
                "farm",
                "");
        BasePlan.Corridor road = new BasePlan.Corridor(
                "home to farm",
                home.entranceApproach(),
                farm.entranceApproach(),
                1,
                BasePlan.Stage.PLANNED,
                List.of(new Pos(5, 64, 5), new Pos(7, 64, 3)));
        BasePlan plan = new BasePlan(
                7,
                "Riverside",
                "minecraft:overworld",
                new Pos(4, 64, 4),
                12,
                2,
                8,
                "oak",
                "oak_stairs",
                "oak_log",
                List.of(home, farm),
                List.of(road),
                11);
        BasePreview preview = BasePreview.of(plan, 1, 2);
        assertEquals(7, preview.baseId());
        assertEquals("Riverside", preview.baseName());
        assertEquals(1, preview.variant());
        assertEquals(2, preview.variantCount());
        assertFalse(preview.cells().isEmpty());
        assertTrue(preview.cells().stream()
                .anyMatch(c -> c.style() == BasePreview.Style.SITE && c.kind().equals("HOME")));
        assertTrue(preview.cells().stream()
                .anyMatch(c -> c.style() == BasePreview.Style.SITE && c.kind().equals("FARM")));
        assertEquals(
                2,
                preview.cells().stream()
                        .filter(c -> c.style() == BasePreview.Style.ENTRANCE)
                        .count());
        Set<String> roads = preview.cells().stream()
                .filter(c -> c.style() == BasePreview.Style.ROUTE)
                .map(c -> c.x() + "," + c.y() + "," + c.z())
                .collect(Collectors.toSet());
        assertTrue(roads.size() > 2, "the corridor path is traced: " + roads);
        assertTrue(preview.cells().stream().anyMatch(c -> c.style() == BasePreview.Style.BOUNDARY));
        assertTrue(preview.cells().stream().anyMatch(c -> c.style() == BasePreview.Style.EXPANSION));
        assertTrue(preview.cells().size() <= BasePreview.MAX_CELLS);
    }

    @Test
    void clampsMalformedVariantCountsAndHandlesMissingPlan() {
        BasePreview empty = BasePreview.of(null, -1, 0);
        assertEquals(0, empty.variant());
        assertEquals(1, empty.variantCount());
        assertTrue(empty.cells().isEmpty());
    }
}
