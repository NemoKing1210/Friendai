package dev.friendai.protocol.build;

import dev.friendai.features.construction.base.BasePreview;
import dev.friendai.features.construction.catalogue.CatalogueEntry;
import dev.friendai.features.construction.catalogue.GhostPreview;
import dev.friendai.features.memory.MenuStatus;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolBodyReader;
import dev.friendai.protocol.ProtocolBodyWriter;
import dev.friendai.protocol.ProtocolDataException;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.ProtocolVersion;
import dev.friendai.protocol.ProtocolView;
import dev.friendai.protocol.ProtocolViewBodies;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Bounded binary wire codecs for the build catalogue and ghost placement views. */
public final class BuildProtocolViewCodec {
    public static final int CATALOGUE_OPERATION = 128;
    public static final int GHOST_OPERATION = 129;
    public static final int MAX_FRAME_BYTES = 1 << 20;
    public static final int MAX_ROWS = 64;
    public static final int MAX_MATERIALS = 64;
    public static final int MAX_BLOCKS = 8192;
    public static final int MAX_BASE_CELLS = BasePreview.MAX_CELLS;
    private static final int MAX_ID_BYTES = 256;
    private static final int MAX_NAME_BYTES = 256;
    private static final int MAX_MATERIAL_BYTES = 128;
    private static final int MAX_STATE_BYTES = 256;
    private static final int MAX_DIMENSION_BYTES = 128;

    private BuildProtocolViewCodec() {}

    public static byte[] encodeCatalogue(BuildCatalogueView view, long requestId) {
        byte[] body = encodeCatalogueBody(view, MAX_FRAME_BYTES - ProtocolVersion.HEADER_BYTES);
        return ProtocolViewBodies.encode(ProtocolFamily.BUILD, CATALOGUE_OPERATION, requestId, body);
    }

    public static DecodeResult<ProtocolView<BuildCatalogueView>> decodeCatalogue(byte[] encoded) {
        return ProtocolViewBodies.decode(
                encoded, ProtocolFamily.BUILD, CATALOGUE_OPERATION, BuildProtocolViewCodec::decodeCatalogueBody);
    }

    public static byte[] encodeGhost(BuildGhostView view, long requestId) {
        byte[] body = encodeGhostBody(view, MAX_FRAME_BYTES - ProtocolVersion.HEADER_BYTES);
        return ProtocolViewBodies.encode(ProtocolFamily.BUILD, GHOST_OPERATION, requestId, body);
    }

    public static DecodeResult<ProtocolView<BuildGhostView>> decodeGhost(byte[] encoded) {
        return ProtocolViewBodies.decode(
                encoded, ProtocolFamily.BUILD, GHOST_OPERATION, BuildProtocolViewCodec::decodeGhostBody);
    }

    private static byte[] encodeCatalogueBody(BuildCatalogueView view, int maxBytes) {
        if (view == null || view.rows().size() > MAX_ROWS)
            throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        ProtocolBodyWriter out = new ProtocolBodyWriter(maxBytes);
        ProtocolViewBodies.writeStatus(out, view.status());
        out.writeUnsignedShort(view.rows().size());
        for (CatalogueEntry row : view.rows()) {
            if (row == null || row.materials().size() > MAX_MATERIALS)
                throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
            out.writeString(row.id(), MAX_ID_BYTES);
            out.writeString(row.name(), MAX_NAME_BYTES);
            out.writeUnsignedByte(sourceId(row.source()));
            out.writeInt(row.width());
            out.writeInt(row.height());
            out.writeInt(row.depth());
            out.writeInt(row.blockCount());
            out.writeUnsignedByte(row.materials().size());
            for (String material : row.materials()) out.writeString(material, MAX_MATERIAL_BYTES);
        }
        return out.toByteArray();
    }

    private static BuildCatalogueView decodeCatalogueBody(ProtocolBodyReader in) {
        Optional<MenuStatus> status = ProtocolViewBodies.readStatus(in);
        int count = ProtocolViewBodies.readCount(in, MAX_ROWS);
        List<CatalogueEntry> rows = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String id = in.readString(MAX_ID_BYTES);
            String name = in.readString(MAX_NAME_BYTES);
            CatalogueEntry.Source source = sourceFor(in.readUnsignedByte());
            int width = in.readInt();
            int height = in.readInt();
            int depth = in.readInt();
            int blocks = in.readInt();
            int materialCount = in.readUnsignedByte();
            if (materialCount > MAX_MATERIALS) throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
            List<String> materials = new ArrayList<>(materialCount);
            for (int m = 0; m < materialCount; m++) materials.add(in.readString(MAX_MATERIAL_BYTES));
            rows.add(new CatalogueEntry(id, name, source, width, height, depth, blocks, materials));
        }
        return new BuildCatalogueView(rows, status);
    }

    private static byte[] encodeGhostBody(BuildGhostView view, int maxBytes) {
        if (view == null || view.blocks().size() > MAX_BLOCKS)
            throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        ProtocolBodyWriter out = new ProtocolBodyWriter(maxBytes);
        out.writeUnsignedByte(outcomeId(view.outcome()));
        writeOptional(out, view.sessionId(), (writer, value) -> writer.writeUuid(value));
        out.writeString(view.entryId(), MAX_ID_BYTES);
        out.writeString(view.name(), MAX_NAME_BYTES);
        out.writeInt(view.originX());
        out.writeInt(view.originY());
        out.writeInt(view.originZ());
        out.writeUnsignedByte(view.turns());
        out.writeInt(view.lift());
        out.writeString(view.dimension(), MAX_DIMENSION_BYTES);
        out.writeLong(view.expiresInMillis());
        writeOptional(out, view.refusal(), (writer, reason) -> writer.writeUnsignedByte(reasonId(reason)));
        out.writeUnsignedShort(view.blocks().size());
        for (BuildGhostView.Block block : view.blocks()) {
            if (block == null) throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
            out.writeInt(block.x());
            out.writeInt(block.y());
            out.writeInt(block.z());
            out.writeString(block.state(), MAX_STATE_BYTES);
        }
        writeOptional(out, view.basePreview(), BuildProtocolViewCodec::writeBasePreview);
        return out.toByteArray();
    }

    private static BuildGhostView decodeGhostBody(ProtocolBodyReader in) {
        BuildGhostView.Outcome outcome = outcomeFor(in.readUnsignedByte());
        Optional<UUID> sessionId = readOptional(in, ProtocolBodyReader::readUuid);
        String entryId = in.readString(MAX_ID_BYTES);
        String name = in.readString(MAX_NAME_BYTES);
        int originX = in.readInt();
        int originY = in.readInt();
        int originZ = in.readInt();
        int turns = in.readUnsignedByte();
        if (turns > 3) throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        int lift = in.readInt();
        String dimension = in.readString(MAX_DIMENSION_BYTES);
        long expires = in.readLong();
        if (expires < 0) throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        Optional<GhostPreview.ConfirmResult.Reason> refusal =
                readOptional(in, reader -> reasonFor(reader.readUnsignedByte()));
        int count = ProtocolViewBodies.readCount(in, MAX_BLOCKS);
        List<BuildGhostView.Block> blocks = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            blocks.add(
                    new BuildGhostView.Block(in.readInt(), in.readInt(), in.readInt(), in.readString(MAX_STATE_BYTES)));
        }
        Optional<BasePreview> basePreview = readOptional(in, BuildProtocolViewCodec::readBasePreview);
        return new BuildGhostView(
                outcome,
                sessionId,
                entryId,
                name,
                originX,
                originY,
                originZ,
                turns,
                lift,
                dimension,
                expires,
                blocks,
                refusal,
                basePreview);
    }

    private static void writeBasePreview(ProtocolBodyWriter out, BasePreview preview) {
        if (preview == null || preview.cells().size() > MAX_BASE_CELLS)
            throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        out.writeLong(preview.baseId());
        out.writeString(preview.baseName(), MAX_NAME_BYTES);
        out.writeString(preview.dimension(), MAX_DIMENSION_BYTES);
        out.writeLong(preview.revision());
        out.writeUnsignedByte(preview.variant());
        out.writeUnsignedByte(preview.variantCount());
        out.writeUnsignedShort(preview.cells().size());
        for (BasePreview.Cell cell : preview.cells()) {
            if (cell == null) throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
            out.writeInt(cell.x());
            out.writeInt(cell.y());
            out.writeInt(cell.z());
            out.writeUnsignedByte(cell.style().ordinal());
            out.writeString(cell.kind(), MAX_NAME_BYTES);
        }
    }

    private static BasePreview readBasePreview(ProtocolBodyReader in) {
        long baseId = in.readLong();
        String baseName = in.readString(MAX_NAME_BYTES);
        String dimension = in.readString(MAX_DIMENSION_BYTES);
        long revision = in.readLong();
        int variant = in.readUnsignedByte();
        int variantCount = in.readUnsignedByte();
        if (variantCount < 1) throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        int count = ProtocolViewBodies.readCount(in, MAX_BASE_CELLS);
        List<BasePreview.Cell> cells = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int x = in.readInt();
            int y = in.readInt();
            int z = in.readInt();
            int style = in.readUnsignedByte();
            if (style >= BasePreview.Style.values().length)
                throw new ProtocolDataException(DecodeResult.Reason.INVALID_ENUM);
            cells.add(new BasePreview.Cell(x, y, z, BasePreview.Style.values()[style], in.readString(MAX_NAME_BYTES)));
        }
        return new BasePreview(baseId, baseName, dimension, revision, variant, variantCount, cells);
    }

    private interface Writer<T> {
        void write(ProtocolBodyWriter out, T value);
    }

    private interface Reader<T> {
        T read(ProtocolBodyReader in);
    }

    private static <T> void writeOptional(ProtocolBodyWriter out, Optional<T> value, Writer<T> writer) {
        out.writeBoolean(value.isPresent());
        if (value.isPresent()) writer.write(out, value.get());
    }

    private static <T> Optional<T> readOptional(ProtocolBodyReader in, Reader<T> reader) {
        return in.readBoolean() ? Optional.of(reader.read(in)) : Optional.empty();
    }

    private static int sourceId(CatalogueEntry.Source source) {
        return switch (source) {
            case GENERATOR -> 1;
            case SAVED -> 2;
            case TEMPLATE -> 3;
        };
    }

    private static CatalogueEntry.Source sourceFor(int id) {
        return switch (id) {
            case 1 -> CatalogueEntry.Source.GENERATOR;
            case 2 -> CatalogueEntry.Source.SAVED;
            case 3 -> CatalogueEntry.Source.TEMPLATE;
            default -> throw new ProtocolDataException(DecodeResult.Reason.INVALID_ENUM);
        };
    }

    private static int outcomeId(BuildGhostView.Outcome outcome) {
        return switch (outcome) {
            case ACTIVE -> 1;
            case CONFIRMED -> 2;
            case CANCELLED -> 3;
            case REFUSED -> 4;
        };
    }

    private static BuildGhostView.Outcome outcomeFor(int id) {
        return switch (id) {
            case 1 -> BuildGhostView.Outcome.ACTIVE;
            case 2 -> BuildGhostView.Outcome.CONFIRMED;
            case 3 -> BuildGhostView.Outcome.CANCELLED;
            case 4 -> BuildGhostView.Outcome.REFUSED;
            default -> throw new ProtocolDataException(DecodeResult.Reason.INVALID_ENUM);
        };
    }

    private static int reasonId(GhostPreview.ConfirmResult.Reason reason) {
        return switch (reason) {
            case STALE -> 1;
            case EXPIRED -> 2;
            case FOREIGN_OWNER -> 3;
            case WRONG_DIMENSION -> 4;
            case OUT_OF_RANGE -> 5;
            case OUT_OF_BOUNDS -> 6;
            case NO_COMPANION -> 7;
            case NOT_FOUND -> 8;
            case INVALID -> 9;
        };
    }

    private static GhostPreview.ConfirmResult.Reason reasonFor(int id) {
        return switch (id) {
            case 1 -> GhostPreview.ConfirmResult.Reason.STALE;
            case 2 -> GhostPreview.ConfirmResult.Reason.EXPIRED;
            case 3 -> GhostPreview.ConfirmResult.Reason.FOREIGN_OWNER;
            case 4 -> GhostPreview.ConfirmResult.Reason.WRONG_DIMENSION;
            case 5 -> GhostPreview.ConfirmResult.Reason.OUT_OF_RANGE;
            case 6 -> GhostPreview.ConfirmResult.Reason.OUT_OF_BOUNDS;
            case 7 -> GhostPreview.ConfirmResult.Reason.NO_COMPANION;
            case 8 -> GhostPreview.ConfirmResult.Reason.NOT_FOUND;
            case 9 -> GhostPreview.ConfirmResult.Reason.INVALID;
            default -> throw new ProtocolDataException(DecodeResult.Reason.INVALID_ENUM);
        };
    }
}
