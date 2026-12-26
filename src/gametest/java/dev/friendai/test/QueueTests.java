package dev.friendai.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.agent.verify.OutcomeChecker;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.HoldKey;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.JobState;
import dev.friendai.execution.queue.PlanOptions;
import dev.friendai.execution.queue.PlanStatus;
import dev.friendai.execution.queue.QueueHold;
import dev.friendai.execution.queue.QueueSave;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.queue.RetryPolicy;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolExecutor;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.inventory.minecraft.task.PickupItemsTask;
import dev.friendai.features.inventory.minecraft.task.StoreItemsTask;
import dev.friendai.features.navigation.minecraft.task.StayTask;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.presentation.companion.QueueRow;
import dev.friendai.protocol.ProtocolCapabilities;
import dev.friendai.protocol.control.ControlRequest;
import dev.friendai.server.agent.OutcomeFacts;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.interact.ContainerAccess;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.task.queue.CompanionGuardFacts;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;

/** End-to-end queue tool validation on the server. */
public final class QueueTests {
    private static final class ThrowOnStartTask implements Task {
        @Override
        public String type() {
            return "throw_on_restore_start";
        }

        @Override
        public void start(TaskContext context) {
            throw new IllegalStateException("restore start failed");
        }

        @Override
        public TaskStatus tick(TaskContext context) {
            return TaskStatus.RUNNING;
        }

        @Override
        public void stop(TaskContext context) {}

        @Override
        public String describe() {
            return "throwing restore task";
        }

        @Override
        public String resultSummary() {
            return "unexpected completion";
        }
    }

    /** A task that dies after its tool may already have committed part of its work. */
    private static final class CrashOnTickTask implements Task {
        @Override
        public String type() {
            return "move_items";
        }

        @Override
        public void start(TaskContext context) {}

        @Override
        public TaskStatus tick(TaskContext context) {
            throw new IllegalStateException("crashed before it recorded where it stopped");
        }

        @Override
        public void stop(TaskContext context) {}

        @Override
        public String describe() {
            return "transfer";
        }

        @Override
        public String resultSummary() {
            return "unexpected completion";
        }
    }

    /** Ends at once with a plain failure, the shape an ordinary task reports when it cannot do its work. */
    private static final class FailingTask implements Task {
        @Override
        public String type() {
            return "failing_work";
        }

        @Override
        public void start(TaskContext context) {}

        @Override
        public TaskStatus tick(TaskContext context) {
            return TaskStatus.FAILED;
        }

        @Override
        public void stop(TaskContext context) {}

        @Override
        public String describe() {
            return "failing work";
        }

        @Override
        public String resultSummary() {
            return "could not do the work";
        }
    }

    /** Ends at once with a measured remainder, the shape a delivery that ran short reports. */
    private static final class PartialWorkTask implements Task {
        @Override
        public String type() {
            return "partial_work";
        }

        @Override
        public void start(TaskContext context) {}

        @Override
        public TaskStatus tick(TaskContext context) {
            return TaskStatus.FAILED;
        }

        @Override
        public void stop(TaskContext context) {}

        @Override
        public String describe() {
            return "partial handover";
        }

        @Override
        public String resultSummary() {
            return "handed over 3 of 8 wheat";
        }

        @Override
        public Optional<TaskWorkResult> workResult() {
            return Optional.of(new TaskWorkResult(
                    List.of(new TaskWorkResult.Line("minecraft:wheat", 8, 3, TaskWorkResult.Evidence.HANDED_OVER)),
                    "short_stock",
                    "",
                    "hand over the remaining wheat"));
        }
    }

    /** Records what the coordinator tells the brain, so a stop can be told apart from a finish. */
    private static final class RecordingSink implements TaskEventSink {
        final List<String> finished = new ArrayList<>();
        final List<String> cancelled = new ArrayList<>();

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {
            finished.add(toolName + ":" + status);
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {
            cancelled.add(toolName + ":" + reason);
        }
    }

    /**
     * The seam BrainServiceTests uses to count turns: every request is recorded and answered without a model, so a
     * status read that wrongly posted a brain event would show up here as a request.
     */
    private static final class CountingGateway implements LlmGateway {
        final List<List<Message>> requests = Collections.synchronizedList(new ArrayList<>());

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            requests.add(new ArrayList<>(messages));
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        }
    }

    private static QueuedStep stayStep(UUID principal) {
        return new QueuedStep(
                "stay",
                new JsonObject(),
                null,
                List.of(),
                GuardAction.WAIT,
                FailurePolicy.ASK,
                1,
                List.of(),
                principal,
                false);
    }

    /** A cancel of an unknown or finished id is an error, not a silent success. */
    @GameTest(maxTicks = 200)
    public void queueEditCancelValidatesItsTargetAndReportsWhatItCancelled(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Caller ownerCaller = new Caller(owner, "queue-test", AccessLevel.OWNER);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        var coordinator = companion.executionCoordinator();
        long plan = coordinator.enqueuePlan(
                "cancel me",
                List.of(new QueuedStep(
                        "stay", new JsonObject(), null, List.of(), GuardAction.WAIT, FailurePolicy.ASK, 1, List.of())),
                List.of(context -> new Task() {
                    @Override
                    public String type() {
                        return "stay";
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
                        return "stay";
                    }

                    @Override
                    public String resultSummary() {
                        return "";
                    }
                }),
                PlanOptions.DEFAULT);
        long job = coordinator.queue().jobsOfPlan(plan).getFirst().id();

        ToolResult unknown = run(tools, "queue_edit", "{\"action\":\"cancel\",\"job\":9999}", ownerCaller);
        h.assertTrue(unknown.error(), "an unknown id is refused: " + unknown.content());
        h.assertTrue(unknown.content().contains("9999"), unknown.content());

        ToolResult cancelled = run(tools, "queue_edit", "{\"action\":\"cancel\",\"job\":" + job + "}", ownerCaller);
        h.assertTrue(!cancelled.error(), "a real cancel succeeds: " + cancelled.content());

        ToolResult again = run(tools, "queue_edit", "{\"action\":\"cancel\",\"job\":" + job + "}", ownerCaller);
        h.assertTrue(again.error(), "cancelling a settled id is an error: " + again.content());

        var structuredStep = new QueuedStep(
                "stay", new JsonObject(), null, List.of(), GuardAction.WAIT, FailurePolicy.ASK, 1, List.of());
        long structured = coordinator.enqueuePlan(
                "structured cancel",
                new dev.friendai.execution.queue.PlanDefinition(
                        List.of(new dev.friendai.execution.queue.PlanNode.Action(structuredStep))),
                PlanOptions.DEFAULT,
                Map.of("stay", (context, step) -> new StayTask(40)));
        for (int i = 0; i < 5 && coordinator.queue().jobsOfPlan(structured).isEmpty(); i++) coordinator.tick();
        h.assertTrue(
                !coordinator.queue().jobsOfPlan(structured).isEmpty(), "the structured plan emitted its step as a job");
        long structuredJob =
                coordinator.queue().jobsOfPlan(structured).getFirst().id();
        ToolResult wholePlan =
                run(tools, "queue_edit", "{\"action\":\"cancel\",\"job\":" + structuredJob + "}", ownerCaller);
        h.assertFalse(
                wholePlan.error(),
                "cancelling a structured-plan step is an applied outcome, not an error: " + wholePlan.content());
        h.assertTrue(
                wholePlan.content().contains("applied")
                        && wholePlan.content().contains("structured plan #" + structured)
                        && wholePlan.content().contains("whole plan was cancelled"),
                "the outcome names the whole-plan cancellation: " + wholePlan.content());
        h.assertTrue(
                coordinator.queue().plan(structured).isEmpty()
                        || coordinator.queue().planStatus(structured) != dev.friendai.execution.queue.PlanStatus.ACTIVE,
                "the structured plan really stopped");
        coordinator.stop("test over");
        h.succeed();
    }

    /**
     * The menu can defer one pending job by its live row identity while an unrelated eligible job runs; pause resumes
     * only that row, and a stale click or a click naming another companion or tool never touches it.
     */
    @GameTest(maxTicks = 400)
    public void menuDefersOnePendingJobWhileEligibleWorkContinuesAndRefusesStaleRows(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "job-hold", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity companion = manager.create(owner, "Ada").body().orElseThrow();
        CompanionEntity sibling = manager.create(owner, "Beck").body().orElseThrow();
        CompanionId primaryId = companion.companionId().orElseThrow();
        CompanionId siblingId = sibling.companionId().orElseThrow();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        runtime.protocolConnections().negotiateForTest(owner, ProtocolCapabilities.friendai());
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.resume();
        long first = coordinator.enqueue(
                new QueuedStep(
                        "smelt_items",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of(),
                        owner.getUUID(),
                        false),
                ctx -> new StayTask(6));
        long smelt = coordinator.enqueue(
                new QueuedStep(
                        "smelt_items",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of(),
                        owner.getUUID(),
                        false),
                ctx -> new StayTask(6));
        long other = coordinator.enqueue(
                new QueuedStep(
                        "mine_blocks",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of(),
                        owner.getUUID(),
                        false),
                ctx -> new StayTask(6));
        for (int i = 0; i < 3; i++) coordinator.tick();
        QueueRow row = coordinator.queueRows().stream()
                .filter(candidate -> candidate.id() == smelt)
                .findFirst()
                .orElseThrow();
        h.assertValueEqual(row.tool(), "smelt_items", "the menu row names the pending job");
        h.assertTrue(
                row.state().equals("ready") || row.state().equals("blocked"), "the smelt is pending: " + row.state());
        var q = coordinator.queue();
        // Stale clicks: wrong tool, wrong companion and a vanished id all leave the live job untouched.
        TestMenuRequests.handle(
                owner, new ControlRequest.QueueJobEdit(smelt, primaryId, "smelt_other", row.state(), "defer", 200));
        h.assertTrue(q.hold(HoldKey.job(smelt)).isEmpty(), "a wrong tool identity cannot hold the row");
        TestMenuRequests.handle(
                owner, new ControlRequest.QueueJobEdit(smelt, siblingId, "smelt_items", row.state(), "pause", 0));
        h.assertTrue(q.hold(HoldKey.job(smelt)).isEmpty(), "another companion cannot hold the row");
        TestMenuRequests.handle(
                owner,
                new ControlRequest.QueueJobEdit(smelt + 10_000, primaryId, "smelt_items", row.state(), "pause", 0));
        h.assertTrue(q.hold(HoldKey.job(smelt)).isEmpty(), "a vanished row id affects nothing");

        TestMenuRequests.handle(
                owner, new ControlRequest.QueueJobEdit(smelt, primaryId, "smelt_items", row.state(), "pause", 0));
        QueueHold paused = q.hold(HoldKey.job(smelt)).orElse(null);
        h.assertTrue(paused != null && paused.kind() == QueueHold.Kind.PAUSE, "the pending smelt can be paused");
        QueueRow pausedRow = coordinator.queueRows().stream()
                .filter(candidate -> candidate.id() == smelt)
                .findFirst()
                .orElseThrow();
        TestMenuRequests.handle(
                owner,
                new ControlRequest.QueueJobEdit(smelt, primaryId, pausedRow.tool(), pausedRow.state(), "resume", 0));
        h.assertTrue(q.hold(HoldKey.job(smelt)).isEmpty(), "resume releases the paused job");
        QueueRow resumedRow = coordinator.queueRows().stream()
                .filter(candidate -> candidate.id() == smelt)
                .findFirst()
                .orElseThrow();
        TestMenuRequests.handle(
                owner,
                new ControlRequest.QueueJobEdit(smelt, primaryId, resumedRow.tool(), resumedRow.state(), "defer", 200));
        QueueHold held = q.hold(HoldKey.job(smelt)).orElse(null);
        h.assertTrue(held != null && held.kind() == QueueHold.Kind.DEFER, "the pending smelt is deferred");
        h.assertTrue(held.wakeTick() >= q.clock() + 200, "the defer names its requested wake time: " + held);
        for (int i = 0; i < 60; i++) coordinator.tick();
        h.assertTrue(q.hold(HoldKey.job(smelt)).isPresent(), "the deferred smelt stays held before its wake time");
        h.assertTrue(
                q.job(smelt).isPresent() && q.job(smelt).get().state() != JobState.RUNNING,
                "the deferred smelt never ran while held");
        h.assertTrue(q.job(first).isEmpty(), "the unrelated first job finished");
        h.assertTrue(q.job(other).isEmpty(), "the separate eligible job ran and finished while the smelt waited");
        QueueRow fresh = coordinator.queueRows().stream()
                .filter(candidate -> candidate.id() == smelt)
                .findFirst()
                .orElseThrow();
        TestMenuRequests.handle(
                owner, new ControlRequest.QueueJobEdit(smelt, primaryId, fresh.tool(), fresh.state(), "resume", 0));
        h.assertTrue(q.hold(HoldKey.job(smelt)).isEmpty(), "explicit resume releases the deferred job");
        for (int i = 0; i < 40; i++) coordinator.tick();
        h.assertTrue(q.job(smelt).isEmpty(), "the resumed smelt runs and finishes");
        h.succeed();
    }

    @GameTest(maxTicks = 200)
    public void queueEditPauseStopsTheRunningStepAndResumeContinuesIt(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Caller ownerCaller = new Caller(owner, "queue-test", AccessLevel.OWNER);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        var coordinator = companion.executionCoordinator();
        int[] ticks = {0};
        long plan = coordinator.enqueuePlan(
                "held through the tool",
                List.of(new QueuedStep(
                        "stay", new JsonObject(), null, List.of(), GuardAction.WAIT, FailurePolicy.ASK, 1, List.of())),
                List.of(context -> new Task() {
                    @Override
                    public String type() {
                        return "stay";
                    }

                    @Override
                    public void start(TaskContext context) {}

                    @Override
                    public TaskStatus tick(TaskContext context) {
                        ticks[0]++;
                        return TaskStatus.RUNNING;
                    }

                    @Override
                    public void stop(TaskContext context) {}

                    @Override
                    public String describe() {
                        return "stay";
                    }

                    @Override
                    public String resultSummary() {
                        return "";
                    }
                }),
                PlanOptions.DEFAULT);
        long job = coordinator.queue().jobsOfPlan(plan).getFirst().id();
        coordinator.tick();
        h.assertTrue(coordinator.runningJobIs(job), "the queued step starts");
        int before = ticks[0];

        ToolResult paused = run(tools, "queue_edit", "{\"action\":\"pause\",\"plan\":" + plan + "}", ownerCaller);
        h.assertTrue(!paused.error(), "pause failed: " + paused.content());
        h.assertTrue(
                paused.content().contains("stops at its next tick"),
                "the acknowledgement names the boundary: " + paused.content());
        coordinator.tick();
        coordinator.tick();
        h.assertValueEqual(ticks[0], before, "no further work happens under the pause");

        ToolResult resumed = run(tools, "queue_edit", "{\"action\":\"resume\",\"plan\":" + plan + "}", ownerCaller);
        h.assertTrue(!resumed.error(), "resume failed: " + resumed.content());
        for (int i = 0; i < 4 && ticks[0] == before; i++) coordinator.tick();
        h.assertTrue(ticks[0] > before, "resuming continues the same step");
        coordinator.stop("test over");
        h.succeed();
    }

    private static ToolResult run(ToolExecutor tools, String name, String json) {
        JsonObject args = JsonParser.parseString(json).getAsJsonObject();
        return tools.execute(new ToolCall("queue-test", name, args, json, null));
    }

    private static ToolResult run(ToolExecutor tools, String name, String json, Caller caller) {
        JsonObject args = JsonParser.parseString(json).getAsJsonObject();
        return tools.execute(new ToolCall("queue-test", name, args, json, null), caller);
    }

    /** A structured plan with one failed step retries by plan id and shows that job id in the plan tree. */
    @GameTest(maxTicks = 120)
    public void queueEditRetriesUniqueFailedStructuredPlanStepByPlanId(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Caller ownerCaller = new Caller(owner, "queue-test", AccessLevel.OWNER);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        var coordinator = companion.executionCoordinator();
        var step = new QueuedStep(
                "wait", new JsonObject(), null, List.of(), GuardAction.WAIT, FailurePolicy.ASK, 1, List.of());
        long structured = coordinator.enqueuePlan(
                "retry structured",
                new dev.friendai.execution.queue.PlanDefinition(
                        List.of(new dev.friendai.execution.queue.PlanNode.Action(step))),
                PlanOptions.DEFAULT,
                Map.of(
                        "wait",
                        (context, ignored) -> new dev.friendai.features.interaction.minecraft.task.WaitTask(40)));
        for (int i = 0; i < 5 && coordinator.queue().jobsOfPlan(structured).isEmpty(); i++) coordinator.tick();
        h.assertTrue(
                !coordinator.queue().jobsOfPlan(structured).isEmpty(), "the structured plan emitted its step as a job");
        long jobId = coordinator.queue().jobsOfPlan(structured).getFirst().id();
        coordinator.queue().failPermanently(jobId, "test failure");

        ToolResult retried =
                run(tools, "queue_edit", "{\"action\":\"retry\",\"plan\":" + structured + "}", ownerCaller);
        h.assertFalse(retried.error(), "retrying by plan id succeeds: " + retried.content());
        h.assertTrue(
                retried.content().contains("job #" + jobId),
                "the applied retry names the retried job: " + retried.content());
        h.assertValueEqual(
                coordinator.queue().job(jobId).orElseThrow().state(),
                JobState.PENDING,
                "the failed step is pending again");

        ToolResult shown = run(tools, "queue_show", "{\"plan\":" + structured + "}", ownerCaller);
        h.assertFalse(shown.error(), shown.content());
        h.assertTrue(
                shown.content().contains("wait #" + jobId), "the plan tree shows the live job id: " + shown.content());
        coordinator.stop("test over");
        h.succeed();
    }

    /** A model-written craft chain is checked against the carried bag before admission, not on its first tick. */
    @GameTest(maxTicks = 120)
    public void queueAddPrefilightsACraftChainAgainstCarriedMaterials(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Caller ownerCaller = new Caller(owner, "queue-test", AccessLevel.OWNER);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        companion.executionCoordinator().suspend();
        companion.inventory().setItem(0, new ItemStack(Items.OAK_PLANKS, 2));
        companion.inventory().setItem(1, new ItemStack(Items.STICK, 4));
        String chain = "{\"steps\":[{\"tool\":\"craft_item\","
                + "\"args\":\"{\\\"item\\\":\\\"minecraft:stick\\\",\\\"count\\\":4}\"},"
                + "{\"tool\":\"craft_item\","
                + "\"args\":\"{\\\"item\\\":\\\"minecraft:torch\\\",\\\"count\\\":1}\"}]}";

        ToolResult refused = run(tools, "queue_add", chain, ownerCaller);
        h.assertTrue(refused.error(), "the chain without coal is refused before admission: " + refused.content());
        h.assertTrue(refused.content().contains("minecraft:torch"), refused.content());
        h.assertTrue(refused.content().contains("obtain_item"), "the refusal names the repair: " + refused.content());
        h.assertTrue(
                refused.content().contains("total"),
                "the refusal says the obtain count is a total: " + refused.content());
        h.assertValueEqual(companion.executionCoordinator().queue().planCount(), 0, "nothing was queued");

        companion.inventory().setItem(2, new ItemStack(Items.COAL, 1));
        ToolResult admitted = run(tools, "queue_add", chain, ownerCaller);
        h.assertFalse(admitted.error(), "enough carried coal admits the chain: " + admitted.content());
        h.succeed();
    }

    /** A step naming a non-existent item id is refused at queue_add, so it never queues and blocks later. */
    @GameTest(maxTicks = 120)
    public void queueAddRefusesAnUnknownItemIdInAStepArgument(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Caller ownerCaller = new Caller(owner, "queue-test", AccessLevel.OWNER);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        companion.executionCoordinator().suspend();

        ToolResult unknown = run(
                tools,
                "queue_add",
                "{\"steps\":[{\"tool\":\"obtain_item\",\"args\":\"{\\\"item\\\":\\\"minecraft:raw_rabbit\\\",\\\"count\\\":1}\"}]}",
                ownerCaller);
        h.assertTrue(unknown.error(), "an unknown item id is refused: " + unknown.content());
        h.assertTrue(unknown.content().contains("unknown item"), unknown.content());
        h.assertValueEqual(
                companion.executionCoordinator().queue().planCount(), 0, "no plan is queued for an unknown item");

        ToolResult valid = run(
                tools,
                "queue_add",
                "{\"steps\":[{\"tool\":\"obtain_item\",\"args\":\"{\\\"item\\\":\\\"minecraft:rabbit\\\",\\\"count\\\":1}\"}]}",
                ownerCaller);
        h.assertTrue(!valid.error(), "a real item id queues: " + valid.content());
        h.succeed();
    }

    @GameTest(maxTicks = 200)
    public void optimizedJobsExecuteTheMergedArgumentsAsTheOriginalPrincipal(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Caller ownerCaller = new Caller(owner, "queue-test", AccessLevel.OWNER);
        Caller optimizer = new Caller(UUID.randomUUID(), "helper", AccessLevel.TRUSTED);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        var coordinator = companion.executionCoordinator();
        coordinator.suspend();
        ToolResult added = run(
                tools,
                "queue_add",
                "{\"steps\":["
                        + "{\"tool\":\"mine_blocks\",\"args\":\"{\\\"block\\\":\\\"minecraft:coal_ore\\\",\\\"count\\\":2}\"},"
                        + "{\"tool\":\"mine_blocks\",\"args\":\"{\\\"block\\\":\\\"minecraft:iron_ore\\\",\\\"count\\\":3}\"}],"
                        + "\"optimize\":true}",
                ownerCaller);
        h.assertTrue(!added.error(), "queue_add failed: " + added.content());
        var queue = companion.executionCoordinator().queue();
        var plan = queue.plans().getFirst();
        var jobs = queue.jobsOfPlan(plan.id());
        h.assertTrue(jobs.size() == 2, "the differing block keeps both jobs pending");
        long second = jobs.get(1).id();
        ToolResult updated = run(
                tools,
                "queue_edit",
                "{\"action\":\"update\",\"job\":" + second
                        + ",\"args\":\"{\\\"block\\\":\\\"minecraft:coal_ore\\\",\\\"count\\\":3}\"}",
                ownerCaller);
        h.assertTrue(!updated.error(), "update failed: " + updated.content());
        ToolResult optimized =
                run(tools, "queue_edit", "{\"action\":\"optimize\",\"plan\":" + plan.id() + "}", optimizer);
        h.assertTrue(!optimized.error(), "optimize failed: " + optimized.content());
        h.assertTrue(optimized.content().contains("count=5"), "the jobs should merge: " + optimized.content());
        coordinator.resume();
        String[] started = {null};
        boolean[] principalKept = {false};
        h.succeedWhen(() -> {
            coordinator.tick();
            if (started[0] == null) {
                var task = coordinator.current().orElse(null);
                if (task == null || !task.describe().startsWith("mining")) return;
                started[0] = task.describe();
                principalKept[0] =
                        owner.equals(coordinator.activeJob().orElseThrow().principal());
            }
            h.assertTrue(started[0].contains("mining 5"), "execution must use the merged count, got: " + started[0]);
            h.assertTrue(principalKept[0], "the optimized job keeps its original principal");
        });
    }

    /** A repair that prunes a satisfied acquisition step remaps the dependent step's after index. */
    @GameTest
    public void queueRepairRemapsDependencyPastSatisfiedAcquisition(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Caller ownerCaller = new Caller(owner, "queue-test", AccessLevel.OWNER);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        companion.inventory().setItem(0, new ItemStack(Items.COBBLESTONE, 3));
        var queue = companion.executionCoordinator().queue();
        JsonObject dropArgs = new JsonObject();
        dropArgs.addProperty("item", "minecraft:dirt");
        dropArgs.addProperty("count", 1);
        long planId = queue.addPlan(
                        "repair",
                        List.of(new QueuedStep(
                                "drop_items", dropArgs, null, List.of(), GuardAction.WAIT, null, 1, List.of())),
                        PlanOptions.DEFAULT)
                .planId();
        long failed = queue.jobsOfPlan(planId).getFirst().id();
        queue.fail(failed, "test failure");
        String replacement = "{\"action\":\"replace\",\"job\":" + failed + ",\"steps\":["
                + "{\"tool\":\"obtain_item\",\"args\":\"{\\\"item\\\":\\\"minecraft:cobblestone\\\",\\\"count\\\":3}\"},"
                + "{\"tool\":\"drop_items\",\"args\":\"{\\\"item\\\":\\\"minecraft:dirt\\\",\\\"count\\\":1}\",\"after\":[1]}]}";
        ToolResult result = run(tools, "queue_edit", replacement, ownerCaller);
        h.assertFalse(result.error(), "repair should accept the remapped dependency: " + result.content());
        var jobs = queue.jobsOfPlan(planId);
        h.assertValueEqual(jobs.size(), 1, "the satisfied acquisition step was pruned: " + jobs);
        h.assertTrue(jobs.getFirst().tool().equals("drop_items"), "the dependent step remains: " + jobs);
        h.assertTrue(
                jobs.getFirst().after().isEmpty(),
                "the dependency on the pruned step is dropped: "
                        + jobs.getFirst().after());
        h.succeed();
    }

    @GameTest
    public void queueAddRejectsBadStepsWithoutAdding(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        ToolResult badDependency = run(
                tools,
                "queue_add",
                "{\"steps\":[{\"tool\":\"drop_items\",\"args\":\"{\\\"item\\\":\\\"minecraft:dirt\\\",\\\"count\\\":1}\",\"after\":[1]}]}");
        h.assertTrue(badDependency.error(), "forward dependency should fail: " + badDependency.content());
        h.assertTrue(
                companion.executionCoordinator().queue().jobCount() == 0
                        && companion.executionCoordinator().queue().planCount() == 0,
                "invalid input partially changed the queue");
        h.succeed();
    }

    /**
     * "If you have a pickaxe, mine stone" with no else, queued for a companion with no pickaxe: the plan would finish
     * at once and report success with nothing done. A live player request was swallowed exactly this way.
     */
    @GameTest
    public void queueAddRefusesAPlanWhoseConditionsSkipEveryStep(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Caller caller = new Caller(owner, "queue-test", AccessLevel.OWNER);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        String idle = "{\"goal\":\"get stone\",\"steps\":[{\"when\":{\"type\":\"has_item\",\"item\":"
                + "\"minecraft:wooden_pickaxe\"},\"then\":[{\"tool\":\"jump\"}]}]}";
        ToolResult refused = run(tools, "queue_add", idle, caller);
        h.assertTrue(
                refused.error() && refused.content().contains("without doing anything"),
                "a plan that runs no step must be refused: " + refused.content());
        h.assertValueEqual(companion.executionCoordinator().queue().planCount(), 0, "nothing was queued");

        companion.inventory().addItem(new ItemStack(Items.WOODEN_PICKAXE));
        ToolResult queued = run(tools, "queue_add", idle, caller);
        h.assertTrue(!queued.error(), "the same plan runs once its condition holds: " + queued.content());
        h.succeed();
    }

    /**
     * The same order admitted by the planner is refused by the tool: a plan that does not deliver what the owner asked
     * for never starts, and the refusal names the missing delivery.
     */
    @GameTest
    public void queueAddRefusesAPartialOwnerDelivery(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Caller caller = new Caller(owner, "queue-test", AccessLevel.OWNER);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        String partial = "{\"goal\":\"give me 4 cobblestone\",\"steps\":["
                + "{\"tool\":\"give_items\",\"args\":\"{\\\"item\\\":\\\"minecraft:cobblestone\\\",\\\"count\\\":2}\"}]}";
        ToolResult refused = run(tools, "queue_add", partial, caller);
        h.assertTrue(
                refused.error() && refused.content().contains("does not cover the order"),
                "a partial delivery must not start: " + refused.content());
        h.assertTrue(
                refused.content().contains("owner 4"), "the refusal names the missing quantity: " + refused.content());
        h.assertValueEqual(companion.executionCoordinator().queue().planCount(), 0, "nothing was queued");

        String whole = "{\"goal\":\"give me 4 cobblestone\",\"steps\":["
                + "{\"tool\":\"give_items\",\"args\":\"{\\\"item\\\":\\\"minecraft:cobblestone\\\",\\\"count\\\":4}\"}]}";
        ToolResult queued = run(tools, "queue_add", whole, caller);
        h.assertTrue(!queued.error(), "the full delivery is admitted: " + queued.content());
        h.succeed();
    }

    @GameTest
    public void queueShowIncludesPlanAndJobs(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Caller caller = new Caller(owner, "queue-test", AccessLevel.OWNER);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        ToolResult added = run(
                tools,
                "queue_add",
                "{\"goal\":\"drop dirt\",\"steps\":[{\"tool\":\"drop_items\",\"args\":\"{\\\"item\\\":\\\"minecraft:dirt\\\",\\\"count\\\":1}\"}]}",
                caller);
        h.assertTrue(!added.error(), "queue_add failed: " + added.content());
        ToolResult shown = run(tools, "queue_show", "{}", caller);
        h.assertTrue(
                !shown.error()
                        && shown.content().contains("drop dirt")
                        && shown.content().contains("drop_items"),
                "queue_show did not include the added plan: " + shown.content());
        h.succeed();
    }

    @GameTest
    public void activeQueueJobSurvivesEntitySave(GameTestHelper h) {
        CompanionEntity original = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        original.setOwner(owner);
        original.executionCoordinator()
                .enqueue(
                        new QueuedStep(
                                "stay",
                                new JsonObject(),
                                null,
                                List.of(),
                                GuardAction.WAIT,
                                FailurePolicy.ASK,
                                1,
                                List.of(),
                                owner,
                                false),
                        ctx -> new StayTask());
        TagValueOutput output = TagValueOutput.createWithContext(
                ProblemReporter.DISCARDING, h.getLevel().registryAccess());
        original.saveWithoutId(output);
        CompanionEntity restored = h.spawn(FriendaiEntities.COMPANION, 5, 2, 5);
        restored.load(
                TagValueInput.create(ProblemReporter.DISCARDING, h.getLevel().registryAccess(), output.buildResult()));
        h.assertTrue(restored.executionCoordinator().queue().jobCount() == 1, "queued job did not restore");
        h.assertTrue(
                restored.executionCoordinator().queue().jobs().getFirst().state()
                        == dev.friendai.execution.queue.JobState.RUNNING,
                "active job state did not restore");
        h.assertTrue(
                restored.executionCoordinator().suspended(), "restored owner work waits while the owner is offline");
        h.assertTrue(
                restored.executionCoordinator().current().isEmpty(),
                "restored owner work must not start before the owner logs in");
        long jobId = restored.executionCoordinator().queue().jobs().getFirst().id();
        h.assertTrue(
                restored.executionCoordinator().persistenceActiveJobId() == jobId,
                "the deferred task is still the active work of its job for persistence");
        h.assertTrue(
                restored.executionCoordinator().persistenceTaskState().isPresent(),
                "the deferred checkpoint must survive a save");
        TagValueOutput secondOutput = TagValueOutput.createWithContext(
                ProblemReporter.DISCARDING, h.getLevel().registryAccess());
        restored.saveWithoutId(secondOutput);
        CompanionEntity again = h.spawn(FriendaiEntities.COMPANION, 6, 2, 6);
        again.load(TagValueInput.create(
                ProblemReporter.DISCARDING, h.getLevel().registryAccess(), secondOutput.buildResult()));
        h.assertTrue(
                again.executionCoordinator().queue().jobCount() == 1,
                "a save while the owner is away must keep the restored queue");
        h.assertTrue(
                again.executionCoordinator().queue().jobs().getFirst().state()
                        == dev.friendai.execution.queue.JobState.RUNNING,
                "the deferred job stays running across the save");
        h.assertTrue(again.executionCoordinator().suspended(), "the second restore also waits for the owner");
        CompanionManager.get(h.getLevel().getServer()).register(again);
        GameTestSupport.runtime(h.getLevel().getServer()).sessions().onOwnerJoined(owner);
        h.assertTrue(
                again.executionCoordinator()
                        .current()
                        .map(task -> task.type().equals("stay"))
                        .orElse(false),
                "the restored task starts when the owner joins");
        h.succeed();
    }

    @GameTest
    public void restoredAskPlanWaitsAfterTaskStartFailure(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ExecutionCoordinator execution = new ExecutionCoordinator(companion, () -> 32, () -> true);
        JobQueue queue = new JobQueue(companion.serverSettings().queueLimits());
        JobQueue.Added plan = queue.addPlan(
                "restored decision",
                List.of(new QueuedStep(
                        "throw_on_restore_start",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of())),
                new PlanOptions(0, FailurePolicy.ASK, 0));
        long jobId = plan.jobIds().getFirst();
        queue.markRunning(jobId);

        execution.installRestoredState(new QueueSave.Decoded(queue, jobId), Map.of(), Map.of(), new ThrowOnStartTask());
        execution.tick();

        Job failed = execution.queue().job(jobId).orElseThrow();
        h.assertTrue(failed.state() == JobState.FAILED, "failed restored task should stay failed");
        h.assertTrue(
                execution.queue().planStatus(plan.planId()) == PlanStatus.NEEDS_DECISION,
                "failed ASK plan should still require a decision");
        h.assertTrue(execution.current().isEmpty(), "default follow must wait for the owner's decision");
        h.succeed();
    }

    @GameTest(maxTicks = 200)
    public void theOutcomeSnapshotReadsHealthAndFoodOffTheBody(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        companion.setHealth(companion.getMaxHealth() * 0.5f);

        var snapshot = dev.friendai.server.agent.OutcomeFacts.snapshot(companion);
        h.assertValueEqual(snapshot.healthPercent(), 50, "the snapshot carries the body's health");
        h.assertTrue(snapshot.foodLevel() >= 0, "and its hunger: " + snapshot.foodLevel());
        h.succeed();
    }

    @GameTest(maxTicks = 300)
    public void theLastDirectJobCanBeRetriedAfterItStops(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.resume();
        coordinator.enqueue(
                new QueuedStep(
                        "stay",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of(),
                        owner.getUUID(),
                        false),
                ctx -> new StayTask());
        for (int i = 0; i < 5; i++) {
            coordinator.tick();
        }
        coordinator.stop("test");
        coordinator.tick();
        h.assertValueEqual(coordinator.queue().jobCount(), 0, "the stopped job is gone");
        h.assertFalse(coordinator.retryLast() == false, "the last direct job can be retried");
        h.assertValueEqual(coordinator.queue().jobCount(), 1, "retry queues exactly one job again");
        h.assertValueEqual(coordinator.queue().jobs().getFirst().tool(), "stay", "retry keeps the same tool");
        h.succeed();
    }

    /**
     * A history row that names an older direct job is retried by its own identity: the newest activation of another
     * job is never replayed in its place, and a row that left both the queue and this session's record is refused
     * with a reason instead of doing something else.
     */
    @GameTest(maxTicks = 300)
    public void anOlderHistoryRowIsRetriedByItsOwnIdentity(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.resume();

        long first = coordinator.enqueue(
                new QueuedStep(
                        "give_items",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of()),
                ctx -> new FailingTask());
        for (int i = 0; i < 40 && coordinator.queue().job(first).isPresent(); i++) coordinator.tick();
        h.assertValueEqual(
                coordinator.retryLast(first, "FAILED").outcome(),
                RetryPolicy.Outcome.QUEUED,
                "a row that failed without remarking on its work is replayed from this session's record");

        long second = coordinator.enqueue(stayStep(owner.getUUID()), ctx -> new StayTask(1));
        for (int i = 0; i < 40 && coordinator.queue().job(second).isPresent(); i++) coordinator.tick();
        h.assertTrue(first != second, "the two activations are distinct jobs");

        // The older row is still remembered by its own id, so a click on it replays that row — never the newer job.
        h.assertValueEqual(
                coordinator.retryLast(first, "FAILED").outcome(),
                RetryPolicy.Outcome.QUEUED,
                "an older history row is retried by its own identity");
        Job retried = coordinator.queue().jobs().getFirst();
        h.assertValueEqual(retried.tool(), "give_items", "the queued job is the older row, not the newer stay");
        h.assertTrue(retried.id() != second, "the newer activation is never chosen to stand in for the older row");
        h.succeed();
    }

    /**
     * A failed job the queue still lists answers from its own state: an attempt that may have changed the world
     * without recording where is refused under that row's own identity, and the row stays exactly as it stopped.
     */
    @GameTest(maxTicks = 300)
    public void aListedFailedRowIsAnsweredFromItsOwnState(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.setCommitsWorldEffects(tool -> tool.equals("move_items"));
        coordinator.resume();

        long job = coordinator.enqueue(
                new QueuedStep(
                        "move_items",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of()),
                ctx -> new CrashOnTickTask());
        for (int i = 0;
                i < 20
                        && coordinator
                                .queue()
                                .job(job)
                                .filter(queued -> queued.state() == JobState.FAILED)
                                .isEmpty();
                i++) coordinator.tick();
        h.assertValueEqual(
                coordinator.queue().job(job).orElseThrow().state(), JobState.FAILED, "the crash settles failed");

        // A crash without a readable checkpoint must still refuse the replay, or the withdrawal would apply twice.
        h.assertValueEqual(
                coordinator.retryLast(job, "FAILED").outcome(),
                RetryPolicy.Outcome.UNRECORDED,
                "a committed attempt with no usable checkpoint is refused by its own row");
        h.assertValueEqual(
                coordinator.queue().job(job).orElseThrow().state(), JobState.FAILED, "the refused row stays failed");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aTaskThatFinishesFarFromTheOwnerStillReportsTheOwnerDistanceDelta(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        // A live owner, because the distance fact is read through the player list.
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "far", 2, 2, 2, true).player();
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.resume();
        RecordingSink events = new RecordingSink();
        coordinator.setEventSink(events);

        var before = OutcomeFacts.snapshot(companion);
        h.assertTrue(before.ownerDistance() >= 0, "the online owner must have a distance: " + before.ownerDistance());

        // The owner walks ~20 blocks away while the companion stays put, and the queued stay still ends by itself.
        Vec3 far = h.absoluteVec(new Vec3(15, 2, 15));
        owner.teleportTo(far.x, far.y, far.z);
        coordinator.enqueue(stayStep(owner.getUUID()), ctx -> new StayTask(40));
        for (int i = 0; i < 80 && coordinator.queue().jobCount() > 0; i++) coordinator.tick();
        h.assertValueEqual(coordinator.queue().jobCount(), 0, "the short stay finishes on its own");
        h.assertTrue(events.finished.contains("stay:SUCCESS"), "the finish is reported: " + events.finished);

        var after = OutcomeFacts.snapshot(companion);
        h.assertTrue(
                after.ownerDistance() - before.ownerDistance() >= 8,
                "the owner is far away by the end: " + before.ownerDistance() + " -> " + after.ownerDistance());
        var outcome = OutcomeChecker.check(before, after, true, List.of(), new CompanionGuardFacts(companion));
        h.assertTrue(
                outcome.factsLine().contains("owner " + after.ownerDistance() + " blocks away"),
                "the finished task reports the owner distance: " + outcome.factsLine());
        h.succeed();
    }

    @GameTest(maxTicks = 200)
    public void anOwnerStopDoesNotProduceATaskFinishedEvent(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.resume();
        RecordingSink events = new RecordingSink();
        coordinator.setEventSink(events);
        coordinator.enqueue(stayStep(owner.getUUID()), ctx -> new StayTask(200));
        for (int i = 0; i < 5; i++) coordinator.tick();
        h.assertTrue(coordinator.current().isPresent(), "the queued stay runs before the stop");
        h.assertTrue(events.finished.isEmpty(), "nothing finished before the stop: " + events.finished);

        coordinator.stop("owner asked");
        coordinator.tick();

        h.assertTrue(events.finished.isEmpty(), "an owner stop is a cancellation, not a finish: " + events.finished);
        h.assertTrue(
                events.cancelled.contains("stay:owner asked"),
                "the stop reaches the brain as a cancellation: " + events.cancelled);
        h.succeed();
    }

    /**
     * A direct task's history id is its activation id, which can coincide with a live queue job id. Targeted Retry on the
     * direct row must not requeue that unrelated queue job.
     */
    @GameTest(maxTicks = 300)
    public void aDirectRowRetryDoesNotReplayACollidingQueueJob(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.resume();
        // A queued job that fails and stays listed with a small id.
        long queued = coordinator.enqueue(stayStep(owner.getUUID()), ctx -> new StayTask(200));
        for (int i = 0; i < 3; i++) coordinator.tick();
        coordinator.stop("test");
        coordinator.tick();
        // Reload the runnable queue so the stopped job is gone, then start a direct task whose activation id equals it.
        coordinator.start(new StayTask(200), "stay");
        coordinator.stop("test direct");
        coordinator.tick();

        // Retry the direct row by an id equal to the (now gone) queue job id: it must not requeue a queue job.
        coordinator.retryLast((int) queued, "FAILED");
        h.assertTrue(
                coordinator.queue().job(queued).isEmpty(), "a direct-row retry did not requeue an unrelated queue id");
        h.succeed();
    }

    @GameTest(maxTicks = 300)
    public void aCancelledQueuedJobCanBeRetriedAndRunsToCompletion(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.resume();
        RecordingSink events = new RecordingSink();
        coordinator.setEventSink(events);
        coordinator.enqueue(stayStep(owner.getUUID()), ctx -> new StayTask(15));
        for (int i = 0; i < 4; i++) coordinator.tick();
        coordinator.stop("owner asked");
        coordinator.tick();
        h.assertValueEqual(coordinator.queue().jobCount(), 0, "the stopped job is gone");

        h.assertTrue(coordinator.retryLast(), "a cancelled direct job can be retried");
        h.assertValueEqual(coordinator.queue().jobCount(), 1, "retry queues the job again");
        h.assertValueEqual(coordinator.queue().jobs().getFirst().tool(), "stay", "the retried job is the same tool");
        long retried = coordinator.queue().jobs().getFirst().id();

        for (int i = 0; i < 80 && coordinator.queue().job(retried).isPresent(); i++) coordinator.tick();

        h.assertTrue(coordinator.queue().job(retried).isEmpty(), "the retried stay leaves the queue when it ends");
        h.assertValueEqual(coordinator.queue().jobCount(), 0, "the completed retry leaves no job behind");
        h.assertTrue(events.finished.contains("stay:SUCCESS"), "the retry finishes on its own: " + events.finished);
        h.succeed();
    }

    /**
     * One accepted Retry, and the refusals that keep a stale or successful click from doing the work twice.
     */
    @GameTest(maxTicks = 300)
    public void aRetryNamesTheJobAndRefusesWhenReplayingItWouldBeWrong(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.resume();

        h.assertValueEqual(
                coordinator.retryLast(7, "FAILED").outcome(),
                RetryPolicy.Outcome.NOTHING,
                "nothing was started in this session");
        long jobId = coordinator.enqueue(stayStep(owner.getUUID()), ctx -> new StayTask(200));
        for (int i = 0; i < 5; i++) coordinator.tick();
        coordinator.stop("test");
        coordinator.tick();

        h.assertValueEqual(
                coordinator.retryLast(jobId + 1, "FAILED").outcome(),
                RetryPolicy.Outcome.STALE,
                "a click for another job cannot replay this one");
        h.assertValueEqual(coordinator.queue().jobCount(), 0, "a stale refusal queues nothing");
        h.assertTrue(coordinator.retryLast(jobId, "FAILED").queued(), "the failed job itself is queued again");
        h.assertValueEqual(coordinator.queue().jobCount(), 1, "exactly one job is queued");
        h.succeed();
    }

    @GameTest(maxTicks = 300)
    public void retryNeverRepeatsASuccessOrAPartlyDoneStep(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.resume();

        long succeeded = coordinator.enqueue(stayStep(owner.getUUID()), ctx -> new StayTask(1));
        for (int i = 0; i < 40 && coordinator.queue().job(succeeded).isPresent(); i++) coordinator.tick();
        h.assertValueEqual(coordinator.queue().jobCount(), 0, "the short stay finishes on its own");
        h.assertValueEqual(
                coordinator.retryLast(succeeded, "SUCCESS").outcome(),
                RetryPolicy.Outcome.SUCCEEDED,
                "a finished job is not run twice");
        h.assertValueEqual(coordinator.queue().jobCount(), 0, "a refused retry queues nothing");

        long partial = coordinator.enqueue(
                new QueuedStep(
                        "give_items",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of(),
                        owner.getUUID(),
                        false),
                ctx -> new PartialWorkTask());
        for (int i = 0; i < 40 && coordinator.queue().job(partial).isPresent(); i++) coordinator.tick();
        h.assertValueEqual(
                coordinator.retryLast(partial, "FAILED").outcome(),
                RetryPolicy.Outcome.PARTIAL,
                "a step that measured part of its work is not replayed blindly");
        h.assertValueEqual(coordinator.queue().jobCount(), 0, "the partial step is not queued again");
        h.succeed();
    }

    /**
     * A committing tool that died without recording where it stopped is not replayed through either retry path: the
     * queue refuses the job and the menu answers with its own outcome, so a batch already withdrawn stays withdrawn
     * once instead of twice. A tool that commits nothing has no such entry and is retried as before.
     */
    @GameTest(maxTicks = 300)
    public void aCrashOnACommittingToolIsRefusedByBothRetryPaths(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.setCommitsWorldEffects(tool -> tool.equals("move_items"));
        coordinator.resume();
        Caller ownerCaller = new Caller(owner.getUUID(), "queue-test", AccessLevel.OWNER);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);

        long crashed = coordinator.enqueue(
                new QueuedStep(
                        "move_items",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of(),
                        owner.getUUID(),
                        false),
                ctx -> new CrashOnTickTask());
        for (int i = 0;
                i < 20
                        && coordinator
                                .queue()
                                .job(crashed)
                                .filter(job -> job.state() == JobState.FAILED)
                                .isEmpty();
                i++) coordinator.tick();
        h.assertValueEqual(
                coordinator.queue().job(crashed).orElseThrow().state(),
                JobState.FAILED,
                "the crashed transfer settles failed");
        h.assertTrue(
                coordinator.retryCheckpoints().peek(crashed).isPresent(),
                "a crash on a committing tool keeps the marker that says it must not repeat");

        ToolResult queueRetry = run(tools, "queue_edit", "{\"action\":\"retry\",\"job\":" + crashed + "}", ownerCaller);
        h.assertTrue(queueRetry.error(), "the queue refuses to replay it: " + queueRetry.content());
        h.assertTrue(
                queueRetry.content().contains("move_items"),
                "the refusal names the tool whose work may already be done: " + queueRetry.content());
        h.assertValueEqual(
                coordinator.queue().job(crashed).orElseThrow().state(),
                JobState.FAILED,
                "the refused job stays failed");
        h.assertValueEqual(
                coordinator.retryLast(crashed, "FAILED").outcome(),
                RetryPolicy.Outcome.UNRECORDED,
                "the menu also refuses and says why");
        h.assertValueEqual(coordinator.queue().jobCount(), 1, "neither refusal queues a second attempt");

        long search = coordinator.enqueue(
                new QueuedStep(
                        "search_resource",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of(),
                        owner.getUUID(),
                        false),
                ctx -> new CrashOnTickTask());
        for (int i = 0;
                i < 20
                        && coordinator
                                .queue()
                                .job(search)
                                .filter(job -> job.state() == JobState.FAILED)
                                .isEmpty();
                i++) coordinator.tick();
        h.assertTrue(
                coordinator.retryLast(search, "FAILED").queued(),
                "a crash on a tool that commits nothing is retried as before");
        h.succeed();
    }

    /**
     * A status check is a read: while a guard keeps a job waiting, asking for the queue over and over must never
     * become work for the brain. The gateway override is the same seam BrainServiceTests counts turns with.
     */
    @GameTest(maxTicks = 3600)
    public void repeatedStatusChecksDoNotMultiplyBrainEvents(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        CountingGateway gateway = new CountingGateway();
        state.sessions().setGatewayOverride(owner.getUUID(), gateway);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.resume();
        long jobId = coordinator.enqueue(
                new QueuedStep(
                        "stay",
                        new JsonObject(),
                        null,
                        List.of(new Guard.HasItem("minecraft:diamond", 64)),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of(),
                        owner.getUUID(),
                        false),
                ctx -> new StayTask(200));
        for (int i = 0; i < 5; i++) coordinator.tick();
        h.assertValueEqual(
                coordinator.queue().job(jobId).orElseThrow().state(),
                JobState.PENDING,
                "the guarded job cannot run while its guard is unmet");
        h.assertTrue(
                coordinator.activeJob().map(job -> job.id() != jobId).orElse(true),
                "the guarded job must not become the active job");

        int before = gateway.requests.size();
        for (int i = 0; i < 20; i++) {
            String status = coordinator.queueSummary();
            h.assertTrue(
                    status.contains("Blocked") && status.contains("stay"),
                    "the status view keeps the waiting job: " + status);
            coordinator.tick();
        }
        h.assertValueEqual(
                gateway.requests.size(), before, "a status check must not enqueue brain events: " + gateway.requests);
        h.assertValueEqual(coordinator.queue().jobCount(), 1, "the waiting job is still queued");

        // The counter does move for a real event, so the unchanged count above is meaningful.
        state.sessions().post(owner.getUUID(), new BrainEvent.WorldNotice("queue status checked"));
        h.succeedWhen(
                () -> h.assertTrue(gateway.requests.size() > before, "a real event should reach the model gateway"));
    }

    /** Automatic item repair asks for the guard total, acquires only the shortfall and activates the original job. */
    private static QueuedStep errandStep(
            String tool, JsonObject args, UUID principal, Integer priority, FailurePolicy failure) {
        return new QueuedStep(
                tool, args, priority, List.of(), GuardAction.WAIT, failure, 1, List.of(), principal, false);
    }

    private static void dropSeedPile(GameTestHelper h, Vec3 at) {
        ItemEntity drop = new ItemEntity(h.getLevel(), at.x, at.y, at.z, new ItemStack(Items.WHEAT_SEEDS, 8));
        drop.setDeltaMovement(0, 0, 0);
        drop.setPickUpDelay(0);
        h.getLevel().addFreshEntity(drop);
    }

    private static void clearSeedDrops(GameTestHelper h, Vec3 at) {
        h.getLevel()
                .getEntitiesOfClass(
                        ItemEntity.class,
                        new net.minecraft.world.phys.AABB(at, at).inflate(2),
                        entity -> entity.getItem().is(Items.WHEAT_SEEDS))
                .forEach(net.minecraft.world.entity.Entity::discard);
    }

    private static void clearChest(GameTestHelper h, BlockPos absolute) {
        Container chest = ContainerAccess.at(h.getLevel(), absolute).orElseThrow();
        for (int slot = 0; slot < chest.getContainerSize(); slot++) chest.setItem(slot, ItemStack.EMPTY);
        chest.setChanged();
    }

    private static int countChest(BlockPos absolute, GameTestHelper h, net.minecraft.world.item.Item item) {
        Container chest = ContainerAccess.at(h.getLevel(), absolute).orElseThrow();
        int count = 0;
        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
            ItemStack stack = chest.getItem(slot);
            if (stack.is(item)) count += stack.getCount();
        }
        return count;
    }

    /**
     * Two ready errands at nearby sites share one shorter walking route while keeping two separate jobs and their
     * independent outcomes. The baseline is the same two errands run one at a time from the identical start.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void nearbySeedPickupAndFoodDropOffCombineIntoOneShorterTrip(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(12, 2, 8, Blocks.CHEST);
        BlockPos chest = h.absolutePos(new BlockPos(12, 2, 8));
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 4, 2, 8);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Vec3 start = h.absoluteVec(new Vec3(4.5, 2.0, 8.5));
        companion.setPos(start.x, start.y, start.z);
        Vec3 seedSite = h.absoluteVec(new Vec3(8.5, 2.1, 8.5));
        ItemMatcher seeds = ItemMatcher.parse("minecraft:wheat_seeds").orElseThrow();
        ItemMatcher food = ItemMatcher.parse("minecraft:cooked_beef").orElseThrow();
        var coordinator = new ExecutionCoordinator(companion, () -> 1200, () -> false);
        RecordingSink sink = new RecordingSink();
        coordinator.setEventSink(sink);
        double[] travel = {0};
        double[] last = {start.x, start.y, start.z};
        double[] baseline = {0};
        boolean[] sawPickupTravel = {false};
        Runnable measureTick = () -> {
            coordinator.tick();
            double dx = companion.getX() - last[0];
            double dy = companion.getY() - last[1];
            double dz = companion.getZ() - last[2];
            travel[0] += Math.sqrt(dx * dx + dy * dy + dz * dz);
            last[0] = companion.getX();
            last[1] = companion.getY();
            last[2] = companion.getZ();
        };
        java.util.function.Consumer<Vec3> resetToStart = position -> {
            companion.setPos(position.x, position.y, position.z);
            companion.setDeltaMovement(0, 0, 0);
            last[0] = position.x;
            last[1] = position.y;
            last[2] = position.z;
            travel[0] = 0;
        };

        companion.inventory().addItem(new ItemStack(Items.COOKED_BEEF, 1));
        dropSeedPile(h, seedSite);
        JsonObject pickupArgs = new JsonObject();
        pickupArgs.addProperty("radius", 6);
        pickupArgs.addProperty("item", "minecraft:wheat_seeds");
        long baselinePickup = coordinator.enqueue(
                errandStep("pickup_items", pickupArgs, owner, null, FailurePolicy.SKIP),
                context -> new PickupItemsTask(6, seeds));
        int[] phase = {0};
        double[] separatePickup = {0};
        long[] combinedIds = new long[2];
        h.succeedWhen(() -> {
            measureTick.run();
            if (phase[0] == 0) {
                if (!sink.finished.contains("pickup_items:SUCCESS")) {
                    h.assertTrue(false, "waiting for the baseline seed pickup");
                    return;
                }
                h.assertTrue(baselinePickup > 0, "the baseline pickup has its own queue job");
                h.assertValueEqual(companion.inventory().countItem(Items.WHEAT_SEEDS), 8, "the seeds were picked up");
                separatePickup[0] = travel[0];
                h.assertTrue(separatePickup[0] > 1.0, "the pickup travel is measured: " + separatePickup[0]);
                // Reset to the identical starting position for the independent store baseline.
                companion.inventory().clearContent();
                resetToStart.accept(start);
                JsonObject storeArgs = new JsonObject();
                storeArgs.addProperty("item", "minecraft:cooked_beef");
                storeArgs.addProperty("count", 1);
                storeArgs.addProperty("x", chest.getX());
                storeArgs.addProperty("y", chest.getY());
                storeArgs.addProperty("z", chest.getZ());
                coordinator.enqueue(
                        errandStep("store_items", storeArgs, owner, null, FailurePolicy.SKIP),
                        context -> new StoreItemsTask(food, 1, chest));
                companion.inventory().addItem(new ItemStack(Items.COOKED_BEEF, 1));
                phase[0] = 1;
                h.assertTrue(false, "waiting for the baseline food drop-off");
                return;
            }
            if (phase[0] == 1) {
                if (!sink.finished.contains("store_items:SUCCESS")) {
                    h.assertTrue(false, "waiting for the baseline food drop-off");
                    return;
                }
                h.assertValueEqual(countChest(chest, h, Items.COOKED_BEEF), 1, "the baseline stored the food");
                baseline[0] = separatePickup[0] + travel[0];
                h.assertTrue(travel[0] > 1.0, "the store baseline travel is measured");
                // Combined run: same start, same nearby sites, store queued first and pickup second.
                clearChest(h, chest);
                clearSeedDrops(h, seedSite);
                companion.inventory().clearContent();
                companion.inventory().addItem(new ItemStack(Items.COOKED_BEEF, 1));
                resetToStart.accept(start);
                dropSeedPile(h, seedSite);
                sink.finished.clear();
                JsonObject storeArgs = new JsonObject();
                storeArgs.addProperty("item", "minecraft:cooked_beef");
                storeArgs.addProperty("count", 1);
                storeArgs.addProperty("x", chest.getX());
                storeArgs.addProperty("y", chest.getY());
                storeArgs.addProperty("z", chest.getZ());
                coordinator.suspend();
                combinedIds[0] = coordinator.enqueue(
                        errandStep("store_items", storeArgs, owner, null, FailurePolicy.SKIP),
                        context -> new StoreItemsTask(food, 1, chest));
                combinedIds[1] = coordinator.enqueue(
                        errandStep("pickup_items", pickupArgs, owner, null, FailurePolicy.SKIP),
                        context -> new PickupItemsTask(6, seeds));
                coordinator.resume();
                phase[0] = 2;
                h.assertTrue(false, "waiting for the combined errand trip");
                return;
            }
            if (phase[0] == 2) {
                if (!sink.finished.contains("store_items:SUCCESS") || !sink.finished.contains("pickup_items:SUCCESS")) {
                    h.assertTrue(false, "waiting for both combined errands: " + sink.finished);
                    return;
                }
                h.assertTrue(
                        combinedIds[0] > 0 && combinedIds[1] > 0 && combinedIds[0] != combinedIds[1],
                        "the two errands keep separate job identities");
                h.assertValueEqual(sink.finished.getFirst(), "pickup_items:SUCCESS", "the on-route pickup runs first");
                h.assertValueEqual(
                        countChest(chest, h, Items.COOKED_BEEF), 1, "the food drop-off verified its outcome");
                h.assertValueEqual(
                        companion.inventory().countItem(Items.WHEAT_SEEDS), 8, "the seed pickup verified its outcome");
                double combined = travel[0];
                h.assertTrue(
                        combined + 1.0 < baseline[0],
                        "the combined trip travels fewer blocks than the separate baseline: combined=" + combined
                                + ", baseline=" + baseline[0]);
                phase[0] = 3;
            }
        });
    }

    /**
     * A same-priority non-errand between two compatible errands keeps its place: the earlier errand runs first, then
     * the non-errand, then the later errand, instead of the trip reordering the later errand ahead of the non-errand.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void errandTripDoesNotReorderAheadOfSamePriorityNonErrand(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(12, 2, 8, Blocks.CHEST);
        BlockPos chest = h.absolutePos(new BlockPos(12, 2, 8));
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 4, 2, 8);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Vec3 start = h.absoluteVec(new Vec3(4.5, 2.0, 8.5));
        companion.setPos(start.x, start.y, start.z);
        Vec3 seedSite = h.absoluteVec(new Vec3(8.5, 2.1, 8.5));
        ItemMatcher seeds = ItemMatcher.parse("minecraft:wheat_seeds").orElseThrow();
        ItemMatcher food = ItemMatcher.parse("minecraft:cooked_beef").orElseThrow();
        var coordinator = new ExecutionCoordinator(companion, () -> 1200, () -> false);
        RecordingSink sink = new RecordingSink();
        coordinator.setEventSink(sink);
        companion.inventory().addItem(new ItemStack(Items.COOKED_BEEF, 1));
        dropSeedPile(h, seedSite);
        JsonObject storeArgs = new JsonObject();
        storeArgs.addProperty("item", "minecraft:cooked_beef");
        storeArgs.addProperty("count", 1);
        storeArgs.addProperty("x", chest.getX());
        storeArgs.addProperty("y", chest.getY());
        storeArgs.addProperty("z", chest.getZ());
        JsonObject pickupArgs = new JsonObject();
        pickupArgs.addProperty("radius", 6);
        pickupArgs.addProperty("item", "minecraft:wheat_seeds");
        coordinator.suspend();
        coordinator.enqueue(
                errandStep("store_items", storeArgs, owner, 1, FailurePolicy.SKIP),
                context -> new StoreItemsTask(food, 1, chest));
        coordinator.enqueue(
                new QueuedStep(
                        "mixed_work",
                        new JsonObject(),
                        1,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.SKIP,
                        1,
                        List.of(),
                        owner,
                        false),
                context -> new Task() {
                    @Override
                    public String type() {
                        return "mixed_work";
                    }

                    @Override
                    public void start(TaskContext context) {}

                    @Override
                    public TaskStatus tick(TaskContext context) {
                        return TaskStatus.SUCCESS;
                    }

                    @Override
                    public void stop(TaskContext context) {}

                    @Override
                    public String describe() {
                        return "mixed priority work";
                    }

                    @Override
                    public String resultSummary() {
                        return "mixed work done";
                    }
                });
        coordinator.enqueue(
                errandStep("pickup_items", pickupArgs, owner, 1, FailurePolicy.SKIP),
                context -> new PickupItemsTask(6, seeds));
        coordinator.resume();
        h.succeedWhen(() -> {
            coordinator.tick();
            if (!sink.finished.contains("store_items:SUCCESS")
                    || !sink.finished.contains("mixed_work:SUCCESS")
                    || !sink.finished.contains("pickup_items:SUCCESS")) {
                h.assertTrue(false, "waiting for the mixed errand and non-errand work: " + sink.finished);
                return;
            }
            h.assertValueEqual(
                    sink.finished.subList(0, 3),
                    List.of("store_items:SUCCESS", "mixed_work:SUCCESS", "pickup_items:SUCCESS"),
                    "the non-errand keeps its place between the two errands");
            h.assertValueEqual(countChest(chest, h, Items.COOKED_BEEF), 1, "the first errand stored the food");
            h.assertValueEqual(
                    companion.inventory().countItem(Items.WHEAT_SEEDS), 8, "the later errand picked up seeds");
        });
    }

    /**
     * A full destination, a higher-priority order and a full bag each keep the eligible independent errand runnable;
     * grouping never blocks or merges away work that cannot share the trip.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void errandTripKeepsEligibleWorkRunnableForFullDestinationUrgentOrderAndCapacity(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(12, 2, 8, Blocks.CHEST);
        BlockPos chest = h.absolutePos(new BlockPos(12, 2, 8));
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 4, 2, 8);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Vec3 start = h.absoluteVec(new Vec3(4.5, 2.0, 8.5));
        companion.setPos(start.x, start.y, start.z);
        Vec3 seedSite = h.absoluteVec(new Vec3(8.5, 2.1, 8.5));
        ItemMatcher seeds = ItemMatcher.parse("minecraft:wheat_seeds").orElseThrow();
        ItemMatcher food = ItemMatcher.parse("minecraft:cooked_beef").orElseThrow();
        var coordinator = new ExecutionCoordinator(companion, () -> 1200, () -> false);
        RecordingSink sink = new RecordingSink();
        coordinator.setEventSink(sink);
        JsonObject pickupArgs = new JsonObject();
        pickupArgs.addProperty("radius", 6);
        pickupArgs.addProperty("item", "minecraft:wheat_seeds");
        JsonObject storeArgs = new JsonObject();
        storeArgs.addProperty("item", "minecraft:cooked_beef");
        storeArgs.addProperty("count", 1);
        storeArgs.addProperty("x", chest.getX());
        storeArgs.addProperty("y", chest.getY());
        storeArgs.addProperty("z", chest.getZ());
        Runnable reset = () -> {
            companion.inventory().clearContent();
            companion.setPos(start.x, start.y, start.z);
            companion.setDeltaMovement(0, 0, 0);
            clearSeedDrops(h, seedSite);
            clearChest(h, chest);
            sink.finished.clear();
        };

        // Phase 0: full destination. The store errand cannot take the food, but the pickup errand still runs.
        Container fullChest = ContainerAccess.at(h.getLevel(), chest).orElseThrow();
        for (int slot = 0; slot < fullChest.getContainerSize(); slot++) {
            fullChest.setItem(slot, new ItemStack(Items.STONE, 64));
        }
        fullChest.setChanged();
        companion.inventory().addItem(new ItemStack(Items.COOKED_BEEF, 1));
        dropSeedPile(h, seedSite);
        coordinator.suspend();
        coordinator.enqueue(
                errandStep("store_items", storeArgs, owner, 1, FailurePolicy.SKIP),
                context -> new StoreItemsTask(food, 1, chest));
        coordinator.enqueue(
                errandStep("pickup_items", pickupArgs, owner, 1, FailurePolicy.SKIP),
                context -> new PickupItemsTask(6, seeds));
        coordinator.resume();
        int[] phase = {0};
        h.succeedWhen(() -> {
            coordinator.tick();
            if (phase[0] == 0) {
                if (!sink.finished.contains("pickup_items:SUCCESS")) {
                    h.assertTrue(
                            false, "waiting for the independent pickup beside a full destination: " + sink.finished);
                    return;
                }
                h.assertFalse(sink.finished.contains("store_items:SUCCESS"), "the full chest stored nothing");
                h.assertValueEqual(
                        companion.inventory().countItem(Items.WHEAT_SEEDS), 8, "the pickup outcome is verified");
                reset.run();
                companion.inventory().addItem(new ItemStack(Items.COOKED_BEEF, 1));
                dropSeedPile(h, seedSite);
                coordinator.suspend();
                coordinator.enqueue(
                        errandStep("pickup_items", pickupArgs, owner, 1, FailurePolicy.SKIP),
                        context -> new PickupItemsTask(6, seeds));
                coordinator.enqueue(
                        errandStep("store_items", storeArgs, owner, 1, FailurePolicy.SKIP),
                        context -> new StoreItemsTask(food, 1, chest));
                coordinator.enqueue(
                        new QueuedStep(
                                "urgent_work",
                                new JsonObject(),
                                5,
                                List.of(),
                                GuardAction.WAIT,
                                FailurePolicy.SKIP,
                                1,
                                List.of(),
                                owner,
                                false),
                        context -> new Task() {
                            @Override
                            public String type() {
                                return "urgent_work";
                            }

                            @Override
                            public void start(TaskContext context) {}

                            @Override
                            public TaskStatus tick(TaskContext context) {
                                return TaskStatus.SUCCESS;
                            }

                            @Override
                            public void stop(TaskContext context) {}

                            @Override
                            public String describe() {
                                return "urgent owner work";
                            }

                            @Override
                            public String resultSummary() {
                                return "urgent work done";
                            }
                        });
                coordinator.resume();
                phase[0] = 1;
                h.assertTrue(false, "waiting for urgent work and the errands after it");
                return;
            }
            if (phase[0] == 1) {
                if (!sink.finished.contains("pickup_items:SUCCESS")
                        || !sink.finished.contains("store_items:SUCCESS")
                        || !sink.finished.contains("urgent_work:SUCCESS")) {
                    h.assertTrue(false, "waiting for urgent work and both errands: " + sink.finished);
                    return;
                }
                h.assertValueEqual(sink.finished.getFirst(), "urgent_work:SUCCESS", "the urgent order runs first");
                h.assertValueEqual(companion.inventory().countItem(Items.WHEAT_SEEDS), 8, "pickup still verified");
                h.assertValueEqual(countChest(chest, h, Items.COOKED_BEEF), 1, "drop-off still verified");
                reset.run();
                // Complete bag: no room for seeds, so pickup cannot join a trip, while the store errand stays runnable.
                companion.inventory().addItem(new ItemStack(Items.COOKED_BEEF, 1));
                for (int slot = 0; slot < 26; slot++) {
                    companion.inventory().addItem(new ItemStack(Items.STONE, 64));
                }
                dropSeedPile(h, seedSite);
                coordinator.suspend();
                coordinator.enqueue(
                        errandStep("pickup_items", pickupArgs, owner, 1, FailurePolicy.SKIP),
                        context -> new PickupItemsTask(6, seeds));
                coordinator.enqueue(
                        errandStep("store_items", storeArgs, owner, 1, FailurePolicy.SKIP),
                        context -> new StoreItemsTask(food, 1, chest));
                coordinator.resume();
                phase[0] = 2;
                h.assertTrue(false, "waiting for the independent store with a full bag");
                return;
            }
            if (phase[0] == 2) {
                if (!sink.finished.contains("store_items:SUCCESS")) {
                    h.assertTrue(false, "waiting for the independent store with a full bag");
                    return;
                }
                h.assertValueEqual(countChest(chest, h, Items.COOKED_BEEF), 1, "the eligible store still ran");
                h.assertValueEqual(
                        companion.inventory().countItem(Items.WHEAT_SEEDS), 0, "a full bag kept the seeds unpicked");
                phase[0] = 3;
            }
        });
    }

    @GameTest(maxTicks = 120)
    public void idleRepairUsesRequiredTotalAndActivatesTheOriginalJob(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        companion.inventory().clearContent();
        companion.inventory().addItem(new ItemStack(Items.OAK_LOG, 6));
        ExecutionCoordinator coordinator = new ExecutionCoordinator(companion, () -> 300, () -> false);
        java.util.concurrent.atomic.AtomicInteger repairCount = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger started = new java.util.concurrent.atomic.AtomicInteger();
        coordinator.setRepairFactory((principal, args) -> {
            repairCount.set(args.get("count").getAsInt());
            return java.util.Optional.of(new ExecutionCoordinator.RepairPlan(
                    context -> new Task() {
                        boolean added;

                        @Override
                        public String type() {
                            return "obtain_item";
                        }

                        @Override
                        public void start(TaskContext context) {}

                        @Override
                        public TaskStatus tick(TaskContext context) {
                            if (!added) {
                                added = true;
                                context.companion().inventory().addItem(new ItemStack(Items.OAK_LOG, 4));
                            }
                            return TaskStatus.SUCCESS;
                        }

                        @Override
                        public void stop(TaskContext context) {}

                        @Override
                        public String resultSummary() {
                            return "repaired";
                        }

                        @Override
                        public String describe() {
                            return "repairing stock";
                        }
                    },
                    false));
        });
        JsonObject args = new JsonObject();
        args.addProperty("block", "minecraft:oak_planks");
        QueuedStep blocked = new QueuedStep(
                "place_block",
                args,
                null,
                List.of(new Guard.HasItem("minecraft:oak_log", 10)),
                GuardAction.WAIT,
                FailurePolicy.ASK,
                1,
                List.of());
        coordinator.enqueuePlan(
                "use ten logs",
                List.of(blocked),
                List.of(context -> new Task() {
                    @Override
                    public String type() {
                        return "place_block";
                    }

                    @Override
                    public void start(TaskContext context) {
                        started.incrementAndGet();
                    }

                    @Override
                    public TaskStatus tick(TaskContext context) {
                        return TaskStatus.SUCCESS;
                    }

                    @Override
                    public void stop(TaskContext context) {}

                    @Override
                    public String resultSummary() {
                        return "done";
                    }

                    @Override
                    public String describe() {
                        return "using logs";
                    }
                }),
                PlanOptions.DEFAULT);
        h.succeedWhen(() -> {
            coordinator.tick();
            if (started.get() == 0) return;
            h.assertValueEqual(repairCount.get(), 10, "the remedy asks for the total ten, not the four missing");
            h.assertValueEqual(companion.inventory().countItem(Items.OAK_LOG), 10, "six plus four = ten logs");
            h.assertValueEqual(started.get(), 1, "the original job activates exactly once");
            coordinator.stop("test cleanup");
        });
    }
}
