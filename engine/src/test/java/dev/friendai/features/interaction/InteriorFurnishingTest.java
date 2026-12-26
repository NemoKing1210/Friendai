package dev.friendai.features.interaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class InteriorFurnishingTest {
    private static BuildingInterior.Room room(int minX, int maxX, int minZ, int maxZ) {
        java.util.ArrayList<BuildingInterior.Cell> cells = new java.util.ArrayList<>();
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) cells.add(new BuildingInterior.Cell(x, 2, z));
        }
        return new BuildingInterior.Room(2, cells, cells, List.of(new BuildingInterior.Cell(minX, 2, minZ)), List.of());
    }

    @Test
    void layoutPlacesBedChestsAndTableInsideAndKeepsPassage() {
        var layout = InteriorFurnishing.plan(
                room(0, 4, 0, 4),
                List.of(
                        InteriorFurnishing.Kind.BED,
                        InteriorFurnishing.Kind.CHEST,
                        InteriorFurnishing.Kind.CRAFTING_TABLE));
        assertTrue(layout.ok(), layout.blocker());
        assertEquals(3, layout.placements().size());
        assertTrue(layout.placements().getFirst().secondCell() != null, "the bed occupies two cells");
        for (var placement : layout.placements()) {
            assertTrue(placement.cell().x() >= 0 && placement.cell().x() <= 4);
            assertTrue(placement.cell().z() >= 0 && placement.cell().z() <= 4);
            assertFalse(placement.cell().equals(new BuildingInterior.Cell(0, 2, 0)), "the doorway is not blocked");
        }
    }

    @Test
    void smallRoomReportsTheMissingSpotInsteadOfOverlapping() {
        var crowded = InteriorFurnishing.plan(
                room(0, 1, 0, 1),
                List.of(InteriorFurnishing.Kind.BED, InteriorFurnishing.Kind.BED, InteriorFurnishing.Kind.CHEST));
        assertFalse(crowded.ok());
        assertTrue(crowded.blocker().contains("bed") || crowded.blocker().contains("chest"));
    }

    @Test
    void interiorAssemblyLabelsGroundUpstairsBasementAndDoors() {
        var cells = List.of(
                new BuildingInterior.Cell(0, 2, 0),
                new BuildingInterior.Cell(1, 2, 0),
                new BuildingInterior.Cell(0, 6, 0),
                new BuildingInterior.Cell(0, 0, 0));
        var stairs = List.of(
                new BuildingInterior.Cell(1, 0, 1),
                new BuildingInterior.Cell(1, 2, 1),
                new BuildingInterior.Cell(1, 6, 1));
        var doors = List.of(new BuildingInterior.Cell(0, 2, -1));
        var result = BuildingInterior.assemble(2, cells, cells, doors, stairs);
        assertTrue(result.known());
        assertEquals(3, result.floors().size());
        assertEquals("ground floor", result.groundFloor().orElseThrow().label());
        assertEquals(6, result.upstairs().orElseThrow().y());
        assertEquals(0, result.downstairs().orElseThrow().y());
        assertTrue(result.promptLine().contains("Interior at"));
        assertFalse(BuildingInterior.assemble(2, List.of(), List.of(), List.of(), List.of())
                .known());
    }
}
