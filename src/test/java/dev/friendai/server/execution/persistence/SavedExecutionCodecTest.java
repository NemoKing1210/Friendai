package dev.friendai.server.execution.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.QueueLimits;
import dev.friendai.execution.queue.QueueSave;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.task.TaskState;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SavedExecutionCodecTest {
    @Test
    void roundTripsQueueAndTypedActiveTaskCheckpoint() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long plan = queue.addPlan(
                        "gather",
                        List.of(new QueuedStep(
                                "mine_blocks",
                                new JsonObject(),
                                null,
                                List.of(),
                                GuardAction.WAIT,
                                FailurePolicy.ASK,
                                1,
                                List.of())),
                        dev.friendai.execution.queue.PlanOptions.DEFAULT)
                .planId();
        long active = queue.jobsOfPlan(plan).getFirst().id();
        queue.markRunning(active);
        SavedExecution saved = new SavedExecution(
                SavedExecution.CURRENT_VERSION,
                new QueueSave.Decoded(queue, active),
                new TaskState("mine_blocks", "checkpoint"));

        String encoded = SavedExecutionCodec.encode(saved);
        SavedExecution decoded =
                SavedExecutionCodec.decode(encoded, QueueLimits.DEFAULTS).orElseThrow();

        assertTrue(encoded.contains("\"version\":" + SavedExecution.CURRENT_VERSION));
        assertFalse(encoded.contains("queue:v1:"));
        assertFalse(encoded.contains("queue:v2:"));
        assertEquals("gather", decoded.queue().queue().plan(plan).orElseThrow().goal());
        assertEquals(active, decoded.queue().activeJobId());
        assertEquals(saved.firstCheckpoint(), decoded.firstCheckpoint());
        assertFalse(decoded.manualPause(), "an unpaused save stays unpaused");
    }

    @Test
    void keepsTheOwnerPauseAndStillLoadsADocumentThatPredatesIt() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        String paused = SavedExecutionCodec.encode(new SavedExecution(new QueueSave.Decoded(queue, 0), null, true));
        assertTrue(paused.contains("\"manualPause\":true"));
        SavedExecution decoded =
                SavedExecutionCodec.decode(paused, QueueLimits.DEFAULTS).orElseThrow();
        assertTrue(decoded.manualPause(), "the pause survives the round trip");
        assertEquals(SavedExecution.CURRENT_VERSION, decoded.version());

        String legacy = SavedExecutionCodec.encode(new SavedExecution(new QueueSave.Decoded(queue, 0), null, false))
                .replace("\"version\":" + SavedExecution.CURRENT_VERSION, "\"version\":1");
        SavedExecution older =
                SavedExecutionCodec.decode(legacy, QueueLimits.DEFAULTS).orElseThrow();
        assertFalse(older.manualPause(), "a document written before the pause existed cannot claim one");
        assertEquals(SavedExecution.CURRENT_VERSION, older.version(), "the older document is read at the new shape");
    }

    @Test
    void roundTripsTheOwnersStopAndAPreviousDocumentReadsAsNotStopped() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        String stopped =
                SavedExecutionCodec.encode(new SavedExecution(new QueueSave.Decoded(queue, 0), null, false, true));
        assertTrue(stopped.contains("\"stoppedByOrder\":true"));
        SavedExecution decoded =
                SavedExecutionCodec.decode(stopped, QueueLimits.DEFAULTS).orElseThrow();
        assertTrue(decoded.stoppedByOrder(), "the stop survives the round trip");
        assertFalse(decoded.manualPause(), "a stop is not the owner's pause");
        assertEquals(SavedExecution.CURRENT_VERSION, decoded.version());

        String unstopped = SavedExecutionCodec.encode(new SavedExecution(new QueueSave.Decoded(queue, 0), null, false));
        assertFalse(unstopped.contains("stoppedByOrder"), "a companion that was not stopped carries no field");

        // A document written before the stop existed: a field it could not have written is not read from a version
        // that predates it. The payload is built at the old shape, then given the field to prove the version gate.
        String previous = unstopped
                .replace(
                        "\"version\":" + SavedExecution.CURRENT_VERSION,
                        "\"version\":" + SavedExecution.PRE_STOP_VERSION)
                .replaceFirst("\\{", "{\"stoppedByOrder\":true,");
        SavedExecution preStop =
                SavedExecutionCodec.decode(previous, QueueLimits.DEFAULTS).orElseThrow();
        assertFalse(
                preStop.stoppedByOrder(),
                "a document written before the stop existed cannot claim the owner ended the work");
        String legacy = unstopped.replace("\"version\":" + SavedExecution.CURRENT_VERSION, "\"version\":1");
        assertFalse(
                SavedExecutionCodec.decode(legacy, QueueLimits.DEFAULTS)
                        .orElseThrow()
                        .stoppedByOrder(),
                "a legacy document reads as not stopped");
    }

    @Test
    void roundTripsTheProgressARetryResumes() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long plan = queue.addPlan(
                        "gather",
                        List.of(new QueuedStep(
                                "move_items",
                                new JsonObject(),
                                null,
                                List.of(),
                                GuardAction.WAIT,
                                FailurePolicy.ASK,
                                2,
                                List.of())),
                        dev.friendai.execution.queue.PlanOptions.DEFAULT)
                .planId();
        long job = queue.jobsOfPlan(plan).getFirst().id();
        SavedExecution saved = new SavedExecution(
                new QueueSave.Decoded(queue, 0),
                null,
                false,
                Map.of(
                        job,
                        new dev.friendai.server.execution.RetryCheckpoints.Entry(
                                "{\"count\":5}", new TaskState("move_items", "STORE"))));

        SavedExecution decoded = SavedExecutionCodec.decode(SavedExecutionCodec.encode(saved), QueueLimits.DEFAULTS)
                .orElseThrow();

        assertEquals(1, decoded.retryProgress().size());
        var entry = decoded.retryProgress().get(job);
        assertEquals("{\"count\":5}", entry.args());
        assertEquals(new TaskState("move_items", "STORE"), entry.state());

        SavedExecution blocked = new SavedExecution(
                new QueueSave.Decoded(queue, 0),
                null,
                false,
                Map.of(job, new dev.friendai.server.execution.RetryCheckpoints.Entry("{}", null)));
        SavedExecution read = SavedExecutionCodec.decode(SavedExecutionCodec.encode(blocked), QueueLimits.DEFAULTS)
                .orElseThrow();
        assertFalse(read.retryProgress().get(job).resumable(), "a blocked attempt stays blocked");
    }

    @Test
    void theActiveClockTravelsWithTheCheckpointAndAnOlderDocumentStartsFresh() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        SavedExecution saved = new SavedExecution(
                new QueueSave.Decoded(queue, 0),
                new TaskState("mine_blocks", "checkpoint"),
                false,
                Map.of(),
                1_200,
                300);

        SavedExecution decoded = SavedExecutionCodec.decode(SavedExecutionCodec.encode(saved), QueueLimits.DEFAULTS)
                .orElseThrow();
        assertEquals(1_200, decoded.activeElapsedTicks(), "the spent budget survives the round trip");
        assertEquals(300, decoded.activeTimeoutSec(), "the timeout the budget was measured against survives too");

        String older = SavedExecutionCodec.encode(saved)
                .replaceAll(",\"activeElapsedTicks\":1200", "")
                .replaceAll(",\"activeTimeoutSec\":300", "")
                .replace("\"version\":" + SavedExecution.CURRENT_VERSION, "\"version\":3");
        SavedExecution legacy =
                SavedExecutionCodec.decode(older, QueueLimits.DEFAULTS).orElseThrow();
        assertEquals(0, legacy.activeElapsedTicks(), "a document from before the clock cannot claim spent time");
        assertEquals(0, legacy.activeTimeoutSec(), "and it keeps the current server timeout");
    }

    @Test
    void theSingleActivationShapeFromBeforeVersionFiveStillLoads() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        // A hand-written version-4 document: the queue, one task, one budget and one timeout, no activations list.
        String v4 = "{\"version\":4,\"queue\":"
                + QueueSave.encode(queue, 0)
                + ",\"activeTask\":{\"type\":\"stay\",\"data\":\"40\"},"
                + "\"activeElapsedTicks\":7,\"activeTimeoutSec\":60}";

        SavedExecution decoded =
                SavedExecutionCodec.decode(v4, QueueLimits.DEFAULTS).orElseThrow();

        assertEquals(1, decoded.activations().size(), "one task in an old save is one activation");
        assertEquals(new TaskState("stay", "40"), decoded.firstCheckpoint());
        assertEquals(7, decoded.activeElapsedTicks());
        assertEquals(60, decoded.activeTimeoutSec());
    }

    @Test
    void twoActivationsRoundTripWithTheirOwnBudgets() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long first = queue.addPlan(
                        "dig",
                        List.of(new QueuedStep(
                                "mine_blocks",
                                new JsonObject(),
                                null,
                                List.of(),
                                GuardAction.WAIT,
                                FailurePolicy.ASK,
                                1,
                                List.of())),
                        dev.friendai.execution.queue.PlanOptions.DEFAULT)
                .jobIds()
                .getFirst();
        long second = queue.addPlan(
                        "build",
                        List.of(new QueuedStep(
                                "place_block",
                                new JsonObject(),
                                null,
                                List.of(),
                                GuardAction.WAIT,
                                FailurePolicy.ASK,
                                1,
                                List.of())),
                        dev.friendai.execution.queue.PlanOptions.DEFAULT)
                .jobIds()
                .getFirst();
        queue.markRunning(first);
        queue.markRunning(second);
        SavedExecution saved = new SavedExecution(
                SavedExecution.CURRENT_VERSION,
                new QueueSave.Decoded(queue, List.of(first, second)),
                List.of(
                        new SavedExecution.Activation(first, new TaskState("mine_blocks", "cell 3"), 30, 120),
                        new SavedExecution.Activation(second, new TaskState("place_block", "x 4"), 5, 60)),
                false,
                false,
                Map.of());

        SavedExecution decoded = SavedExecutionCodec.decode(SavedExecutionCodec.encode(saved), QueueLimits.DEFAULTS)
                .orElseThrow();

        assertEquals(List.of(first, second), decoded.queue().activeJobIds(), "both live rows are named");
        assertEquals(2, decoded.activations().size());
        assertEquals(
                new TaskState("mine_blocks", "cell 3"),
                decoded.activations().get(0).state());
        assertEquals(30, decoded.activations().get(0).elapsedTicks());
        assertEquals(
                new TaskState("place_block", "x 4"),
                decoded.activations().get(1).state());
        assertEquals(60, decoded.activations().get(1).timeoutSec());
    }

    @Test
    void admittedWorkAndTheOwnersPauseLoadAfterTheAdmissionBoundIsLowered() {
        JobQueue queue = new JobQueue(new QueueLimits(3, 8, 32, 8192, 5));
        long first = queue.addPlan(
                        "dig",
                        List.of(new QueuedStep(
                                "mine_blocks",
                                new JsonObject(),
                                null,
                                List.of(),
                                GuardAction.WAIT,
                                FailurePolicy.ASK,
                                1,
                                List.of())),
                        dev.friendai.execution.queue.PlanOptions.DEFAULT)
                .jobIds()
                .getFirst();
        queue.addDirect(new QueuedStep(
                "stay", new JsonObject(), null, List.of(), GuardAction.WAIT, FailurePolicy.ASK, 1, List.of()));
        queue.addDirect(new QueuedStep(
                "stay", new JsonObject(), null, List.of(), GuardAction.WAIT, FailurePolicy.ASK, 1, List.of()));
        queue.markRunning(first);
        SavedExecution saved =
                new SavedExecution(new QueueSave.Decoded(queue, first), new TaskState("mine_blocks", "cell 1"), true);

        SavedExecution decoded = SavedExecutionCodec.decode(
                        SavedExecutionCodec.encode(saved), new QueueLimits(1, 8, 32, 8192, 5))
                .orElseThrow();

        assertEquals(3, decoded.queue().queue().jobCount(), "work admitted under a higher bound still loads");
        assertTrue(decoded.manualPause(), "and the owner's pause comes back with it");
        assertEquals(new TaskState("mine_blocks", "cell 1"), decoded.firstCheckpoint());
    }

    @Test
    void anOutOfRangeActiveClockIsRejectedRatherThanClamped() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        String encoded = SavedExecutionCodec.encode(new SavedExecution(
                new QueueSave.Decoded(queue, 0), new TaskState("mine_blocks", "checkpoint"), false, Map.of(), 5, 60));
        String huge = encoded.replace("\"activeElapsedTicks\":5", "\"activeElapsedTicks\":99999999");
        String longTimeout = encoded.replace("\"activeTimeoutSec\":60", "\"activeTimeoutSec\":999999");
        assertTrue(SavedExecutionCodec.decode(huge, QueueLimits.DEFAULTS).isEmpty());
        assertTrue(SavedExecutionCodec.decode(longTimeout, QueueLimits.DEFAULTS).isEmpty());
    }

    @Test
    void aDocumentWithoutRetryProgressStillLoads() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        String versionTwo = SavedExecutionCodec.encode(new SavedExecution(new QueueSave.Decoded(queue, 0), null, false))
                .replace("\"version\":" + SavedExecution.CURRENT_VERSION, "\"version\":2");
        SavedExecution older =
                SavedExecutionCodec.decode(versionTwo, QueueLimits.DEFAULTS).orElseThrow();
        assertTrue(older.retryProgress().isEmpty());
        assertEquals(SavedExecution.CURRENT_VERSION, older.version());
    }

    @Test
    void rejectsMalformedTruncatedAndFutureDocuments() {
        assertTrue(SavedExecutionCodec.decode("{", QueueLimits.DEFAULTS).isEmpty());
        assertTrue(SavedExecutionCodec.decode("{\"version\":99}", QueueLimits.DEFAULTS)
                .isEmpty());
        assertTrue(
                SavedExecutionCodec.decode("{\"version\":0}", QueueLimits.DEFAULTS)
                        .isEmpty(),
                "an older execution document is rejected, not replayed");
        assertTrue(SavedExecutionCodec.decode("{}", QueueLimits.DEFAULTS).isEmpty());
    }

    /** A future document is recognized so a downgrade can keep it; a malformed one is not kept. */
    @Test
    void aFutureDocumentIsRecognizedAsWorthKeepingButAMalformedOneIsNot() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        String current = SavedExecutionCodec.encode(new SavedExecution(new QueueSave.Decoded(queue, 0), null, false));
        String future = current.replace(
                "\"version\":" + SavedExecution.CURRENT_VERSION, "\"version\":" + (SavedExecution.CURRENT_VERSION + 1));

        assertTrue(SavedExecutionCodec.isFuture(future), "a newer build's document is preserved, not erased");
        assertFalse(SavedExecutionCodec.isFuture(current), "this build's own document is read normally");
        assertFalse(SavedExecutionCodec.isFuture("{"), "garbage is not a payload worth keeping");
        assertFalse(
                SavedExecutionCodec.isFuture("{\"version\":\"x\"}"), "a non-numeric version is malformed, not future");
        assertTrue(SavedExecutionCodec.decode(future, QueueLimits.DEFAULTS).isEmpty(), "and it is still not acted on");
    }

    @Test
    void boundsTaskStateAndChunkCount() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        SavedExecution saved = new SavedExecution(
                SavedExecution.CURRENT_VERSION,
                new QueueSave.Decoded(queue, 0),
                new TaskState("stay", "x".repeat(8_192)));
        var parts = SavedExecutionCodec.split(SavedExecutionCodec.encode(saved));
        assertTrue(parts.size() <= SavedExecutionCodec.MAX_PARTS);
        assertTrue(SavedExecutionCodec.join(parts).isPresent());
        assertFalse(SavedExecutionCodec.join(List.of("x".repeat(SavedExecutionCodec.CHUNK_CHARS + 1)))
                .isPresent());
        assertFalse(SavedExecutionCodec.join(java.util.Collections.nCopies(SavedExecutionCodec.MAX_PARTS + 1, "x"))
                .isPresent());
    }

    @Test
    void chunksDoNotSplitUnicodeCodePoints() {
        String encoded = "x".repeat(SavedExecutionCodec.CHUNK_CHARS - 1) + "😀" + "y".repeat(40);
        List<String> parts = SavedExecutionCodec.split(encoded);

        assertEquals(encoded, SavedExecutionCodec.join(parts).orElseThrow());
        for (String part : parts) {
            for (int index = 0; index < part.length(); index++) {
                char value = part.charAt(index);
                if (Character.isHighSurrogate(value)) {
                    assertTrue(index + 1 < part.length() && Character.isLowSurrogate(part.charAt(index + 1)));
                    index++;
                } else assertFalse(Character.isLowSurrogate(value));
            }
        }
    }

    @Test
    void oneMalformedRetryRowIsSkippedAndTheQueueStillLoads() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long plan = queue.addPlan(
                        "keep me",
                        List.of(new QueuedStep(
                                "stay",
                                new JsonObject(),
                                null,
                                List.of(),
                                GuardAction.WAIT,
                                FailurePolicy.ASK,
                                1,
                                List.of())),
                        dev.friendai.execution.queue.PlanOptions.DEFAULT)
                .planId();
        long good = queue.jobsOfPlan(plan).getFirst().id();
        SavedExecution saved = new SavedExecution(
                new QueueSave.Decoded(queue, 0),
                null,
                false,
                Map.of(good, new dev.friendai.server.execution.RetryCheckpoints.Entry("{}", null)));
        // Corrupt one retry row's args into a non-string; the row must be skipped while the queue and the good retry
        // still load, instead of the whole execution document being discarded.
        String encoded = SavedExecutionCodec.encode(saved)
                .replace("\"retries\":[{\"job\":1,\"args\":\"{}\"}]", "\"retries\":[{\"job\":1,\"args\":{}}]");
        SavedExecution decoded =
                SavedExecutionCodec.decode(encoded, QueueLimits.DEFAULTS).orElseThrow();

        assertTrue(decoded.queue().queue().plan(plan).isPresent(), "the queue loads despite one bad retry row");
    }
}
