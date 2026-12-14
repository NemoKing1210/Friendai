package dev.friendai.presentation.layout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The companion strip: one tab per companion, the create button out of the way of every tab, and honest pages. */
class MenuStripLayoutTest {
    private static final int LEFT = 100;
    private static final int WIDTH = 560;

    private static MenuStripLayout.Row row(int tabs, int first) {
        return MenuStripLayout.arrange(LEFT, 30, WIDTH, tabs, first);
    }

    @Test
    void theCreateButtonStaysAtTheRightWhenTheRosterChanges() {
        MenuStripLayout.Rect create = row(0, 0).plus();

        assertEquals(LEFT + WIDTH, create.right());
        assertEquals(create, row(1, 0).plus());
        assertEquals(create, row(30, 0).plus());
    }

    @Test
    void oneTabAndTheCreateButtonFitSideBySide() {
        MenuStripLayout.Row row = row(1, 0);

        assertEquals(1, row.tabs().size());
        assertEquals(LEFT, row.tabs().getFirst().x());
        assertTrue(row.tabs().getFirst().width() <= MenuStripLayout.MAX_TAB_WIDTH);
        assertEquals(MenuStripLayout.PLUS_WIDTH, row.plus().width());
        assertTrue(row.plus().x() >= row.tabs().getFirst().right(), "the create button never overlaps a tab");
        assertEquals(MenuStripLayout.HEIGHT, row.plus().height());
        assertFalse(row.pages(), "one companion needs no overflow square");
    }

    @Test
    void threeTabsShareTheRowWithoutOverlapping() {
        MenuStripLayout.Row row = row(3, 0);

        assertEquals(3, row.tabs().size());
        Set<Integer> lefts = new HashSet<>();
        for (MenuStripLayout.Rect tab : row.tabs()) {
            assertTrue(lefts.add(tab.x()), "two tabs share a left edge");
            assertTrue(tab.width() >= MenuStripLayout.MIN_TAB_WIDTH);
        }
        MenuStripLayout.Rect last = row.tabs().getLast();
        assertTrue(row.plus().x() >= last.right() + MenuStripLayout.GAP);
        assertTrue(row.plus().right() <= LEFT + WIDTH, "the row stays inside its column");
    }

    @Test
    void aCrowdedRowPagesInsteadOfSqueezingTabsToNothing() {
        MenuStripLayout.Row row = row(30, 0);

        assertTrue(row.pages(), "thirty companions cannot share one row");
        assertTrue(row.visibleTabs() < 30);
        for (MenuStripLayout.Rect tab : row.tabs()) {
            assertTrue(tab.width() >= MenuStripLayout.MIN_TAB_WIDTH, "a shown tab stays readable");
        }
        assertEquals(row.plus().height(), row.overflow().width());
        assertEquals(row.plus().x() - MenuStripLayout.GAP, row.overflow().right());
    }

    @Test
    void theCreateButtonKeepsItsSquareWhenNoTabFits() {
        MenuStripLayout.Row row = MenuStripLayout.arrange(LEFT, 30, 30, 4, 0);

        assertEquals(0, row.tabs().size());
        assertEquals(MenuStripLayout.PLUS_WIDTH, row.plus().width());
        assertTrue(row.plus().right() <= LEFT + 30);
    }

    @Test
    void aCompactRowKeepsOneReadableTabAndBothControls() {
        MenuStripLayout.Row row = MenuStripLayout.arrange(LEFT, 30, 88, 8, 7);

        assertEquals(7, row.firstTab());
        assertEquals(1, row.visibleTabs());
        assertEquals(MenuStripLayout.MIN_TAB_WIDTH, row.tabs().getFirst().width());
        assertTrue(row.tabs().getFirst().right() < row.overflow().x());
        assertEquals(LEFT + 88, row.plus().right());
    }

    @Test
    void aPagedRowShowsTheNextTabsAndMapsClicksBack() {
        MenuStripLayout.Row first = row(30, 0);
        MenuStripLayout.Row next = row(30, first.visibleTabs());

        assertEquals(first.visibleTabs(), next.firstTab());
        MenuStripLayout.Rect second = next.tabs().get(1);
        assertEquals(next.firstTab() + 1, MenuStripLayout.tabAt(next, second.x() + 1));
        assertEquals(-1, MenuStripLayout.tabAt(next, next.plus().x()));
        assertTrue(
                MenuStripLayout.hitsPlus(next, next.plus().x() + 1, next.plus().y() + 1));
        assertFalse(MenuStripLayout.hitsPlus(
                next, next.tabs().getFirst().x(), next.plus().y() + 1));
        assertTrue(MenuStripLayout.hitsOverflow(
                next, next.overflow().x() + 1, next.overflow().y() + 1));
    }

    @Test
    void theLastCompanionIsReachedWithoutScrollingPastIt() {
        MenuStripLayout.Row row = row(12, 9);

        assertEquals(12, row.firstTab() + row.visibleTabs(), "the last companion is shown");
        assertTrue(row.firstTab() >= 0);
    }

    @Test
    void pagingToAShownTabLeavesTheRowWhereItIs() {
        int visible = row(30, 0).visibleTabs();

        assertEquals(4, MenuStripLayout.pageFor(4, visible, 30, 4), "the first shown tab keeps the page");
        assertEquals(4, MenuStripLayout.pageFor(4, visible, 30, 4 + visible - 1), "the last shown tab too");
    }

    @Test
    void pagingToAHiddenTabMovesOnlyAsFarAsItMust() {
        int visible = row(30, 0).visibleTabs();

        assertEquals(0, MenuStripLayout.pageFor(visible, visible, 30, 0), "a tab to the left pages back to the start");
        assertEquals(3, MenuStripLayout.pageFor(4, visible, 30, 3), "the previous tab shifts the row by one");
        assertEquals(1, MenuStripLayout.pageFor(0, visible, 30, visible), "the next tab shifts the row by one");
        assertEquals(
                30 - visible, MenuStripLayout.pageFor(0, visible, 30, 29), "the last page ends on the last companion");
    }

    @Test
    void aTurnShowsTheNextPageAndTheRowDrawsExactlyWhatItAskedFor() {
        int visible = row(30, 0).visibleTabs();

        int next = MenuStripLayout.nextPage(0, visible, 30);
        assertEquals(visible, next, "one turn advances by one page");
        assertEquals(
                next,
                MenuStripLayout.arrange(LEFT, 30, WIDTH, 30, next).firstTab(),
                "the page a turn asks for is the page the row draws");
    }

    @Test
    void theLastPageEndsOnTheLastCompanionBeforeWrapping() {
        int visible = row(30, 0).visibleTabs();
        int maxStart = MenuStripLayout.maxStart(WIDTH, 30);

        assertEquals(30 - visible, maxStart, "the row never starts on a half-empty page past the end");
        assertEquals(maxStart, MenuStripLayout.nextPage(18, visible, 30), "a turn stops on the last page, not past it");
        assertEquals(
                0, MenuStripLayout.nextPage(maxStart, visible, 30), "the turn after the last page wraps to the first");
        assertEquals(30, row(30, maxStart).firstTab() + row(30, maxStart).visibleTabs());
    }

    @Test
    void everyCompanionIsReachableWithinOneCycleOfTurns() {
        int visible = row(30, 0).visibleTabs();
        Set<Integer> shown = new HashSet<>();
        int start = 0;
        for (int turn = 0; turn < 30; turn++) {
            MenuStripLayout.Row page = MenuStripLayout.arrange(LEFT, 30, WIDTH, 30, start);
            for (int i = 0; i < page.visibleTabs(); i++) {
                shown.add(page.firstTab() + i);
            }
            start = MenuStripLayout.nextPage(page.firstTab(), page.visibleTabs(), 30);
            if (start == 0) {
                break;
            }
        }
        assertEquals(30, shown.size(), "every companion appears on some page of one cycle");
    }
}
