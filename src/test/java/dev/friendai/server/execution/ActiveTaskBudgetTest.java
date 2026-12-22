package dev.friendai.server.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.execution.TaskDisposition;
import dev.friendai.server.configuration.ServerSettings;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ActiveTaskBudgetTest {
    @Test
    void aFreshActivationStartsWithItsFullBudget() {
        ActiveTaskController controller = new ActiveTaskController(() -> 1);

        controller.start(new SpinningTask(), start("mine_blocks"));

        assertEquals(0, controller.elapsedActiveTicks());
        assertEquals(1, controller.activeTimeoutSec());
    }

    @Test
    void aRestoredActivationKeepsTheTimeItAlreadySpent() {
        ActiveTaskController controller = new ActiveTaskController(() -> 60);

        controller.start(new SpinningTask(), start("mine_blocks"), 900, 60);
        controller.tick(context());

        assertEquals(901, controller.elapsedActiveTicks(), "one spent tick sits on top of the restored 900");
        assertEquals(60, controller.activeTimeoutSec());
    }

    @Test
    void aRestoredTaskTimesOutAfterItsRemainingTicksOnly() {
        ActiveTaskController controller = new ActiveTaskController(() -> 1);

        // 19 ticks of a 20-tick budget were spent before the save: one tick of real work remains.
        controller.start(new SpinningTask(), start("mine_blocks"), 19, 1);
        var first = controller.tick(context());
        assertTrue(first.isEmpty(), "the first tick still fits in the remaining budget");

        var second = controller.tick(context()).orElseThrow();
        assertEquals(TaskStatus.FAILED, second.status());
        assertEquals("timed out", second.summary(), "a restored task keeps the original hard deadline");
    }

    @Test
    void aRestoredTimeoutIsCappedAtTheBound() {
        ActiveTaskController controller = new ActiveTaskController(() -> 60);

        controller.start(
                new SpinningTask(), start("mine_blocks"), 10, ActiveTaskController.MAX_RESTORED_TIMEOUT_SEC + 1);

        assertEquals(
                ActiveTaskController.MAX_RESTORED_TIMEOUT_SEC,
                controller.activeTimeoutSec(),
                "a save cannot extend an activation beyond the bounded maximum");
    }

    @Test
    void anElapsedBudgetBeyondTheLimitIsClampedInsteadOfWrapping() {
        ActiveTaskController controller = new ActiveTaskController(() -> 60);

        controller.start(
                new SpinningTask(), start("mine_blocks"), ActiveTaskController.MAX_RESTORED_ELAPSED_TICKS + 500, 60);

        assertEquals(
                ActiveTaskController.MAX_RESTORED_ELAPSED_TICKS,
                controller.elapsedActiveTicks(),
                "a hostile save cannot claim more than the bounded maximum");
    }

    @Test
    void aFrozenActivationReportsTheWorkItDidBeforeTheInterrupt() {
        ActiveTaskController controller = new ActiveTaskController(() -> 60);
        controller.start(new SpinningTask(), start("mine_blocks"));
        controller.tick(context());
        controller.tick(context());

        controller.parkCurrent();
        assertEquals(2, controller.elapsedActiveTicks(), "a freeze saves the work done before the interrupt");
        assertEquals(60, controller.activeTimeoutSec());

        controller.resumeFrozen(controller.takeFrozen());
        assertEquals(2, controller.elapsedActiveTicks(), "the interrupt itself adds no active time");
        controller.tick(context());
        assertEquals(3, controller.elapsedActiveTicks(), "work continues from where the freeze left it");
    }

    @Test
    void parkingASecondActivationKeepsTheFirstOnesOwnBudget() {
        ActiveTaskController controller = new ActiveTaskController(() -> 60);
        controller.start(new SpinningTask(), start("mine_blocks", 11));
        controller.tick(context());
        controller.parkCurrent();
        controller.start(new SpinningTask(), start("place_block", 22));
        controller.tick(context());
        controller.tick(context());
        controller.parkCurrent();

        assertEquals(2, controller.allParked().size(), "both activations stay parked");
        assertEquals(1, controller.allParked().get(0).elapsedTicks(), "the first keeps its own spent work");
        assertEquals(2, controller.allParked().get(1).elapsedTicks(), "the second keeps its own");
        assertEquals(22, controller.frozenActive().jobId(), "the most recently parked is the one a resume prefers");

        controller.resumeFrozen(controller.takeFrozen(11));
        assertEquals(1, controller.elapsedActiveTicks(), "resuming the first restores its budget, not the other's");
        controller.tick(context());
        assertEquals(2, controller.elapsedActiveTicks());
        assertEquals(1, controller.allParked().size(), "the other activation is untouched by that resume");
    }

    @Test
    void resumingAfterAnotherTasksTicksDoesNotInflateTheStallWindow() {
        ActiveTaskController controller = new ActiveTaskController(() -> 60);
        TimedTask timed = new TimedTask();
        controller.start(timed, start("mine_blocks", 11));
        controller.tick(context());
        controller.parkCurrent();

        controller.start(new SpinningTask(), start("place_block", 22));
        for (int i = 0; i < 700; i++) controller.tick(context());
        controller.stop(new StopRequest("test"), context());

        controller.resumeFrozen(controller.takeFrozen(11));
        assertTrue(
                controller.tick(context()).isEmpty(),
                "a resumed task is not stalled by the other task's ticks while it was parked");
        assertEquals(2, controller.elapsedActiveTicks());
    }

    @Test
    void parkingPastTheLimitReturnsTheOldestActivations() {
        ActiveTaskController controller = new ActiveTaskController(() -> 60);
        for (int i = 1; i <= ActiveTaskController.MAX_PARKED; i++) {
            controller.start(new SpinningTask(), start("mine_blocks", i));
            controller.tick(context());
            assertTrue(controller.parkCurrent().isEmpty(), "within the limit nothing is evicted");
        }
        controller.start(new SpinningTask(), start("mine_blocks", ActiveTaskController.MAX_PARKED + 1));
        controller.tick(context());

        List<ActiveTaskController.Parked> evicted = controller.parkCurrent();

        assertEquals(1, evicted.size(), "the oldest activation is returned rather than silently dropped");
        assertEquals(1L, evicted.getFirst().task().jobId());
        assertEquals(ActiveTaskController.MAX_PARKED, controller.allParked().size());
        assertEquals(
                ActiveTaskController.MAX_PARKED,
                controller.parkedFor(ActiveTaskController.MAX_PARKED).task().jobId());
    }

    /** A task with a progress stamp and no timeout, so the stall watch is observable. */
    private static final class TimedTask implements Task {
        @Override
        public String type() {
            return "timed_task";
        }

        @Override
        public void start(TaskContext context) {}

        @Override
        public TaskStatus tick(TaskContext context) {
            return TaskStatus.RUNNING;
        }

        @Override
        public void stop(TaskContext context) {}

        @Override
        public String describe() {
            return "timed";
        }

        @Override
        public String resultSummary() {
            return "";
        }

        @Override
        public boolean hasTimeout() {
            return false;
        }

        @Override
        public long progressStamp() {
            return 1L;
        }
    }

    private static TaskContext context() {
        return new TaskContext(null, null, null, null, null);
    }

    private static TaskStartContext start(String tool) {
        return start(tool, 1);
    }

    private static TaskStartContext start(String tool, long jobId) {
        return new TaskStartContext(
                tool,
                null,
                null,
                true,
                false,
                false,
                1,
                jobId,
                0,
                false,
                ServerSettings.DEFAULTS,
                context(),
                null,
                "test");
    }

    private static final class SpinningTask implements Task {
        @Override
        public String type() {
            return "spinning_task";
        }

        @Override
        public void start(TaskContext context) {}

        @Override
        public TaskStatus tick(TaskContext context) {
            return TaskStatus.RUNNING;
        }

        @Override
        public void stop(TaskContext context) {}

        @Override
        public String describe() {
            return "spinning";
        }

        @Override
        public String resultSummary() {
            return "";
        }
    }

    @Test
    void aRestoredActivationAlreadyPastItsDeadlineTimesOutBeforeTicking() {
        ActiveTaskController controller = new ActiveTaskController(() -> 1);
        java.util.concurrent.atomic.AtomicInteger ticked = new java.util.concurrent.atomic.AtomicInteger();
        dev.friendai.task.Task counting = new dev.friendai.task.Task() {
            public String type() {
                return "counting";
            }

            public void start(dev.friendai.task.TaskContext c) {}

            public dev.friendai.task.TaskStatus tick(dev.friendai.task.TaskContext c) {
                ticked.incrementAndGet();
                return dev.friendai.task.TaskStatus.RUNNING;
            }

            public void stop(dev.friendai.task.TaskContext c) {}

            public String describe() {
                return "counting";
            }

            public String resultSummary() {
                return "";
            }

            public boolean hasTimeout() {
                return true;
            }
        };
        // The activation already spent the whole 1-second budget before the save, so no further mutating tick runs.
        controller.start(counting, start("mine_blocks"), 20, 1);

        var result = controller.tick(context()).orElseThrow();
        assertEquals(TaskStatus.FAILED, result.status());
        assertEquals("timed out", result.summary(), "a restored past-deadline activation times out before its tick");
        assertEquals(0, ticked.get(), "the restored task must not run one more mutating tick");
    }

    /** A task that declares a wait with its own deadline, so the wait-expiry report is observable. */
    private static final class WaitingTask implements Task {
        private final int waiting;
        private final int limit;

        WaitingTask(int waiting, int limit) {
            this.waiting = waiting;
            this.limit = limit;
        }

        @Override
        public String type() {
            return "waiting_task";
        }

        @Override
        public void start(TaskContext context) {}

        @Override
        public TaskStatus tick(TaskContext context) {
            return TaskStatus.RUNNING;
        }

        @Override
        public void stop(TaskContext context) {}

        @Override
        public String describe() {
            return "waiting";
        }

        @Override
        public String resultSummary() {
            return "";
        }

        @Override
        public long progressStamp() {
            return 1L;
        }

        @Override
        public int waitingTicks() {
            return waiting;
        }

        @Override
        public int waitingLimitTicks() {
            return limit;
        }
    }

    @Test
    void aRestoredActivationKeepsTheStallWindowItAlreadyUsed() {
        ActiveTaskController controller = new ActiveTaskController(() -> 4);
        // A 4-second timeout gives a 40-tick window; the activation spent 30 of them before the save. The stall is
        // decided inside a tick, so a tick that reports nothing is the tick that ended on the stall.
        controller.start(new TimedTask(), start("mine_blocks"), 30);
        Optional<ActiveTaskController.Completion> stalled = Optional.empty();
        for (int i = 0; i < 20 && stalled.isEmpty(); i++) stalled = controller.tick(context());
        assertEquals(
                TaskDisposition.FAILED,
                stalled.orElseThrow().disposition(),
                "the restored activation stalls on the remainder of its window, not on a fresh one: "
                        + stalled.orElseThrow().summary());
    }

    @Test
    void anExpiredDeclaredWaitNamesTheWaitInsteadOfASilentStall() {
        ActiveTaskController controller = new ActiveTaskController(() -> 4);
        controller.start(new WaitingTask(21, 20), start("cook_food"));
        Optional<ActiveTaskController.Completion> expired = Optional.empty();
        for (int i = 0; i < 5 && expired.isEmpty(); i++) expired = controller.tick(context());

        assertEquals(TaskDisposition.FAILED, expired.orElseThrow().disposition());
        assertTrue(
                expired.orElseThrow().summary().contains("waited"),
                "the report names the wait that ran past its deadline: "
                        + expired.orElseThrow().summary());
        assertFalse(
                expired.orElseThrow().summary().contains("no progress for"),
                "an expired declared wait is not reported as a silent stall: "
                        + expired.orElseThrow().summary());
    }
}
