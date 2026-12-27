package dev.friendai.test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.goal.GoalStage;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.plan.PlanProposal;
import dev.friendai.agent.plan.PlannerInput;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.agent.CompanionSessions;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

public class GoalTickTests {
    private static final class Recorder implements LlmGateway {
        final List<String> userLines = new ArrayList<>();

        @Override
        public CompletableFuture<LlmResponse> complete(
                String system, List<Message> messages, List<dev.friendai.agent.llm.model.ToolSpec> tools) {
            messages.forEach(m -> userLines.add(m.text()));
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        }

        boolean sawNudge() {
            return userLines.stream().anyMatch(line -> line.contains("is still open"));
        }
    }

    private static dev.friendai.execution.tool.ToolResult setGoal(CompanionEntity c, ServerPlayer player) {
        String json = "{\"text\":\"get a pickaxe\"}";
        ToolCall call =
                new ToolCall("1", "set_goal", JsonParser.parseString(json).getAsJsonObject(), json, null);
        return GameTestToolRegistry.create(c, () -> 32)
                .bind(c)
                .execute(call, new Caller(player.getUUID(), "Steve", AccessLevel.OWNER));
    }

    private static ServerConfig fastTicks(String autonomy) {
        ServerConfig config = ServerConfig.defaults();
        config.agent.goalTickSec = 10;
        config.agent.initiative = autonomy;
        // The post-turn cooldown runs on the wall clock while the goal interval runs on server ticks; a lone test
        // batch ticks far faster than real time, so a 500 ms cooldown would outlast the whole wait.
        config.brain.cooldownMs = 0;
        return config;
    }

    /**
     * "Chop twenty logs", then "stop, that's enough": the model had set a goal, the stop cancelled the work, and a
     * minute later the goal's nudge woke the planner and the companion went back to chopping. A stop order now holds
     * the nudges until new work is given. Its own environment keeps the server-wide autonomy setting to itself.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2_400, environment = "friendai-gametest:goal_tick_stop")
    public void a_stop_order_holds_goal_nudges_until_new_work(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        state.applyConfig(fastTicks("assistive"));
        CompanionSessions brains = state.sessions();
        Recorder recorder = new Recorder();
        brains.setGatewayOverride(player.getUUID(), recorder);
        CompanionEntity c = CompanionManager.get(server).summon(player);
        brains.post(player.getUUID(), new BrainEvent.WorldNotice("ready"));
        h.assertFalse(setGoal(c, player).error(), "set_goal failed");
        ToolCall stop = new ToolCall("2", "stop", JsonParser.parseString("{}").getAsJsonObject(), "{}", null);
        var stopped = GameTestToolRegistry.create(c, () -> 32)
                .bind(c)
                .execute(stop, new Caller(player.getUUID(), "Steve", AccessLevel.OWNER));
        h.assertFalse(stopped.error(), "stop failed: " + stopped.content());
        int intervalTicks = state.config().agent.goalTickSec * 20;
        h.runAfterDelay(intervalTicks + 20, () -> {
            h.assertFalse(recorder.sawNudge(), "a stop order must hold the goal's nudges; saw " + recorder.userLines);
            // New work released the hold: the owner's own order starts the restored work it was holding.
            c.executionCoordinator()
                    .start(
                            new dev.friendai.features.interaction.minecraft.task.WaitTask(5),
                            "wait",
                            new Caller(player.getUUID(), "Steve", AccessLevel.OWNER),
                            false);
            h.succeedWhen(() -> {
                h.assertTrue(recorder.sawNudge(), "new work must release the hold; saw " + recorder.userLines);
            });
        });
    }

    /**
     * The done criterion of item 275: the owner stops an active goal, the body is saved and reloaded, and the goal
     * waits through several nudge intervals instead of restarting the work. The save is the body codec's own
     * document, so the reload here is the one a world save performs.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2_400, environment = "friendai-gametest:goal_tick_stop")
    public void a_stop_survives_a_reload_and_holds_goal_nudges(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        state.applyConfig(fastTicks("assistive"));
        CompanionSessions brains = state.sessions();
        Recorder recorder = new Recorder();
        brains.setGatewayOverride(player.getUUID(), recorder);
        var manager = CompanionManager.get(server);
        CompanionEntity c = manager.summon(player);
        brains.post(player.getUUID(), new BrainEvent.WorldNotice("ready"));
        h.assertFalse(setGoal(c, player).error(), "set_goal failed");
        ToolCall stop = new ToolCall("2", "stop", JsonParser.parseString("{}").getAsJsonObject(), "{}", null);
        var stopped = GameTestToolRegistry.create(c, () -> 32)
                .bind(c)
                .execute(stop, new Caller(player.getUUID(), "Steve", AccessLevel.OWNER));
        h.assertFalse(stopped.error(), "stop failed: " + stopped.content());

        var persistence = state.taskPersistence();
        var saved = persistence.capture(c.executionCoordinator()).orElseThrow();
        h.assertTrue(saved.stoppedByOrder(), "the stop must travel with the save");
        manager.dismiss(player);
        CompanionEntity reopened = manager.summon(player);
        // A dismissal retires the identity, so the replacement body is a new companion with its own session: the
        // scripted gateway is armed on the identity that will actually wake.
        brains.setGatewayOverride(reopened.companionId().orElseThrow(), recorder);
        persistence.restore(reopened, saved);
        h.assertTrue(
                reopened.executionCoordinator().stoppedByOrder(),
                "the reload must bring the owner's stop back before the goal can ask again");

        int intervalTicks = state.config().agent.goalTickSec * 20;
        h.runAfterDelay(intervalTicks * 2 + 40, () -> {
            h.assertFalse(
                    recorder.sawNudge(),
                    "a reloaded stop must hold the goal's nudges through several intervals; saw " + recorder.userLines);
            // The owner's own order is what releases the stop; a direct command is that order here.
            reopened.executionCoordinator()
                    .start(
                            new dev.friendai.features.interaction.minecraft.task.WaitTask(5),
                            "wait",
                            new Caller(player.getUUID(), "Steve", AccessLevel.OWNER),
                            false);
            h.succeedWhen(() -> {
                h.assertTrue(
                        recorder.sawNudge(),
                        "new owner work must release the reloaded stop; saw " + recorder.userLines);
            });
        });
    }

    /**
     * One test for both levels: the autonomy setting is server-wide, so two tests flipping it in parallel would
     * see each other's setting. First an assistive companion is nudged, then a passive one is not.
     */
    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 2_400,
            environment = "friendai-gametest:goal_tick_autonomy")
    public void assistive_companion_is_nudged_and_passive_one_is_not(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        state.applyConfig(fastTicks("assistive"));
        CompanionSessions brains = state.sessions();
        Recorder recorder = new Recorder();
        brains.setGatewayOverride(player.getUUID(), recorder);
        CompanionEntity c = CompanionManager.get(server).summon(player);
        brains.post(player.getUUID(), new BrainEvent.WorldNotice("ready"));
        var goalResult = setGoal(c, player);
        h.assertFalse(goalResult.error(), "set_goal failed: " + goalResult.content());
        h.assertTrue(
                state.goals().board(player.getUUID()).primary().isPresent(), "set_goal did not persist a primary goal");
        int intervalTicks = state.config().agent.goalTickSec * 20;
        h.runAfterDelay(intervalTicks + 40, () -> {
            var runner = c.executionCoordinator();
            var session = brains.find(player.getUUID()).orElse(null);
            var primary = state.goals().board(player.getUUID()).primary().orElseThrow();
            h.assertTrue(
                    recorder.sawNudge(),
                    "an idle companion with a goal should be nudged; saw " + recorder.userLines
                            + "; owner=" + c.owner().isPresent()
                            + ", thinking=" + (session != null && session.isThinking())
                            + ", work=" + runner.hasWork()
                            + ", jobs=" + runner.queue().jobCount()
                            + ", active=" + runner.queue().active().isPresent()
                            + ", paused=" + runner.paused()
                            + ", suspended=" + runner.suspended()
                            + ", sleeping=" + c.isSleeping()
                            + ", target=" + (c.getTarget() != null)
                            + ", goal=" + primary.status()
                            + ", initiative=" + state.config().agent.initiative
                            + ", interval=" + state.config().agent.goalTickSec
                            + ", serverTicks=" + server.getTickCount()
                            + ", levelTicks=" + h.getLevel().getGameTime());
            state.applyConfig(fastTicks("passive"));
            int before = recorder.userLines.size();
            int passiveIntervalTicks = state.config().agent.goalTickSec * 20;
            h.runAfterDelay(passiveIntervalTicks * 2 + 20, () -> {
                long nudgesAfter = recorder.userLines.subList(before, recorder.userLines.size()).stream()
                        .filter(line -> line.contains("is still open"))
                        .count();
                h.assertTrue(
                        nudgesAfter == 0,
                        "a passive companion must not start on its own; saw "
                                + recorder.userLines.subList(before, recorder.userLines.size()));
                h.succeed();
            });
        });
    }

    private static PlanProposal stagedJumpProposal(GoalStage stage) {
        JsonArray steps = new JsonArray();
        JsonObject step = new JsonObject();
        step.addProperty("tool", "jump");
        steps.add(step);
        var action = new QueuedStep("jump", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of());
        return new PlanProposal(
                new PlanDefinition(List.of(new PlanNode.Action(action))),
                steps,
                "one bounded stage",
                "the stage is done",
                0,
                "",
                null,
                stage);
    }

    private static CompanionEntity stagedCompanion(
            GameTestHelper h, ServerPlayer player, ServerRuntime state, int sticks) {
        state.sessions().setGatewayOverride(player.getUUID(), (system, messages, tools) -> {
            return CompletableFuture.completedFuture(new LlmResponse(
                    "[silent]",
                    List.of(),
                    dev.friendai.agent.llm.model.StopReason.END,
                    new dev.friendai.agent.llm.model.Usage(0, 0)));
        });
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        if (sticks > 0) {
            c.inventory().addItem(new ItemStack(Items.STICK, sticks));
        }
        state.sessions().post(player.getUUID(), new BrainEvent.WorldNotice("ready"));
        return c;
    }

    private static long setStagedGoal(GameTestHelper h, CompanionEntity c, ServerPlayer player) {
        String json = "{\"text\":\"gather sticks\",\"criteria\":["
                + "{\"text\":\"2 sticks\",\"type\":\"has_item\",\"item\":\"minecraft:stick\",\"count\":2}]}";
        ToolCall call =
                new ToolCall("1", "set_goal", JsonParser.parseString(json).getAsJsonObject(), json, null);
        var result = GameTestToolRegistry.create(c, () -> 32)
                .bind(c)
                .execute(call, new Caller(player.getUUID(), "Steve", AccessLevel.OWNER));
        h.assertFalse(result.error(), "set_goal failed: " + result.content());
        return GameTestSupport.runtime(h.getLevel().getServer())
                .goals()
                .board(player.getUUID())
                .primary()
                .orElseThrow()
                .id();
    }

    /**
     * One approved goal whose stage is confirmed by live inventory: the first plan ends, the stage's live check holds,
     * the stage clears, and the next goal tick makes the planner draft the next bounded stage with no owner message.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2_400, environment = "friendai-gametest:goal_tick_stage")
    public void a_verified_stage_advances_and_the_next_stage_is_planned_without_an_owner_message(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var state = GameTestSupport.runtime(h.getLevel().getServer());
        state.applyConfig(fastTicks("assistive"));
        List<PlannerInput> inputs = new CopyOnWriteArrayList<>();
        AtomicInteger asked = new AtomicInteger();
        GoalStage first = new GoalStage("have one stick", new Guard.HasItem("minecraft:stick", 1));
        GoalStage second = new GoalStage("have two sticks", new Guard.HasItem("minecraft:stick", 2));
        CompanionEntity c = stagedCompanion(h, player, state, 1);
        state.sessions().setPlannerOverride(player.getUUID(), input -> {
            inputs.add(input);
            int call = asked.incrementAndGet();
            return CompletableFuture.completedFuture(stagedJumpProposal(call == 1 ? first : second));
        });
        long goalId = setStagedGoal(h, c, player);

        h.succeedWhen(() -> {
            h.assertTrue(asked.get() >= 2, "the next stage was planned; asked=" + asked.get());
            var goal = state.goals().board(player.getUUID()).find(goalId).orElseThrow();
            h.assertTrue(
                    goal.stage() != null && goal.stage().objective().equals("have two sticks"),
                    "the next stage is recorded: " + goal.stage());
            h.assertTrue(
                    inputs.get(1).goal().stage() == null,
                    "the verified stage was cleared before the next plan: "
                            + inputs.get(1).goal().stage());
        });
    }

    /** A plan that ends without the stage's live fact keeps the same stage, and the planner is shown it again. */
    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 2_400,
            environment = "friendai-gametest:goal_tick_stage_fail")
    public void a_failed_stage_check_keeps_the_same_stage(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var state = GameTestSupport.runtime(h.getLevel().getServer());
        state.applyConfig(fastTicks("assistive"));
        List<PlannerInput> inputs = new CopyOnWriteArrayList<>();
        AtomicInteger asked = new AtomicInteger();
        GoalStage stage = new GoalStage("have one stick", new Guard.HasItem("minecraft:stick", 1));
        CompanionEntity c = stagedCompanion(h, player, state, 0);
        state.sessions().setPlannerOverride(player.getUUID(), input -> {
            inputs.add(input);
            asked.incrementAndGet();
            return CompletableFuture.completedFuture(stagedJumpProposal(stage));
        });
        long goalId = setStagedGoal(h, c, player);

        h.succeedWhen(() -> {
            h.assertTrue(asked.get() >= 2, "the unproven stage is planned again; asked=" + asked.get());
            var goal = state.goals().board(player.getUUID()).find(goalId).orElseThrow();
            h.assertTrue(
                    goal.stage() != null && goal.stage().objective().equals("have one stick"),
                    "the stage stays: " + goal.stage());
            h.assertTrue(
                    inputs.get(1).goal().stage() != null
                            && inputs.get(1).goal().stage().objective().equals("have one stick"),
                    "the planner sees the same unproven stage: "
                            + inputs.get(1).goal().stage());
        });
    }

    /** An owner stop after a verified stage holds the next stage's continuation. */
    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 2_400,
            environment = "friendai-gametest:goal_tick_stage_stop")
    public void an_owner_stop_holds_stage_continuation(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var state = GameTestSupport.runtime(h.getLevel().getServer());
        state.applyConfig(fastTicks("assistive"));
        AtomicInteger asked = new AtomicInteger();
        GoalStage stage = new GoalStage("have one stick", new Guard.HasItem("minecraft:stick", 1));
        CompanionEntity c = stagedCompanion(h, player, state, 1);
        state.sessions().setPlannerOverride(player.getUUID(), input -> {
            asked.incrementAndGet();
            return CompletableFuture.completedFuture(stagedJumpProposal(stage));
        });
        long goalId = setStagedGoal(h, c, player);

        h.startSequence()
                .thenWaitUntil(() -> {
                    var goal =
                            state.goals().board(player.getUUID()).find(goalId).orElse(null);
                    h.assertTrue(
                            asked.get() == 1 && goal != null && goal.stage() == null,
                            "waiting for the verified stage to clear; asked=" + asked.get() + " stage="
                                    + (goal == null ? null : goal.stage()));
                })
                .thenExecute(() -> {
                    ToolCall stop = new ToolCall(
                            "2", "stop", JsonParser.parseString("{}").getAsJsonObject(), "{}", null);
                    var stopped = GameTestToolRegistry.create(c, () -> 32)
                            .bind(c)
                            .execute(stop, new Caller(player.getUUID(), "Steve", AccessLevel.OWNER));
                    h.assertFalse(stopped.error(), "stop failed: " + stopped.content());
                })
                .thenIdle(430)
                .thenExecute(() ->
                        h.assertTrue(asked.get() == 1, "an owner stop holds stage continuation; asked=" + asked.get()))
                .thenSucceed();
    }
}
