package dev.friendai.client.ui;

import dev.friendai.client.build.BuildGhostState;
import dev.friendai.features.construction.catalogue.CatalogueEntry;
import dev.friendai.features.construction.catalogue.GhostPreview;
import dev.friendai.presentation.companion.BuildTabModel;
import dev.friendai.protocol.build.BuildRequest;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;

/** The build catalogue page: catalogue rows, a ghost placement action and controls for an active ghost. */
final class BuildTab extends StatefulMenuTab {
    private static final int ROW = 20;
    private static final int GAP = 4;
    private static final int LINE = 10;
    private static final int PAD = 8;
    private static final int CATALOGUE_ROW = 30;

    private BuildTabModel model;
    private final ScrollView catalogueView = new ScrollView(false);
    private Host host;
    private final List<FocusRow> rows = new ArrayList<>();
    private FlatButton place;
    private FlatButton refresh;
    private FlatButton previewBase;
    private FlatButton confirm;
    private FlatButton cancel;
    private int buttonWidth;
    private boolean waitingForGhost;
    private long waitingSince;

    private int listLeft;
    private int listTop;
    private int listWidth;
    private int listHeight;
    private int actionY;
    private int statusY;

    @Override
    public void init(Host host, int left, int top, int width, int height) {
        model = state.buildTabModel();
        this.host = host;
        statusY = top + height - LINE;
        actionY = statusY - GAP - ROW;
        listLeft = left;
        listTop = top + ROW + GAP;
        listWidth = width;
        listHeight = Math.max(LINE, actionY - GAP - listTop);

        buttonWidth = Math.max(32, (width - 4 * GAP) / 5);
        place = host.add(new FlatButton(
                left,
                actionY,
                buttonWidth,
                ROW,
                Component.translatable("friendai.menu.build.place"),
                Ui.GOOD,
                this::place));
        refresh = host.add(new FlatButton(
                left + buttonWidth + GAP,
                actionY,
                buttonWidth,
                ROW,
                Component.translatable("friendai.menu.build.refresh"),
                Ui.ACCENT,
                this::requestCatalogue));
        previewBase = host.add(new FlatButton(
                left + 2 * (buttonWidth + GAP),
                actionY,
                buttonWidth,
                ROW,
                Component.translatable("friendai.menu.build.preview_base"),
                Ui.ACCENT,
                this::previewBase));
        confirm = host.add(new FlatButton(
                left + 3 * (buttonWidth + GAP),
                actionY,
                buttonWidth,
                ROW,
                Component.translatable("friendai.menu.build.confirm"),
                Ui.GOOD,
                this::confirmGhost));
        cancel = host.add(new FlatButton(
                left + 4 * (buttonWidth + GAP),
                actionY,
                buttonWidth,
                ROW,
                Component.translatable("friendai.menu.build.cancel"),
                Ui.WARN,
                this::cancelGhost));
        rows.clear();
        sync();
        ensureRows();
    }

    private void requestCatalogue() {
        CompanionRequests.send(new BuildRequest.Catalogue(""));
    }

    @Override
    public void tick() {
        if (waitingForGhost) {
            if (BuildGhostState.active().isPresent()) {
                waitingForGhost = false;
                Minecraft.getInstance().setScreenAndShow(null);
            } else if (BuildGhostState.lastRefusal().isPresent()
                    || System.currentTimeMillis() - waitingSince > 3_000L) {
                waitingForGhost = false;
            }
        }
        sync();
        ensureRows();
    }

    private void sync() {
        boolean supported = CompanionRequests.buildSupported() && CompanionRequests.serverSupported();
        boolean hasSelection = model.selected().isPresent();
        var ghost = BuildGhostState.active();
        place.visible = supported;
        place.active = supported && hasSelection;
        refresh.visible = supported;
        refresh.active = supported;
        previewBase.visible = supported;
        previewBase.active = supported;
        boolean ghostVisible = supported && ghost.isPresent();
        confirm.visible = ghostVisible;
        confirm.active = ghostVisible;
        confirm.setWidth(ghostVisible ? buttonWidth : 0);
        cancel.visible = ghostVisible;
        cancel.active = ghostVisible;
        cancel.setWidth(ghostVisible ? buttonWidth : 0);
    }

    private void ensureRows() {
        List<CatalogueEntry> entries = model.rows();
        while (rows.size() < entries.size()) {
            int index = rows.size();
            rows.add(host.add(
                    new FocusRow(Component.empty(), () -> select(index)).withRingWidth(Math.max(1, listWidth - 6))));
        }
        boolean supported = CompanionRequests.buildSupported();
        for (int i = 0; i < rows.size(); i++) {
            FocusRow row = rows.get(i);
            boolean used = supported && i < entries.size();
            row.visible = used;
            row.active = used;
            if (used) row.setMessage(Component.literal(entries.get(i).name()));
        }
    }

    private void select(int index) {
        List<CatalogueEntry> entries = model.rows();
        if (index < entries.size()) {
            model.select(entries.get(index).id());
            sync();
        }
    }

    private void place() {
        CatalogueEntry entry = model.selected().orElse(null);
        Minecraft minecraft = Minecraft.getInstance();
        if (entry == null || minecraft.player == null) return;
        var player = minecraft.player;
        BlockPos base = player.blockPosition();
        var look = player.getLookAngle();
        int x = base.getX() + (int) Math.round(look.x * 4.0);
        int z = base.getZ() + (int) Math.round(look.z * 4.0);
        BuildGhostState.clearNotice();
        long sent = CompanionRequests.send(new BuildRequest.GhostStart(entry.id(), x, base.getY(), z, 0));
        waitingForGhost = sent > 0;
        waitingSince = System.currentTimeMillis();
        sync();
    }

    private void previewBase() {
        BuildGhostState.clearNotice();
        long sent = CompanionRequests.send(new BuildRequest.BasePreviewStart("", 0));
        waitingForGhost = sent > 0;
        waitingSince = System.currentTimeMillis();
        sync();
    }

    private void confirmGhost() {
        var active = BuildGhostState.active();
        if (active.isEmpty()) return;
        active.get().sessionId().ifPresent(id -> {
            if (active.get().basePreview().isPresent()) {
                CompanionRequests.send(new BuildRequest.BasePreviewConfirm(id));
            } else {
                CompanionRequests.send(new BuildRequest.GhostConfirm(id));
            }
        });
    }

    private void cancelGhost() {
        var active = BuildGhostState.active();
        if (active.isEmpty()) return;
        active.get().sessionId().ifPresent(id -> {
            if (active.get().basePreview().isPresent()) {
                CompanionRequests.send(new BuildRequest.BasePreviewCancel(id));
            } else {
                CompanionRequests.send(new BuildRequest.GhostCancel(id));
            }
        });
    }

    @Override
    public void render(
            GuiGraphicsExtractor g, Font font, int left, int top, int width, int height, int mouseX, int mouseY) {
        drawHeader(g, font, left, width);
        if (!CompanionRequests.buildSupported()) {
            Ui.text(
                    g,
                    font,
                    Component.translatable("friendai.menu.build.unsupported"),
                    listLeft + 2,
                    listTop + 4,
                    Ui.BAD);
        } else if (model.rows().isEmpty()) {
            Ui.text(g, font, Component.translatable("friendai.menu.build.empty"), listLeft + 2, listTop + 4, Ui.DIM);
        } else {
            drawRows(g, font);
        }
        drawStatus(g, font);
    }

    private void drawHeader(GuiGraphicsExtractor g, Font font, int left, int width) {
        int y = topOfHeader(font);
        Ui.text(g, font, Component.translatable("friendai.menu.tab.build"), left, y, Ui.TEXT);
        String count = String.valueOf(model.rows().size());
        Ui.text(g, font, count, left + width - font.width(count), y, Ui.DIM);
    }

    private int topOfHeader(Font font) {
        return listTop - GAP - ROW + (ROW - font.lineHeight) / 2;
    }

    private void drawRows(GuiGraphicsExtractor g, Font font) {
        List<CatalogueEntry> entries = model.rows();
        int total = entries.size() * (CATALOGUE_ROW + GAP);
        reveal(catalogueView, listTop, listTop + listHeight);
        catalogueView.begin(g, listLeft, listTop, listWidth, listHeight, total);
        int y = catalogueView.top();
        String selectedId = model.selected().map(CatalogueEntry::id).orElse("");
        int cardWidth = listWidth - 6;
        for (int i = 0; i < entries.size(); i++) {
            CatalogueEntry entry = entries.get(i);
            if (catalogueView.visible(y, CATALOGUE_ROW)) {
                boolean current = entry.id().equals(selectedId);
                Ui.card(
                        g,
                        listLeft,
                        y,
                        cardWidth,
                        CATALOGUE_ROW,
                        current ? Ui.CARD_HOVER : Ui.CARD,
                        current ? Ui.ACCENT : Ui.BORDER);
                g.fill(listLeft, y, listLeft + 3, y + CATALOGUE_ROW, current ? Ui.ACCENT : Ui.GOOD);
                int x = listLeft + PAD;
                ItemStack icon = thumbnail(entry);
                if (!icon.isEmpty()) {
                    g.fakeItem(icon, x, y + 7);
                    x += 18;
                }
                int badgeWidth = Ui.badge(
                        g,
                        font,
                        Component.translatable(sourceKey(entry.source())).getString(),
                        x,
                        y + 3,
                        sourceColor(entry.source()));
                Ui.text(
                        g,
                        font,
                        Ui.clip(font, entry.name(), Math.max(20, cardWidth - PAD - (x - listLeft) - badgeWidth - 5)),
                        x + badgeWidth + 5,
                        y + 5,
                        Ui.TEXT);
                String meta = Component.translatable(
                                "friendai.menu.build.meta",
                                entry.width(),
                                entry.height(),
                                entry.depth(),
                                entry.blockCount())
                        .getString();
                if (!entry.materials().isEmpty()) {
                    meta += " · " + String.join(", ", entry.materials());
                }
                Ui.text(
                        g,
                        font,
                        Ui.clip(font, meta, Math.max(20, cardWidth - PAD - (x - listLeft))),
                        x,
                        y + 5 + font.lineHeight + 1,
                        Ui.DIM);
            }
            placeRow(i, y);
            y += CATALOGUE_ROW + GAP;
        }
        catalogueView.end(g);
    }

    private void drawStatus(GuiGraphicsExtractor g, Font font) {
        Component status = status();
        if (status == null) return;
        int color = BuildGhostState.lastRefusal().isPresent() || !CompanionRequests.buildSupported() ? Ui.BAD : Ui.DIM;
        g.enableScissor(listLeft, statusY, listLeft + listWidth, statusY + LINE + 2);
        Ui.text(g, font, Ui.clip(font, status.getString(), Math.max(20, listWidth)), listLeft, statusY + 1, color);
        g.disableScissor();
    }

    private Component status() {
        if (!CompanionRequests.buildSupported()) {
            return Component.translatable("friendai.menu.build.unsupported");
        }
        if (waitingForGhost) return Component.translatable("friendai.menu.build.waiting");
        var refusal = BuildGhostState.lastRefusal();
        if (refusal.isPresent()) return Component.translatable(refusalKey(refusal.get()));
        if (BuildGhostState.active().isPresent()) {
            boolean base = BuildGhostState.active().get().basePreview().isPresent();
            return Component.translatable(base ? "friendai.menu.build.controls.base" : "friendai.menu.build.controls");
        }
        var notice = BuildGhostState.notice();
        if (notice.isEmpty()) return null;
        return switch (notice.get().outcome()) {
            case CONFIRMED -> Component.translatable("friendai.menu.build.confirmed");
            case CANCELLED -> Component.translatable("friendai.menu.build.cancelled");
            case REFUSED -> Component.translatable("friendai.menu.build.refused.invalid");
            case ACTIVE -> null;
        };
    }

    private static String sourceKey(CatalogueEntry.Source source) {
        return switch (source) {
            case GENERATOR -> "friendai.menu.build.source.generator";
            case SAVED -> "friendai.menu.build.source.saved";
            case TEMPLATE -> "friendai.menu.build.source.template";
        };
    }

    private static int sourceColor(CatalogueEntry.Source source) {
        return switch (source) {
            case GENERATOR -> Ui.ACCENT;
            case SAVED -> Ui.GOOD;
            case TEMPLATE -> Ui.PURPLE;
        };
    }

    private static String refusalKey(GhostPreview.ConfirmResult.Reason reason) {
        return switch (reason) {
            case STALE -> "friendai.menu.build.refused.stale";
            case EXPIRED -> "friendai.menu.build.refused.expired";
            case FOREIGN_OWNER -> "friendai.menu.build.refused.owner";
            case WRONG_DIMENSION -> "friendai.menu.build.refused.dimension";
            case OUT_OF_RANGE -> "friendai.menu.build.refused.range";
            case OUT_OF_BOUNDS -> "friendai.menu.build.refused.bounds";
            case NO_COMPANION -> "friendai.menu.build.refused.companion";
            case NOT_FOUND -> "friendai.menu.build.refused.not_found";
            case INVALID -> "friendai.menu.build.refused.invalid";
        };
    }

    private static ItemStack thumbnail(CatalogueEntry entry) {
        if (entry.materials().isEmpty()) return ItemStack.EMPTY;
        String first = entry.materials().getFirst();
        int marker = first.lastIndexOf(" x");
        String id = marker > 0 ? first.substring(0, marker) : first;
        Identifier key = Identifier.tryParse(id);
        if (key == null) return ItemStack.EMPTY;
        Item item = BuiltInRegistries.ITEM.getOptional(key).orElse(null);
        if (item == null) {
            Block block = BuiltInRegistries.BLOCK.getOptional(key).orElse(null);
            item = block == null ? null : block.asItem();
        }
        return item == null || item == net.minecraft.world.item.Items.AIR ? ItemStack.EMPTY : new ItemStack(item);
    }

    private void reveal(ScrollView view, int viewTop, int viewBottom) {
        if (host == null || !Minecraft.getInstance().getLastInputType().isKeyboard()) return;
        GuiEventListener focused = host.focused();
        if (focused == null) return;
        int index = rows.indexOf(focused);
        if (index < 0) return;
        FocusRow row = rows.get(index);
        if (row.rowTop() < viewTop) {
            view.nudge(row.rowTop() - viewTop);
        } else if (row.rowHeight() <= viewBottom - viewTop && row.rowBottom() > viewBottom) {
            view.nudge(row.rowBottom() - viewBottom);
        }
    }

    private void placeRow(int index, int y) {
        if (index < rows.size()) {
            rows.get(index).place(listLeft, y, listWidth, CATALOGUE_ROW, listTop, listTop + listHeight);
        }
    }

    @Override
    public boolean scroll(double x, double y, double amount) {
        return catalogueView.contains(x, y) && catalogueView.scroll(amount);
    }
}
