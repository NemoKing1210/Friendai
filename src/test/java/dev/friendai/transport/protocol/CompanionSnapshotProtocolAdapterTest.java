package dev.friendai.transport.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.friendai.execution.history.TaskRecord;
import dev.friendai.foundation.companion.TurnPhase;
import dev.friendai.foundation.diagnostics.LogEntry;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.presentation.companion.CompanionSnapshot;
import dev.friendai.presentation.companion.CompanionVitals;
import dev.friendai.presentation.companion.QueueNote;
import dev.friendai.presentation.companion.QueueRow;
import java.util.List;
import org.junit.jupiter.api.Test;

final class CompanionSnapshotProtocolAdapterTest {
    @Test
    void presentationSnapshotSurvivesProtocolBoundaryMapping() {
        CompanionSnapshot snapshot = new CompanionSnapshot(
                true,
                true,
                "Friend",
                "provider",
                "model",
                true,
                "working",
                List.of(new TaskRecord(1, "mine", "SUCCESS", "finished")),
                List.of(new LogEntry(1, 2, LogKind.ASSISTANT, "hello")),
                "perception",
                List.of("mine_blocks"),
                new CompanionVitals(18, 20, 16, 3, 36, "owner", "steady", "follow", "nearby", "slow", 12, 0.5f),
                List.of(new QueueRow(
                        4,
                        2,
                        "goal",
                        "running",
                        "mine",
                        "{}",
                        "ready",
                        "note",
                        List.of(3L),
                        1,
                        3,
                        5,
                        0,
                        0,
                        QueueNote.of("friendai.queue.note.depends", "depends on #3, which failed", "3", "failed"))),
                true,
                true,
                false,
                false,
                true,
                "exploring",
                false,
                true,
                "next",
                "budget",
                "last shift",
                "planner",
                "close",
                List.of("rescue", "shared work"),
                "build a shelter",
                List.of("gather wood", "put the roof on"),
                List.of("put the roof on"),
                false,
                0,
                "",
                "",
                false,
                "",
                TurnPhase.PLANNING,
                dev.friendai.agent.plan.PendingPlanView.NONE);

        assertEquals(
                snapshot,
                CompanionSnapshotProtocolAdapter.fromProtocol(CompanionSnapshotProtocolAdapter.toProtocol(snapshot)));
        CompanionSnapshot back =
                CompanionSnapshotProtocolAdapter.fromProtocol(CompanionSnapshotProtocolAdapter.toProtocol(snapshot));
        assertEquals("close", back.bondTier());
        assertEquals(List.of("rescue", "shared work"), back.bondReasons());
        assertEquals("build a shelter", back.goalText());
        assertEquals(List.of("gather wood", "put the roof on"), back.goalCriteria());
        assertEquals(List.of("put the roof on"), back.goalUnmet());
        assertEquals(TurnPhase.PLANNING, back.turnPhase(), "the wait the owner is shown survives the wire");
        QueueNote note = back.queue().getFirst().noteMessage();
        assertEquals("friendai.queue.note.depends", note.key(), "the structured note survives the wire");
        assertEquals(List.of("3", "failed"), note.args(), "its arguments survive the wire");
        assertEquals("depends on #3, which failed", note.text(), "the English fallback survives the wire");
    }
}
