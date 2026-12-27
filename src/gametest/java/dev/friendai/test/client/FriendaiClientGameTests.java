package dev.friendai.test.client;

import dev.friendai.client.FriendaiClient;
import dev.friendai.client.ui.CompanionControlScreen;
import dev.friendai.client.ui.CompanionRequests;
import dev.friendai.client.ui.CompanionViewScreen;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.presentation.companion.CompanionSnapshot;
import dev.friendai.presentation.companion.CompanionViewState;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.network.chat.Component;

/** Runs the full release checks or a core launch with both optional integrations absent. */
public final class FriendaiClientGameTests implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        boolean withoutOptionalMods = Boolean.getBoolean("friendai.gametest.noOptionalMods");
        FabricLoader loader = FabricLoader.getInstance();
        if (loader.isModLoaded("yet_another_config_lib_v3") == withoutOptionalMods
                || loader.isModLoaded("modmenu") == withoutOptionalMods) {
            throw new AssertionError("Unexpected optional mod presence for the client test mode");
        }
        if (withoutOptionalMods) {
            openCoreMenu(context);
        } else {
            watchCompanion(context);
            new SettingsScreenTests().runTest(context);
            new ReleaseConnectionTests().runTest(context);
        }
    }

    private static void openCoreMenu(ClientGameTestContext context) {
        try (var world = context.worldBuilder().create()) {
            context.waitFor(client -> CompanionRequests.serverSupported(), 400);
            context.runOnClient(client -> client.setScreenAndShow(new PauseScreen(true)));
            context.waitForScreen(PauseScreen.class);
            if (!context.tryClickScreenButton("friendai.menu.button")) {
                throw new AssertionError("The companion button is missing without optional integrations");
            }
            context.waitForScreen(CompanionControlScreen.class);
            context.waitFor(client -> activeButton(client.gui.screen(), "+") != null, 200);
            click(context, "+");
            context.waitFor(
                    client ->
                            view().snapshot().filter(CompanionSnapshot::present).isPresent()
                                    && activeButton(client.gui.screen(), "+") != null,
                    200);
            String first = context.computeOnClient(
                    client -> view().snapshot().orElseThrow().companionName());
            // Creation has its own server rate limit.
            context.waitTicks(15);
            click(context, "+");
            context.waitFor(client -> view().rosterTabModel().entries().size() == 2, 200);
            List<String> names = context.computeOnClient(client -> view().rosterTabModel().entries().stream()
                    .map(entry -> entry.name())
                    .toList());
            String second = names.stream()
                    .filter(name -> !name.equals(first))
                    .findFirst()
                    .orElseThrow();
            String tasks = Component.translatable("friendai.menu.tab.tasks").getString();
            String teleport = Component.translatable("friendai.menu.teleport").getString();
            context.waitFor(client -> activeButton(client.gui.screen(), second) != null, 200);
            context.runOnClient(client -> {
                Screen screen = client.gui.screen();
                AbstractButton tab = activeButton(screen, first);
                AbstractButton rail = activeButton(screen, tasks);
                if (tab == null || rail == null || tab.getY() + tab.getHeight() >= rail.getY()) {
                    throw new AssertionError("The companion strip must sit above the page navigation");
                }
            });
            click(context, tasks);
            click(context, second);
            context.waitFor(client -> showing(second) && activeButton(client.gui.screen(), teleport) != null, 200);
            context.takeScreenshot(TestScreenshotOptions.of("companion-tabs").disableCounterPrefix());
            click(context, first);
            context.waitFor(client -> showing(first) && activeButton(client.gui.screen(), tasks) != null, 200);
            context.runOnClient(client -> {
                if (activeButton(client.gui.screen(), teleport) != null) {
                    throw new AssertionError("Returning to the first companion should restore its Tasks page");
                }
            });
        }
        System.out.println(
                "FRIENDAI_CLIENT PASS: created and switched between two companion tabs without optional mods");
    }

    private static void watchCompanion(ClientGameTestContext context) {
        try (var world = context.worldBuilder().create()) {
            context.waitFor(client -> client.player != null && CompanionRequests.serverSupported(), 400);
            context.runOnClient(client -> client.getConnection().sendCommand("friendai summon"));
            context.waitFor(client -> companion(client) != null, 200);
            CompanionEntity target = context.computeOnClient(FriendaiClientGameTests::companion);
            CameraType originalType = context.computeOnClient(client -> client.options.getCameraType());
            try {
                context.runOnClient(client -> {
                    client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
                    client.setScreenAndShow(new PauseScreen(true));
                });
                context.waitForScreen(PauseScreen.class);
                context.clickScreenButton("friendai.menu.button");
                context.waitForScreen(CompanionControlScreen.class);
                String watchLabel =
                        Component.translatable("friendai.menu.companion_view").getString();
                context.waitFor(client -> activeButton(client.gui.screen(), watchLabel) != null, 200);
                click(context, watchLabel);
                context.waitForScreen(CompanionViewScreen.class);
                context.runOnClient(client -> {
                    if (client.getCameraEntity() != target) {
                        throw new AssertionError("The camera did not switch to the selected companion");
                    }
                    if (client.options.getCameraType() != CameraType.FIRST_PERSON
                            || client.gui.screen().isPauseScreen()) {
                        throw new AssertionError("The companion view must be first person and keep the game running");
                    }
                });
                context.waitTick();
                context.takeScreenshot(
                        TestScreenshotOptions.of("companion-first-person").disableCounterPrefix());
                context.runOnClient(client -> {
                    client.gui.screen().onClose();
                    if (client.getCameraEntity() != client.player
                            || client.options.getCameraType() != CameraType.THIRD_PERSON_BACK) {
                        throw new AssertionError("Closing the companion view did not restore the player camera");
                    }
                });
            } finally {
                context.runOnClient(client -> {
                    if (client.gui.screen() instanceof CompanionViewScreen screen) screen.onClose();
                    client.options.setCameraType(originalType);
                });
            }
        }
        System.out.println(
                "FRIENDAI_CLIENT PASS: watched the companion in first person and restored the player camera");
    }

    private static CompanionEntity companion(Minecraft client) {
        if (client.level != null) {
            for (var entity : client.level.entitiesForRendering()) {
                if (entity instanceof CompanionEntity companion) return companion;
            }
        }
        return null;
    }

    private static CompanionViewState view() {
        return FriendaiClient.companionSession().viewState();
    }

    private static boolean showing(String name) {
        return view().snapshot()
                .filter(snapshot -> snapshot.companionName().equals(name))
                .isPresent();
    }

    private static AbstractButton activeButton(Screen screen, String label) {
        if (screen == null) return null;
        for (var child : screen.children()) {
            if (child instanceof AbstractButton button
                    && button.active
                    && button.visible
                    && button.getMessage().getString().replaceFirst("^★ ", "").equals(label)) return button;
        }
        return null;
    }

    private static void click(ClientGameTestContext context, String label) {
        context.runOnClient(client -> {
            Screen screen = client.gui.screen();
            AbstractButton button = activeButton(screen, label);
            if (button == null) throw new AssertionError("Missing menu button: " + label);
            boolean clicked = screen.mouseClicked(
                    new MouseButtonEvent(
                            button.getX() + button.getWidth() / 2.0,
                            button.getY() + button.getHeight() / 2.0,
                            new MouseButtonInfo(1, 0)),
                    false);
            if (!clicked) throw new AssertionError("Menu button did not accept the click: " + label);
        });
    }
}
