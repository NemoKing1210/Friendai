package dev.friendai.presentation.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.companion.view.TeamPlanView;
import java.util.List;
import org.junit.jupiter.api.Test;

final class TeamPlanTabModelTest {
    private static TeamPlanView view(boolean active, String worker) {
        return new TeamPlanView(
                true,
                active,
                !active,
                1,
                1,
                active ? 0 : 1,
                active ? 1 : 0,
                0,
                List.of(new TeamPlanView.Row(worker, "", 0, 0, false, "", active ? "running" : "done")));
    }

    @Test
    void aStaleResponseNeverReplacesTheLatestPlan() {
        TeamPlanTabModel model = new TeamPlanTabModel();
        assertEquals(TeamPlanView.EMPTY, model.view());
        assertTrue(model.due(0, 1000), "the first poll is due immediately");
        model.beginRequest(5, 1000);
        assertTrue(model.loading());
        assertFalse(model.due(1500, 1000), "polling waits while a request is in flight");
        assertFalse(model.onView(4, view(true, "Old")), "a response from an older request is dropped");
        assertTrue(model.loading(), "the current request is still awaited");
        assertTrue(model.onView(5, view(false, "New")));
        assertFalse(model.loading());
        assertEquals("New", model.view().rows().getFirst().worker());
        assertFalse(model.onView(5, view(false, "Late")), "a duplicate answer after completion is dropped");
        assertEquals("New", model.view().rows().getFirst().worker());
    }

    @Test
    void aFailedAttemptStillPacesTheNextPollAndResetClearsThePlan() {
        TeamPlanTabModel model = new TeamPlanTabModel();
        model.beginRequest(-1, 1000);
        assertFalse(model.loading());
        assertFalse(model.due(1999, 1000));
        assertTrue(model.due(2000, 1000));
        model.beginRequest(6, 2000);
        assertFalse(model.onFailure(5, "friendai.menu.crew.error"), "a stale failure is dropped");
        assertTrue(model.onFailure(6, "friendai.menu.crew.error"));
        assertEquals("friendai.menu.crew.error", model.errorKey());
        assertFalse(model.loading());
        model.reset();
        assertEquals(TeamPlanView.EMPTY, model.view());
        assertEquals("", model.errorKey());
        assertTrue(model.due(0, 1000));
    }
}
