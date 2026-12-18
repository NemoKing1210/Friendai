package dev.friendai.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.execution.log.TaskLogEvent;
import dev.friendai.execution.log.TaskLogEvents;
import dev.friendai.foundation.diagnostics.LogCategory;
import dev.friendai.foundation.diagnostics.LogContext;
import dev.friendai.foundation.diagnostics.LogLevel;
import dev.friendai.foundation.diagnostics.LogRecord;
import dev.friendai.foundation.diagnostics.LogSettings;
import dev.friendai.foundation.diagnostics.LogSink;
import dev.friendai.task.TaskPhase;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Task cause chains stay inside the companion session that produced them. */
class DebugServiceCorrelationTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID COMPANION_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID COMPANION_B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID COMPANION_C = UUID.fromString("00000000-0000-0000-0000-00000000000c");

    private static LogSettings settings() {
        return new LogSettings(LogLevel.INFO, Set.of(LogCategory.TASK), 1_000_000L, 2_000_000L, 7, 20, true);
    }

    private static LogContext context(long execution, long span, long cause) {
        return new LogContext("trace", 0L, 0L, 0L, 0L, execution, span, 0L, "", cause);
    }

    @Test
    void interleavedCompanionsWithTheSameExecutionAndSpanKeepTheirOwnParents() {
        List<LogRecord> records = new ArrayList<>();
        LogSink sink = records::add;
        DebugService debug =
                new DebugService(text -> text, System::currentTimeMillis, DebugServiceCorrelationTest::settings, sink);

        long startA = debug.emitTaskDiagnostic(
                OWNER, COMPANION_A, "sA", TaskLogEvents.startEvent(context(5, 0, 100), "mine_blocks"));
        long startB = debug.emitTaskDiagnostic(
                OWNER, COMPANION_B, "sB", TaskLogEvents.startEvent(context(5, 0, 101), "mine_blocks"));
        long startC = debug.emitTaskDiagnostic(
                OWNER, COMPANION_C, "sC", TaskLogEvents.startEvent(context(5, 0, 102), "mine_blocks"));

        TaskLogEvent spanA = TaskLogEvents.spanStart(context(5, 2, 0), "mine", "step", Map.of());
        TaskLogEvent spanB = TaskLogEvents.spanStart(context(5, 2, 0), "mine", "step", Map.of());
        TaskLogEvent spanC = TaskLogEvents.spanStart(context(5, 2, 0), "mine", "step", Map.of());
        debug.emitTaskDiagnostic(OWNER, COMPANION_A, "sA", spanA);
        debug.emitTaskDiagnostic(OWNER, COMPANION_B, "sB", spanB);
        debug.emitTaskDiagnostic(OWNER, COMPANION_C, "sC", spanC);

        // One body finishing must not erase a sibling's active execution or span.
        long finishA = debug.emitTaskDiagnostic(
                OWNER, COMPANION_A, "sA", TaskLogEvents.finishEvent(context(5, 0, 0), "mine_blocks", "success"));
        long finishB = debug.emitTaskDiagnostic(
                OWNER, COMPANION_B, "sB", TaskLogEvents.finishEvent(context(5, 0, 0), "mine_blocks", "success"));
        long finishC = debug.emitTaskDiagnostic(
                OWNER, COMPANION_C, "sC", TaskLogEvents.finishEvent(context(5, 0, 0), "mine_blocks", "success"));

        assertEquals(startA, record(records, finishA).cause(), "A's finish descends from A's start");
        assertEquals(startB, record(records, finishB).cause(), "B's finish still descends from B's start");
        assertEquals(startC, record(records, finishC).cause(), "C's finish still descends from C's start");
        assertEquals(COMPANION_A, record(records, finishA).companion());
        assertEquals(COMPANION_B, record(records, finishB).companion());
        assertEquals(COMPANION_C, record(records, finishC).companion());
        assertEquals(startA, recordByEvent(records, "span.start", COMPANION_A).cause());
        assertEquals(startB, recordByEvent(records, "span.start", COMPANION_B).cause());
        assertEquals(startC, recordByEvent(records, "span.start", COMPANION_C).cause());
        assertTrue(records.stream().noneMatch(r -> "unresolved".equals(r.data().get("unresolved"))));
    }

    @Test
    void aMissingParentStaysExplicitlyUnresolvedAndAClearedSessionLosesItsOldStarts() {
        List<LogRecord> records = new ArrayList<>();
        LogSink sink = records::add;
        DebugService debug =
                new DebugService(text -> text, System::currentTimeMillis, DebugServiceCorrelationTest::settings, sink);

        debug.emitTaskDiagnostic(OWNER, COMPANION_A, "sA", TaskLogEvents.startEvent(context(7, 0, 100), "mine_blocks"));
        long unknown = debug.emitTaskDiagnostic(
                OWNER,
                COMPANION_B,
                "sB",
                TaskLogEvents.phaseEvent(context(7, 0, 0), "mine_blocks", TaskPhase.PROGRESS, -1, "running", "x"));
        assertEquals(0L, record(records, unknown).cause(), "B cannot borrow A's execution 7");
        assertEquals("execution", record(records, unknown).data().get("unresolved"));

        debug.clearCorrelation(OWNER, COMPANION_A, "sA");
        long afterClear = debug.emitTaskDiagnostic(
                OWNER, COMPANION_A, "sA", TaskLogEvents.finishEvent(context(7, 0, 0), "mine_blocks", "success"));
        assertEquals(0L, record(records, afterClear).cause(), "a cleared session does not resolve its old start");
        assertEquals("execution", record(records, afterClear).data().get("unresolved"));
    }

    @Test
    void correlationBookkeepingIsBounded() {
        List<LogRecord> records = new ArrayList<>();
        LogSink sink = records::add;
        DebugService debug =
                new DebugService(text -> text, System::currentTimeMillis, DebugServiceCorrelationTest::settings, sink);
        for (int i = 0; i < DebugService.CORRELATION_CAPACITY + 10; i++) {
            debug.correlation(OWNER, UUID.randomUUID(), "s" + i);
        }
        assertTrue(debug.correlationCount() <= DebugService.CORRELATION_CAPACITY);
    }

    private static LogRecord record(List<LogRecord> records, long seq) {
        return records.stream().filter(r -> r.seq() == seq).findFirst().orElseThrow();
    }

    private static LogRecord recordByEvent(List<LogRecord> records, String event, UUID companion) {
        return records.stream()
                .filter(r -> event.equals(r.event()) && companion.equals(r.companion()))
                .findFirst()
                .orElseThrow();
    }
}
