package dev.friendai.protocol.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.friendai.features.construction.base.BasePreview;
import dev.friendai.features.construction.catalogue.CatalogueEntry;
import dev.friendai.features.construction.catalogue.GhostPreview;
import dev.friendai.features.memory.MenuStatus;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolView;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class BuildProtocolViewCodecTest {
    @Test
    void roundTripsBoundedCatalogueRowsWithStatus() {
        BuildCatalogueView view = new BuildCatalogueView(
                List.of(
                        new CatalogueEntry(
                                "generator:house",
                                "House",
                                CatalogueEntry.Source.GENERATOR,
                                7,
                                5,
                                7,
                                120,
                                List.of("minecraft:oak_planks x40", "minecraft:cobblestone x80")),
                        new CatalogueEntry(
                                "template:minecraft:village/plains/houses/plains_small_house_1",
                                "Plains house",
                                CatalogueEntry.Source.TEMPLATE,
                                9,
                                6,
                                9,
                                200,
                                List.of())),
                Optional.of(MenuStatus.ok("friendai.menu.build.refreshed")));

        DecodeResult<ProtocolView<BuildCatalogueView>> decoded =
                BuildProtocolViewCodec.decodeCatalogue(BuildProtocolViewCodec.encodeCatalogue(view, 7));
        assertInstanceOf(DecodeResult.Valid.class, decoded);
        ProtocolView<BuildCatalogueView> value = decoded instanceof DecodeResult.Valid<?> valid
                ? (ProtocolView<BuildCatalogueView>) valid.value()
                : null;
        assertEquals(
                7,
                ((DecodeResult.Valid<ProtocolView<BuildCatalogueView>>) decoded)
                        .value()
                        .requestId());
        assertEquals(
                view,
                ((DecodeResult.Valid<ProtocolView<BuildCatalogueView>>) decoded)
                        .value()
                        .value());
        assertEquals(2, value.value().rows().size());
    }

    @Test
    void roundTripsAnActiveGhostWithBlocksAndARefusal() {
        UUID session = UUID.fromString("00000000-0000-0000-0000-000000000456");
        BuildGhostView active = new BuildGhostView(
                BuildGhostView.Outcome.ACTIVE,
                Optional.of(session),
                "generator:house",
                "House",
                10,
                64,
                20,
                1,
                2,
                "minecraft:overworld",
                120_000L,
                List.of(new BuildGhostView.Block(10, 66, 20, "minecraft:oak_planks")),
                Optional.empty());
        DecodeResult<ProtocolView<BuildGhostView>> decoded =
                BuildProtocolViewCodec.decodeGhost(BuildProtocolViewCodec.encodeGhost(active, 9));
        assertInstanceOf(DecodeResult.Valid.class, decoded);
        assertEquals(
                9,
                ((DecodeResult.Valid<ProtocolView<BuildGhostView>>) decoded)
                        .value()
                        .requestId());
        assertEquals(
                active,
                ((DecodeResult.Valid<ProtocolView<BuildGhostView>>) decoded)
                        .value()
                        .value());

        BuildGhostView refused = new BuildGhostView(
                BuildGhostView.Outcome.REFUSED,
                Optional.of(session),
                "generator:house",
                "",
                0,
                0,
                0,
                0,
                0,
                "",
                0,
                List.of(),
                Optional.of(GhostPreview.ConfirmResult.Reason.OUT_OF_RANGE));
        DecodeResult<ProtocolView<BuildGhostView>> refusedDecoded =
                BuildProtocolViewCodec.decodeGhost(BuildProtocolViewCodec.encodeGhost(refused, 10));
        assertEquals(
                Optional.of(GhostPreview.ConfirmResult.Reason.OUT_OF_RANGE),
                ((DecodeResult.Valid<ProtocolView<BuildGhostView>>) refusedDecoded)
                        .value()
                        .value()
                        .refusal());
    }

    @Test
    void roundTripsABasePreviewOutlineAndRejectsOversizedOutlines() {
        UUID session = UUID.fromString("00000000-0000-0000-0000-000000000789");
        BasePreview preview = new BasePreview(
                5,
                "Riverside",
                "minecraft:overworld",
                12,
                1,
                2,
                List.of(
                        new BasePreview.Cell(1, 64, 2, BasePreview.Style.SITE, "HOME"),
                        new BasePreview.Cell(3, 64, 2, BasePreview.Style.ENTRANCE, "HOME"),
                        new BasePreview.Cell(4, 64, 2, BasePreview.Style.ROUTE, "ROAD"),
                        new BasePreview.Cell(5, 64, 2, BasePreview.Style.BOUNDARY, "TERRITORY"),
                        new BasePreview.Cell(6, 64, 2, BasePreview.Style.EXPANSION, "EXPANSION")));
        BuildGhostView active = new BuildGhostView(
                BuildGhostView.Outcome.ACTIVE,
                Optional.of(session),
                "base:5",
                "Riverside",
                0,
                64,
                0,
                0,
                0,
                "minecraft:overworld",
                120_000L,
                List.of(),
                Optional.empty(),
                Optional.of(preview));
        DecodeResult<ProtocolView<BuildGhostView>> decoded =
                BuildProtocolViewCodec.decodeGhost(BuildProtocolViewCodec.encodeGhost(active, 11));
        assertEquals(
                active,
                ((DecodeResult.Valid<ProtocolView<BuildGhostView>>) decoded)
                        .value()
                        .value());

        List<BasePreview.Cell> cells = new ArrayList<>();
        for (int i = 0; i < BasePreview.MAX_CELLS + 1; i++) {
            cells.add(new BasePreview.Cell(i, 64, 0, BasePreview.Style.BOUNDARY, "TERRITORY"));
        }
        BasePreview oversized = new BasePreview(5, "Riverside", "minecraft:overworld", 12, 0, 1, cells);
        assertThrows(
                dev.friendai.protocol.ProtocolDataException.class,
                () -> BuildProtocolViewCodec.encodeGhost(
                        new BuildGhostView(
                                BuildGhostView.Outcome.ACTIVE,
                                Optional.of(session),
                                "base:5",
                                "Riverside",
                                0,
                                64,
                                0,
                                0,
                                0,
                                "minecraft:overworld",
                                1_000L,
                                List.of(),
                                Optional.empty(),
                                Optional.of(oversized)),
                        1));
    }

    @Test
    void refusesOversizedRowsMaterialsAndBlocks() {
        List<CatalogueEntry> rows = new ArrayList<>();
        for (int i = 0; i < BuildProtocolViewCodec.MAX_ROWS + 1; i++) {
            rows.add(new CatalogueEntry("id" + i, "Name", CatalogueEntry.Source.SAVED, 1, 1, 1, 1, List.of()));
        }
        assertThrows(
                dev.friendai.protocol.ProtocolDataException.class,
                () -> BuildProtocolViewCodec.encodeCatalogue(new BuildCatalogueView(rows), 1));

        List<BuildGhostView.Block> blocks = new ArrayList<>();
        for (int i = 0; i < BuildProtocolViewCodec.MAX_BLOCKS + 1; i++) {
            blocks.add(new BuildGhostView.Block(i, 64, 0, "minecraft:stone"));
        }
        assertThrows(
                dev.friendai.protocol.ProtocolDataException.class,
                () -> BuildProtocolViewCodec.encodeGhost(
                        new BuildGhostView(
                                BuildGhostView.Outcome.ACTIVE,
                                Optional.of(UUID.randomUUID()),
                                "id",
                                "Name",
                                0,
                                64,
                                0,
                                0,
                                0,
                                "minecraft:overworld",
                                1_000L,
                                blocks,
                                Optional.empty()),
                        1));
    }

    @Test
    void rejectsMalformedBodiesAndWrongOperation() {
        byte[] encoded = BuildProtocolViewCodec.encodeCatalogue(new BuildCatalogueView(List.of()), 1);
        byte[] truncated = java.util.Arrays.copyOf(encoded, encoded.length - 1);
        assertInstanceOf(DecodeResult.Malformed.class, BuildProtocolViewCodec.decodeCatalogue(truncated));
        assertInstanceOf(DecodeResult.Unsupported.class, BuildProtocolViewCodec.decodeGhost(encoded));
    }
}
