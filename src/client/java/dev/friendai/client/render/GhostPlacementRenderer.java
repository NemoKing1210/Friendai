package dev.friendai.client.render;

import dev.friendai.FriendaiMod;
import dev.friendai.client.build.BuildGhostState;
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
        }
        Vec3 eye = minecraft.player.getEyePosition();
        double maxDistanceSquared = MAX_RENDER_DISTANCE * MAX_RENDER_DISTANCE;
        int drawn = 0;
        for (Cell cell : cachedCells) {
            if (drawn >= MAX_RENDER_CELLS) break;
            if (eye.distanceToSqr(
                            cell.pos().getX() + 0.5,
                            cell.pos().getY() + 0.5,
                            cell.pos().getZ() + 0.5)
                    > maxDistanceSquared) continue;
            if (cell.state() != null
                    && minecraft.level.getBlockState(cell.pos()).equals(cell.state())) continue;
            int rgb = cell.state() == null
                    ? FALLBACK_RGB
                    : cell.state().getMapColor(minecraft.level, cell.pos()).col & 0xFFFFFF;
            Gizmos.cuboid(cell.pos(), GizmoStyle.strokeAndFill(0xFF000000 | rgb, 1.5F, 0x55000000 | rgb))
                    .setAlwaysOnTop();
            drawn++;
        }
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
