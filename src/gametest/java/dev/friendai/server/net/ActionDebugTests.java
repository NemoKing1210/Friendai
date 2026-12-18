package dev.friendai.server.net;

import dev.friendai.debug.DebugAction;
import dev.friendai.debug.DebugTarget;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.protocol.debug.ActionDebugView;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

/** Server assembly checks for the action overlay shown above each companion. */
public final class ActionDebugTests {
    @GameTest
    public void activeTaskFieldsExplainWhatTheCompanionIsDoing(GameTestHelper helper) {
        CompanionEntity companion = helper.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.executionCoordinator().start(new DescriptiveTask(), "debug_action");

        ActionDebugView.CompanionActivity activity = ActionDebugStream.build(
                ServerRuntimeRegistry.getOrCreate(helper.getLevel().getServer()), companion);

        helper.assertValueEqual(activity.companionId(), companion.getId(), "companion id");
        helper.assertValueEqual(activity.task(), "debug action test", "task description");
        helper.assertValueEqual(activity.taskStatus(), "phase=waiting, tries=1", "task status");
        helper.assertValueEqual(activity.waitingTicks(), 40, "waiting ticks");
        helper.assertValueEqual(activity.waitingLimitTicks(), 200, "waiting limit");
        helper.assertValueEqual(activity.targetAction(), "break", "target action token");
        helper.assertValueEqual(activity.targetDetail(), "Mine minecraft:oak_log", "target detail");
        helper.assertTrue(!activity.navState().isBlank(), "the navigator state is always present");
        helper.assertTrue(activity.error().isBlank(), "a healthy task reports no issue");
        helper.succeed();
    }

    @GameTest
    public void aThrowingHookDoesNotBreakTheView(GameTestHelper helper) {
        CompanionEntity companion = helper.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.executionCoordinator().start(new ThrowingTask(), "debug_action_throwing");

        ActionDebugView.CompanionActivity activity = ActionDebugStream.build(
                ServerRuntimeRegistry.getOrCreate(helper.getLevel().getServer()), companion);

        helper.assertValueEqual(activity.task(), "debug throwing action test", "the task line survives a failing hook");
        helper.assertTrue(
                activity.error().contains("debug: task status unavailable"),
                "the failing hook is reported in the issue line: " + activity.error());
        helper.succeed();
    }

    private static final class DescriptiveTask implements Task {
        @Override
        public String type() {
            return "debug_action";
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
            return "debug action test";
        }

        @Override
        public String resultSummary() {
            return "";
        }

        @Override
        public String debugStatus() {
            return "phase=waiting, tries=1";
        }

        @Override
        public int waitingTicks() {
            return 40;
        }

        @Override
        public int waitingLimitTicks() {
            return 200;
        }

        @Override
        public List<DebugTarget> debugTargets() {
            return List.of(new DebugTarget(1, 2, 3, DebugAction.BREAK, "Mine minecraft:oak_log"));
        }
    }

    private static final class ThrowingTask implements Task {
        @Override
        public String type() {
            return "debug_action_throwing";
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
            return "debug throwing action test";
        }

        @Override
        public String resultSummary() {
            return "";
        }

        @Override
        public String debugStatus() {
            throw new IllegalStateException("broken status hook");
        }
    }
}
