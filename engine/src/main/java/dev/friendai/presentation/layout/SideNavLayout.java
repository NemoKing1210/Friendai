package dev.friendai.presentation.layout;

import java.util.ArrayList;
import java.util.List;

/**
 * Where the companion menu puts its window, its navigation rail and the selected tab's content. One window:
 * a companion strip above a rail of pages and the selected page, a title above the window and the Done
 * button below. Pure arithmetic, no drawing.
 *
 * <p>Responsive rules, in order: the window never grows past {@link #MAX_WINDOW_WIDTH} nor past the screen; the
 * rail goes compact when the content would fall below {@link #MIN_CONTENT_WIDTH}; entries shrink once when the
 * height cannot hold them at full size and the rail scrolls when even that is not enough, so an entry is never
 * silently dropped.
 */
public final class SideNavLayout {
    public static final int MARGIN_X = 14;
    /** The title sits above the window, on the dimmed world. */
    public static final int WINDOW_TOP = 24;
    /** Space below the window for the Done button: 8 above it, 20 high, 8 to the screen edge. */
    public static final int BOTTOM_RESERVE = 36;

    public static final int PAD = 8;
    private static final int STRIP_GAP = 5;

    public static final int RAIL_WIDTH = 124;
    public static final int COMPACT_RAIL_WIDTH = 68;
    public static final int GAP = 8;
    /** Below this the content column stops being usable, so the rail gives up width instead. */
    public static final int MIN_CONTENT_WIDTH = 300;
    /** 560 content + 124 rail + 8 gap + 2 x 8 pad: the widest the window ever gets. */
    public static final int MAX_WINDOW_WIDTH = 708;

    public static final int ENTRY_HEIGHT = 20;
    public static final int ENTRY_GAP = 2;
    public static final int COMPACT_ENTRY_HEIGHT = 16;
    public static final int COMPACT_ENTRY_GAP = 1;
    /** The last compression step before the rail scrolls: ten entries and their separator fit the smallest window. */
    public static final int MIN_ENTRY_HEIGHT = 14;

    public static final int MIN_ENTRY_GAP = 1;
    public static final int SEPARATOR = 6;
    public static final int COMPACT_SEPARATOR = 4;
    public static final int MIN_SEPARATOR = 3;

    private SideNavLayout() {}

    public record Rect(int x, int y, int width, int height) {
        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }
    }

    /** One rail entry's rectangle. */
    public record Slot(int x, int y, int width, int height) {}

    /**
     * The rail column. {@code slots} are the entries at the top scroll position; a screen showing another
     * position moves them up by that many pixels. {@code separatorY} is -1 when every entry is the owner's.
     */
    public record Rail(Rect box, int contentHeight, int maxScroll, int entryHeight, List<Slot> slots, int separatorY) {}

    /** The window, the optional companion strip and the columns for the rail and selected page. */
    public record Layout(Rect window, Rail rail, Rect content, boolean compact, Rect strip) {}

    /**
     * Lays the menu out in a {@code screenWidth} x {@code screenHeight} GUI rectangle.
     *
     * @param entryCount how many tabs are shown (owner tabs, then the operator ones)
     * @param operatorStart the index of the first operator tab, or -1 when there is none
     */
    public static Layout arrange(int screenWidth, int screenHeight, int entryCount, int operatorStart) {
        return arrange(screenWidth, screenHeight, entryCount, operatorStart, false);
    }

    /** Reserves the full top row for companion tabs when the connection supports the roster. */
    public static Layout arrange(
            int screenWidth, int screenHeight, int entryCount, int operatorStart, boolean hasStrip) {
        int windowWidth = Math.max(1, Math.min(screenWidth - 2 * MARGIN_X, MAX_WINDOW_WIDTH));
        int windowHeight = Math.max(1, screenHeight - WINDOW_TOP - BOTTOM_RESERVE);
        int windowX = (screenWidth - windowWidth) / 2;
        Rect window = new Rect(windowX, WINDOW_TOP, windowWidth, windowHeight);

        int railWidth = RAIL_WIDTH;
        if (windowWidth - 2 * PAD - railWidth - GAP < MIN_CONTENT_WIDTH) {
            railWidth = COMPACT_RAIL_WIDTH;
        }
        int innerX = windowX + PAD;
        int innerY = WINDOW_TOP + PAD;
        int innerWidth = Math.max(1, windowWidth - 2 * PAD);
        Rect strip = hasStrip ? new Rect(innerX, innerY, innerWidth, MenuStripLayout.HEIGHT) : null;
        int bodyY = hasStrip ? strip.bottom() + STRIP_GAP : innerY;
        int bodyHeight = Math.max(1, window.bottom() - PAD - bodyY);
        int contentWidth = Math.max(1, innerWidth - railWidth - GAP);
        Rect railBox = new Rect(innerX, bodyY, railWidth, bodyHeight);
        Rect content = new Rect(railBox.right() + GAP, bodyY, contentWidth, bodyHeight);

        boolean grouped = operatorStart >= 0 && operatorStart < entryCount;
        int entryHeight = ENTRY_HEIGHT;
        int gap = ENTRY_GAP;
        int separator = grouped ? SEPARATOR : 0;
        int contentHeight = columnHeight(entryCount, entryHeight, gap, separator);
        if (contentHeight > railBox.height()) {
            entryHeight = COMPACT_ENTRY_HEIGHT;
            gap = COMPACT_ENTRY_GAP;
            separator = grouped ? COMPACT_SEPARATOR : 0;
            contentHeight = columnHeight(entryCount, entryHeight, gap, separator);
        }
        if (contentHeight > railBox.height()) {
            entryHeight = MIN_ENTRY_HEIGHT;
            gap = MIN_ENTRY_GAP;
            separator = grouped ? MIN_SEPARATOR : 0;
            contentHeight = columnHeight(entryCount, entryHeight, gap, separator);
        }
        int maxScroll = Math.max(0, contentHeight - railBox.height());

        List<Slot> slots = new ArrayList<>(entryCount);
        int y = railBox.y();
        for (int i = 0; i < entryCount; i++) {
            if (i > 0) {
                y += gap;
                if (grouped && i == operatorStart) {
                    y += separator;
                }
            }
            slots.add(new Slot(railBox.x(), y, railWidth, entryHeight));
            y += entryHeight;
        }

        int separatorY = -1;
        if (grouped && operatorStart > 0 && operatorStart < slots.size()) {
            int previousBottom = slots.get(operatorStart - 1).y() + entryHeight;
            int nextTop = slots.get(operatorStart).y();
            separatorY = previousBottom + (nextTop - previousBottom) / 2;
        }

        Rail rail = new Rail(railBox, contentHeight, maxScroll, entryHeight, List.copyOf(slots), separatorY);
        return new Layout(window, rail, content, railWidth == COMPACT_RAIL_WIDTH, strip);
    }

    private static int columnHeight(int entryCount, int entryHeight, int gap, int separator) {
        if (entryCount <= 0) {
            return 0;
        }
        return entryCount * entryHeight + (entryCount - 1) * gap + separator;
    }
}
