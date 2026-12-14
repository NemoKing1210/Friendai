package dev.friendai.presentation.layout;

import java.util.ArrayList;
import java.util.List;

/**
 * The companion strip: one tab per companion across the top of the menu, with a create button at its end. Pure
 * arithmetic, no drawing.
 *
 * <p>Widths work outward from what never moves: the create button keeps its square, each tab takes an equal share of
 * what is left, and a tab narrower than {@link #MIN_TAB_WIDTH} is dropped from the row rather than squeezed to
 * unreadable. When the owner has more companions than the row can show, the last slot is a square that pages the strip
 * instead of an unreadable tab; the screen turns that square into the control that advances the strip and wraps back to
 * the first page. A name longer than its tab is truncated by the caller with the full text in a tooltip, so nothing
 * here measures text.
 */
public final class MenuStripLayout {
    public static final int HEIGHT = 20;
    public static final int GAP = 2;
    public static final int PLUS_WIDTH = 20;
    /** Below this a tab shows no readable name, so the visible tabs are cut and the row pages instead. */
    public static final int MIN_TAB_WIDTH = 44;
    /** At most this many tabs share the row; the rest are reached by paging the strip. */
    public static final int MAX_VISIBLE_TABS = 10;

    private MenuStripLayout() {}

    public record Rect(int x, int y, int width, int height) {
        public int right() {
            return x + width;
        }
    }

    /**
     * One row: the tab rectangles in display order, the overflow square (null when every companion is shown), the
     * create button, and the index of the first tab shown. The row is centred in {@code width} at {@code y}.
     */
    public record Row(List<Rect> tabs, Rect overflow, Rect plus, int firstTab, int visibleTabs) {
        /** Whether this row leaves companions out and offers a square that pages to them. */
        public boolean pages() {
            return overflow != null;
        }
    }

    /** How many tabs of {@link #MIN_TAB_WIDTH} fit beside the create button in a {@code width} column. */
    public static int capacity(int width) {
        int available = width - PLUS_WIDTH - GAP;
        return Math.max(0, Math.min(MAX_VISIBLE_TABS, (available + GAP) / (MIN_TAB_WIDTH + GAP)));
    }

    /**
     * Lays the strip out for {@code tabCount} companions in a {@code width} column.
     *
     * @param firstTab the first tab to show; the row backs up so it always ends on the owner's last companion and
     *     never leaves the row half empty
     */
    public static Row arrange(int x, int y, int width, int tabCount, int firstTab) {
        int available = width - PLUS_WIDTH - GAP;
        int capacity = capacity(width);
        if (capacity <= 0 || tabCount <= 0) {
            // Nothing fits, or there is nobody to show: the create button still sits at the row's left edge.
            return new Row(List.of(), null, new Rect(x, y, PLUS_WIDTH, HEIGHT), 0, 0);
        }
        boolean pages = tabCount > capacity;
        int visible = pages ? Math.max(1, capacity - 1) : tabCount;
        int start = Math.max(0, Math.min(firstTab, tabCount - visible));
        int slots = visible + (pages ? 1 : 0);
        int tabWidth = (available - (slots - 1) * GAP) / slots;
        int used = slots * tabWidth + (slots - 1) * GAP + GAP + PLUS_WIDTH;
        int left = x + Math.max(0, (width - used) / 2);
        List<Rect> tabs = new ArrayList<>(visible);
        int cursor = left;
        for (int i = 0; i < visible; i++) {
            tabs.add(new Rect(cursor, y, tabWidth, HEIGHT));
            cursor += tabWidth + GAP;
        }
        Rect overflow = null;
        if (pages) {
            overflow = new Rect(cursor, y, tabWidth, HEIGHT);
            cursor += tabWidth + GAP;
        }
        return new Row(List.copyOf(tabs), overflow, new Rect(cursor, y, PLUS_WIDTH, HEIGHT), start, visible);
    }

    /** The tab index a click at {@code clickX} lands on, or -1 for a gap, the overflow square or outside the row. */
    public static int tabAt(Row row, double clickX) {
        for (int i = 0; i < row.tabs().size(); i++) {
            Rect tab = row.tabs().get(i);
            if (clickX >= tab.x() && clickX < tab.right()) {
                return row.firstTab() + i;
            }
        }
        return -1;
    }

    /** Whether a click at ({@code clickX}, {@code clickY}) hits the create button. */
    public static boolean hitsPlus(Row row, double clickX, double clickY) {
        return hits(row.plus(), clickX, clickY);
    }

    /** Whether a click at ({@code clickX}, {@code clickY}) hits the square that pages the strip. */
    public static boolean hitsOverflow(Row row, double clickX, double clickY) {
        return row.overflow() != null && hits(row.overflow(), clickX, clickY);
    }

    /**
     * The first tab to show so that tab {@code index} is on screen, moving the row only when it is not. A tab already
     * shown keeps the row where it is, so the strip does not jump under the owner's click.
     */
    public static int pageFor(int firstTab, int visibleTabs, int tabCount, int index) {
        if (visibleTabs <= 0 || tabCount <= 0) {
            return 0;
        }
        if (visibleTabs >= tabCount) {
            return 0;
        }
        int maxStart = tabCount - visibleTabs;
        if (index >= firstTab && index < firstTab + visibleTabs) {
            return Math.max(0, Math.min(firstTab, maxStart));
        }
        return Math.max(0, Math.min(index - visibleTabs + 1, maxStart));
    }

    /**
     * The largest first tab that still ends the row on the owner's last companion: a row starting later would show a
     * half-empty page past the end, so paging backs up to here.
     */
    public static int maxStart(int width, int tabCount) {
        int capacity = capacity(width);
        if (capacity <= 0 || tabCount <= 0) {
            return 0;
        }
        int visible = tabCount > capacity ? Math.max(1, capacity - 1) : tabCount;
        return Math.max(0, tabCount - visible);
    }

    /**
     * The first tab the next page shows: the row advances by one page, stops at {@link #maxStart} so the last page
     * ends on the last companion, and wraps to the first page from there. {@link #arrange} backs a page up by the
     * same rule, so the page a turn asks for is the page that is drawn and every companion is reachable.
     */
    public static int nextPage(int firstTab, int visibleTabs, int tabCount) {
        if (visibleTabs <= 0 || tabCount <= visibleTabs) {
            return 0;
        }
        int maxStart = tabCount - visibleTabs;
        if (firstTab >= maxStart) {
            return 0;
        }
        return Math.min(firstTab + visibleTabs, maxStart);
    }

    private static boolean hits(Rect rect, double clickX, double clickY) {
        return clickX >= rect.x() && clickX < rect.right() && clickY >= rect.y() && clickY < rect.y() + rect.height();
    }
}
