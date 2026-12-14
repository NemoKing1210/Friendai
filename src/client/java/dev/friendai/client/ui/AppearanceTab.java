package dev.friendai.client.ui;

import dev.friendai.client.FriendaiClient;
import dev.friendai.client.skin.SkinSources;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.session.ClientSessionId;
import dev.friendai.presentation.companion.CompanionSnapshot;
import dev.friendai.protocol.control.ControlRequest;
import java.net.URI;
import java.util.Objects;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.network.chat.Component;

/** The companion's name and skin: rename it, or pick a skin from a file, a Minecraft username or a URL. */
final class AppearanceTab extends StatefulMenuTab {
    private static final int FIELD = 20;
    private static final int GAP = 6;
    private static final int HEADING = 12;
    private static final int APPLY_WIDTH = 64;
    /** The column is 192 px tall; below that the gaps tighten instead of the last button running past the page. */
    private static final int TIGHT_BELOW = 192;

    private static final int TIGHT_GAP = 2;
    private static final int TIGHT_HEADING = 10;
    private static final String SKIN_SITE = "https://www.minecraftskins.com/";

    // Kept across tab switches and screen rebuilds.
    private boolean slim;
    private byte[] lastPng;
    private Component status = Component.empty();
    private int statusColor = Ui.DIM;
    private String nameText = "";
    private String userText = "";
    private String urlText = "";

    private EditBox name;
    private FlatButton rename;
    private FlatButton file;
    private FlatButton userApply;
    private FlatButton urlApply;
    private FlatButton wide;
    private FlatButton slimButton;
    private FlatButton reset;
    private int statusY;
    private int heading = HEADING;
    private int gap = GAP;

    @Override
    public void init(Host host, int left, int top, int width, int height) {
        boolean tight = height < TIGHT_BELOW;
        heading = tight ? TIGHT_HEADING : HEADING;
        gap = tight ? TIGHT_GAP : GAP;
        int y = top + heading;
        name = host.add(new EditBox(
                host.font(),
                left,
                y,
                width - APPLY_WIDTH - gap,
                FIELD,
                Component.translatable("friendai.menu.appearance.name_hint")));
        name.setMaxLength(32);
        name.setHint(Component.translatable("friendai.menu.appearance.name_hint"));
        name.setValue(nameText.isEmpty() ? currentName() : nameText);
        name.setResponder(s -> nameText = s);
        rename = host.add(new FlatButton(
                left + width - APPLY_WIDTH,
                y,
                APPLY_WIDTH,
                FIELD,
                Component.translatable("friendai.menu.appearance.rename"),
                Ui.GOOD,
                this::rename));

        y += FIELD + gap + heading;
        file = host.add(new FlatButton(
                left,
                y,
                width,
                FIELD,
                Component.translatable("friendai.menu.appearance.choose_file"),
                Ui.ACCENT,
                () -> run(SkinSources::fromFile)));

        y += FIELD + gap;
        EditBox user = host.add(new EditBox(
                host.font(),
                left,
                y,
                width - APPLY_WIDTH - gap,
                FIELD,
                Component.translatable("friendai.menu.appearance.username_hint")));
        user.setMaxLength(16);
        user.setHint(Component.translatable("friendai.menu.appearance.username_hint"));
        user.setValue(userText);
        user.setResponder(s -> userText = s);
        userApply = host.add(new FlatButton(
                left + width - APPLY_WIDTH,
                y,
                APPLY_WIDTH,
                FIELD,
                Component.translatable("friendai.menu.appearance.apply"),
                Ui.ACCENT,
                () -> run(callback -> SkinSources.fromUsername(user.getValue(), callback))));

        y += FIELD + gap;
        EditBox url = host.add(new EditBox(
                host.font(),
                left,
                y,
                width - APPLY_WIDTH - gap,
                FIELD,
                Component.translatable("friendai.menu.appearance.url_hint")));
        url.setMaxLength(500);
        url.setHint(Component.translatable("friendai.menu.appearance.url_hint"));
        url.setValue(urlText);
        url.setResponder(s -> urlText = s);
        urlApply = host.add(new FlatButton(
                left + width - APPLY_WIDTH,
                y,
                APPLY_WIDTH,
                FIELD,
                Component.translatable("friendai.menu.appearance.apply"),
                Ui.ACCENT,
                () -> run(callback -> SkinSources.fromUrl(url.getValue(), callback))));

        y += FIELD + gap;
        int third = (width - 2 * GAP) / 3;
        wide = host.add(new FlatButton(
                left,
                y,
                third,
                FIELD,
                Component.translatable("friendai.menu.appearance.wide"),
                Ui.ACCENT,
                () -> setSlim(false)));
        slimButton = host.add(new FlatButton(
                left + third + GAP,
                y,
                third,
                FIELD,
                Component.translatable("friendai.menu.appearance.slim"),
                Ui.ACCENT,
                () -> setSlim(true)));
        reset = host.add(new FlatButton(
                left + 2 * (third + GAP),
                y,
                width - 2 * (third + GAP),
                FIELD,
                Component.translatable("friendai.menu.appearance.reset"),
                Ui.WARN,
                this::resetSkin));
        statusY = y + FIELD + gap;
        host.add(new FlatButton(
                left,
                statusY + heading + gap,
                width,
                FIELD,
                Component.translatable("friendai.menu.appearance.find_skins"),
                Ui.PURPLE,
                AppearanceTab::openSkinSite));
        tick();
    }

    /** Opens the skin site through Minecraft's own link confirmation. */
    private static void openSkinSite() {
        Minecraft minecraft = Minecraft.getInstance();
        ConfirmLinkScreen.confirmLinkNow(minecraft.gui.screen(), URI.create(SKIN_SITE));
    }

    /**
     * Renames the companion the strip selected, naming it explicitly so a click on one tab's editor can never land on
     * a sibling's roster row. Without the roster the legacy operation renames the only companion there is.
     */
    private void rename() {
        String value = name.getValue();
        CompanionId target = selectedCompanion();
        CompanionRequests.send(
                target == null ? new ControlRequest.Rename(value) : new ControlRequest.RenameNamed(target, value));
        if (target != null) host().rosterChanged();
    }

    private String currentName() {
        return state.snapshot()
                .filter(CompanionSnapshot::present)
                .map(CompanionSnapshot::companionName)
                .orElse("");
    }

    private CompanionId selectedCompanion() {
        return CompanionRequests.rosterSupported() ? state.rosterTabModel().selectedId() : null;
    }

    private void run(Consumer<Consumer<SkinSources.Outcome>> source) {
        ClientSessionId session = FriendaiClient.runtime().sessionId();
        CompanionId target = selectedCompanion();
        say(Component.translatable("friendai.menu.appearance.working"), Ui.DIM);
        source.accept(outcome -> onOutcome(outcome, session, target));
    }

    private void onOutcome(SkinSources.Outcome outcome, ClientSessionId session, CompanionId target) {
        if (Minecraft.getInstance().gui.screen() != host()
                || !Objects.equals(target, selectedCompanion())
                || state.companionSelectionPending()) {
            say(Component.translatable("friendai.menu.appearance.connection_changed"), Ui.BAD);
            return;
        }
        if (outcome.picked() == null) {
            say(outcome.error(), Ui.BAD);
            return;
        }
        if (outcome.picked().slim() != null) {
            slim = outcome.picked().slim();
        }
        lastPng = outcome.picked().png();
        if (!CompanionRequests.uploadSkin(session, lastPng, slim)) {
            say(Component.translatable("friendai.menu.appearance.connection_changed"), Ui.BAD);
            return;
        }
        say(Component.translatable("friendai.menu.appearance.applied"), Ui.GOOD);
    }

    private void setSlim(boolean value) {
        slim = value;
        if (lastPng != null) {
            CompanionRequests.uploadSkin(FriendaiClient.runtime().sessionId(), lastPng, slim);
        }
    }

    private void resetSkin() {
        lastPng = null;
        slim = false;
        CompanionRequests.uploadSkin(new byte[0], false);
        say(Component.translatable("friendai.menu.appearance.reset_done"), Ui.GOOD);
    }

    private void say(Component message, int color) {
        status = message;
        statusColor = color;
    }

    @Override
    public void tick() {
        boolean present = state.snapshot().map(CompanionSnapshot::present).orElse(false);
        boolean connected = CompanionRequests.serverSupported() && !state.isStale() && present;
        boolean skins = connected && CompanionRequests.skinsSupported();
        rename.active = connected;
        for (FlatButton button : new FlatButton[] {file, userApply, urlApply, wide, slimButton, reset}) {
            button.active = skins;
        }
        wide.setStatus(slim ? Ui.DIM : Ui.GOOD);
        slimButton.setStatus(slim ? Ui.GOOD : Ui.DIM);
    }

    @Override
    public void render(
            GuiGraphicsExtractor g, Font font, int left, int top, int width, int height, int mouseX, int mouseY) {
        Ui.heading(g, font, Component.translatable("friendai.menu.appearance.name"), left, top, width);
        Ui.heading(
                g,
                font,
                Component.translatable("friendai.menu.appearance.skin"),
                left,
                top + heading + FIELD + gap,
                width);
        Ui.text(g, font, Ui.clip(font, status.getString(), width), left, statusY, statusColor);
    }
}
