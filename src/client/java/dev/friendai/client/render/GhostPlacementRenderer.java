package dev.friendai.client.render;

import dev.friendai.FriendaiMod;
import dev.friendai.client.build.BuildGhostState;
import dev.friendai.features.construction.base.BasePreview;
import dev.friendai.protocol.build.BuildGhostView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Draws the server-synced ghost selection block by block as translucent map-coloured boxes, hiding cells the client
 * world already holds with the wanted state. Work is bounded per frame to nearby cells; an unparsable state falls
 * back to a neutral outline.
 */
public final class GhostPlacementRenderer {
    private static final int MAX_RENDER_CELLS = 512;
    private static final double MAX_RENDER_DISTANCE = 64.0;
    private static final int FALLBACK_RGB = 0x7FE0FF;

    private static BuildGhostView cachedView;
    private static List<Cell> cachedCells = List.of();
    /** Cells within draw distance, rebuilt only when the view or the player's block changes. */
    private static List<Cell> nearCells = List.of();

    private static BasePreview cachedBase;
    private static List<BaseCell> nearBaseCells = List.of();

    private record BaseCell(BlockPos pos, BasePreview.Style style, String kind) {}

    private static BlockPos cachedEye;
    private static long lastFailureLogNanos;

    private record Cell(BlockPos pos, BlockState state) {}

    private GhostPlacementRenderer() {}

    public static void register() {
        LevelRenderEvents.BEFORE_GIZMOS.register(context -> draw());
    }

    private static void draw() {
        var active = BuildGhostState.active();
        if (active.isEmpty()) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) return;
        try {
            draw(minecraft, active.get());
        } catch (RuntimeException failure) {
            long now = System.nanoTime();
            if (now - lastFailureLogNanos >= 10_000_000_000L) {
                lastFailureLogNanos = now;
                FriendaiMod.LOGGER.warn("Build ghost drawing failed; the preview stays on", failure);
            }
        }
    }

    private static void draw(Minecraft minecraft, BuildGhostView view) {
        if (cachedView != view) {
            cachedView = view;
            cachedCells = parse(view);
            cachedEye = null;
            nearCells = List.of();
            cachedBase = null;
            nearBaseCells = List.of();
        }
        Vec3 eye = minecraft.player.getEyePosition();
        BlockPos eyeCell = minecraft.player.blockPosition();
        if (!eyeCell.equals(cachedEye)) {
            // One pass over the cached cells per movement step, not per frame: a distant preview no longer scans
            // every cached cell on every rendered frame.
            cachedEye = eyeCell;
            double maxDistanceSquared = MAX_RENDER_DISTANCE * MAX_RENDER_DISTANCE;
            List<Cell> near = new ArrayList<>();
            for (Cell cell : cachedCells) {
                if (eye.distanceToSqr(
                                cell.pos().getX() + 0.5,
                                cell.pos().getY() + 0.5,
                                cell.pos().getZ() + 0.5)
                        <= maxDistanceSquared) {
                    near.add(cell);
                }
            }
            nearCells = List.copyOf(near);
            nearBaseCells = nearBase(view, eye);
        }
        int drawn = 0;
        for (Cell cell : nearCells) {
            if (drawn >= MAX_RENDER_CELLS) break;
            if (cell.state() != null
                    && minecraft.level.getBlockState(cell.pos()).equals(cell.state())) continue;
            int rgb = cell.state() == null
                    ? FALLBACK_RGB
                    : cell.state().getMapColor(minecraft.level, cell.pos()).col & 0xFFFFFF;
            Gizmos.cuboid(cell.pos(), GizmoStyle.strokeAndFill(0xFF000000 | rgb, 1.5F, 0x55000000 | rgb))
                    .setAlwaysOnTop();
            drawn++;
        }
        BasePreview base = view.basePreview().orElse(null);
        if (base != null) {
            if (cachedBase != base) {
                cachedBase = base;
                nearBaseCells = nearBase(view, eye);
            }
            for (BaseCell cell : nearBaseCells) {
                if (drawn >= MAX_RENDER_CELLS) break;
                int rgb = baseColor(cell.style(), cell.kind());
                Gizmos.cuboid(cell.pos(), GizmoStyle.strokeAndFill(0xFF000000 | rgb, 1.0F, 0x33000000 | rgb))
                        .setAlwaysOnTop();
                drawn++;
            }
        }
    }

    private static List<BaseCell> nearBase(BuildGhostView view, Vec3 eye) {
        BasePreview base = view.basePreview().orElse(null);
        if (base == null || base.cells().isEmpty()) return List.of();
        double maxDistanceSquared = MAX_RENDER_DISTANCE * MAX_RENDER_DISTANCE;
        List<BaseCell> near = new ArrayList<>();
        for (BasePreview.Cell cell : base.cells()) {
            BlockPos pos = new BlockPos(cell.x(), cell.y(), cell.z());
            if (eye.distanceToSqr(cell.x() + 0.5, cell.y() + 0.5, cell.z() + 0.5) <= maxDistanceSquared) {
                near.add(new BaseCell(pos, cell.style(), cell.kind()));
            }
        }
        return List.copyOf(near);
    }

    private static int baseColor(BasePreview.Style style, String kind) {
        if (style == null) return FALLBACK_RGB;
        return switch (style) {
            case ENTRANCE -> 0xFFEE55;
            case ROUTE -> 0x55DDFF;
            case BOUNDARY -> 0x5577FF;
            case EXPANSION -> 0xAA77FF;
            case SITE ->
                switch (kind == null ? "" : kind) {
                    case "HOME" -> 0x66CCFF;
                    case "FARM" -> 0x66DD66;
                    case "MINE" -> 0xDDBB66;
                    case "STORAGE" -> 0xFFCC66;
                    default -> FALLBACK_RGB;
                };
        };
    }

    private static List<Cell> parse(BuildGhostView view) {
        if (view.blocks().isEmpty()) return List.of();
        Map<String, BlockState> states = new HashMap<>();
        List<Cell> cells = new ArrayList<>(view.blocks().size());
        for (BuildGhostView.Block block : view.blocks()) {
            BlockState state;
            if (states.containsKey(block.state())) {
                state = states.get(block.state());
            } else {
                try {
                    state = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, block.state(), false)
                            .blockState();
                } catch (Exception unparsable) {
                    state = null;
                }
                states.put(block.state(), state);
            }
            if (state != null && state.isAir()) continue;
            cells.add(new Cell(new BlockPos(block.x(), block.y(), block.z()), state));
        }
        return List.copyOf(cells);
    }
}
