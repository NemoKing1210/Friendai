package dev.friendai.presentation.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.companion.view.RosterPageView;
import dev.friendai.foundation.companion.CompanionId;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The roster tab's pure state: correlation, paging across revisions and a selection that outlives a page. */
final class RosterTabModelTest {
    private static CompanionId id(int n) {
        return new CompanionId(new java.util.UUID(0L, n));
    }

    private static RosterPageView page(
            long revision, boolean more, CompanionId next, int counted, int limit, CompanionId... ids) {
        List<RosterPageView.Entry> entries = new java.util.ArrayList<>();
        for (int i = 0; i < ids.length; i++) {
            entries.add(
                    new RosterPageView.Entry(ids[i], "C" + ids[i].value().getLeastSignificantBits(), true, "idle", i));
        }
        return new RosterPageView(revision, entries, next, more, counted, limit);
    }

    @Test
    void aLatePageFromAnEarlierRequestIsDropped() {
        RosterTabModel model = new RosterTabModel();
        model.beginRequest(5, true);
        model.beginRequest(6, true);

        assertFalse(model.onPage(5, page(1, false, null, 1, 10, id(1))), "a stale response is dropped");
        assertTrue(model.loading(), "the newer request is still in flight");
        assertTrue(model.onPage(6, page(1, false, null, 1, 10, id(1))), "the matching response applies");
        assertFalse(model.loading());
    }

    @Test
    void aPageThatArrivesWithNothingInFlightIsDropped() {
        RosterTabModel model = new RosterTabModel();
        assertFalse(model.onPage(1, page(1, false, null, 1, 10, id(1))));
        assertEquals(0, model.entries().size());
    }

    @Test
    void aChangedRevisionOnAContinuationRestartsInsteadOfMixingRows() {
        RosterTabModel model = new RosterTabModel();
        model.beginRequest(1, true);
        model.onPage(1, page(7, true, id(2), 2, 10, id(1), id(2)));
        assertEquals(2, model.entries().size());

        model.beginRequest(2, false);
        model.onPage(2, page(8, true, id(4), 4, 10, id(3), id(4)));
        assertTrue(model.restartRequired());
        assertEquals(2, model.entries().size(), "rows from two revisions never mix");

        model.restartServed();
        model.beginRequest(3, true);
        model.onPage(3, page(8, false, null, 4, 10, id(1), id(2), id(3), id(4)));
        assertFalse(model.restartRequired());
        assertEquals(4, model.entries().size());
    }

    @Test
    void theSelectionOutlivesAPageThatDoesNotHoldItAndIsPrunedOnlyWhenTheRosterIsComplete() {
        RosterTabModel model = new RosterTabModel();
        model.beginRequest(1, true);
        model.onPage(1, page(7, false, null, 1, 10, id(1)));
        assertTrue(model.select(id(1)));
        assertFalse(model.select(id(9)), "an id that is not listed cannot be selected");

        model.beginRequest(2, true);
        model.onPage(2, page(7, true, id(2), 2, 10, id(2), id(3)));
        assertEquals(id(1), model.selectedId(), "a page that does not hold the selection keeps it");

        model.beginRequest(3, false);
        model.onPage(3, page(7, false, null, 2, 10, id(4)));
        assertEquals(null, model.selectedId(), "a complete roster without the selection drops it");
    }

    @Test
    void aContinuationAppendsWithoutDuplicatingAnIdentity() {
        RosterTabModel model = new RosterTabModel();
        model.beginRequest(1, true);
        model.onPage(1, page(3, true, id(1), 2, 10, id(1)));
        model.beginRequest(2, false);
        model.onPage(2, page(3, false, null, 2, 10, id(1), id(2)));

        assertEquals(2, model.entries().size(), "an overlapping identity is kept once");
    }

    @Test
    void theLoadedPagesSayWhenMoreCompanionsExist() {
        RosterTabModel model = new RosterTabModel();
        model.beginRequest(1, true);
        model.onPage(1, page(1, true, id(32), 40, 10, id(1)));
        assertTrue(model.hasMore(), "a page the server cut carries more");

        model.beginRequest(2, false);
        model.onPage(2, page(1, false, null, 40, 10, id(2)));
        assertFalse(model.hasMore(), "the last page ends the strip");

        model.reset();
        assertFalse(model.hasMore(), "a reset forgets the answered page");
    }

    @Test
    void aCreateNeedsRoomInTheQuotaAndAnUnlimitedQuotaAlwaysHasRoom() {
        RosterTabModel model = new RosterTabModel();
        model.beginRequest(1, true);
        model.onPage(1, page(1, false, null, 10, 10, id(1)));
        assertFalse(model.canCreate());

        model.beginRequest(2, true);
        model.onPage(2, page(1, false, null, 10, 0, id(1)));
        assertTrue(model.canCreate(), "quota 0 is unlimited");

        model.beginRequest(3, true);
        model.onPage(3, page(1, false, null, 3, 10, id(1)));
        assertTrue(model.canCreate(), "three of ten leaves room");
    }
}
