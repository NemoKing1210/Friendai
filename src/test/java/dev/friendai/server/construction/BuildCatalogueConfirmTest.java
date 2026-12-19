package dev.friendai.server.construction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import dev.friendai.features.construction.blueprint.BlockSpec;
import dev.friendai.features.construction.blueprint.Blueprint;
import dev.friendai.features.construction.catalogue.GhostPlacement;
import dev.friendai.features.construction.catalogue.GhostPreview;
import dev.friendai.foundation.spatial.Pos;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Root-side confirm rejection and preview-intent conversion checks for the ghost placement session. */
class BuildCatalogueConfirmTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID COMPANION = UUID.fromString("00000000-0000-0000-0000-0000000000a2");

    @Test
    void staleForeignAndOutOfRangeConfirmsAreRejected() {
        Blueprint blueprint = new Blueprint("wall", 1, 1, 1, List.of(new BlockSpec(0, 0, 0, "minecraft:cobblestone")));
        GhostPreview preview = new GhostPreview(
                UUID.randomUUID(),
                OWNER,
                COMPANION,
                "saved:wall",
                blueprint,
                GhostPlacement.at(new Pos(5, 64, 5)),
                "minecraft:overworld",
                2_000L);

        assertEquals(
                GhostPreview.ConfirmResult.Reason.STALE,
                reason(GhostPreview.confirmSession(
                        null, OWNER, "minecraft:overworld", new Pos(5, 64, 5), 16, -64, 320, 100L)));
        assertEquals(
                GhostPreview.ConfirmResult.Reason.FOREIGN_OWNER,
                reason(preview.confirm(
                        UUID.randomUUID(), "minecraft:overworld", new Pos(5, 64, 5), 16, -64, 320, 100L)));
        assertEquals(
                GhostPreview.ConfirmResult.Reason.OUT_OF_RANGE,
                reason(preview.confirm(OWNER, "minecraft:overworld", new Pos(300, 64, 5), 16, -64, 320, 100L)));
        assertEquals(
                GhostPreview.ConfirmResult.Reason.EXPIRED,
                reason(preview.confirm(OWNER, "minecraft:overworld", new Pos(5, 64, 5), 16, -64, 320, 2_000L)));
    }

    @Test
    void confirmedSelectionConvertsToThePersistedPreviewIntent() {
        Blueprint blueprint = new Blueprint("wall", 1, 1, 1, List.of(new BlockSpec(0, 0, 0, "minecraft:cobblestone")));
        GhostPreview preview = new GhostPreview(
                UUID.randomUUID(),
                OWNER,
                COMPANION,
                "saved:wall",
                blueprint,
                new GhostPlacement(new Pos(5, 64, 5), 1, 2),
                "minecraft:overworld",
                2_000L);

        var confirmed = assertInstanceOf(
                GhostPreview.ConfirmResult.Confirmed.class,
                preview.confirm(OWNER, "minecraft:overworld", new Pos(5, 64, 5), 16, -64, 320, 100L));

        var intent = BuildCatalogueService.intentFor(confirmed.selection());
        assertEquals(blueprint, intent.blueprint());
        assertEquals(5, intent.origin().getX());
        assertEquals(66, intent.origin().getY());
        assertEquals(5, intent.origin().getZ());
        assertEquals(net.minecraft.world.level.block.Rotation.CLOCKWISE_90, intent.rotation());
        assertEquals("minecraft:overworld", intent.dimension());
    }

    private static GhostPreview.ConfirmResult.Reason reason(GhostPreview.ConfirmResult result) {
        return assertInstanceOf(GhostPreview.ConfirmResult.Refused.class, result)
                .reason();
    }
}
