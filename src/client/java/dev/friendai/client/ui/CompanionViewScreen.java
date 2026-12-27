package dev.friendai.client.ui;

import dev.friendai.entity.CompanionEntity;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Watches a tracked companion while the player and the server continue normally. */
public final class CompanionViewScreen extends Screen {
    private final CompanionEntity target;
    private final CameraType previousView;

    private CompanionViewScreen(CompanionEntity target, CameraType previousView) {
        super(Component.translatable("friendai.companion_view.title"));
        this.target = target;
        this.previousView = previousView;
    }

    public static boolean open(Minecraft client, CompanionEntity target) {
        if (client.player == null
                || client.getCameraEntity() != client.player
                || !client.player.getUUID().toString().equals(target.syncedOwner())
                || !available(client, target)) {
            return false;
        }
        client.setScreenAndShow(new CompanionViewScreen(target, client.options.getCameraType()));
        client.options.setCameraType(CameraType.FIRST_PERSON);
        client.setCameraEntity(target);
        return true;
    }

    private static boolean available(Minecraft client, CompanionEntity target) {
        return client.level != null
                && client.player != null
                && client.player.isAlive()
                && target.isAlive()
                && client.level.getEntity(target.getId()) == target;
    }

    @Override
    protected void init() {
        Component label = Component.translatable("friendai.companion_view.exit");
        int buttonWidth = Math.min(width - 16, font.width(label) + 24);
        addRenderableWidget(Button.builder(label, button -> onClose())
                .bounds(width - buttonWidth - 8, height - 28, buttonWidth, 20)
                .build());
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        // The world rendered from the companion is the entire background.
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void tick() {
        if (!available(minecraft, target) || minecraft.getCameraEntity() != target) onClose();
    }

    @Override
    public void removed() {
        if (minecraft.getCameraEntity() == target) minecraft.setCameraEntity(minecraft.player);
        minecraft.options.setCameraType(previousView);
    }
}
