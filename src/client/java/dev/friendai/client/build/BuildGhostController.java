package dev.friendai.client.build;

import com.mojang.blaze3d.platform.InputConstants;
import dev.friendai.client.ui.ClientKeys;
import dev.friendai.client.ui.CompanionRequests;
import dev.friendai.protocol.build.BuildRequest;
import java.util.UUID;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

/**
 * In-world ghost placement controls. The bindings only act while the server has an active ghost and no screen is
 * open, and every edit is a typed request the server revalidates before it changes or confirms the selection.
 */
public final class BuildGhostController {
    private static KeyMapping rotate;
    private static KeyMapping north;
    private static KeyMapping south;
    private static KeyMapping west;
    private static KeyMapping east;
    private static KeyMapping raise;
    private static KeyMapping lower;
    private static KeyMapping confirm;
    private static KeyMapping cancel;
    private static KeyMapping[] all = new KeyMapping[0];

    private BuildGhostController() {}

    public static void register() {
        rotate = key("key.friendai.build_rotate", InputConstants.KEY_R);
        north = key("key.friendai.build_north", InputConstants.KEY_UP);
        south = key("key.friendai.build_south", InputConstants.KEY_DOWN);
        west = key("key.friendai.build_west", InputConstants.KEY_LEFT);
        east = key("key.friendai.build_east", InputConstants.KEY_RIGHT);
        raise = key("key.friendai.build_raise", InputConstants.KEY_PAGEUP);
        lower = key("key.friendai.build_lower", InputConstants.KEY_PAGEDOWN);
        confirm = key("key.friendai.build_confirm", InputConstants.KEY_Y);
        cancel = key("key.friendai.build_cancel", InputConstants.KEY_N);
        all = new KeyMapping[] {rotate, north, south, west, east, raise, lower, confirm, cancel};
        ClientTickEvents.END_CLIENT_TICK.register(BuildGhostController::tick);
    }

    private static KeyMapping key(String name, int defaultKey) {
        return KeyMappingHelper.registerKeyMapping(
                new KeyMapping(name, InputConstants.Type.KEYBOARD, defaultKey, ClientKeys.category()));
    }

    private static void tick(Minecraft minecraft) {
        var ghost = BuildGhostState.active();
        if (ghost.isEmpty() || minecraft.player == null || minecraft.gui.screen() != null) {
            drain();
            return;
        }
        UUID sessionId = ghost.get().sessionId().orElse(null);
        if (sessionId == null) {
            drain();
            return;
        }
        var basePreview = ghost.get().basePreview();
        if (basePreview.isPresent()) {
            var preview = basePreview.get();
            while (rotate.consumeClick()) {
                int next = preview.variantCount() <= 1 ? 0 : (preview.variant() + 1) % preview.variantCount();
                CompanionRequests.send(new BuildRequest.BasePreviewVariant(sessionId, next));
            }
            drainMovement();
            while (confirm.consumeClick()) CompanionRequests.send(new BuildRequest.BasePreviewConfirm(sessionId));
            while (cancel.consumeClick()) CompanionRequests.send(new BuildRequest.BasePreviewCancel(sessionId));
            return;
        }
        while (rotate.consumeClick()) sendUpdate(sessionId, 0, 0, 0, 1);
        while (north.consumeClick()) sendUpdate(sessionId, 0, -1, 0, 0);
        while (south.consumeClick()) sendUpdate(sessionId, 0, 1, 0, 0);
        while (west.consumeClick()) sendUpdate(sessionId, -1, 0, 0, 0);
        while (east.consumeClick()) sendUpdate(sessionId, 1, 0, 0, 0);
        while (raise.consumeClick()) sendUpdate(sessionId, 0, 0, 1, 0);
        while (lower.consumeClick()) sendUpdate(sessionId, 0, 0, -1, 0);
        while (confirm.consumeClick()) CompanionRequests.send(new BuildRequest.GhostConfirm(sessionId));
        while (cancel.consumeClick()) CompanionRequests.send(new BuildRequest.GhostCancel(sessionId));
    }

    private static void sendUpdate(UUID sessionId, int dx, int dz, int dy, int turnDelta) {
        CompanionRequests.send(new BuildRequest.GhostUpdate(sessionId, dx, dz, dy, turnDelta));
    }

    private static void drainMovement() {
        for (KeyMapping mapping : new KeyMapping[] {north, south, west, east, raise, lower}) {
            if (mapping != null) while (mapping.consumeClick()) {}
        }
    }

    private static void drain() {
        for (KeyMapping mapping : all) {
            if (mapping != null) while (mapping.consumeClick()) {}
        }
    }
}
