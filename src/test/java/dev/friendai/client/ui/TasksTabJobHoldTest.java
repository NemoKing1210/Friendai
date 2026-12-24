package dev.friendai.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.presentation.companion.CompanionSnapshot;
import dev.friendai.presentation.companion.CompanionVitals;
import dev.friendai.presentation.companion.QueueRow;
import dev.friendai.protocol.control.ControlRequest;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A job action from the queue acts only on the exact live row the owner clicked, on the shown companion. */
final class TasksTabJobHoldTest {
    private static final CompanionId COMPANION = CompanionId.create();

    private static QueueRow row(long id, String tool, String state) {
        return new QueueRow(id, 0, "", "", tool, "{}", state, "", List.of(), 0, 0, 0);
    }

    private static CompanionSnapshot snapshot(QueueRow... rows) {
        return new CompanionSnapshot(
                true,
                false,
                "Ada",
                "test",
                "test",
                false,
                "",
                List.of(),
                List.of(),
                "",
                List.of(),
                CompanionVitals.NONE,
                List.of(rows),
                false,
                false,
                false,
                false,
                false,
                "",
                false,
                false,
                "",
                "",
                "",
                "",
                "",
                List.of(),
                "",
                List.of(),
                List.of());
    }

    @Test
    void deferringAPendingSmeltRowNamesItsIdToolStateCompanionAndDelay() {
        QueueRow smelt = row(12, "smelt_items", "blocked");
        CompanionSnapshot snapshot = snapshot(row(11, "stay", "running"), smelt);
        ControlRequest.QueueJobEdit request = TasksTab.jobRequest(snapshot, COMPANION, smelt, "defer", 6_000);
        assertNotNull(request);
        assertEquals(12L, request.jobId());
        assertEquals(COMPANION, request.companion());
        assertEquals("smelt_items", request.expectedTool());
        assertEquals("blocked", request.expectedState());
        assertEquals("defer", request.action());
        assertEquals(6_000L, request.delay());
    }

    @Test
    void aStaleRowCannotSendAnActionForAReplacedOrSettledJob() {
        QueueRow shown = row(12, "smelt_items", "blocked");
        assertNull(
                TasksTab.jobRequest(snapshot(row(12, "mine_blocks", "blocked")), COMPANION, shown, "pause", 0),
                "same id with another tool is a different job");
        assertNull(
                TasksTab.jobRequest(snapshot(row(12, "smelt_items", "done")), COMPANION, shown, "defer", 0),
                "a settled row is stale");
        assertNull(
                TasksTab.jobRequest(snapshot(), COMPANION, shown, "resume", 0),
                "a vanished row never falls back to another job");
        assertNull(TasksTab.jobRequest(snapshot(shown), null, shown, "pause", 0), "the companion must be known");
        assertTrue(
                TasksTab.jobRequest(snapshot(shown), COMPANION, shown, "resume", 0) != null,
                "the live exact row still acts");
    }
}
