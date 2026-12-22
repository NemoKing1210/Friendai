package dev.friendai.client.ui;

import dev.friendai.features.survival.OwnerDeathView;
import dev.friendai.protocol.places.PlaceRequest;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.network.chat.Component;

/**
 * The owner-only recovery tab: recent death places from the synced {@link OwnerDeathView}, with a guarded forget
 * action. Nothing here reads server state; coordinates and causes are the bounded rows the server sent for this
 * owner's connection.
 */
final class RecoveryTab extends StatefulMenuTab {
    private static final int ROW = 20;
    private static final int GAP = 4;
    private static final int LINE = 10;
    private static final int PAD = 8;
    private static final int PLACE_ROW = 34;
    private static final long CONFIRM_MILLIS = 3_000;

    private final ScrollView view = new ScrollView(false);
    private final List<FocusRow> rows = new ArrayList<>();
    private OwnerDeathView lastView;
    private int selected = -1;
    private long armedAt = -1;
    private int armedIndex = -1;

    private FlatButton delete;
    private Host host;
    private int headLeft;
    private int headWidth;
    private int listLeft;
    private int listTop;
    private int listWidth;
    private int listHeight;

    @Override
    public void init(Host host, int left, int top, int width, int height) {
        this.host = host;
        headLeft = left;
        headWidth = width;
        int statusY = top + height - LINE;
        int actionY = statusY - GAP - ROW;
        listLeft = left;
        listTop = top + ROW + GAP;
        listWidth = width;
        listHeight = Math.max(LINE, actionY - GAP - listTop);
        int deleteWidth = 80;
        delete = host.add(new FlatButton(
                left + width - deleteWidth,
                actionY,
                deleteWidth,
                ROW,
                Component.translatable("friendai.menu.recovery.delete"),
                Ui.WARN,
                this::clickDelete));
        rows.clear();
        sync();
        ensureRows();
    }

    @Override
    public void tick() {
        state.ownerDeathView().ifPresent(current -> {
            if (current != lastView) {
                lastView = current;
                if (selected != -1 && current.entries().stream().noneMatch(row -> row.index() == selected)) {
                    selected = -1;
                }
                if (armedIndex != -1 && current.entries().stream().noneMatch(row -> row.index() == armedIndex)) {
                    clearArmed();
                }
            }
        });
        if (armedIndex != -1 && System.currentTimeMillis() - armedAt > CONFIRM_MILLIS) clearArmed();
        sync();
        ensureRows();
    }

    private OwnerDeathView viewOrEmpty() {
        return state.ownerDeathView().orElse(lastView);
    }

    private void sync() {
        List<OwnerDeathView.Row> entries = entries();
        boolean hasSelection = entries.stream().anyMatch(row -> row.index() == selected);
        boolean armed = hasSelection && armedIndex == selected;
        delete.visible = true;
        delete.active = hasSelection;
        delete.setMessage(Component.translatable(
                armed ? "friendai.menu.recovery.delete_confirm" : "friendai.menu.recovery.delete"));
        delete.setStatus(armed ? Ui.BAD : Ui.WARN);
    }

    private List<OwnerDeathView.Row> entries() {
        OwnerDeathView view = viewOrEmpty();
        return view == null ? List.of() : view.entries();
    }

    @Override
    public void render(
            GuiGraphicsExtractor g, Font font, int left, int top, int width, int height, int mouseX, int mouseY) {
        OwnerDeathView view = viewOrEmpty();
        if (view == null) return;
        int y = listTop - GAP - ROW + (ROW - font.lineHeight) / 2;
        Ui.text(g, font, Component.translatable("friendai.menu.tab.recovery"), headLeft, y, Ui.TEXT);
        String count = String.valueOf(view.entries().size());
        Ui.text(g, font, count, headLeft + headWidth - font.width(count), y, Ui.DIM);
        List<OwnerDeathView.Row> entries = view.entries();
        if (entries.isEmpty()) {
            Ui.text(g, font, Component.translatable("friendai.menu.recovery.empty"), listLeft + 2, listTop + 4, Ui.DIM);
            return;
        }
        int total = entries.size() * (PLACE_ROW + GAP);
        reveal(rows, listTop, listTop + listHeight);
        this.view.begin(g, listLeft, listTop, listWidth, listHeight, total);
        int rowY = this.view.top();
        int cardWidth = listWidth - 6;
        for (int i = 0; i < entries.size(); i++) {
            OwnerDeathView.Row entry = entries.get(i);
            if (this.view.visible(rowY, PLACE_ROW)) {
                boolean current = entry.index() == selected;
                Ui.card(
                        g,
                        listLeft,
                        rowY,
                        cardWidth,
                        PLACE_ROW,
                        current ? Ui.CARD_HOVER : Ui.CARD,
                        current ? Ui.ACCENT : Ui.BORDER);
                g.fill(listLeft, rowY, listLeft + 3, rowY + PLACE_ROW, current ? Ui.ACCENT : Ui.WARN);
                String title = "#" + entry.index() + " " + entry.dimension() + " " + entry.x() + " " + entry.y() + " "
                        + entry.z();
                Ui.text(
                        g,
                        font,
                        Ui.clip(font, title, Math.max(20, cardWidth - 2 * PAD)),
                        listLeft + PAD,
                        rowY + 5,
                        Ui.TEXT);
                String detail = detail(entry);
                Ui.text(
                        g,
                        font,
                        Ui.clip(font, detail, Math.max(20, cardWidth - 2 * PAD)),
                        listLeft + PAD,
                        rowY + 5 + font.lineHeight + 1,
                        Ui.DIM);
            }
            placeRow(i, rowY);
            rowY += PLACE_ROW + GAP;
        }
        this.view.end(g);
    }

    private static String detail(OwnerDeathView.Row entry) {
        StringBuilder out = new StringBuilder();
        if (!entry.cause().isBlank()) out.append(entry.cause());
        if (!entry.drops().isEmpty()) {
            if (!out.isEmpty()) out.append(" · ");
            out.append(String.join(", ", entry.drops()));
        }
        if (entry.atMillis() > 0) {
            if (!out.isEmpty()) out.append(" · ");
            out.append(ago(entry.atMillis()));
        }
        return out.isEmpty() ? "-" : out.toString();
    }

    private static String ago(long atMillis) {
        long minutes = Math.max(0L, (System.currentTimeMillis() - atMillis) / 60_000L);
        if (minutes < 60) return minutes + "m";
        long hours = minutes / 60;
        if (hours < 24) return hours + "h";
        return (hours / 24) + "d";
    }

    private void reveal(List<FocusRow> widgets, int viewTop, int viewBottom) {
        if (host == null || !Minecraft.getInstance().getLastInputType().isKeyboard()) return;
        GuiEventListener focused = host.focused();
        if (focused == null) return;
        int index = widgets.indexOf(focused);
        if (index < 0) return;
        FocusRow row = widgets.get(index);
        if (row.rowTop() < viewTop) {
            view.nudge(row.rowTop() - viewTop);
        } else if (row.rowHeight() <= viewBottom - viewTop && row.rowBottom() > viewBottom) {
            view.nudge(row.rowBottom() - viewBottom);
        }
    }

    private void placeRow(int index, int y) {
        if (index < rows.size())
            rows.get(index).place(listLeft, y, listWidth, PLACE_ROW, listTop, listTop + listHeight);
    }

    private void ensureRows() {
        List<OwnerDeathView.Row> entries = entries();
        while (rows.size() < entries.size()) {
            int index = rows.size();
            rows.add(host.add(
                    new FocusRow(Component.empty(), () -> select(index)).withRingWidth(Math.max(1, listWidth - 6))));
        }
        for (int i = 0; i < rows.size(); i++) {
            FocusRow row = rows.get(i);
            boolean used = i < entries.size();
            row.visible = used;
            row.active = used;
            if (used) {
                OwnerDeathView.Row entry = entries.get(i);
                row.setMessage(Component.literal("#" + entry.index() + " " + entry.dimension() + " " + entry.x() + " "
                        + entry.y() + " " + entry.z()));
            }
        }
    }

    private void select(int index) {
        List<OwnerDeathView.Row> entries = entries();
        if (index >= entries.size()) return;
        int chosen = entries.get(index).index();
        if (selected != chosen) {
            selected = chosen;
            clearArmed();
        }
        sync();
    }

    private void clickDelete() {
        List<OwnerDeathView.Row> entries = entries();
        OwnerDeathView.Row row = entries.stream()
                .filter(entry -> entry.index() == selected)
                .findFirst()
                .orElse(null);
        if (row == null) return;
        long now = System.currentTimeMillis();
        if (armedIndex == row.index() && now - armedAt <= CONFIRM_MILLIS) {
            clearArmed();
            CompanionRequests.send(new PlaceRequest.RecoveryForget(row.index()));
        } else {
            armedIndex = row.index();
            armedAt = now;
        }
        sync();
    }

    private void clearArmed() {
        armedIndex = -1;
        armedAt = -1;
    }

    @Override
    public boolean scroll(double x, double y, double amount) {
        return view.contains(x, y) && view.scroll(amount);
    }
}
