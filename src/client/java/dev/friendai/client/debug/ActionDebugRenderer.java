package dev.friendai.client.debug;

import dev.friendai.FriendaiMod;
import dev.friendai.protocol.debug.ActionDebugView;
import java.util.List;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/** Draws each companion's current activity, waits and thoughts as a short stack of lines above its head. */
public final class ActionDebugRenderer {
    private static final double MAX_RENDER_DISTANCE = 64;
    /** Above the hitbox, clear of the thought dots and the mood mark the entity renderer draws. */
    private static final double BASE_OFFSET = 1.1;

    private static final double LINE_SPACING = 0.28;
    private static final long FAILURE_LOG_INTERVAL_NANOS = 10_000_000_000L;

    /** Rate limit for the warning only: one bad frame must not disable the overlay for the whole session. */
    private static long lastFailureLogNanos;

    private ActionDebugRenderer() {}

    public static void register() {
        LevelRenderEvents.BEFORE_GIZMOS.register(context -> drawWorld());
    }

    private static void drawWorld() {
        var view = ActionDebugState.view();
        if (view.isEmpty()) {
            return;
        }
        try {
            draw(view.get());
        } catch (RuntimeException e) {
            reportDrawingFailure(e);
        }
    }

    private static void draw(ActionDebugView view) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            return;
        }
        for (ActionDebugView.CompanionActivity activity : view.companions()) {
            Entity companion = mc.level.getEntity(activity.companionId());
            if (companion == null) {
                continue;
            }
            if (mc.player.distanceToSqr(companion) > MAX_RENDER_DISTANCE * MAX_RENDER_DISTANCE) {
                continue;
            }
            List<ActionDebugFormatter.Line> lines =
                    ActionDebugFormatter.format(activity, ActionDebugRenderer::translate);
            if (lines.isEmpty()) {
                continue;
            }
            double baseY = companion.getBoundingBox().maxY + BASE_OFFSET;
            for (int i = 0; i < lines.size(); i++) {
                ActionDebugFormatter.Line line = lines.get(i);
                double y = baseY + (lines.size() - 1 - i) * LINE_SPACING;
                Gizmos.billboardText(
                                line.text(),
                                new Vec3(companion.getX(), y, companion.getZ()),
                                TextGizmo.Style.forColorAndCentered(line.color()))
                        .setAlwaysOnTop();
            }
        }
    }

    private static String translate(String key, Object... args) {
        return Component.translatable(key, args).getString();
    }

    private static void reportDrawingFailure(RuntimeException e) {
        long now = System.nanoTime();
        if (now - lastFailureLogNanos < FAILURE_LOG_INTERVAL_NANOS) {
            return;
        }
        lastFailureLogNanos = now;
        FriendaiMod.LOGGER.warn("Action debug drawing failed; the overlay stays on", e);
    }
}
