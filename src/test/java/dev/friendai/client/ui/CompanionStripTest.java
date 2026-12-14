package dev.friendai.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.client.ui.RosterSource.RosterEntry;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The strip's paging and reload rules without a game: a page turn is not undone by the selection, every companion is
 * reachable within one cycle of turns, and a creation or dismissal asks for the roster again at once.
 *
 * <p>The row is read through the hover tooltip, which maps a pixel to the tab under it without a click and without
 * moving the selection.
 */
final class CompanionStripTest {
    private static final int LEFT = 100;
    private static final int TOP = 30;
    private static final int WIDTH = 560;

    @Test
    void everyCompanionIsReachableWithinOneCycleOfTurns() {
        FakeRosterSource source = FakeRosterSource.with(30);
        CompanionStrip strip = strip(source);
        Set<String> reachable = new HashSet<>();
        // One cycle of turns reaches every page; the extra pass collects the first page again to prove the wrap.
        for (int turn = 0; turn <= 30; turn++) {
            reachable.addAll(namesOnTheRow(strip));
            if (!turnPage(strip)) break;
        }
        assertEquals(30, reachable.size(), "every companion has a page that shows it");
    }

    @Test
    void aPageTurnIsNotUndoneByTheSelectionOnTheNextTick() {
        FakeRosterSource source = FakeRosterSource.with(30);
        CompanionStrip strip = strip(source);
        // The first page arrives and the strip selects its first tab, as the screen does when the menu opens.
        strip.selectFirstIfNone();
        String selectedTab = source.selectedId();
        String before = firstNameOnTheRow(strip);

        assertTrue(turnPage(strip), "the square turns the page");
        String after = firstNameOnTheRow(strip);

        strip.revealSelection();

        assertEquals(after, firstNameOnTheRow(strip), "the selection must not page the row back to its own tab");
        assertNotEquals(before, after, "the page really turned");
        assertEquals(selectedTab, source.selectedId(), "paging never moves the selection");
    }

    @Test
    void aReloadAsksForTheFirstPageAgainAtOnce() {
        FakeRosterSource source = FakeRosterSource.with(2);
        CompanionStrip strip = strip(source);
        source.requests.clear();

        strip.reload();

        assertEquals(List.of("first"), source.requests, "a creation or dismissal fetches the first page immediately");
    }

    @Test
    void aReloadSupersedesAPageStillInFlight() {
        FakeRosterSource source = FakeRosterSource.with(2);
        CompanionStrip strip = strip(source);
        source.loading = true;
        source.requests.clear();

        strip.reload();

        assertEquals(
                List.of("first"),
                source.requests,
                "a page from the membership before the change must not be applied over the new one");
    }

    private static CompanionStrip strip(FakeRosterSource source) {
        CompanionStrip strip = new CompanionStrip(source);
        strip.layout(LEFT, TOP, WIDTH);
        return strip;
    }

    private static boolean turnPage(CompanionStrip strip) {
        var overflow = strip.overflow();
        if (overflow == null) return false;
        return strip.clickOverflow(overflow.x() + 1, overflow.y() + 1);
    }

    /** Every companion name the tooltip maps to across the row's tabs, without clicking anything. */
    private static Set<String> namesOnTheRow(CompanionStrip strip) {
        Set<String> names = new HashSet<>();
        for (int x = LEFT; x < LEFT + WIDTH; x++) {
            var tip = strip.tooltipAt(x, TOP + 1);
            if (tip != null) {
                names.add(tip.getString().substring(0, tip.getString().indexOf(" — ")));
            }
        }
        return names;
    }

    private static String firstNameOnTheRow(CompanionStrip strip) {
        for (int x = LEFT; x < LEFT + WIDTH; x++) {
            var tip = strip.tooltipAt(x, TOP + 1);
            if (tip != null) {
                String text = tip.getString();
                return text.substring(0, text.indexOf(" — "));
            }
        }
        throw new AssertionError("no tab is on the row");
    }

    /** The roster the strip reads: a fixed page of entries, a request log and the in-flight flag the test sets. */
    private static final class FakeRosterSource implements RosterSource {
        final List<String> requests = new ArrayList<>();
        boolean loading;
        private final List<RosterEntry> entries;
        private String selected;

        private FakeRosterSource(List<RosterEntry> entries) {
            this.entries = entries;
        }

        static FakeRosterSource with(int count) {
            List<RosterEntry> entries = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                entries.add(new RosterEntry("id-" + i, "C" + i, true, "idle"));
            }
            return new FakeRosterSource(List.copyOf(entries));
        }

        @Override
        public boolean supported() {
            return true;
        }

        @Override
        public void requestPage(String afterIdOrNull) {
            requests.add(afterIdOrNull == null ? "first" : "after:" + afterIdOrNull);
            // The strip is the only caller, so a page it asks for is in flight until the test answers it.
            loading = true;
        }

        @Override
        public List<RosterEntry> entries() {
            return entries;
        }

        @Override
        public String selectedId() {
            return selected;
        }

        @Override
        public void select(String id) {
            selected = id;
        }

        @Override
        public boolean loading() {
            return loading;
        }

        @Override
        public boolean hasMore() {
            return false;
        }

        @Override
        public Optional<String> errorKey() {
            return Optional.empty();
        }

        @Override
        public void call(String id) {}

        @Override
        public void teleport(String id) {}

        @Override
        public void dismiss(String id) {}

        @Override
        public boolean canCreate() {
            return true;
        }

        @Override
        public int[] occupancy() {
            return new int[] {entries.size(), 10};
        }

        @Override
        public void create(String name) {}

        @Override
        public boolean restartRequired() {
            return false;
        }

        @Override
        public void restartServed() {}
    }
}
