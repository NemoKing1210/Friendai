package dev.friendai.client.ui;

import dev.friendai.client.ui.RosterSource.RosterEntry;
import dev.friendai.presentation.layout.MenuStripLayout;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

/**
 * The strip across the top of the companion menu: one tab per companion, in roster order, and a {@code +} that
 * creates one. The screen owns the plus button as a widget; this class draws the tabs and maps a click to a roster
 * index, so the strip stays a projection of {@link RosterSource} plus {@link MenuStripLayout} geometry.
 *
 * <p>When the owner has more companions than the row can show, the last slot is a square with "»" that pages the
 * strip: it advances by a page and wraps to the first when the last companion is already shown. The selected
 * companion is always paged into view, so its tab is on screen whatever page the owner last looked at.
 *
 * <p>The strip is only drawn when the connection negotiated the roster; without it the menu shows the primary
 * companion exactly as it did before the strip existed, and no tab is drawn.
 */
final class CompanionStrip {
    private static final int DOT = 5;
    private static final int PAD = 6;
    private static final int TEXT_HEIGHT = 8;
    private static final String OVERFLOW_LABEL = "»";

    private final RosterSource source;
    private boolean firstRequested;
    private String lastCursor = "";
    /** The failure the strip already shows; a cleared one lets the failed page be asked for once more. */
    private String errorSeen = "";
    /** The selection last paged into view, so a manual page turn is not undone on the next tick. */
    private String automaticSelection;
    /** Set when a create or dismissal changed the membership, so the whole first page is fetched again. */
    private boolean reloadRequested;

    private MenuStripLayout.Row row;
    private int left;
    private int top;
    private int width;
    private int firstTab;
    private int rowCount = -1;

    CompanionStrip(RosterSource source) {
        this.source = source;
    }

    boolean supported() {
        return source.supported();
    }

    /** Recomputes the row for the window's content column and asks for the page the strip needs. */
    void layout(int left, int top, int width) {
        if (!supported()) {
            return;
        }
        this.left = left;
        this.top = top;
        this.width = width;
        rebuild();
        ensurePage();
    }

    /** Rebuilds the row from the current entries and page, keeping the whole strip inside its column. */
    private void rebuild() {
        int count = source.entries().size();
        rowCount = count;
        // The page the owner asked for is the page drawn: arrange() is the only bound on it, so a turn to the last
        // page survives instead of being pulled back a tab short by a second, slightly smaller clamp.
        row = MenuStripLayout.arrange(left, top, width, count, firstTab);
        firstTab = row.firstTab();
    }

    /**
     * Re-lays the row when a page added or removed companions; a page that changed the count also asks for the page
     * after the last loaded one, so the strip fills as the server sends more.
     */
    void refresh() {
        if (!supported() || row == null) {
            return;
        }
        if (rowCount != source.entries().size()) {
            rebuild();
        }
        ensurePage();
    }

    /**
     * Asks for the first page again because the membership changed under the strip — a companion was created or
     * dismissed. The new request supersedes any page already in flight, so a stale page from the old membership is
     * dropped and the new or removed tab shows without waiting for a page turn. A connection failure holds the
     * reload until it clears, like every other request the strip makes, so a dead connection cannot spin.
     */
    void reload() {
        reloadRequested = true;
        ensurePage();
    }

    /**
     * Asks for the first page once, then for the page after the last loaded companion whenever every loaded tab is
     * shown and the server said there is more. A failure holds the requests until it clears, so a dead connection
     * cannot spin. A creation or dismissal changes the roster's revision, and a continuation that finds it changed
     * asks for the whole first page again instead of appending rows from two memberships.
     */
    private void ensurePage() {
        if (source.errorKey().isPresent()) {
            errorSeen = source.errorKey().orElse("");
            return;
        }
        if (!errorSeen.isEmpty()) {
            // The failure cleared: allow the failed cursor, or the first page, to be asked for once more.
            errorSeen = "";
            firstRequested = false;
            lastCursor = "";
        }
        if (reloadRequested) {
            // A first page replaces the whole membership, so asking for it now is what makes a create or dismissal
            // visible even while the page it supersedes is still in flight.
            reloadRequested = false;
            firstRequested = true;
            lastCursor = "";
            source.requestPage(null);
            return;
        }
        if (source.loading()) {
            return;
        }
        if (source.restartRequired()) {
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
        // More tabs are asked for only while the row's page ends on the last loaded companion and the server said
        // there are more; a loaded page that already covers the window costs no request.
        if (!source.hasMore()) {
            return;
        }
        if (row != null && row.firstTab() + row.visibleTabs() >= entries.size()) {
            String cursor = entries.getLast().id();
            if (!cursor.equals(lastCursor)) {
                lastCursor = cursor;
                source.requestPage(cursor);
            }
        }
    }

    /** Selects the first companion when nothing is selected yet and the first page has arrived. */
    void selectFirstIfNone() {
        if (!source.supported()
                || source.selectedId() != null
                || source.entries().isEmpty()) {
            return;
        }
        source.select(source.entries().getFirst().id());
        automaticSelection = source.entries().getFirst().id();
    }

    /**
     * Pages the selected companion into view once per selection: a tab already on screen keeps the row where it is, so
     * the strip never jumps under the owner's pointer. Paging again every tick would undo a page turn the owner made
     * with the overflow square, because the selection stays on the tab they paged away from.
     *
     * <p>Only an automatic selection is paged into view. Clicking a tab does not page the row, so clicking one beside
     * the overflow square still selects it instead of turning the page out from under the click.
     */
    void revealSelection() {
        if (row == null) {
            return;
        }
        String selected = source.selectedId();
        if (selected == null || selected.equals(automaticSelection)) {
            return;
        }
        List<RosterEntry> entries = source.entries();
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).id().equals(selected)) {
                automaticSelection = selected;
                int next = MenuStripLayout.pageFor(row.firstTab(), row.visibleTabs(), entries.size(), i);
                if (next != row.firstTab()) {
                    firstTab = next;
                    rebuild();
                }
                return;
            }
        }
    }

    /** Selects the tab under the pointer; returns false when the click missed every tab. */
    boolean click(double mouseX, double mouseY) {
        if (row == null || mouseY < top || mouseY >= top + MenuStripLayout.HEIGHT) {
            return false;
        }
        int index = MenuStripLayout.tabAt(row, mouseX);
        List<RosterEntry> entries = source.entries();
        if (index < 0 || index >= entries.size()) {
            return false;
        }
        source.select(entries.get(index).id());
        // A click picks a tab the owner can already see, so the row must not page to keep the selection on screen.
        automaticSelection = entries.get(index).id();
        return true;
    }

    /** Pages the strip when the click landed on the overflow square; true when a page was turned. */
    boolean clickOverflow(double mouseX, double mouseY) {
        if (row == null || !row.pages() || !MenuStripLayout.hitsOverflow(row, mouseX, mouseY)) {
            return false;
        }
        int next = MenuStripLayout.nextPage(
                row.firstTab(), row.visibleTabs(), source.entries().size());
        if (next == row.firstTab()) {
            return false;
        }
        firstTab = next;
        rebuild();
        ensurePage();
        return true;
    }

    /** The plus's rectangle, so the screen can put a real widget there; null when the strip is not drawn. */
    MenuStripLayout.Rect plus() {
        return row == null ? null : row.plus();
    }

    /** The overflow square's rectangle, so the screen can make it a real widget; null when every tab is shown. */
    MenuStripLayout.Rect overflow() {
        return row == null ? null : row.overflow();
    }

    /** Whether another companion fits the owner's quota. */
    boolean canCreate() {
        return source.canCreate();
    }

    /** Draws the tabs, the overflow square and the selected tab's underline. The plus is a widget and draws itself. */
    void render(GuiGraphicsExtractor g, Font font, int mouseX, int mouseY) {
        if (!supported() || row == null) {
            return;
        }
        List<RosterEntry> entries = source.entries();
        if (entries.isEmpty()) {
            drawEmptyLine(g, font);
            return;
        }
        String selectedId = source.selectedId();
        for (int i = 0; i < row.tabs().size() && row.firstTab() + i < entries.size(); i++) {
            MenuStripLayout.Rect tab = row.tabs().get(i);
            RosterEntry entry = entries.get(row.firstTab() + i);
            boolean current = entry.id().equals(selectedId);
            drawTab(g, font, tab, entry, current, mouseX, mouseY);
        }
        MenuStripLayout.Rect overflow = row.overflow();
        if (overflow != null) {
            boolean hovered = hovered(overflow, mouseX, mouseY);
            Ui.card(
                    g,
                    overflow.x(),
                    overflow.y(),
                    overflow.width(),
                    overflow.height(),
                    hovered ? Ui.CARD_HOVER : Ui.CARD,
                    Ui.BORDER);
            Ui.text(
                    g,
                    font,
                    OVERFLOW_LABEL,
                    overflow.x() + (overflow.width() - font.width(OVERFLOW_LABEL)) / 2,
                    overflow.y() + (overflow.height() - TEXT_HEIGHT) / 2,
                    hovered ? Ui.TEXT : Ui.DIM);
        }
    }

    private void drawEmptyLine(GuiGraphicsExtractor g, Font font) {
        Component message = source.errorKey().isPresent()
                ? Component.translatable(source.errorKey().orElse("friendai.roster.error"))
                : Component.translatable(source.loading() ? "friendai.roster.loading" : "friendai.roster.empty");
        Ui.text(
                g,
                font,
                Ui.clip(font, message.getString(), Math.max(1, row.plus().x() - left - 4)),
                left + 2,
                top + 6,
                source.errorKey().isPresent() ? Ui.BAD : Ui.DIM);
    }

    private void drawTab(
            GuiGraphicsExtractor g,
            Font font,
            MenuStripLayout.Rect tab,
            RosterEntry entry,
            boolean current,
            int mouseX,
            int mouseY) {
        boolean hovered = hovered(tab, mouseX, mouseY);
        Ui.card(
                g,
                tab.x(),
                tab.y(),
                tab.width(),
                tab.height(),
                current || hovered ? Ui.CARD_HOVER : Ui.CARD,
                current ? Ui.ACCENT : Ui.BORDER);
        if (current) {
            g.fill(tab.x(), tab.y() + tab.height() - 2, tab.right(), tab.y() + tab.height(), Ui.ACCENT);
        }
        Ui.dot(g, tab.x() + PAD, tab.y() + (tab.height() - DOT) / 2, DOT, entry.present() ? Ui.GOOD : Ui.DIM);
        String name = entry.name().isBlank() ? entry.id() : entry.name();
        Ui.text(
                g,
                font,
                Ui.clip(font, name, Math.max(1, tab.width() - 2 * PAD - DOT - 4)),
                tab.x() + PAD + DOT + 4,
                tab.y() + (tab.height() - TEXT_HEIGHT) / 2,
                current ? Ui.ACCENT : Ui.TEXT);
    }

    /** The hovered tab's full name and state, or null; the screen shows it as a tooltip. */
    Component tooltipAt(int mouseX, int mouseY) {
        if (row == null || mouseY < top || mouseY >= top + MenuStripLayout.HEIGHT) {
            return null;
        }
        int index = MenuStripLayout.tabAt(row, mouseX);
        List<RosterEntry> entries = source.entries();
        if (index < 0 || index >= entries.size()) {
            return null;
        }
        RosterEntry entry = entries.get(index);
        String name = entry.name().isBlank() ? entry.id() : entry.name();
        String state = entry.status().isEmpty()
                ? Component.translatable(entry.present() ? "friendai.roster.present" : "friendai.roster.absent")
                        .getString()
                : Component.translatable(statusKey(entry.status())).getString();
        return Component.literal(name + " — " + state);
    }

    private static boolean hovered(MenuStripLayout.Rect rect, int mouseX, int mouseY) {
        return mouseX >= rect.x() && mouseX < rect.right() && mouseY >= rect.y() && mouseY < rect.y() + rect.height();
    }

    private static String statusKey(String status) {
        return switch (status) {
            case "idle" -> "friendai.roster.status.idle";
            case "working" -> "friendai.roster.status.working";
            case "paused" -> "friendai.roster.status.paused";
            case "unavailable" -> "friendai.roster.status.unavailable";
            default -> "friendai.roster.absent";
        };
    }
}
