package dev.friendai.infrastructure.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.persistence.LatestWriteQueue;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.Test;

class LatestWriteQueueTest {
    /** Runs submitted work only when the test asks, so the coalescing can be observed without sleeps. */
    private static final class ManualExecutor implements Executor {
        private final Queue<Runnable> tasks = new ArrayDeque<>();
        private boolean refusing;

        @Override
        public void execute(Runnable command) {
            if (refusing) throw new RejectedExecutionException("full");
            tasks.add(command);
        }

        void runAll() {
            Runnable task;
            while ((task = tasks.poll()) != null) {
                task.run();
            }
        }
    }

    private final ManualExecutor executor = new ManualExecutor();
    private final List<String> written = new ArrayList<>();
    private final List<String> deleted = new ArrayList<>();
    private final LatestWriteQueue<String, String> queue =
            new LatestWriteQueue<>(executor, value -> written.add(value));

    @Test
    void aBurstOfSubmitsWritesOnlyTheNewestValue() {
        queue.submit("build", "one");
        queue.submit("build", "two");
        queue.submit("build", "three");

        executor.runAll();

        assertEquals(List.of("three"), written);
    }

    @Test
    void valuesSubmittedWhileWritingDrainAfterwards() {
        queue.submit("build", "first");
        executor.runAll();
        queue.submit("build", "second");
        executor.runAll();

        assertEquals(List.of("first", "second"), written);
    }

    @Test
    void deleteDropsAPendingValueAndRunsAfterAnyWrite() {
        queue.submit("build", "snapshot");
        queue.delete("build", () -> deleted.add("removed"));
        executor.runAll();

        assertTrue(written.isEmpty(), "a value deleted before its write must not reach the disk");
        assertEquals(List.of("removed"), deleted);
        assertTrue(queue.idle("build"));
    }

    @Test
    void deleteRunsAfterAnInFlightWrite() {
        queue.submit("build", "snapshot");
        executor.runAll();
        queue.delete("build", () -> deleted.add("removed"));

        assertEquals(List.of("snapshot"), written);
        assertEquals(List.of("removed"), deleted);
    }

    @Test
    void aFailedWriteIsCountedByNameAndASuccessClearsTheEpisode() {
        LatestWriteQueue<String, String> failing = new LatestWriteQueue<>(executor, value -> {
            if (value.equals("bad")) throw new IllegalStateException("disk full");
            written.add(value);
        });

        failing.submit("build", "bad");
        executor.runAll();
        assertEquals(1, failing.writeFailures());
        assertEquals(1, failing.consecutiveFailures());
        assertEquals("IllegalStateException", failing.lastFailure());

        failing.submit("build", "good");
        executor.runAll();
        assertEquals(1, failing.writeFailures());
        assertEquals(0, failing.consecutiveFailures());
        assertEquals("", failing.lastFailure());
        assertEquals(List.of("good"), written);
    }

    @Test
    void flushWritesNowAndSupersedesAPendingValue() {
        queue.submit("build", "queued");
        queue.flush("build", "terminal");

        assertEquals(List.of("terminal"), written);

        executor.runAll();
        assertEquals(List.of("terminal"), written, "the superseded value must not reach the disk afterwards");
        assertTrue(queue.idle("build"));
    }

    @Test
    void aFailedFlushIsCountedAndRethrown() {
        LatestWriteQueue<String, String> failing = new LatestWriteQueue<>(executor, value -> {
            throw new IllegalStateException("disk full");
        });

        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalStateException.class, () -> failing.flush("build", "terminal"));
        assertEquals(1, failing.writeFailures());
        assertEquals("IllegalStateException", failing.lastFailure());
    }

    @Test
    void aRefusedSubmitKeepsTheValueForTheNextAttempt() {
        executor.refusing = true;
        assertFalse(queue.submit("build", "snapshot"));
        assertEquals(1, queue.writeFailures());
        assertFalse(queue.idle("build"));

        executor.refusing = false;
        assertTrue(queue.submit("build", "snapshot"));
        executor.runAll();
        assertEquals(List.of("snapshot"), written);
    }

    @Test
    void aWriteInProgressNeverBlocksSubmitOrIdle() throws Exception {
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        LatestWriteQueue<String, String> slow = new LatestWriteQueue<>(executor, value -> {
            writing.countDown();
            try {
                release.await(2, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            written.add(value);
        });
        slow.submit("build", "first");
        Thread writer = new Thread(executor::runAll, "slow-writer");
        writer.setDaemon(true);
        writer.start();
        assertTrue(writing.await(2, java.util.concurrent.TimeUnit.SECONDS), "the write never started");

        // The disk is busy with `first`; a caller offering the next snapshot and a caller asking whether the record
        // is settled must both return at once instead of waiting for it.
        long started = System.nanoTime();
        assertTrue(slow.submit("build", "second"), "an offer during a write must be accepted");
        assertFalse(slow.idle("build"), "a value is still waiting, the record is not settled");
        long waitedMs = (System.nanoTime() - started) / 1_000_000;
        assertTrue(waitedMs < 500, "a submit waited " + waitedMs + " ms for a write it does not run");

        release.countDown();
        writer.join(2_000);
        assertEquals(List.of("first", "second"), written, "the newest value follows the in-flight one");
        assertTrue(slow.idle("build"));
    }

    @Test
    void aSubmittedDeleteRunsOnTheExecutorNotTheCaller() {
        queue.submit("build", "snapshot");
        executor.runAll();
        assertTrue(queue.submitDelete("build", () -> deleted.add("removed")));

        assertTrue(deleted.isEmpty(), "the delete belongs to the executor, not the submitting thread");
        executor.runAll();

        assertEquals(List.of("snapshot"), written);
        assertEquals(List.of("removed"), deleted);
        assertTrue(queue.idle("build"));
    }

    @Test
    void aSubmittedDeleteIsOrderedAfterASnapshotAlreadyScheduled() {
        queue.submit("build", "snapshot");
        assertTrue(queue.submitDelete("build", () -> deleted.add("removed")));

        // The writer runs one task at a time in submission order, so the snapshot written before the delete is
        // removed by it afterwards: the build ends with its record gone, which is what a release promises.
        executor.runAll();

        assertEquals(List.of("snapshot"), written);
        assertEquals(List.of("removed"), deleted);
        assertTrue(queue.idle("build"));
    }

    @Test
    void aValuePendingWhenTheDeleteRunsIsDropped() {
        queue.submit("build", "snapshot");
        executor.runAll();
        assertTrue(queue.submitDelete("build", () -> deleted.add("removed")));
        // Submitted while the delete waits for the writer: the delete owns the slot when it runs, so this value is
        // dropped rather than written after the record was removed.
        queue.submit("build", "after");
        executor.runAll();

        assertEquals(List.of("snapshot"), written);
        assertEquals(List.of("removed"), deleted);
        assertTrue(queue.idle("build"));
    }

    @Test
    void aRefusedSubmittedDeleteCanBeRetriedAndRemovesNothingYet() {
        executor.refusing = true;
        assertFalse(queue.submitDelete("build", () -> deleted.add("removed")));
        assertTrue(deleted.isEmpty(), "a refused delete must not run");

        executor.refusing = false;
        assertTrue(queue.submitDelete("build", () -> deleted.add("removed")));
        executor.runAll();
        assertEquals(List.of("removed"), deleted);
    }

    @Test
    void aValueSubmittedAfterASubmittedDeleteStillWins() {
        queue.submitDelete("build", () -> deleted.add("removed"));
        executor.runAll();
        queue.submit("build", "late");
        executor.runAll();

        assertEquals(List.of("removed"), deleted);
        assertEquals(List.of("late"), written, "a snapshot submitted after the delete is the newer state");
    }
}
