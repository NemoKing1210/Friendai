package dev.friendai.client.ui;

import dev.friendai.client.ui.RosterSource.RosterEntry;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.network.chat.Component;

/**
 * Every companion the owner has, one row each, with who is present in the world and what each is doing. A row is
 * selected with the pointer or the arrow keys, and the selected companion's three actions sit under the list; a
 * dismissal asks for confirmation first.
 *
 * <p>The page reads and writes only through {@link RosterSource}, so the menu never touches the network. A source that
 * reports {@link RosterSource#supported()} false keeps the tab off the rail; the tab is then never initialised and
 * draws, requests and selects nothing.
 */
final class CompanionRosterTab extends StatefulMenuTab {
    private static final int PAD = 8;
    private static final int GAP = 4;
    private static final int ROW = 24;
    private static final int ROW_STEP = ROW + GAP;
    private static final int BUTTON_HEIGHT = 20;
    private static final int CONFIRM_HEIGHT = 11;
    private static final int DOT = 6;

    private final RosterSource source;
    private final ScrollView view = new ScrollView(false);

    private FlatButton call;
    private FlatButton teleport;
    private FlatButton dismiss;
    private FlatButton confirm;
    private FlatButton cancel;
    private FlatButton create;

    private int listLeft;
    private int listTop;
    private int listWidth;
    private int listHeight;
    private int actionsY;

    /** The last painted frame's names and whether each was truncated, by entry index, for the hover tooltip. */
    private List<String> drawnNames = List.of();

    private boolean[] drawnClipped = new boolean[0];

    /** The dismiss confirmation is armed for this entry until Confirm, Cancel, a new selection or its removal. */
    private String armedId;

    /** The first page was already asked for once; the cursor of the last "load more" request; the last error seen. */
    private boolean firstRequested;

    private String lastCursor = "";
    private String errorSeen = "";

    CompanionRosterTab(RosterSource source) {
        this.source = source;
    }

    /** Whether the menu may put this tab on its rail at all. */
    boolean supported() {
        return source.supported();
    }

    /** Called when the owner switches to this tab: the first page is asked for once when the source has nothing. */
    void open() {
        if (!source.supported() || source.loading() || !source.entries().isEmpty()) {
            return;
        }
        firstRequested = true;
        lastCursor = "";
        source.requestPage(null);
    }

    @Override
    public void init(Host host, int left, int top, int width, int height) {
        // The actions row keeps its place whether or not the confirmation is armed; the question draws just above it.
        actionsY = top + height - BUTTON_HEIGHT;
        listLeft = left;
        // The create row sits above the list, so the first page never hides the way to add a companion.
        int createHeight = BUTTON_HEIGHT + GAP;
        listTop = top + createHeight;
        listWidth = width;
        listHeight = Math.max(1, actionsY - GAP - listTop);

        int buttonWidth = (width - 2 * GAP) / 3;
        call = host.add(new FlatButton(
                left,
                actionsY,
                buttonWidth,
                BUTTON_HEIGHT,
                Component.translatable("friendai.roster.call"),
                Ui.GOOD,
                () -> act(Action.CALL)));
        teleport = host.add(new FlatButton(
                left + buttonWidth + GAP,
                actionsY,
                buttonWidth,
                BUTTON_HEIGHT,
                Component.translatable("friendai.roster.teleport"),
                Ui.ACCENT,
                () -> act(Action.TELEPORT)));
        dismiss = host.add(new FlatButton(
                left + 2 * (buttonWidth + GAP),
                actionsY,
                Math.max(1, width - 2 * (buttonWidth + GAP)),
                BUTTON_HEIGHT,
                Component.translatable("friendai.roster.dismiss"),
                Ui.WARN,
                this::armDismiss));
        int confirmWidth = (width - GAP) / 2;
        confirm = host.add(new FlatButton(
                left,
                actionsY,
                confirmWidth,
                BUTTON_HEIGHT,
                Component.translatable("friendai.roster.confirm"),
                Ui.BAD,
                this::confirmDismiss));
        cancel = host.add(new FlatButton(
                left + confirmWidth + GAP,
                actionsY,
                Math.max(1, width - confirmWidth - GAP),
                BUTTON_HEIGHT,
                Component.translatable("friendai.roster.cancel"),
                0,
                () -> armedId = null));
        create = host.add(new FlatButton(
                left,
                top,
                width,
                BUTTON_HEIGHT,
                Component.translatable("friendai.roster.create"),
                Ui.GOOD,
                () -> source.create("")));
        host.add(new RosterList(listLeft, listTop, listWidth, listHeight));
        sync();
    }

    @Override
    public void tick() {
        maybeRequestPage();
        if (armedId != null && !armedId.equals(source.selectedId())) {
            armedId = null;
        }
        sync();
    }

    private void sync() {
        if (call == null) {
            return;
        }
        // Nothing is selected on the first page: pick the first row so the actions are usable at once.
        if (source.selectedId() == null && !source.entries().isEmpty()) {
            source.select(source.entries().getFirst().id());
        }
        RosterEntry selected = selectedEntry();
        boolean ready = source.supported() && selected != null;
        boolean armed = armedId != null;
        call.visible = !armed;
        teleport.visible = !armed;
        dismiss.visible = !armed;
        confirm.visible = armed;
        cancel.visible = armed;
        call.active = ready && !selected.present();
        teleport.active = ready && selected.present();
        // A companion that is away can still be dismissed; only the request needs a loaded body.
        dismiss.active = ready;
        confirm.active = armed;
        cancel.active = armed;
        create.visible = !armed;
        create.active = source.supported() && source.canCreate();
    }

    private RosterEntry selectedEntry() {
        String id = source.selectedId();
        if (id == null) {
            return null;
        }
        for (RosterEntry entry : source.entries()) {
            if (entry.id().equals(id)) {
                return entry;
            }
        }
        return null;
    }

    private void act(Action action) {
        RosterEntry selected = selectedEntry();
        if (selected == null) {
            return;
        }
        switch (action) {
            case CALL -> source.call(selected.id());
            case TELEPORT -> source.teleport(selected.id());
        }
    }

    private enum Action {
        CALL,
        TELEPORT
    }

    private void armDismiss() {
        RosterEntry selected = selectedEntry();
        if (selected != null) {
            armedId = selected.id();
        }
    }

    private void confirmDismiss() {
        String id = armedId;
        armedId = null;
        if (id != null) {
            source.dismiss(id);
        }
    }

    /**
     * Asks for the first page once, then for the page after the last entry whenever the end of the list is in view.
     * A cursor is requested once, and an error holds the requests until it clears, so a dead connection cannot spin.
     */
    private void maybeRequestPage() {
        if (!source.supported()) {
            return;
        }
        if (source.errorKey().isPresent()) {
            errorSeen = source.errorKey().get();
            return;
        }
        if (!errorSeen.isEmpty()) {
            // The failure cleared: allow the failed cursor, or the first page, to be asked for once more.
            errorSeen = "";
            firstRequested = false;
            lastCursor = "";
        }
        if (source.loading()) {
            return;
        }
        if (source.restartRequired()) {
            // The membership changed between pages: start over so rows from two revisions never mix.
            source.restartServed();
            firstRequested = true;
            lastCursor = "";
            source.requestPage(null);
            return;
        }
        List<RosterEntry> entries = source.entries();
        if (entries.isEmpty()) {
            if (!firstRequested) {
                firstRequested = true;
                source.requestPage(null);
            }
            return;
        }
        if (!endInView(entries.size())) {
            return;
        }
        String cursor = entries.getLast().id();
        if (!cursor.equals(lastCursor)) {
            lastCursor = cursor;
            source.requestPage(cursor);
        }
    }

    private boolean endInView(int size) {
        if (listHeight <= 0) {
            return false;
        }
        int rowTop = view.top() + (size - 1) * ROW_STEP;
        return view.visible(rowTop, ROW);
    }

    /** Selects the row at the position of a click. */
    private void clickRow(int index) {
        List<RosterEntry> entries = source.entries();
        if (index >= 0 && index < entries.size()) {
            source.select(entries.get(index).id());
        }
    }

    /** Moves the selection by one row, wrapping the ends only when nothing was selected yet. */
    private void moveSelection(int delta) {
        List<RosterEntry> entries = source.entries();
        if (entries.isEmpty()) {
            return;
        }
        int current = indexOfSelected(entries);
        int next = current < 0 ? (delta < 0 ? entries.size() - 1 : 0) : current + delta;
        next = Math.max(0, Math.min(entries.size() - 1, next));
        source.select(entries.get(next).id());
        reveal(next);
    }

    private int indexOfSelected(List<RosterEntry> entries) {
        String id = source.selectedId();
        if (id == null) {
            return -1;
        }
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).id().equals(id)) {
                return i;
            }
        }
        return -1;
    }

    private void reveal(int index) {
        int top = view.top() + index * ROW_STEP;
        if (top < listTop) {
            view.nudge(top - listTop);
        } else if (top + ROW > listTop + listHeight) {
            view.nudge(top + ROW - (listTop + listHeight));
        }
    }

    private int rowAt(double screenY) {
        if (screenY < listTop || screenY >= listTop + listHeight) {
            return -1;
        }
        int contentY = (int) (screenY - view.top());
        if (contentY < 0) {
            return -1;
        }
        int index = contentY / ROW_STEP;
        return contentY % ROW_STEP < ROW && index < source.entries().size() ? index : -1;
    }

    @Override
    public void render(
            GuiGraphicsExtractor g, Font font, int left, int top, int width, int height, int mouseX, int mouseY) {
        if (!source.supported()) {
            return;
        }
        List<RosterEntry> entries = source.entries();
        drawnNames = new ArrayList<>(entries.size());
        drawnClipped = new boolean[entries.size()];
        ListState state = listState(entries);
        if (state != null) {
            Ui.text(g, font, Component.translatable(state.key()), listLeft + 2, listTop + 4, state.color());
            return;
        }

        int[] quota = source.occupancy();
        String quotaText = quota[1] == 0
                ? Component.translatable("friendai.roster.unlimited", Integer.toString(quota[0]))
                        .getString()
                : Component.translatable("friendai.roster.full", Integer.toString(quota[0]), Integer.toString(quota[1]))
                        .getString();
        Ui.text(
                g,
                font,
                Ui.clip(font, quotaText, listWidth),
                listLeft + listWidth - Math.min(font.width(quotaText), listWidth),
                top + 3,
                source.canCreate() ? Ui.DIM : Ui.WARN);

        int contentHeight = entries.size() * ROW_STEP - GAP;
        view.begin(g, listLeft, listTop, listWidth, listHeight, contentHeight);
        int cardWidth = listWidth - 6;
        String selectedId = source.selectedId();
        int y = view.top();
        for (int i = 0; i < entries.size(); i++) {
            RosterEntry entry = entries.get(i);
            boolean current = entry.id().equals(selectedId);
            String name = rawName(entry);
            int nameWidth = nameWidth(font, entry);
            boolean clipped = font.width(name) > nameWidth;
            drawnNames.add(name);
            drawnClipped[i] = clipped;
            if (view.visible(y, ROW)) {
                drawRow(g, font, entry, current, cardWidth, y, name, nameWidth);
            }
            y += ROW_STEP;
        }
        view.end(g);

        if (armedId != null) {
            RosterEntry target = selectedEntry();
            String name = target == null ? "" : rawName(target);
            Component text = Component.translatable("friendai.roster.dismiss_confirm", name);
            Ui.text(g, font, Ui.clip(font, text.getString(), width), listLeft, actionsY - CONFIRM_HEIGHT, Ui.BAD);
        }
    }

    /** What the list shows instead of rows, or null when it has entries. */
    private ListState listState(List<RosterEntry> entries) {
        if (source.errorKey().isPresent()) {
            return new ListState(source.errorKey().get(), Ui.BAD);
        }
        if (entries.isEmpty()) {
            return source.loading()
                    ? new ListState("friendai.roster.loading", Ui.DIM)
                    : new ListState("friendai.roster.empty", Ui.DIM);
        }
        return null;
    }

    private record ListState(String key, int color) {}

    private void drawRow(
            GuiGraphicsExtractor g,
            Font font,
            RosterEntry entry,
            boolean current,
            int cardWidth,
            int y,
            String name,
            int nameWidth) {
        int presenceColor = entry.present() ? Ui.GOOD : Ui.DIM;
        Ui.card(g, listLeft, y, cardWidth, ROW, current ? Ui.CARD_HOVER : Ui.CARD, current ? Ui.ACCENT : Ui.BORDER);
        g.fill(listLeft, y, listLeft + 3, y + ROW, current ? Ui.ACCENT : presenceColor);
        Ui.dot(g, listLeft + PAD, y + (ROW - DOT) / 2, DOT, presenceColor);

        int textX = listLeft + PAD + DOT + 6;
        int statusCap = statusCap(font, entry);
        Ui.text(g, font, Ui.clip(font, name, nameWidth), textX, y + 5, Ui.TEXT);
        if (statusCap > 0) {
            String status = Ui.clip(font, statusText(entry.status()).getString(), statusCap);
            Ui.text(g, font, status, listLeft + cardWidth - PAD - font.width(status), y + 5, Ui.DIM);
        }
        Component presence =
                Component.translatable(entry.present() ? "friendai.roster.present" : "friendai.roster.absent");
        Ui.text(g, font, Ui.clip(font, presence.getString(), nameWidth), textX, y + 15, presenceColor);
    }

    /** How much room the name keeps on its line, so a long status can never squeeze it out of the row. */
    private int nameWidth(Font font, RosterEntry entry) {
        int statusCap = statusCap(font, entry);
        int nameEnd = listLeft + listWidth - PAD - (statusCap == 0 ? 0 : statusCap + 6);
        return Math.max(20, nameEnd - (listLeft + PAD + DOT + 6));
    }

    private int statusCap(Font font, RosterEntry entry) {
        String status = statusText(entry.status()).getString();
        return status.isEmpty() ? 0 : Math.min(font.width(status), Math.max(40, listWidth / 2 - PAD));
    }

    private static String rawName(RosterEntry entry) {
        return entry.name().isBlank() ? entry.id() : entry.name();
    }

    private static Component statusText(String status) {
        if (status.isEmpty()) {
            return Component.empty();
        }
        // The server sends neutral state codes; each known code has its own key, any other text shows as-is.
        String key = switch (status) {
            case "idle" -> "friendai.roster.status.idle";
            case "working" -> "friendai.roster.status.working";
            case "paused" -> "friendai.roster.status.paused";
            case "unavailable" -> "friendai.roster.status.unavailable";
            default -> null;
        };
        return key == null ? Component.literal(status) : Component.translatable(key);
    }

    private String nameAt(int index) {
        return index >= 0 && index < drawnNames.size() ? drawnNames.get(index) : null;
    }

    private boolean nameClipped(int index) {
        return index >= 0 && index < drawnClipped.length && drawnClipped[index];
    }

    @Override
    public boolean scroll(double x, double y, double amount) {
        return view.contains(x, y) && view.scroll(amount);
    }

    /**
     * The list's pointer and keyboard surface. The tab paints the rows itself; this widget only maps a click or an
     * arrow key to a row, draws the focus ring when the keyboard is on it, and carries the full-name tooltip of a row
     * whose name does not fit.
     */
    private final class RosterList extends AbstractWidget {
        RosterList(int x, int y, int width, int height) {
            super(x, y, width, height, Component.translatable("friendai.menu.tab.roster"));
        }

        @Override
        public void onClick(MouseButtonEvent event, boolean doubleClick) {
            int index = rowAt(event.y());
            if (index >= 0) {
                clickRow(index);
            }
        }

        @Override
        public boolean keyPressed(KeyEvent event) {
            if (event.isUp()) {
                moveSelection(-1);
                return true;
            }
            if (event.isDown()) {
                moveSelection(1);
                return true;
            }
            return super.keyPressed(event);
        }

        @Override
        public void playDownSound(SoundManager sounds) {}

        @Override
        protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            // The screen draws this widget after the tab, so the ring sits on top of the painted rows.
            if (isFocused() && getHeight() > 0) {
                Ui.border(g, getX(), getY(), getWidth(), getHeight(), Ui.ACCENT);
            }
            int index = rowAt(mouseY);
            String full = nameAt(index);
            setTooltip(full != null && nameClipped(index) ? Tooltip.create(Component.literal(full)) : null);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {
            output.add(NarratedElementType.TITLE, Component.translatable("friendai.menu.tab.roster"));
            output.add(
                    NarratedElementType.USAGE,
                    Component.translatable(
                            isFocused() ? "narration.button.usage.focused" : "narration.button.usage.hovered"));
        }
    }
}
