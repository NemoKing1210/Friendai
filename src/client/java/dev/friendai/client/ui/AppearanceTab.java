package dev.friendai.client.ui;

import dev.friendai.client.FriendaiClient;
import dev.friendai.client.skin.SkinCache;
import dev.friendai.client.skin.SkinSources;
import dev.friendai.entity.CompanionEntity;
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

    /** How long an optimistic shape upload waits for the synced authoritative model before it is treated as lost. */
    private static final long SHAPE_CONFIRM_NANOS = 2_000_000_000L;

    /** One model-shape edit in flight; its displayed state comes from the synced entity, never from this flag. */
    private static final class ShapeEdit {
        final ClientSessionId session;
        final CompanionId target;
        final String hash;
        final boolean desired;
        boolean sent;
        long deadlineNanos;

        ShapeEdit(ClientSessionId session, CompanionId target, String hash, boolean desired) {
            this.session = session;
            this.target = target;
            this.hash = hash;
            this.desired = desired;
            this.deadlineNanos = System.nanoTime() + SHAPE_CONFIRM_NANOS;
        }
    }

    // Kept across tab switches and screen rebuilds.
    private boolean slim;
    private byte[] lastPng;
    private CompanionId lastPngTarget;
    /** A slim/wide choice made before any image was picked, kept until the picked image carries it. */
    private boolean slimChoicePending;

    private ShapeEdit pendingShape;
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
        lastPngTarget = target;
        pendingShape = null;
        if (!CompanionRequests.uploadSkin(session, lastPng, slim)) {
            say(Component.translatable("friendai.menu.appearance.connection_changed"), Ui.BAD);
            return;
        }
        say(Component.translatable("friendai.menu.appearance.applied"), Ui.GOOD);
    }

    private void setSlim(boolean value) {
        CompanionId target = selectedCompanion();
        ClientSessionId session = FriendaiClient.runtime().sessionId();
        CompanionEntity body = selectedBody(target);
        byte[] picked = lastPng != null && Objects.equals(lastPngTarget, target) ? lastPng : null;
        if (picked != null) {
            sendShape(session, target, picked, value, null, body);
            return;
        }
        String hash = body == null || body.getSkinHash() == null ? "" : body.getSkinHash();
        if (hash.isEmpty()) {
            // No custom image yet: this chooses the model shape used by the next picked image, and it must survive
            // the per-tick sync until that image exists.
            pendingShape = null;
            slim = value;
            slimChoicePending = true;
            return;
        }
        if (body.isSlimSkin() == value) {
            pendingShape = null;
            slim = value;
            return;
        }
        byte[] canonical = SkinCache.canonicalPng(hash);
        if (canonical != null) {
            if (sendShape(session, target, canonical, value, hash, body)) return;
            return;
        }
        if (session == null) {
            say(Component.translatable("friendai.menu.appearance.connection_changed"), Ui.BAD);
            return;
        }
        // The canonical PNG is not in the bounded working set yet: request it and upload as soon as it arrives.
        pendingShape = new ShapeEdit(session, target, hash, value);
        say(Component.translatable("friendai.menu.appearance.working"), Ui.DIM);
        SkinCache.textureFor(hash);
    }

    /**
     * Uploads a model-shape change with the exact canonical image bytes and revalidates the session, selected body
     * and expected skin hash immediately before sending. The entity's synced slim flag confirms the result; a stale
     * or rejected request is never folded into the displayed shape.
     */
    private boolean sendShape(
            ClientSessionId session,
            CompanionId target,
            byte[] png,
            boolean value,
            String expectedHash,
            CompanionEntity expectedBody) {
        if (session == null
                || !Objects.equals(session, FriendaiClient.runtime().sessionId())
                || !Objects.equals(target, selectedCompanion())
                || state.companionSelectionPending()) {
            pendingShape = null;
            say(Component.translatable("friendai.menu.appearance.connection_changed"), Ui.BAD);
            return false;
        }
        CompanionEntity body = selectedBody(target);
        if (expectedHash != null
                && (body == null
                        || body != expectedBody
                        || !expectedHash.equals(body.getSkinHash())
                        || body.isSlimSkin() == value)) {
            pendingShape = null;
            say(Component.translatable("friendai.menu.appearance.connection_changed"), Ui.BAD);
            return false;
        }
        if (!CompanionRequests.uploadSkin(session, png, value)) {
            pendingShape = null;
            say(Component.translatable("friendai.menu.appearance.connection_changed"), Ui.BAD);
            return false;
        }
        pendingShape = new ShapeEdit(session, target, expectedHash, value);
        pendingShape.sent = true;
        say(Component.translatable("friendai.menu.appearance.applied"), Ui.GOOD);
        return true;
    }

    private void resetSkin() {
        lastPng = null;
        lastPngTarget = null;
        pendingShape = null;
        slim = false;
        if (!CompanionRequests.uploadSkin(new byte[0], false)) {
            // A refused request changes nothing, so saying "reset done" would promise a look that never left the
            // client.
            say(Component.translatable("friendai.menu.appearance.connection_changed"), Ui.BAD);
            return;
        }
        say(Component.translatable("friendai.menu.appearance.reset_done"), Ui.GOOD);
    }

    /** The client-side synced body for the selected companion, when it is loaded and owned by this player. */
    private CompanionEntity selectedBody(CompanionId target) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) return null;
        String owner = minecraft.player.getUUID().toString();
        CompanionEntity only = null;
        for (var entity : minecraft.level.entitiesForRendering()) {
            if (!(entity instanceof CompanionEntity companion) || !owner.equals(companion.syncedOwner())) continue;
            if (target != null) {
                // The client entity's own companionId is server-only; the synced identity is what the client knows.
                if (target.equals(companion.syncedCompanionId())) return companion;
            } else {
                if (only != null) return null;
                only = companion;
            }
        }
        return target == null ? only : null;
    }

    private void syncShape(CompanionId target, CompanionEntity body) {
        long now = System.nanoTime();
        if (pendingShape != null) {
            ShapeEdit edit = pendingShape;
            if (!Objects.equals(edit.session, FriendaiClient.runtime().sessionId())
                    || !Objects.equals(edit.target, target)
                    || state.companionSelectionPending()) {
                pendingShape = null;
            } else if (!edit.sent) {
                if (body == null || !edit.hash.equals(body.getSkinHash()) || body.isSlimSkin() == edit.desired) {
                    pendingShape = null;
                } else if (now >= edit.deadlineNanos) {
                    pendingShape = null;
                } else {
                    byte[] canonical = SkinCache.canonicalPng(edit.hash);
                    if (canonical == null) {
                        SkinCache.textureFor(edit.hash);
                    } else if (Objects.equals(edit.target, selectedCompanion())
                            && Objects.equals(
                                    edit.session, FriendaiClient.runtime().sessionId())
                            && !state.companionSelectionPending()
                            && selectedBody(edit.target) == body
                            && edit.hash.equals(body.getSkinHash())
                            && body.isSlimSkin() != edit.desired) {
                        if (CompanionRequests.uploadSkin(edit.session, canonical, edit.desired)) {
                            edit.sent = true;
                            edit.deadlineNanos = now + SHAPE_CONFIRM_NANOS;
                            say(Component.translatable("friendai.menu.appearance.applied"), Ui.GOOD);
                        } else {
                            pendingShape = null;
                            say(Component.translatable("friendai.menu.appearance.connection_changed"), Ui.BAD);
                        }
                    } else {
                        pendingShape = null;
                    }
                }
            } else if (body == null
                    || (edit.hash != null
                            && !edit.hash.equals(body.getSkinHash())
                            && body.isSlimSkin() != edit.desired)) {
                pendingShape = null;
            } else if (body.isSlimSkin() == edit.desired) {
                pendingShape = null;
            } else if (now >= edit.deadlineNanos) {
                // No synced confirmation arrived: the server rejected or missed the edit; show what it still has.
                pendingShape = null;
            }
        }
        if (pendingShape == null && body != null) {
            String hash = body.getSkinHash();
            if (hash != null && !hash.isEmpty()) {
                slim = body.isSlimSkin();
                slimChoicePending = false;
            } else if (lastPng == null && !slimChoicePending) {
                slim = false;
            }
        }
    }

    private void say(Component message, int color) {
        status = message;
        statusColor = color;
    }

    @Override
    public void tick() {
        CompanionId selected = selectedCompanion();
        if (lastPng != null && !Objects.equals(lastPngTarget, selected)) {
            lastPng = null;
            lastPngTarget = null;
        }
        syncShape(selected, selectedBody(selected));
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
