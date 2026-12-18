package dev.friendai.foundation.mining;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.spatial.Cell;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.testutil.GridCellView;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Which fluid neighbours of a mining target have to be plugged before the first break. */
class FluidSealTest {
    private static final Pos TARGET = new Pos(1, 1, 1);

    /** A floor, a solid target and air around it. */
    private static GridCellView dryTarget() {
        return new GridCellView("###/###/###", ".#./.#./.#.", ".../.../...");
    }

    @Test
    void aDryTargetNeedsNoSeal() {
        FluidSeal.Plan plan = FluidSeal.plan(dryTarget(), TARGET, pos -> true);

        assertTrue(plan.cells().isEmpty());
        assertNull(plan.fluid());
        assertFalse(plan.blocked());
        assertFalse(plan.needsSeal());
    }

    @Test
    void waterBesideTheTargetIsSealedBeforeTheBreak() {
        GridCellView water = new GridCellView("###/###/###", ".#./.#~/.#.", ".../.../...");

        FluidSeal.Plan plan = FluidSeal.plan(water, TARGET, pos -> true);

        assertEquals(List.of(new Pos(2, 1, 1)), plan.cells(), "the eastern water cell is the one to plug");
        assertEquals(FluidSeal.Kind.WATER, plan.fluid());
        assertFalse(plan.blocked());
        assertTrue(plan.needsSeal());
    }

    @Test
    void everySealableFluidNeighbourIsListedWithLavaTakingPriorityInTheSummary() {
        GridCellView mixed = new GridCellView("###/###/###", ".#./.#~/.#.", ".../.L./...");

        FluidSeal.Plan plan = FluidSeal.plan(mixed, TARGET, pos -> true);

        assertEquals(List.of(new Pos(2, 1, 1), new Pos(1, 2, 1)), plan.cells());
        assertEquals(FluidSeal.Kind.LAVA, plan.fluid());
        assertFalse(plan.blocked());
    }

    @Test
    void aFluidCellThatCannotBeReplacedBlocksTheSeal() {
        GridCellView water = new GridCellView("###/###/###", ".#./.#~/.#.", ".../.../...");
        Pos waterCell = new Pos(2, 1, 1);

        FluidSeal.Plan plan = FluidSeal.plan(water, TARGET, pos -> !pos.equals(waterCell));

        assertTrue(plan.blocked());
        assertEquals(waterCell, plan.blockedAt());
        assertEquals(FluidSeal.Kind.WATER, plan.fluid());
    }

    @Test
    void fluidDirectlyBelowIsLeftToTheExistingLavaRefusal() {
        GridCellView lavaBelow = new GridCellView("###/#L#/###", ".#./.#./.#.", ".../.../...");

        FluidSeal.Plan plan = FluidSeal.plan(lavaBelow, TARGET, pos -> true);

        assertTrue(plan.cells().isEmpty(), "breaking above lava is refused by LavaBelow, never sealed from here");
        assertFalse(plan.blocked());
    }

    @Test
    void waterloggedNonReplacableCellsReadAsWaterAndCanBeRefusedByTheCaller() {
        // The plan sees the cell as water; the predicate answers whether the live block can actually be replaced.
        GridCellView water = new GridCellView("###/###/###", ".#./.#~/.#.", ".../.../...");
        Pos waterCell = new Pos(2, 1, 1);
        Cell cell = water.at(waterCell);

        assertEquals(Cell.Kind.WATER, cell.kind());
        FluidSeal.Plan plan = FluidSeal.plan(water, TARGET, pos -> !pos.equals(waterCell));
        assertTrue(plan.blocked(), "a water cell the caller cannot replace must block the seal");
        assertEquals(waterCell, plan.blockedAt());
        assertEquals(FluidSeal.Kind.WATER, plan.fluid());
    }

    @Test
    void aBlockedWaterCellStillReportsLavaWhenAnyLavaIsInvolved() {
        GridCellView mixed = new GridCellView("###/###/###", ".#./.#~/.#.", ".../.L./...");
        Pos waterCell = new Pos(2, 1, 1);

        FluidSeal.Plan plan = FluidSeal.plan(mixed, TARGET, pos -> !pos.equals(waterCell));

        assertTrue(plan.blocked());
        assertEquals(waterCell, plan.blockedAt());
        assertEquals(FluidSeal.Kind.LAVA, plan.fluid(), "lava takes priority in the report even when water blocks");
    }
}
