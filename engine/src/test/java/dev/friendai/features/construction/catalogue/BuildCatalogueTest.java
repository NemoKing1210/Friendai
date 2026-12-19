package dev.friendai.features.construction.catalogue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.friendai.features.construction.blueprint.BlockSpec;
import dev.friendai.features.construction.blueprint.Blueprint;
import dev.friendai.foundation.spatial.Pos;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BuildCatalogueTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID COMPANION = UUID.fromString("00000000-0000-0000-0000-000000000002");

    private static Blueprint blueprint() {
        return new Blueprint(
                "hut",
                2,
                3,
                3,
                List.of(
                        new BlockSpec(0, 0, 0, "minecraft:oak_planks"),
                        new BlockSpec(1, 2, 2, "minecraft:cobblestone")));
    }

    private static GhostPreview preview(GhostPlacement placement, long expiresAt) {
        return new GhostPreview(
                UUID.randomUUID(),
                OWNER,
                COMPANION,
                "generator:house",
                blueprint(),
                placement,
                "minecraft:overworld",
                expiresAt);
    }

    @Test
    void catalogueRowsFilterSortAndCapDeterministically() {
        List<CatalogueEntry> entries = new ArrayList<>();
        entries.add(new CatalogueEntry("saved:zeta", "Zeta", CatalogueEntry.Source.SAVED, 3, 4, 5, 20, List.of()));
        entries.add(new CatalogueEntry(
                "generator:house", "House", CatalogueEntry.Source.GENERATOR, 7, 5, 7, 100, List.of()));
        entries.add(new CatalogueEntry(
                "template:village/house", "House", CatalogueEntry.Source.TEMPLATE, 9, 6, 9, 80, List.of()));
        entries.add(new CatalogueEntry(
                "generator:platform", "Platform", CatalogueEntry.Source.GENERATOR, 5, 1, 5, 25, List.of()));

        List<CatalogueEntry> rows = BuildCatalogue.rows(entries, "house");

        assertEquals(
                List.of("generator:house", "template:village/house"),
                rows.stream().map(CatalogueEntry::id).toList());
        assertEquals(
                "generator:house",
                BuildCatalogue.rows(entries, "").getFirst().id(),
                "generators sort before saved blueprints");
        List<CatalogueEntry> many = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            many.add(new CatalogueEntry(
                    "generator:" + i, "Entry " + i, CatalogueEntry.Source.GENERATOR, 2, 2, 2, 4, List.of()));
        }
        assertEquals(BuildCatalogue.MAX_ROWS, BuildCatalogue.rows(many, "").size());
        assertThrows(
                IllegalArgumentException.class,
                () -> new CatalogueEntry("", "x", CatalogueEntry.Source.SAVED, 1, 1, 1, 1, List.of()));
    }

    @Test
    void placementRotatesNudgesRaisesAndBoundsTheBlueprint() {
        GhostPlacement base = GhostPlacement.at(new Pos(10, 64, 20));
        GhostPlacement turned = base.rotateClockwise().nudge(2, -1).raise(3);

        assertEquals(1, turned.turns());
        assertEquals(3, turned.lift());
        assertEquals(3, turned.rotatedWidth(blueprint()), "two wide and three deep turns to three wide and two deep");
        assertEquals(2, turned.rotatedDepth(blueprint()));
        assertEquals(new Pos(12, 67, 19), turned.base());
        List<Pos> blocks = turned.blocks(blueprint());
        assertEquals(new Pos(12 + 2, 67, 19), blocks.get(0));
        assertEquals(new Pos(12, 67 + 2, 19 + 1), blocks.get(1));

        assertEquals(new Pos(10, 64, 20), base.blocks(blueprint()).getFirst());
        assertEquals(new Pos(11, 66, 22), base.blocks(blueprint()).get(1));
        assertEquals(16, base.raise(100).lift(), "lift clamps at its upper bound");
        assertEquals(-16, base.raise(-100).lift(), "lift clamps at its lower bound");
        assertEquals(0, base.rotateClockwise().rotateCounterClockwise().turns());
        assertThrows(IllegalArgumentException.class, () -> new GhostPlacement(new Pos(0, 64, 0), 4, 0));
        assertThrows(IllegalArgumentException.class, () -> new GhostPlacement(new Pos(40_000_000, 64, 0), 0, 0));
    }

    @Test
    void confirmChecksOwnerExpiryDimensionRangeAndWorldBounds() {
        GhostPreview active = preview(GhostPlacement.at(new Pos(10, 64, 20)), 1_000L);
        Pos near = new Pos(11, 64, 21);

        GhostPreview.ConfirmResult ok =
                GhostPreview.confirmSession(active, OWNER, "minecraft:overworld", near, 64, -64, 320, 500L);
        var confirmed = assertInstanceOf(GhostPreview.ConfirmResult.Confirmed.class, ok);
        assertEquals(new Pos(10, 64, 20), confirmed.selection().origin());
        assertEquals(0, confirmed.selection().turns());
        assertEquals("minecraft:overworld", confirmed.selection().dimension());

        assertEquals(
                GhostPreview.ConfirmResult.Reason.STALE,
                reason(GhostPreview.confirmSession(null, OWNER, "minecraft:overworld", near, 64, -64, 320, 500L)));
        assertEquals(
                GhostPreview.ConfirmResult.Reason.FOREIGN_OWNER,
                reason(active.confirm(UUID.randomUUID(), "minecraft:overworld", near, 64, -64, 320, 500L)));
        assertEquals(
                GhostPreview.ConfirmResult.Reason.EXPIRED,
                reason(active.confirm(OWNER, "minecraft:overworld", near, 64, -64, 320, 1_000L)));
        assertEquals(
                GhostPreview.ConfirmResult.Reason.WRONG_DIMENSION,
                reason(active.confirm(OWNER, "minecraft:the_nether", near, 64, -64, 320, 500L)));
        assertEquals(
                GhostPreview.ConfirmResult.Reason.OUT_OF_RANGE,
                reason(active.confirm(OWNER, "minecraft:overworld", new Pos(200, 64, 20), 64, -64, 320, 500L)));
        assertEquals(
                GhostPreview.ConfirmResult.Reason.OUT_OF_BOUNDS,
                reason(active.confirm(OWNER, "minecraft:overworld", near, 64, 70, 320, 500L)));

        GhostPreview moved = active.move(2, 0, 2, 1);
        assertEquals(1, moved.placement().turns());
        assertEquals(2, moved.placement().lift());
        assertEquals(12, moved.placement().origin().x());
        assertFalse(moved.expired(999L));
    }

    private static GhostPreview.ConfirmResult.Reason reason(GhostPreview.ConfirmResult result) {
        return assertInstanceOf(GhostPreview.ConfirmResult.Refused.class, result)
                .reason();
    }
}
