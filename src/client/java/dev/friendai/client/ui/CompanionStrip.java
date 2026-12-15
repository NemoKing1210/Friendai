package dev.friendai.client.ui;

import dev.friendai.client.ui.RosterSource.RosterEntry;
import dev.friendai.presentation.layout.MenuStripLayout;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

/** Lays out the roster strip and fetches more entries as the player pages through it. */
final class CompanionStrip {
    record Tab(
            MenuStripLayout.Rect rect,
            String id,
            String name,
            boolean present,
            String status,
            boolean selected,
            boolean leader) {
        /** A tab from before the leader mark existed; it is simply not the leader. */
        Tab(MenuStripLayout.Rect rect, String id, String name, boolean present, String status, boolean selected) {
            this(rect, id, name, present, status, selected, false);
        }

        Component tooltip() {
            String state = status.isEmpty()
                    ? (present ? "friendai.roster.present" : "friendai.roster.absent")
                    : statusKey(status);
            return Component.literal(name + (leader ? " \u2605" : "") + " \u2014 ")
                    .append(Component.translatable(state));
        }
    }

    private final RosterSource source;
    private boolean firstRequested;
    private String lastCursor = "";
    private static final int RETRY_TICKS = 40;
    private int retryTicks;
    /** The selection last paged into view, so a manual page turn is not undone on the next tick. */
    private String automaticSelection;

    private String preferredSelection;
    /** Set when a create or dismissal changed the membership, so the whole first page is fetched again. */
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

    void reopen(String preferredSelection) {
        this.preferredSelection = preferredSelection;
        firstRequested = false;
        lastCursor = "";
        automaticSelection = null;
        retryTicks = 0;
        row = null;
    }

    /** Recomputes the full-width row and asks for the page the strip needs. */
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
        if (source.loading() || source.errorKey().isPresent()) {
            // A rate-limited roster request can be dropped without a response.
            if (++retryTicks >= RETRY_TICKS) reload();
            return;
        }
        retryTicks = 0;
        ensurePage();
    }

    /** Supersedes any page requested before a membership change. */
    void reload() {
        firstRequested = true;
        lastCursor = "";
        retryTicks = 0;
        source.requestPage(null);
    }

    /**
     * Asks for the first page once, then for the page after the last loaded companion whenever every loaded tab is
     * shown and the server said there is more. A failure holds the requests until it clears, so a dead connection
     * cannot spin. A creation or dismissal changes the roster's revision, and a continuation that finds it changed
     * asks for the whole first page again instead of appending rows from two memberships.
     */
    private void ensurePage() {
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
        String selected = source.selectedId();
        if (row != null
                && (preferredSelection != null
                        || (selected != null
                                && entries.stream()
                                        .noneMatch(entry -> entry.id().equals(selected)))
                        || row.firstTab() + row.visibleTabs() >= entries.size())) {
            String cursor = entries.getLast().id();
            if (!cursor.equals(lastCursor)) {
                lastCursor = cursor;
                source.requestPage(cursor);
            }
        }
    }

    String selectedId() {
        return source.selectedId();
    }

    /** Restores the tab after a child screen closes, or opens the first available companion. */
    void selectFirstIfNone() {
        if (source.selectedId() != null || source.entries().isEmpty()) return;
        if (preferredSelection != null) {
            for (RosterEntry entry : source.entries()) {
                if (preferredSelection.equals(entry.id())) {
                    source.select(preferredSelection);
                    preferredSelection = null;
                    revealSelection();
                    return;
                }
            }
            if (source.hasMore()) return;
            preferredSelection = null;
        }
        source.select(source.entries().getFirst().id());
        revealSelection();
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

    void select(String id) {
        source.select(id);
        automaticSelection = id;
    }

    boolean nextPage() {
        return row != null
                && showPage(MenuStripLayout.nextPage(
                        row.firstTab(), row.visibleTabs(), source.entries().size()));
    }

    void pageByWheel(double scroll) {
        if (row == null) return;
        if (scroll < 0) nextPage();
        else showPage(Math.max(0, row.firstTab() - row.visibleTabs()));
    }

    private boolean showPage(int next) {
        if (row.firstTab() == next) return false;
        firstTab = next;
        rebuild();
        ensurePage();
        return true;
    }

    MenuStripLayout.Rect plus() {
        return row.plus();
    }

    MenuStripLayout.Rect overflow() {
        return row.overflow();
    }

    boolean canCreate() {
        return !source.loading() && source.errorKey().isEmpty() && source.canCreate();
    }

    boolean atLimit() {
        return !source.canCreate();
    }

    List<Tab> visibleTabs() {
        List<RosterEntry> entries = source.entries();
        List<Tab> tabs = new ArrayList<>(row.visibleTabs());
        for (int i = 0; i < row.tabs().size() && row.firstTab() + i < entries.size(); i++) {
            RosterEntry entry = entries.get(row.firstTab() + i);
            String name = entry.name().isBlank() ? entry.id() : entry.name();
            tabs.add(new Tab(
                    row.tabs().get(i),
                    entry.id(),
                    name,
                    entry.present(),
                    entry.status(),
                    entry.id().equals(source.selectedId()),
                    entry.leader()));
        }
        return tabs;
    }

    void renderMessage(GuiGraphicsExtractor g, Font font) {
        if (!source.entries().isEmpty()) return;
        var error = source.errorKey();
        Component message = Component.translatable(
                error.orElseGet(() -> source.loading() ? "friendai.roster.loading" : "friendai.roster.empty"));
        Ui.text(
                g,
                font,
                Ui.clip(font, message.getString(), Math.max(1, row.plus().x() - left - 4)),
                left + 2,
                top + 6,
                error.isPresent() ? Ui.BAD : Ui.DIM);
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
