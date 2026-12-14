package dev.friendai.presentation.layout;

import java.util.ArrayList;
import java.util.List;

/**
 * The companion strip: one tab per companion across the top of the menu, with paging and creation on the right.
 * Pure arithmetic, no drawing.
 *
 * <p>Tabs start on the left and share the available space up to {@link #MAX_TAB_WIDTH}. The create button stays at
 * the right edge, even when there are no companions, and the optional paging button sits beside it.
 */
public final class MenuStripLayout {
    public static final int HEIGHT = 20;
    public static final int GAP = 2;
    public static final int PLUS_WIDTH = 20;
    private static final int PAGE_WIDTH = 20;
    /** The target minimum for named tabs. */
    public static final int MIN_TAB_WIDTH = 44;

    public static final int MAX_TAB_WIDTH = 120;
    /** At most this many tabs share the row; the rest are reached by paging the strip. */
    public static final int MAX_VISIBLE_TABS = 10;

    private MenuStripLayout() {}

    public record Rect(int x, int y, int width, int height) {
        public int right() {
            return x + width;
        }
    }

    /**
     * The tab rectangles in display order, the optional overflow square, the create button and the index of the
     * first tab shown.
     */
    public record Row(List<Rect> tabs, Rect overflow, Rect plus, int firstTab, int visibleTabs) {
        /** Whether this row leaves companions out and offers a square that pages to them. */
        public boolean pages() {
            return overflow != null;
        }
    }

    /** How many tabs of {@link #MIN_TAB_WIDTH} fit beside the create button in a {@code width} column. */
    public static int capacity(int width) {
        return tabCapacity(width - PLUS_WIDTH - GAP);
    }

    private static int tabCapacity(int available) {
        return Math.max(0, Math.min(MAX_VISIBLE_TABS, (available + GAP) / (MIN_TAB_WIDTH + GAP)));
    }

    private static int visibleTabs(int available, int tabCount, boolean pages) {
        return pages ? Math.max(1, tabCapacity(available - PAGE_WIDTH - GAP)) : tabCount;
    }

    /**
     * Lays the strip out for {@code tabCount} companions in a {@code width} column.
     *
     * @param firstTab the first tab to show; the row backs up so it always ends on the owner's last companion and
     *     never leaves the row half empty
     */
    public static Row arrange(int x, int y, int width, int tabCount, int firstTab) {
        int plusWidth = Math.min(PLUS_WIDTH, width);
        Rect plus = new Rect(x + width - plusWidth, y, plusWidth, HEIGHT);
        int capacity = capacity(width);
        if (capacity <= 0 || tabCount <= 0) {
            return new Row(List.of(), null, plus, 0, 0);
        }
        boolean pages = tabCount > capacity;
        int available = plus.x() - x - GAP;
        int visible = visibleTabs(available, tabCount, pages);
        int start = Math.max(0, Math.min(firstTab, tabCount - visible));
        Rect overflow = pages ? new Rect(plus.x() - GAP - PAGE_WIDTH, y, PAGE_WIDTH, HEIGHT) : null;
        int tabSpace = pages ? overflow.x() - x - GAP : available;
        int tabWidth = Math.min(MAX_TAB_WIDTH, (tabSpace - (visible - 1) * GAP) / visible);
        List<Rect> tabs = new ArrayList<>(visible);
        int cursor = x;
        for (int i = 0; i < visible; i++) {
            tabs.add(new Rect(cursor, y, tabWidth, HEIGHT));
            cursor += tabWidth + GAP;
        }
        return new Row(List.copyOf(tabs), overflow, plus, start, visible);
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
        int next = index < firstTab ? index : Math.max(firstTab, index - visibleTabs + 1);
        return Math.max(0, Math.min(next, maxStart));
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
        int visible = visibleTabs(width - PLUS_WIDTH - GAP, tabCount, tabCount > capacity);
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
