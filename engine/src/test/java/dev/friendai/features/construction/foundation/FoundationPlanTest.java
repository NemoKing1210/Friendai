package dev.friendai.features.construction.foundation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.spatial.Pos;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class FoundationPlanTest {
    private static final Pos ORIGIN = new Pos(10, 64, 20);

    @Test
    void gradesShallowDipsAndCountsMaterialPerCell() {
        FoundationSpec spec = new FoundationSpec(ORIGIN, 3, 2, FoundationMaterial.DIRT, 4);
        List<FoundationProbe> probes = new ArrayList<>();
        probes.add(FoundationProbe.natural(0, 0, 64));
        probes.add(FoundationProbe.natural(1, 0, 63));
        probes.add(FoundationProbe.natural(2, 0, 62));
        probes.add(FoundationProbe.natural(0, 1, 64));
        probes.add(FoundationProbe.natural(1, 1, 64));
        probes.add(FoundationProbe.natural(2, 1, 64));

        FoundationPlan plan = FoundationPlan.plan(spec, probes);

        assertTrue(plan.feasible());
        assertEquals(4, plan.toClear().size());
        assertEquals(List.of(new Pos(12, 63, 20)), plan.toFill());
        assertEquals(6, plan.toPlace().size());
        assertEquals(7, plan.materialCount(), "six top layer blocks plus one graded fill block");
        assertEquals(new Pos(10, 64, 20), plan.toPlace().getFirst());
        assertTrue(plan.toPlace().contains(new Pos(12, 64, 20)));
    }

    @Test
    void refusesHighSlopesWaterAboveForeignPlacedProtectedAndUnloadedColumns() {
        FoundationSpec spec = new FoundationSpec(ORIGIN, 5, 2, FoundationMaterial.COBBLESTONE, 2);
        List<FoundationProbe> probes = List.of(
                FoundationProbe.natural(0, 0, 61),
                FoundationProbe.natural(1, 0, 64).withFluid(65),
                FoundationProbe.foreign(2, 0, 64, "minecraft:chest"),
                FoundationProbe.owned(3, 0, 64, "minecraft:oak_planks"),
                FoundationProbe.protectedCell(4, 0, 64),
                FoundationProbe.natural(0, 1, 64),
                FoundationProbe.natural(1, 1, 64),
                FoundationProbe.natural(2, 1, 64),
                FoundationProbe.natural(3, 1, 64),
                FoundationProbe.natural(4, 1, 64));

        FoundationPlan plan = FoundationPlan.plan(spec, probes);

        assertFalse(plan.feasible());
        assertEquals(5, plan.refusals().size());
        assertInstanceOf(FoundationRefusal.HighSlope.class, plan.refusals().get(0));
        assertInstanceOf(FoundationRefusal.WaterAbove.class, plan.refusals().get(1));
        assertInstanceOf(FoundationRefusal.ForeignBlock.class, plan.refusals().get(2));
        assertInstanceOf(FoundationRefusal.PlacedBlock.class, plan.refusals().get(3));
        assertInstanceOf(FoundationRefusal.Protected.class, plan.refusals().get(4));
        assertTrue(plan.refusals().get(0).describe().contains("too deep"));
        assertEquals("high slope", plan.refusals().get(0).cause());
    }

    @Test
    void refusesFloodedDeepColumnsButAllowsAHoleCoveredByTheTopLayer() {
        FoundationSpec spec = new FoundationSpec(ORIGIN, 3, 2, FoundationMaterial.DIRT, 2);
        List<FoundationProbe> probes = List.of(
                FoundationProbe.natural(0, 0, 62).withFluid(64),
                FoundationProbe.natural(1, 0, 61).withFluid(64),
                FoundationProbe.natural(2, 0, 61),
                FoundationProbe.natural(0, 1, 64),
                FoundationProbe.natural(1, 1, 64),
                FoundationProbe.natural(2, 1, 64));

        FoundationPlan plan = FoundationPlan.plan(spec, probes);

        assertEquals(2, plan.refusals().size());
        assertInstanceOf(FoundationRefusal.Flooding.class, plan.refusals().get(0));
        assertInstanceOf(FoundationRefusal.HighSlope.class, plan.refusals().get(1));
        assertEquals(4, plan.toPlace().size(), "the fillable water hole and the second row keep their top layers");
    }

    @Test
    void satisfiedCellsNeedNoClearFillPlaceOrMaterial() {
        FoundationSpec spec = new FoundationSpec(ORIGIN, 2, 2, FoundationMaterial.DIRT, 4);
        List<FoundationProbe> probes = List.of(
                FoundationProbe.satisfied(0, 0, 64, "minecraft:dirt"),
                FoundationProbe.satisfied(1, 0, 64, "minecraft:dirt"),
                FoundationProbe.satisfied(0, 1, 64, "minecraft:dirt"),
                FoundationProbe.satisfied(1, 1, 64, "minecraft:dirt"));

        FoundationPlan plan = FoundationPlan.plan(spec, probes);

        assertTrue(plan.feasible());
        assertTrue(plan.toClear().isEmpty());
        assertTrue(plan.toFill().isEmpty());
        assertTrue(plan.toPlace().isEmpty());
        assertEquals(0, plan.materialCount());
    }

    @Test
    void validatesSidesAndGradeDepthAndGridShape() {
        assertThrows(
                IllegalArgumentException.class, () -> new FoundationSpec(ORIGIN, 1, 5, FoundationMaterial.DIRT, 4));
        assertThrows(
                IllegalArgumentException.class, () -> new FoundationSpec(ORIGIN, 36, 5, FoundationMaterial.DIRT, 4));
        assertThrows(
                IllegalArgumentException.class, () -> new FoundationSpec(ORIGIN, 5, 5, FoundationMaterial.DIRT, 0));
        assertThrows(
                IllegalArgumentException.class, () -> new FoundationSpec(ORIGIN, 5, 5, FoundationMaterial.DIRT, 5));
        assertThrows(IllegalArgumentException.class, () -> FoundationMaterial.parse("stone"));
        FoundationSpec spec = new FoundationSpec(ORIGIN, 2, 2, FoundationMaterial.DIRT, 4);
        assertThrows(
                IllegalArgumentException.class,
                () -> FoundationPlan.plan(spec, List.of(FoundationProbe.natural(0, 0, 64))));
        assertThrows(
                IllegalArgumentException.class,
                () -> FoundationPlan.plan(
                        spec,
                        List.of(
                                FoundationProbe.natural(0, 0, 64),
                                FoundationProbe.natural(0, 0, 64),
                                FoundationProbe.natural(2, 0, 64),
                                FoundationProbe.natural(0, 1, 64))));
    }
}
