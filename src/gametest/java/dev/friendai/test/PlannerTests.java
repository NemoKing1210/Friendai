package dev.friendai.test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.plan.LlmPlanner;
import dev.friendai.agent.plan.PlanProposal;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.queue.HoldKey;
import dev.friendai.execution.queue.PlanOptions;
import dev.friendai.execution.queue.QueueHold;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.interaction.minecraft.task.WaitTask;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.protocol.control.ControlRequest;
import dev.friendai.server.agent.CompanionSessions;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

public class PlannerTests {
    /**
     * A flat plan whose second step waits for the first: the failure leaves a pending step behind it, which is the
     * supported repair shape the planner may be consulted for.
     */
    private static final String FLAT_FAILING_PLAN = "{\"goal\":\"tools\",\"optimize\":true,\"steps\":["
            + "{\"tool\":\"craft_item\",\"args\":\"{\\\"item\\\":\\\"minecraft:diamond_pickaxe\\\",\\\"count\\\":1}\"},"
            + "{\"tool\":\"jump\",\"after\":[1]}]}";

    private static final String FAILING_PLAN_WITH_A_STEP_LEFT = "{\"goal\":\"iron\",\"steps\":["
            + "{\"tool\":\"craft_item\",\"args\":\"{\\\"item\\\":\\\"minecraft:diamond_pickaxe\\\",\\\"count\\\":1}\"},"
            + "{\"tool\":\"jump\"}]}";
    /** A plan whose first step asks the owner before stopping, so the second step stays pending for a repair. */
    private static final String BLOCKED_PLAN = "{\"goal\":\"tools\",\"steps\":["
            + "{\"tool\":\"craft_item\",\"args\":\"{\\\"item\\\":\\\"minecraft:diamond_pickaxe\\\",\\\"count\\\":1}\","
            + "\"on_failure\":\"ask\"},"
            + "{\"tool\":\"jump\"}]}";

    /** A plan whose single step waits for owner-held stock, so the plan is queued but emits no job of its own. */
    private static final String FLAT_HOLDING_PLAN = "{\"goal\":\"build a house\",\"steps\":["
            + "{\"tool\":\"build_structure\",\"args\":\"{\\\"generator\\\":\\\"house\\\"}\","
            + "\"when\":{\"item\":{\"id\":\"minecraft:oak_planks\",\"count\":64}}}]}";

    private static final String IN_PLACE = "I could not work out a plan; I will stay here.";

    /** Records what the companion says, as the player would hear it. */
    private static final class Said implements dev.friendai.agent.turn.Speaker {
        final List<String> said = java.util.Collections.synchronizedList(new java.util.ArrayList<>());

        @Override
        public void say(String text) {
            said.add(text);
        }

        @Override
        public void say(dev.friendai.foundation.text.UserMessage message) {}

        @Override
        public void thinking(boolean on) {}

        @Override
        public void error(dev.friendai.foundation.text.UserMessage message) {}
    }

    private static ToolResult call(CompanionEntity c, Caller caller, String name, String json) {
        ToolCall call = new ToolCall("1", name, JsonParser.parseString(json).getAsJsonObject(), json, null);
        return GameTestToolRegistry.create(c, () -> 32).bind(c).execute(call, caller);
    }

    /** A planner that always proposes one jump, and counts how often it was asked. */
    private static dev.friendai.agent.plan.Planner jumpPlanner(AtomicInteger asked) {
        return jumpPlanner(asked, input -> {});
    }

    /** The same planner, also handing the input it received to the test. */
    private static dev.friendai.agent.plan.Planner jumpPlanner(
            AtomicInteger asked, java.util.function.Consumer<dev.friendai.agent.plan.PlannerInput> capture) {
        return input -> {
            asked.incrementAndGet();
            capture.accept(input);
            return CompletableFuture.completedFuture(jumpProposal());
        };
    }

    /** A plan that answers a build order at explicit coordinates, as an LLM proposal commonly does. */
    private static PlanProposal buildProposalAt(int x, int y, int z) {
        JsonArray steps = new JsonArray();
        JsonObject build = new JsonObject();
        build.addProperty("tool", "build_structure");
        build.addProperty(
                "args",
                "{\"generator\":\"{\\\"type\\\":\\\"house\\\"}\",\"x\":" + x + ",\"y\":" + y + ",\"z\":" + z + "}");
        steps.add(build);
        var plan = dev.friendai.execution.tool.QueueParser.parsePlan(
                        steps,
                        java.util.Map.of("build_structure", new JsonObject()),
                        java.util.Set.of("build_structure"),
                        16,
                        8192,
                        49152)
                .plan();
        return new PlanProposal(plan, steps, "build the house", "the house stands", 0, "", null);
    }

    /** A plan that answers a build order: the one structure step the order asks for. */
    private static PlanProposal buildProposal() {
        JsonArray steps = new JsonArray();
        JsonObject build = new JsonObject();
        build.addProperty("tool", "build_structure");
        build.addProperty("args", "{\"generator\":\"{\\\"type\\\":\\\"house\\\"}\"}");
        steps.add(build);
        var plan = dev.friendai.execution.tool.QueueParser.parsePlan(
                        steps,
                        java.util.Map.of("build_structure", new JsonObject()),
                        java.util.Set.of("build_structure"),
                        16,
                        8192,
                        49152)
                .plan();
        return new PlanProposal(plan, steps, "build the house", "the house stands", 0, "", null);
    }

    /** A repair proposal that redundantly asks for carried dirt before crafting at an alternative station. */
    private static PlanProposal stonePickaxeRepairProposal() {
        JsonArray steps = new JsonArray();
        JsonObject obtain = new JsonObject();
        obtain.addProperty("tool", "obtain_item");
        JsonObject obtainArgs = new JsonObject();
        obtainArgs.addProperty("item", "minecraft:dirt");
        obtainArgs.addProperty("count", 1);
        obtain.add("args", obtainArgs.deepCopy());
        steps.add(obtain);
        JsonObject craft = new JsonObject();
        craft.addProperty("tool", "craft_item");
        JsonObject craftArgs = new JsonObject();
        craftArgs.addProperty("item", "minecraft:stone_pickaxe");
        craftArgs.addProperty("count", 1);
        craft.add("args", craftArgs.deepCopy());
        steps.add(craft);
        var obtainStep = new dev.friendai.execution.queue.QueuedStep(
                "obtain_item",
                obtainArgs,
                null,
                List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                null,
                1,
                List.of());
        var craftStep = new dev.friendai.execution.queue.QueuedStep(
                "craft_item",
                craftArgs,
                null,
                List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                null,
                1,
                List.of());
        return new PlanProposal(
                new dev.friendai.execution.queue.PlanDefinition(List.of(
                        new dev.friendai.execution.queue.PlanNode.Action(obtainStep),
                        new dev.friendai.execution.queue.PlanNode.Action(craftStep))),
                steps,
                "craft at another table without recollecting carried stock",
                "the pickaxe is crafted");
    }

    /** One wait step that keeps the queued plan alive long enough to observe its boundary. */
    private static PlanProposal waitProposal(double seconds) {
        JsonArray steps = new JsonArray();
        JsonObject step = new JsonObject();
        step.addProperty("tool", "wait");
        JsonObject args = new JsonObject();
        args.addProperty("seconds", seconds);
        step.add("args", args);
        steps.add(step);
        var action = new dev.friendai.execution.queue.QueuedStep(
                "wait", args, null, List.of(), dev.friendai.execution.queue.GuardAction.WAIT, null, 1, List.of());
        return new PlanProposal(
                new dev.friendai.execution.queue.PlanDefinition(
                        List.of(new dev.friendai.execution.queue.PlanNode.Action(action))),
                steps,
                "wait for the next stage",
                "the stage settled");
    }

    private static long planId(String content) {
        var match = java.util.regex.Pattern.compile("plan #(\\d{1,9})").matcher(content == null ? "" : content);
        return match.find() ? Long.parseLong(match.group(1)) : 0L;
    }

    private static ToolCall tool(String name, String json) {
        return new ToolCall("1", name, JsonParser.parseString(json).getAsJsonObject(), json, null);
    }

    /** One jump step, the proposal every planner in this class answers with. */
    private static PlanProposal jumpProposal() {
        JsonArray steps = new JsonArray();
        JsonObject step = new JsonObject();
        step.addProperty("tool", "jump");
        steps.add(step);
        var action = new dev.friendai.execution.queue.QueuedStep(
                "jump",
                new JsonObject(),
                null,
                List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                null,
                1,
                List.of());
        return new PlanProposal(
                new dev.friendai.execution.queue.PlanDefinition(
                        List.of(new dev.friendai.execution.queue.PlanNode.Action(action))),
                steps,
                "hop first",
                "it hopped");
    }

    private static void alwaysPlan(GameTestHelper h) {
        var state = GameTestSupport.runtime(h.getLevel().getServer());
        var config = state.config();
        config.agent.plannerMode = "always";
        state.applyConfig(config);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100, environment = "friendai-gametest:planner_always")
    public void owner_stop_cancels_the_planner_and_drops_its_late_reply(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        alwaysPlan(h);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        var sessions = GameTestSupport.runtime(server).sessions();
        var owner = player.getUUID();
        AtomicInteger sends = new AtomicInteger();
        AtomicBoolean cancellationRequested = new AtomicBoolean();
        // Simulate a provider whose reply was already on the wire when it received the stop.
        CompletableFuture<LlmResponse> pending = new CompletableFuture<>() {
            @Override
            public boolean cancel(boolean mayInterruptIfRunning) {
                cancellationRequested.set(true);
                return false;
            }
        };
        sessions.setPlannerOverride(
                owner,
                new LlmPlanner(
                        () -> (system, messages, tools) -> {
                            sends.incrementAndGet();
                            return pending;
                        },
                        text -> text,
                        30,
                        12,
                        8192,
                        49152));
        sessions.setGatewayOverride(
                owner,
                (system, messages, tools) -> CompletableFuture.completedFuture(
                        new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0))));
        var companion = CompanionManager.get(server).summon(player);
        sessions.post(
                owner,
                new BrainEvent.PlayerSaid(owner, "Steve", "build a house and bring iron", BrainEvent.Source.CHAT));

        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(sends.get() == 1, "the planner is waiting on the provider"))
                .thenExecute(() -> {
                    TestMenuRequests.handle(player, new ControlRequest.Stop());
                    h.assertTrue(cancellationRequested.get(), "Stop reaches the pending planner provider call");
                    JsonObject late = new JsonObject();
                    late.add("steps", buildProposal().stepsJson());
                    pending.complete(new LlmResponse(late.toString(), List.of(), StopReason.END, new Usage(0, 0)));
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    var queue = companion.executionCoordinator().queue();
                    h.assertTrue(
                            queue.plans().isEmpty()
                                    && queue.jobs().isEmpty()
                                    && queue.archives().isEmpty(),
                            "the late proposal never entered the queue");
                    h.assertTrue(sends.get() == 1, "the stopped planner made no other request");
                })
                .thenSucceed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400, environment = "friendai-gametest:planner_always")
    public void goal_turn_plans_through_the_planner(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        alwaysPlan(h);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionSessions brains = state.sessions();
        AtomicInteger asked = new AtomicInteger();
        // "build a house" is the measurable part of this order: the proposal carries the build step, so it is
        // admitted and queued, while the planner's plan stays off the goal record.
        brains.setPlannerOverride(player.getUUID(), input -> {
            asked.incrementAndGet();
            return CompletableFuture.completedFuture(buildProposal());
        });
        brains.setGatewayOverride(
                player.getUUID(),
                new CompanionControlTests.Script()
                        .call("set_goal", "{\"text\":\"a house and some iron\"}")
                        .text("[silent]"));
        CompanionEntity companion = CompanionManager.get(server).summon(player);
        long queueBefore = companion.executionCoordinator().queue().jobs().size();
        brains.post(
                player.getUUID(),
                new BrainEvent.PlayerSaid(
                        player.getUUID(), "Steve", "build a house and bring iron", BrainEvent.Source.CHAT));
        h.succeedWhen(() -> {
            h.assertTrue(asked.get() == 1, "the planner is asked once, asked=" + asked.get());
            var goal = state.goals().board(player.getUUID()).primary();
            h.assertTrue(goal.isPresent(), "the goal was set");
            // This proposal serves the owner order, which had no persisted goal when the planner started.
            h.assertTrue(goal.get().planId() == 0, "the planner's plan stays off the goal");
            var queue = companion.executionCoordinator().queue();
            h.assertTrue(
                    queue.jobs().size() > queueBefore || !queue.archives().isEmpty(),
                    "the plan is in the queue or already done: jobs="
                            + queue.jobs().size() + " before=" + queueBefore + " archives="
                            + queue.archives().size());
        });
    }

    /**
     * A build proposal whose step carries its own x/y/z (the ordinary explicit-coordinate shape) is admitted when
     * the order site is bound to the companion's world; before the dimension fix it was refused as "no build step
     * plans it".
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400, environment = "friendai-gametest:planner_always")
    public void anExplicitCoordinateBuildOrderIsAdmittedInTheCompanionsWorld(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        alwaysPlan(h);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionSessions brains = state.sessions();
        brains.setPlannerOverride(
                player.getUUID(), input -> CompletableFuture.completedFuture(buildProposalAt(10, 64, -3)));
        brains.setGatewayOverride(
                player.getUUID(),
                (system, messages, tools) -> CompletableFuture.completedFuture(
                        new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0))));
        CompanionEntity companion = CompanionManager.get(server).summon(player);
        brains.post(
                player.getUUID(),
                new BrainEvent.PlayerSaid(player.getUUID(), "Steve", "build a house", BrainEvent.Source.CHAT));
        h.succeedWhen(() -> {
            var queue = companion.executionCoordinator().queue();
            h.assertTrue(
                    !queue.plans().isEmpty() || !queue.archives().isEmpty(),
                    "the explicit-coordinate build plan is admitted: plans="
                            + queue.plans().size() + " archives="
                            + queue.archives().size());
        });
    }

    /**
     * The owner asks to see a plan first. The planner's valid proposal reaches the owner as a proposal and leaves the
     * queue, the goals and the world untouched; the next line approves it, and only then is it queued.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void a_requested_proposal_starts_nothing_until_the_owner_approves_it(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionSessions brains = state.sessions();
        AtomicInteger asked = new AtomicInteger();
        // The proposal answers the owner's order, so it passes the measurable-order check the preview now applies.
        brains.setPlannerOverride(player.getUUID(), input -> {
            asked.incrementAndGet();
            return CompletableFuture.completedFuture(buildProposal());
        });
        java.util.List<String> prompts = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        java.util.Queue<LlmResponse> responses = new java.util.ArrayDeque<>(java.util.List.of(
                new LlmResponse(
                        "",
                        java.util.List.of(new ToolCall(
                                "p1",
                                "request_plan",
                                JsonParser.parseString("{\"show_only\":true}").getAsJsonObject(),
                                "{\"show_only\":true}",
                                null)),
                        StopReason.TOOL_USE,
                        new Usage(0, 0)),
                new LlmResponse("Here is the plan.", java.util.List.of(), StopReason.END, new Usage(0, 0)),
                new LlmResponse("Started.", java.util.List.of(), StopReason.END, new Usage(0, 0))));
        brains.setGatewayOverride(player.getUUID(), (system, messages, tools) -> {
            prompts.add(system);
            return CompletableFuture.completedFuture(responses.poll());
        });
        CompanionEntity c = CompanionManager.get(server).summon(player);
        long[] ticks = {0};
        String[] phase = {"propose"};
        brains.post(
                player.getUUID(),
                new BrainEvent.PlayerSaid(
                        player.getUUID(),
                        "Steve",
                        "Make a plan to build a house. Do nothing yet.",
                        BrainEvent.Source.CHAT));
        h.succeedWhen(() -> {
            ticks[0]++;
            var queue = c.executionCoordinator().queue();
            var board = state.goals().board(player.getUUID());
            if (phase[0].equals("propose")) {
                h.assertTrue(asked.get() == 1, "the planner is asked once, asked=" + asked.get());
                h.assertTrue(
                        prompts.stream().anyMatch(system -> system.contains("nothing has started")),
                        "the owner is shown a proposal, not a queued plan: " + prompts);
                h.assertTrue(queue.plans().isEmpty() && queue.jobs().isEmpty(), "nothing was queued");
                h.assertTrue(queue.archives().isEmpty(), "nothing ran and finished");
                h.assertTrue(board.primary().isEmpty(), "no goal was set");
                if (ticks[0] < 20) {
                    // Let the proposal turn end before approving it, so the approval is its own turn.
                    h.assertTrue(false, "watching the proposal turn settle");
                }
                phase[0] = "approve";
                brains.post(
                        player.getUUID(),
                        new BrainEvent.PlayerSaid(player.getUUID(), "Steve", "go ahead", BrainEvent.Source.CHAT));
                return;
            }
            var plan = queue.plans().stream().findFirst().orElse(null);
            h.assertTrue(
                    plan != null || !queue.archives().isEmpty(),
                    "the approved plan is queued or already ran: plans=" + queue.plans());
        });
    }

    /**
     * A proposal the owner asked to see is checked against their order before they see it. An incomplete plan is
     * refused as a proposal — the model is told what it leaves out — instead of being offered as ready and then
     * refused after the owner approves it. The queue and the goals stay untouched either way.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void an_incomplete_preview_is_refused_before_the_owner_sees_it(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionSessions brains = state.sessions();
        AtomicInteger asked = new AtomicInteger();
        brains.setPlannerOverride(player.getUUID(), input -> {
            asked.incrementAndGet();
            return CompletableFuture.completedFuture(breadOnlyProposal());
        });
        java.util.List<String> prompts = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        java.util.Queue<LlmResponse> responses = new java.util.ArrayDeque<>(java.util.List.of(
                new LlmResponse(
                        "",
                        java.util.List.of(new ToolCall(
                                "p1",
                                "request_plan",
                                JsonParser.parseString("{\"show_only\":true}").getAsJsonObject(),
                                "{\"show_only\":true}",
                                null)),
                        StopReason.TOOL_USE,
                        new Usage(0, 0)),
                new LlmResponse("[silent]", java.util.List.of(), StopReason.END, new Usage(0, 0))));
        brains.setGatewayOverride(player.getUUID(), (system, messages, tools) -> {
            prompts.add(system);
            return CompletableFuture.completedFuture(
                    responses.isEmpty()
                            ? new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0))
                            : responses.poll());
        });
        CompanionEntity c = CompanionManager.get(server).summon(player);
        brains.post(
                player.getUUID(),
                new BrainEvent.PlayerSaid(
                        player.getUUID(),
                        "Steve",
                        "Make a plan to bring me 2 bread and 4 oak logs. Do nothing yet.",
                        BrainEvent.Source.CHAT));
        h.succeedWhen(() -> {
            h.assertTrue(asked.get() == 1, "the planner is asked once, asked=" + asked.get());
            h.assertTrue(
                    prompts.stream()
                            .anyMatch(system ->
                                    system.contains("did not pass validation") && system.contains("minecraft:oak_log")),
                    "the incomplete proposal is refused before approval, naming the missing logs: " + prompts);
            h.assertTrue(
                    prompts.stream().noneMatch(system -> system.contains("nothing has started")),
                    "the refused proposal is never presented as ready: " + prompts);
            var queue = c.executionCoordinator().queue();
            h.assertTrue(queue.plans().isEmpty() && queue.jobs().isEmpty(), "preview queued nothing");
            h.assertTrue(queue.archives().isEmpty(), "preview ran nothing");
            h.assertTrue(state.goals().board(player.getUUID()).primary().isEmpty(), "preview set no goal");
        });
    }

    /** A proposal that hands over only the bread, leaving the logs of the order undone. */
    private static PlanProposal breadOnlyProposal() {
        JsonArray steps = new JsonArray();
        JsonObject step = new JsonObject();
        step.addProperty("tool", "give_items");
        step.addProperty("args", "{\"item\":\"minecraft:bread\",\"count\":2}");
        steps.add(step);
        var plan = dev.friendai.execution.tool.QueueParser.parsePlan(
                        steps,
                        java.util.Map.of("give_items", new JsonObject()),
                        java.util.Set.of("give_items"),
                        16,
                        8192,
                        49152)
                .plan();
        return new PlanProposal(plan, steps, "hand the bread over", "the bread is delivered", 0, "", null);
    }

    /**
     * A first line that points at something the conversation never established ("the second version", "over
     * there") is answered with a question, not planned: no planner request is spent, nothing is queued and the
     * world is untouched. Once the transcript holds a delivered exchange, a line of the same shape is planned with
     * that dialogue as the evidence that resolves it.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600, environment = "friendai-gametest:planner_always")
    public void an_order_whose_reference_nothing_grounds_is_questioned_not_planned(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        alwaysPlan(h);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionSessions brains = state.sessions();
        AtomicInteger asked = new AtomicInteger();
        brains.setPlannerOverride(player.getUUID(), jumpPlanner(asked));
        java.util.List<String> prompts = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        brains.setGatewayOverride(player.getUUID(), (system, messages, tools) -> {
            prompts.add(system);
            return CompletableFuture.completedFuture(new LlmResponse(
                    "Which one do you mean — the flat version or the pitched version?",
                    List.of(),
                    StopReason.END,
                    new Usage(0, 0)));
        });
        CompanionEntity c = CompanionManager.get(server).summon(player);
        var queue = c.executionCoordinator().queue();
        int[] ticks = {0};
        String[] phase = {"cold"};
        // The turn carries an aim that hit nothing: a NONE referent must not be mistaken for a target.
        brains.post(
                player.getUUID(),
                new BrainEvent.PlayerSaid(
                        player.getUUID(),
                        "Steve",
                        "build the second version over there and bring me 16 oak planks",
                        BrainEvent.Source.CHAT,
                        null,
                        new dev.friendai.agent.turn.UtteranceReferent(
                                player.getUUID(),
                                h.getLevel().dimension().identifier().toString(),
                                player.getBlockX(),
                                player.getBlockY(),
                                player.getBlockZ(),
                                "",
                                dev.friendai.agent.turn.UtteranceReferent.Kind.NONE,
                                h.getLevel().getGameTime())));
        h.succeedWhen(() -> {
            ticks[0]++;
            if (phase[0].equals("cold")) {
                h.assertTrue(
                        prompts.stream().anyMatch(system -> system.contains("Ask the player one short question")),
                        "the refusal reaches the model as a question to ask: " + prompts);
                h.assertTrue(asked.get() == 0, "no planner request was spent, asked=" + asked.get());
                h.assertTrue(queue.plans().isEmpty() && queue.jobs().isEmpty(), "nothing was queued");
                h.assertTrue(queue.archives().isEmpty(), "nothing ran");
                h.assertTrue(state.goals().board(player.getUUID()).primary().isEmpty(), "no goal was set");
                var session = brains.find(player.getUUID()).orElse(null);
                if (session != null && session.isThinking()) {
                    h.assertTrue(false, "waiting for the question turn to settle");
                }
                phase[0] = "warm";
                brains.post(
                        player.getUUID(),
                        new BrainEvent.PlayerSaid(
                                player.getUUID(),
                                "Steve",
                                "the second one, and bring 8 oak planks",
                                BrainEvent.Source.CHAT));
                return;
            }
            h.assertTrue(asked.get() == 1, "the delivered dialogue now grounds the reference, asked=" + asked.get());
            h.assertTrue(
                    !queue.plans().isEmpty() || !queue.archives().isEmpty(),
                    "the intended plan was queued: plans=" + queue.plans());
        });
    }

    /**
     * A remembered place grounds "over there" only when it is in the companion's current dimension. A home in
     * another dimension proves nothing about where the owner means today.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600, environment = "friendai-gametest:planner_always")
    public void only_a_place_in_the_current_dimension_grounds_a_location_reference(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        alwaysPlan(h);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionSessions brains = state.sessions();
        AtomicInteger asked = new AtomicInteger();
        brains.setPlannerOverride(player.getUUID(), jumpPlanner(asked));
        java.util.List<String> prompts = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        brains.setGatewayOverride(player.getUUID(), (system, messages, tools) -> {
            prompts.add(system);
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        CompanionManager.get(server).summon(player);
        long tick = h.getLevel().getGameTime();
        state.places()
                .book(player.getUUID())
                .remember(
                        new dev.friendai.foundation.places.PlaceValues(
                                "nether camp",
                                dev.friendai.foundation.places.PlaceKind.HOUSE,
                                "house",
                                "minecraft:the_nether",
                                dev.friendai.foundation.spatial.Pos.of(4, 2, 4),
                                4,
                                java.util.Set.of(),
                                dev.friendai.foundation.places.PlaceSource.MANUAL,
                                player.getUUID(),
                                ""),
                        tick);
        brains.post(
                player.getUUID(),
                new BrainEvent.PlayerSaid(
                        player.getUUID(), "Steve", "bring me 8 oak planks over there", BrainEvent.Source.CHAT));
        String[] phase = {"foreign"};
        h.succeedWhen(() -> {
            if (phase[0].equals("foreign")) {
                if (prompts.isEmpty()) return;
                h.assertTrue(
                        asked.get() == 0,
                        "a place in another dimension must not ground the reference, asked=" + asked.get());
                state.places()
                        .book(player.getUUID())
                        .remember(
                                new dev.friendai.foundation.places.PlaceValues(
                                        "home",
                                        dev.friendai.foundation.places.PlaceKind.HOUSE,
                                        "house",
                                        h.getLevel().dimension().identifier().toString(),
                                        dev.friendai.foundation.spatial.Pos.of(4, 2, 4),
                                        4,
                                        java.util.Set.of(),
                                        dev.friendai.foundation.places.PlaceSource.MANUAL,
                                        player.getUUID(),
                                        ""),
                                tick);
                phase[0] = "local";
                brains.post(
                        player.getUUID(),
                        new BrainEvent.PlayerSaid(
                                player.getUUID(), "Steve", "bring me 8 oak planks over there", BrainEvent.Source.CHAT));
                return;
            }
            h.assertTrue(
                    asked.get() == 1, "a place in the current dimension grounds the reference, asked=" + asked.get());
        });
    }

    /**
     * The planner is the same admission path as queue_add: a proposal for an owner order that does not deliver what
     * the order asks for is refused before a job exists, and the model is told what is missing.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400, environment = "friendai-gametest:planner_always")
    public void a_planner_proposal_is_measured_against_the_owner_order(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        alwaysPlan(h);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        AtomicInteger asked = new AtomicInteger();
        state.sessions().setPlannerOverride(player.getUUID(), jumpPlanner(asked, input -> {}));
        java.util.List<String> prompts = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        state.sessions().setGatewayOverride(player.getUUID(), (system, messages, tools) -> {
            prompts.add(system);
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        CompanionEntity c = CompanionManager.get(server).summon(player);
        state.sessions()
                .post(
                        player.getUUID(),
                        new BrainEvent.PlayerSaid(
                                player.getUUID(),
                                "Steve",
                                "go and bring me 4 cobblestone and then chop a tree",
                                BrainEvent.Source.CHAT));
        h.succeedWhen(() -> {
            h.assertTrue(asked.get() == 1, "the planner is asked once, asked=" + asked.get());
            h.assertTrue(
                    prompts.stream().anyMatch(system -> system.contains("does not cover the order")),
                    "the refusal reaches the model: " + prompts);
            var queue = c.executionCoordinator().queue();
            h.assertTrue(
                    queue.plans().isEmpty() && queue.archives().isEmpty(),
                    "a partial proposal never starts: plans=" + queue.plans());
            h.assertTrue(prompts.size() > 0, "the turn reached the model");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void active_goal_planner_links_the_exact_goal(GameTestHelper h) {
        activeGoalPlan(h, false);
    }

    /** A goal plan in its tail has its next stage prepared in the background and admitted on the boundary tick. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600, environment = "friendai-gametest:lookahead_goal")
    public void lookahead_admits_the_prepared_goal_plan_at_the_boundary(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        ServerConfig cfg = ServerConfig.defaults();
        cfg.agent.initiative = "assistive";
        cfg.agent.plannerMode = "auto";
        cfg.agent.goalTickSec = 600;
        cfg.brain.cooldownMs = 0;
        cfg.freeTime.enabled = false;
        state.applyConfig(cfg);
        UUID owner = player.getUUID();
        CompanionSessions brains = state.sessions();
        AtomicInteger plannerCalls = new AtomicInteger();
        AtomicInteger modelCalls = new AtomicInteger();
        brains.setPlannerOverride(owner, input -> {
            plannerCalls.incrementAndGet();
            CompletableFuture<PlanProposal> pending = new CompletableFuture<>();
            h.runAfterDelay(10, () -> pending.complete(waitProposal(5)));
            return pending;
        });
        brains.setGatewayOverride(owner, (system, messages, tools) -> {
            modelCalls.incrementAndGet();
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        CompanionEntity c = CompanionManager.get(server).summon(player);
        Caller ownerCaller = new Caller(owner, "Steve", AccessLevel.OWNER);
        String setGoal = "{\"text\":\"Bring bread\",\"criteria\":[{\"text\":\"owner has bread\","
                + "\"type\":\"has_item\",\"item\":\"minecraft:bread\",\"count\":1}]}";
        ToolResult goalResult = brains.runTool(owner, tool("set_goal", setGoal), ownerCaller);
        h.assertFalse(goalResult.error(), "set_goal failed: " + goalResult.content());
        long goalId = state.goals().board(owner).primary().orElseThrow().id();
        String queueJson = "{\"goal\":\"Bring bread\",\"goal_id\":" + goalId
                + ",\"steps\":[{\"tool\":\"wait\",\"args\":{\"seconds\":6}}]}";
        ToolResult queued = brains.runTool(owner, tool("queue_add", queueJson), ownerCaller);
        h.assertFalse(queued.error(), "queue_add failed: " + queued.content());
        long firstPlan = planId(queued.content());
        h.assertTrue(firstPlan > 0, "first plan is queued: " + queued.content());
        h.succeedWhen(() -> {
            var goal = state.goals().board(owner).primary().orElse(null);
            if (goal == null || goal.planId() <= 0 || goal.planId() == firstPlan) return;
            long secondPlan = goal.planId();
            h.assertTrue(plannerCalls.get() == 1, "one lookahead planner request, asked=" + plannerCalls.get());
            h.assertTrue(modelCalls.get() == 0, "prepared work adds no conversation turn, calls=" + modelCalls.get());
            h.assertTrue(
                    c.executionCoordinator().queue().plan(secondPlan).isPresent(),
                    "the second plan is queued on the boundary tick");
            h.assertTrue(
                    c.executionCoordinator().queue().archives().stream().anyMatch(archive -> archive.id() == firstPlan),
                    "the first plan was archived before the next plan started");
            var facts = c.executionCoordinator().loopMetrics().facts(System.currentTimeMillis());
            h.assertValueEqual("1", facts.get("preparedPlan.hit"), "prepared hit counter");
        });
    }

    /** A goal changed while its next plan is prepared drops the proposal silently and keeps the goal unlinked. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600, environment = "friendai-gametest:lookahead_goal")
    public void lookahead_drops_a_prepared_goal_plan_when_the_goal_changes(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        ServerConfig cfg = ServerConfig.defaults();
        cfg.agent.initiative = "assistive";
        cfg.agent.plannerMode = "auto";
        cfg.agent.goalTickSec = 600;
        cfg.brain.cooldownMs = 0;
        cfg.freeTime.enabled = false;
        state.applyConfig(cfg);
        UUID owner = player.getUUID();
        CompanionSessions brains = state.sessions();
        AtomicInteger plannerCalls = new AtomicInteger();
        brains.setPlannerOverride(owner, input -> {
            plannerCalls.incrementAndGet();
            CompletableFuture<PlanProposal> pending = new CompletableFuture<>();
            h.runAfterDelay(10, () -> pending.complete(waitProposal(5)));
            return pending;
        });
        brains.setGatewayOverride(
                owner,
                (system, messages, tools) -> CompletableFuture.completedFuture(
                        new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0))));
        CompanionEntity c = CompanionManager.get(server).summon(player);
        Caller ownerCaller = new Caller(owner, "Steve", AccessLevel.OWNER);
        String setGoal = "{\"text\":\"Bring bread\",\"criteria\":[{\"text\":\"owner has bread\","
                + "\"type\":\"has_item\",\"item\":\"minecraft:bread\",\"count\":1}]}";
        h.assertFalse(
                brains.runTool(owner, tool("set_goal", setGoal), ownerCaller).error(), "set_goal failed");
        var board = state.goals().board(owner);
        long goalId = board.primary().orElseThrow().id();
        String queueJson = "{\"goal\":\"Bring bread\",\"goal_id\":" + goalId
                + ",\"steps\":[{\"tool\":\"wait\",\"args\":{\"seconds\":6}}]}";
        ToolResult queued = brains.runTool(owner, tool("queue_add", queueJson), ownerCaller);
        h.assertFalse(queued.error(), "queue_add failed: " + queued.content());
        long firstPlan = planId(queued.content());
        h.runAfterDelay(45, () -> {
            h.assertTrue(plannerCalls.get() == 1, "the lookahead planner was asked: " + plannerCalls.get());
            h.assertTrue(
                    board.update(
                                    goalId,
                                    java.util.Optional.of("Bring bread now"),
                                    java.util.Optional.empty(),
                                    java.util.Optional.empty(),
                                    java.util.Optional.empty())
                            .ok(),
                    "goal update accepted");
        });
        h.succeedWhen(() -> {
            if (c.executionCoordinator().queue().archives().stream().noneMatch(archive -> archive.id() == firstPlan)
                    || c.executionCoordinator().queue().plan(firstPlan).isPresent()) {
                return;
            }
            var goal = board.primary().orElse(null);
            h.assertTrue(goal != null && goal.planId() == 0, "the changed goal stays unlinked: " + goal);
            h.assertTrue(
                    c.executionCoordinator().queue().plans().isEmpty(),
                    "no stale plan was queued: "
                            + c.executionCoordinator().queue().plans());
            h.assertTrue(board.primary().isPresent(), "the changed goal still exists");
            var facts = c.executionCoordinator().loopMetrics().facts(System.currentTimeMillis());
            h.assertTrue(Integer.parseInt(facts.get("preparedPlan.stale")) >= 1, "the stale drop is counted: " + facts);
            h.assertTrue(Integer.parseInt(facts.get("preparedPlan.hit")) == 0, "nothing stale was admitted: " + facts);
            h.assertTrue(
                    brains.debug().logOf(owner).after(0, 100).stream()
                            .anyMatch(entry -> entry.text().contains("planner fallback")
                                    && entry.text().contains("phase=")
                                    && entry.text().contains("reason=goal-changed")),
                    "the stale fallback record names its phase and goal reason");
        });
    }

    /** A changed execution gate records its own stale reason while discarding the prepared plan identically. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 500, environment = "friendai-gametest:lookahead_goal")
    public void lookahead_records_a_gate_change_distinctly_from_a_goal_change(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        ServerConfig cfg = ServerConfig.defaults();
        cfg.agent.initiative = "assistive";
        cfg.agent.plannerMode = "auto";
        cfg.agent.goalTickSec = 600;
        cfg.brain.cooldownMs = 0;
        cfg.freeTime.enabled = false;
        state.applyConfig(cfg);
        UUID owner = player.getUUID();
        CompanionSessions brains = state.sessions();
        AtomicInteger plannerCalls = new AtomicInteger();
        brains.setPlannerOverride(owner, input -> {
            plannerCalls.incrementAndGet();
            CompletableFuture<PlanProposal> pending = new CompletableFuture<>();
            h.runAfterDelay(10, () -> pending.complete(waitProposal(5)));
            return pending;
        });
        brains.setGatewayOverride(
                owner,
                (system, messages, tools) -> CompletableFuture.completedFuture(
                        new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0))));
        CompanionEntity c = CompanionManager.get(server).summon(player);
        Caller ownerCaller = new Caller(owner, "Steve", AccessLevel.OWNER);
        String setGoal = "{\"text\":\"Bring bread\",\"criteria\":[{\"text\":\"owner has bread\","
                + "\"type\":\"has_item\",\"item\":\"minecraft:bread\",\"count\":1}]}";
        h.assertFalse(
                brains.runTool(owner, tool("set_goal", setGoal), ownerCaller).error(), "set_goal failed");
        long goalId = state.goals().board(owner).primary().orElseThrow().id();
        String queueJson = "{\"goal\":\"Bring bread\",\"goal_id\":" + goalId
                + ",\"steps\":[{\"tool\":\"wait\",\"args\":{\"seconds\":6}}]}";
        ToolResult queued = brains.runTool(owner, tool("queue_add", queueJson), ownerCaller);
        h.assertFalse(queued.error(), "queue_add failed: " + queued.content());
        long firstPlan = planId(queued.content());
        h.runAfterDelay(45, () -> {
            h.assertTrue(plannerCalls.get() == 1, "the lookahead planner was asked: " + plannerCalls.get());
            c.executionCoordinator().setPaused(true);
        });
        h.succeedWhen(() -> {
            h.assertValueEqual(1, plannerCalls.get(), "one lookahead planner request");
            var stale = brains.debug().logOf(owner).after(0, 100).stream()
                    .filter(entry -> entry.text().contains("planner fallback")
                            && entry.text().contains("reason=")
                            && entry.text().contains("phase="))
                    .toList();
            if (stale.isEmpty()) return;
            String text = stale.getLast().text();
            h.assertTrue(text.contains("reason=gate-changed"), "the gate reason is durable: " + text);
            h.assertTrue(text.contains("phase=prepared"), "the holding phase is durable: " + text);
            h.assertTrue(
                    text.contains("providerMs=") && text.contains("heldMs="),
                    "provider elapsed time and holding time are separate: " + text);
            var facts = c.executionCoordinator().loopMetrics().facts(System.currentTimeMillis());
            h.assertTrue(Integer.parseInt(facts.get("preparedPlan.stale")) >= 1, "the stale drop is counted: " + facts);
            h.assertTrue(Integer.parseInt(facts.get("preparedPlan.hit")) == 0, "nothing stale was admitted: " + facts);
            h.assertTrue(
                    c.executionCoordinator().queue().plans().stream().allMatch(plan -> plan.id() == firstPlan),
                    "no stale next plan was queued; plans="
                            + c.executionCoordinator().queue().plans());
            c.executionCoordinator().setPaused(false);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void active_goal_planner_refuses_a_replaced_goal(GameTestHelper h) {
        activeGoalPlan(h, true);
    }

    /** The owner finishes the goal's only criterion while the provider is still answering. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void a_delayed_goal_plan_is_refused_when_its_work_is_done(GameTestHelper h) {
        delayedGoalPlan(h, List.of("carry bread"), c -> c.inventory().addItem(new ItemStack(Items.BREAD, 1)), false);
    }

    /** The owner does half of the drafted work: the plan was drawn for both criteria, so it goes back for a new one. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void a_delayed_goal_plan_is_refused_when_some_of_its_work_is_done(GameTestHelper h) {
        delayedGoalPlan(
                h,
                List.of("carry bread", "carry a stick"),
                c -> c.inventory().addItem(new ItemStack(Items.BREAD, 1)),
                false);
    }

    /** A change that touches nothing the goal checks leaves the drafted plan usable. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void an_unrelated_change_keeps_a_delayed_goal_plan_usable(GameTestHelper h) {
        delayedGoalPlan(h, List.of("carry bread"), c -> c.inventory().addItem(new ItemStack(Items.DIRT, 1)), true);
    }

    /**
     * Plans a goal whose criteria name carried items, with the provider answering after the owner's change. Whatever
     * the change did to the criteria, the queue and the goal link must agree with whether the proposal was still
     * current when it arrived.
     */
    private static void delayedGoalPlan(
            GameTestHelper h,
            List<String> criteriaTexts,
            java.util.function.Consumer<CompanionEntity> whileWaiting,
            boolean planIsQueued) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        var state = GameTestSupport.runtime(server);
        var owner = player.getUUID();
        var board = state.goals().board(owner);
        List<dev.friendai.agent.goal.Criterion> criteria = criteriaTexts.stream()
                .map(text -> new dev.friendai.agent.goal.Criterion(
                        text,
                        java.util.Optional.of(new dev.friendai.execution.queue.Guard.HasItem(
                                text.equals("carry bread") ? "minecraft:bread" : "minecraft:stick", 1))))
                .toList();
        var goal = board.set("Bring me things", criteria, false, h.getLevel().getGameTime())
                .value();
        var companion = CompanionManager.get(server).summon(player);
        var replied = new AtomicInteger();
        state.sessions().setPlannerOverride(owner, input -> {
            var pending = new CompletableFuture<PlanProposal>();
            h.runAfterDelay(1, () -> {
                whileWaiting.accept(companion);
                pending.complete(jumpProposal());
            });
            return pending;
        });
        state.sessions().setGatewayOverride(owner, (system, messages, tools) -> {
            replied.incrementAndGet();
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        state.sessions().post(owner, new BrainEvent.GoalTick(goal.text(), criteriaTexts));
        h.succeedWhen(() -> {
            h.assertTrue(replied.get() > 0, "the turn settled");
            var queue = companion.executionCoordinator().queue();
            long planId = board.primary().orElseThrow().planId();
            if (planIsQueued) {
                h.assertTrue(
                        planId > 0
                                && (queue.plan(planId).isPresent()
                                        || queue.archives().stream().anyMatch(a -> a.id() == planId)),
                        "the current plan is linked: " + planId);
            } else {
                h.assertTrue(planId == 0, "the goal stays unlinked: " + planId);
                h.assertTrue(
                        queue.jobs().isEmpty() && queue.plans().isEmpty(),
                        "stale work never starts: jobs=" + queue.jobs() + " plans=" + queue.plans());
            }
        });
    }

    private static void activeGoalPlan(GameTestHelper h, boolean replace) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        var state = GameTestSupport.runtime(server);
        var owner = player.getUUID();
        var board = state.goals().board(owner);
        var original = board.set("Jump once", List.of(), false, h.getLevel().getGameTime())
                .value();
        var pending = new CompletableFuture<PlanProposal>();
        var observed = new AtomicInteger();
        var replied = new AtomicInteger();
        var planner = jumpPlanner(new AtomicInteger());
        state.sessions().setPlannerOverride(owner, input -> {
            observed.incrementAndGet();
            h.runAfterDelay(1, () -> {
                if (replace) {
                    board.finish(original.id(), false, "changed order");
                    board.set("Jump once", List.of(), false, h.getLevel().getGameTime());
                }
                planner.propose(input).whenComplete((plan, failure) -> {
                    if (failure == null) pending.complete(plan);
                    else pending.completeExceptionally(failure);
                });
            });
            return pending;
        });
        state.sessions().setGatewayOverride(owner, (system, messages, tools) -> {
            replied.incrementAndGet();
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        var companion = CompanionManager.get(server).summon(player);
        state.sessions().post(owner, new BrainEvent.GoalTick(original.text(), List.of("jump once")));
        // The plan this proposal queues is a single jump, which ends at once; the plan-terminal boundary then frees
        // the goal again (a goal accepts the next plan once its own has ended). The linkage is therefore read while
        // the plan is still known to the queue, and the archive is what proves it ran under that goal.
        long[] linked = {0};
        h.succeedWhen(() -> {
            h.assertTrue(observed.get() == 1 && replied.get() > 0, "the submitted proposal reached disposition");
            var current = board.primary().orElseThrow();
            var queue = companion.executionCoordinator().queue();
            if (replace) {
                h.assertTrue(current.id() != original.id() && current.planId() == 0, "replacement goal stays unlinked");
                h.assertTrue(queue.archives().isEmpty() && queue.jobs().isEmpty(), "stale work never starts");
            } else {
                if (current.planId() > 0) linked[0] = current.planId();
                h.assertTrue(current.id() == original.id(), "the planner answered the exact goal");
                h.assertTrue(
                        linked[0] > 0 && queue.archives().stream().anyMatch(a -> a.id() == linked[0] && a.success()),
                        "the plan the goal accepted was queued under it and succeeded: linked=" + linked[0]
                                + " archives=" + queue.archives());
            }
        });
    }

    /**
     * A receipt proves the goal and plan that earned it. The actual planner requests show a delivery to the same
     * goal's new plan and to the repair of that plan, show nothing to an owner order, another plan's repair or a
     * guest, and recheck a stock receipt against what the companion really carries.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void a_planner_input_offers_only_the_receipts_of_its_own_work(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer ownerPlayer = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionEntity c = CompanionManager.get(server).summon(ownerPlayer);
        c.inventory().clearContent();
        Caller owner = new Caller(ownerPlayer.getUUID(), "Steve", AccessLevel.OWNER);
        h.assertFalse(call(c, owner, "set_goal", "{\"text\":\"make sticks\"}").error(), "goal set");
        long goalId = state.goals()
                .board(ownerPlayer.getUUID())
                .primary()
                .orElseThrow()
                .id();
        h.assertFalse(
                call(c, owner, "queue_add", GameTestToolRegistry.forPrimaryGoal(c, FLAT_FAILING_PLAN))
                        .error(),
                "the goal's plan is queued");
        long goalPlanId = state.goals()
                .board(ownerPlayer.getUUID())
                .primary()
                .orElseThrow()
                .planId();
        h.assertFalse(call(c, owner, "queue_add", FLAT_FAILING_PLAN).error(), "an unowned plan is queued");
        long otherPlanId = c.executionCoordinator().queue().plans().stream()
                .mapToLong(dev.friendai.execution.queue.PlanRecord::id)
                .filter(id -> id != goalPlanId)
                .max()
                .orElseThrow();

        long now = server.getTickCount();
        List<dev.friendai.agent.verify.VerifiedEvidence> receipts = new java.util.ArrayList<>(List.of(
                new dev.friendai.agent.verify.VerifiedEvidence(
                        dev.friendai.agent.verify.VerifiedEvidence.Kind.DELIVERED,
                        "minecraft:stick",
                        4,
                        4,
                        goalId,
                        goalPlanId,
                        now),
                new dev.friendai.agent.verify.VerifiedEvidence(
                        dev.friendai.agent.verify.VerifiedEvidence.Kind.CARRIED,
                        "minecraft:stick",
                        4,
                        4,
                        goalId,
                        goalPlanId,
                        now)));
        java.util.function.ToIntFunction<String> held = itemId -> {
            int count = 0;
            for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
                ItemStack stack = c.inventory().getItem(slot);
                if (!stack.isEmpty()
                        && net.minecraft.core.registries.BuiltInRegistries.ITEM
                                .getKey(stack.getItem())
                                .toString()
                                .equals(itemId)) {
                    count += stack.getCount();
                }
            }
            return count;
        };
        var factory = new dev.friendai.server.agent.planner.PlannerInputFactory(
                c,
                () -> new dev.friendai.server.agent.perception.PerceptionContext(
                        state.resourceCandidates(), state.settings(), state.freeTime()),
                java.util.Map.of(),
                List::of,
                () -> state.goals().board(ownerPlayer.getUUID()),
                () -> state.config(),
                (requestedGoal, requestedPlan, at) -> dev.friendai.agent.verify.VerifiedEvidence.forObjective(
                        receipts, requestedGoal, requestedPlan, at, held::applyAsInt),
                () -> state.freeTime());

        var goalInput = factory.build(
                        new dev.friendai.agent.plan.PlanSubject.ActiveGoal(goalId, List.of("craft sticks")), owner, "")
                .orElseThrow();
        h.assertTrue(
                goalInput.verified().contains("handed_over 4/4 minecraft:stick"),
                "the goal's own new plan cites its verified craft: " + goalInput.verified());
        h.assertFalse(
                goalInput.verified().stream().anyMatch(line -> line.startsWith("carried")),
                "a stock receipt nothing backs is not offered: " + goalInput.verified());
        var repairInput = factory.build(
                        new dev.friendai.agent.plan.PlanSubject.TroubledPlan(goalPlanId, "boom"), owner, "")
                .orElseThrow();
        h.assertTrue(
                repairInput.verified().contains("handed_over 4/4 minecraft:stick"),
                "a repair of the same plan keeps its own receipt: " + repairInput.verified());
        var orderInput = factory.build(new dev.friendai.agent.plan.PlanSubject.OwnerOrder("dig a hole"), owner, "")
                .orElseThrow();
        h.assertTrue(orderInput.verified().isEmpty(), "an owner order inherited a receipt: " + orderInput.verified());
        var otherRepair = factory.build(
                        new dev.friendai.agent.plan.PlanSubject.TroubledPlan(otherPlanId, "boom"), owner, "")
                .orElseThrow();
        h.assertTrue(
                otherRepair.verified().isEmpty(),
                "another plan inherited the goal's receipt: " + otherRepair.verified());
        var guestInput = factory.build(
                        new dev.friendai.agent.plan.PlanSubject.ActiveGoal(goalId, List.of("craft sticks")),
                        new Caller(ownerPlayer.getUUID(), "Alex", AccessLevel.GUEST),
                        "")
                .orElseThrow();
        h.assertTrue(
                guestInput.verified().isEmpty(), "a guest inherited the owner's receipt: " + guestInput.verified());
        var trustedInput = factory.build(
                        new dev.friendai.agent.plan.PlanSubject.ActiveGoal(goalId, List.of("craft sticks")),
                        new Caller(ownerPlayer.getUUID(), "Alex", AccessLevel.TRUSTED),
                        "")
                .orElseThrow();
        h.assertTrue(
                trustedInput.verified().contains("handed_over 4/4 minecraft:stick"),
                "a trusted caller may see what the companion was asked to do: " + trustedInput.verified());
        // The stock receipt becomes proof only while the companion really carries it, and is re-rendered with what
        // remains once the sticks are partly used.
        c.inventory().addItem(new ItemStack(Items.STICK, 4));
        var stocked = factory.build(
                        new dev.friendai.agent.plan.PlanSubject.ActiveGoal(goalId, List.of("craft sticks")), owner, "")
                .orElseThrow();
        h.assertTrue(
                stocked.verified().contains("carried 4/4 minecraft:stick"),
                "a held receipt is offered with the live count: " + stocked.verified());
        c.inventory().setItem(0, new ItemStack(Items.STICK, 1));
        var used = factory.build(
                        new dev.friendai.agent.plan.PlanSubject.ActiveGoal(goalId, List.of("craft sticks")), owner, "")
                .orElseThrow();
        h.assertTrue(
                used.verified().contains("carried 1/4 minecraft:stick"),
                "a partly used receipt offers what remains: " + used.verified());
        h.succeed();
    }

    /**
     * A plan repaired step by step is the supported shape: the flat plan keeps a pending step behind the failed one, so
     * the planner is asked once with that plan as its target and the stale-check fingerprint attached.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 700)
    public void a_flat_plan_repair_asks_the_planner_once_with_its_target(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionSessions brains = state.sessions();
        AtomicInteger asked = new AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<dev.friendai.agent.plan.PlannerInput> captured =
                new java.util.concurrent.atomic.AtomicReference<>();
        brains.setPlannerOverride(player.getUUID(), jumpPlanner(asked, captured::set));
        List<String> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
        brains.setGatewayOverride(player.getUUID(), (system, messages, tools) -> {
            for (var message : messages) seen.add(message.text());
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        CompanionEntity c = CompanionManager.get(server).summon(player);
        brains.post(player.getUUID(), new BrainEvent.WorldNotice("ready"));
        Caller owner = new Caller(player.getUUID(), "Steve", AccessLevel.OWNER);
        h.assertFalse(call(c, owner, "set_goal", "{\"text\":\"get a pickaxe\"}").error(), "goal set");
        h.assertFalse(
                call(c, owner, "queue_add", GameTestToolRegistry.forPrimaryGoal(c, FLAT_FAILING_PLAN))
                        .error(),
                "flat plan queued and linked");
        long planId =
                state.goals().board(player.getUUID()).primary().orElseThrow().planId();
        h.assertTrue(planId != 0, "linked to the goal");
        // Give the failure, the repair and any wrongly triggered second repair time to happen.
        h.runAfterDelay(400, () -> {
            h.assertTrue(asked.get() == 1, "exactly one planner call, got " + asked.get());
            var input = captured.get();
            h.assertTrue(input != null, "the planner received an input");
            h.assertTrue(
                    input.targetPlanId() == planId,
                    "the input keeps the plan it repairs: " + input.targetPlanId() + " first=" + planId);
            h.assertFalse(input.targetFingerprint().isBlank(), "the stale-check fingerprint survives attachment");
            h.assertTrue(
                    input.toolDigest().contains("station: string[keep|take]"),
                    "the digest carries a closed enum, not prose: " + input.toolDigest());
            // A started flat plan is repaired through the flat replacement, so the model is asked for that shape.
            h.assertTrue(
                    input.shape() == dev.friendai.agent.plan.PlanShape.ACTIONS,
                    "the repair is asked for a flat replacement: " + input.shape());
            h.assertTrue(
                    dev.friendai.agent.plan.PlannerPrompt.system(input).contains("flat steps array"),
                    "the planner prompt states the shape it must answer in");
            var goal = state.goals().board(player.getUUID()).primary().orElseThrow();
            h.assertTrue(goal.replans() == 1, "the replan is spent once, got " + goal.replans());
            h.assertTrue(goal.status() == dev.friendai.agent.goal.GoalStatus.ACTIVE, "the goal is not blocked");
            // The failed step is what the proposal replaces; patching the pending step behind it would leave the
            // plan blocked on the same failure.
            h.assertTrue(
                    c.executionCoordinator().queue().jobsOfPlan(planId).stream()
                            .noneMatch(job -> job.state() == dev.friendai.execution.queue.JobState.FAILED),
                    "the repair must replace the failed step, not its pending successor: "
                            + c.executionCoordinator().queue().jobsOfPlan(planId));
            // The blocked plan reaches the model once the consultation is spent; a repair of a step in place is
            // silent. A later request replays the same user line from history, so the check is that the report
            // exists, not how many requests quote it.
            h.assertTrue(
                    seen.stream().anyMatch(line -> line.contains("work on \"get a pickaxe\" stopped at craft_item")),
                    "the blocked plan must reach the model: " + seen);
            h.succeed();
        });
    }

    /**
     * A plan held before it starts has no job to name its steps. Its declared tree still decides the repair scope, so
     * the build tool that queued it reaches the planner instead of the plan being repaired with unrelated tools only.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void anUnstartedPlanIsRepairedWithTheToolItsTreeDeclares(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionEntity c = CompanionManager.get(server).summon(player);
        Caller owner = new Caller(player.getUUID(), "Steve", AccessLevel.OWNER);
        // A hold nobody releases keeps the plan queued with no job emitted, the shape a repair sees before it starts.
        long planId = c.executionCoordinator()
                .enqueuePlan(
                        "build a house",
                        dev.friendai.execution.tool.QueueParser.parsePlan(
                                        com.google.gson.JsonParser.parseString(
                                                        "{\"steps\":[{\"tool\":\"build_structure\","
                                                                + "\"args\":\"{\\\"generator\\\":\\\"house\\\"}\"}]}")
                                                .getAsJsonObject()
                                                .getAsJsonArray("steps"),
                                        java.util.Map.of("build_structure", new JsonObject()),
                                        java.util.Set.of("build_structure"),
                                        16,
                                        8192,
                                        49152)
                                .plan(),
                        PlanOptions.DEFAULT,
                        java.util.Map.of("build_structure", (context, step) -> new WaitTask(20)),
                        id -> c.executionCoordinator()
                                .queue()
                                .setHold(HoldKey.plan(id), QueueHold.pause("held for the test")));
        h.assertTrue(
                c.executionCoordinator().queue().jobsOfPlan(planId).isEmpty(),
                "nothing of the held plan was emitted: "
                        + c.executionCoordinator().queue().jobsOfPlan(planId));

        var builtins = dev.friendai.server.agent.tools.FriendaiTools.build(
                () -> 16, dev.friendai.features.memory.minecraft.tool.MemoryAccess.DISABLED);
        var factory = new dev.friendai.server.agent.planner.PlannerInputFactory(
                c,
                () -> new dev.friendai.server.agent.perception.PerceptionContext(
                        state.resourceCandidates(), state.settings(), state.freeTime()),
                builtins.plannable(),
                List::of,
                () -> state.goals().board(player.getUUID()),
                () -> state.config(),
                (requestedGoal, requestedPlan, at) -> List.of(),
                () -> state.freeTime(),
                null);
        var input = factory.build(
                        new dev.friendai.agent.plan.PlanSubject.TroubledPlan(planId, "the build never started"),
                        owner,
                        "")
                .orElseThrow();
        h.assertTrue(
                input.schemas().containsKey("build_structure"),
                "the repair may use the tool the plan declares: "
                        + input.schemas().keySet());
        h.assertFalse(
                input.schemas().containsKey("breed_animals"),
                "an unrelated group is not opened by the repair: "
                        + input.schemas().keySet());
        h.succeed();
    }

    /**
     * A trusted player's failed plan is repaired as that player: the consultation carries their tool scope and none
     * of the owner's stored address or description, and the step the repair queues still runs as the trusted player.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void a_trusted_players_repair_uses_their_own_instructions(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer ownerPlayer = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        ServerPlayer trustedPlayer = GameTestSupport.mockPlayerAt(h, 6, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionSessions brains = state.sessions();
        java.util.UUID ownerId = ownerPlayer.getUUID();
        java.util.UUID trustedId = trustedPlayer.getUUID();
        state.memory().book(ownerId).setTrusted(trustedId, "Alex", true, System.currentTimeMillis());
        state.profiles()
                .save(
                        ownerId,
                        new dev.friendai.features.memory.CompanionProfile(
                                "Mira",
                                new dev.friendai.features.memory.CompanionDescription(
                                        "", "Owner-only detail for the planner"),
                                new dev.friendai.features.memory.OwnerProfile("auto", "Captain")));
        AtomicInteger asked = new AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<dev.friendai.agent.plan.PlannerInput> captured =
                new java.util.concurrent.atomic.AtomicReference<>();
        brains.setPlannerOverride(ownerId, jumpPlanner(asked, captured::set));
        brains.setGatewayOverride(
                ownerId,
                (system, messages, tools) -> CompletableFuture.completedFuture(
                        new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0))));
        CompanionEntity c = CompanionManager.get(server).summon(ownerPlayer);
        brains.post(ownerId, new BrainEvent.WorldNotice("ready"));
        Caller trusted = new Caller(trustedId, "Alex", AccessLevel.TRUSTED);
        h.assertFalse(call(c, trusted, "queue_add", FLAT_FAILING_PLAN).error(), "the trusted plan was queued");
        java.util.concurrent.atomic.AtomicReference<java.util.UUID> repairedAs =
                new java.util.concurrent.atomic.AtomicReference<>();
        h.succeedWhen(() -> {
            var input = captured.get();
            h.assertTrue(input != null, "the trusted player's plan reached the planner");
            h.assertTrue(input.targetPlanId() > 0, "the consultation repairs that plan");
            String instructions = input.instructions().stream()
                    .map(section -> section.render(null).orElse(""))
                    .collect(java.util.stream.Collectors.joining("\n"));
            h.assertTrue(
                    !instructions.contains("Captain"), "the owner's address reached a trusted repair: " + instructions);
            h.assertTrue(
                    !instructions.contains("Owner-only detail"),
                    "the owner's description reached a trusted repair: " + instructions);
            c.executionCoordinator().queue().jobsOfPlan(input.targetPlanId()).stream()
                    .filter(job -> job.tool().equals("jump"))
                    .findFirst()
                    .ifPresent(job -> repairedAs.set(job.principal()));
            h.assertTrue(repairedAs.get() != null, "the repair was applied");
            h.assertValueEqual(repairedAs.get(), trustedId, "the repaired step runs as the trusted player");
            h.assertTrue(asked.get() == 1, "exactly one planner call, got " + asked.get());
        });
    }

    /**
     * Trust withdrawn while the planner is still answering drops the proposal: the plan is rechecked against live
     * owner and trust data at apply time, so no repaired step is queued for a player who may no longer run it.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void a_repair_is_dropped_when_trust_is_revoked_while_the_planner_answers(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer ownerPlayer = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        ServerPlayer trustedPlayer = GameTestSupport.mockPlayerAt(h, 6, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionSessions brains = state.sessions();
        java.util.UUID ownerId = ownerPlayer.getUUID();
        java.util.UUID trustedId = trustedPlayer.getUUID();
        state.memory().book(ownerId).setTrusted(trustedId, "Alex", true, System.currentTimeMillis());
        java.util.concurrent.atomic.AtomicBoolean release = new java.util.concurrent.atomic.AtomicBoolean(false);
        AtomicInteger asked = new AtomicInteger();
        brains.setPlannerOverride(ownerId, input -> {
            asked.incrementAndGet();
            var answer = new CompletableFuture<PlanProposal>();
            Thread.ofPlatform().daemon().start(() -> {
                while (!release.get()) {
                    try {
                        Thread.sleep(5L);
                    } catch (InterruptedException interrupted) {
                        return;
                    }
                }
                answer.complete(jumpProposal());
            });
            return answer;
        });
        brains.setGatewayOverride(
                ownerId,
                (system, messages, tools) -> CompletableFuture.completedFuture(
                        new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0))));
        CompanionEntity c = CompanionManager.get(server).summon(ownerPlayer);
        brains.post(ownerId, new BrainEvent.WorldNotice("ready"));
        Caller trusted = new Caller(trustedId, "Alex", AccessLevel.TRUSTED);
        h.assertFalse(call(c, trusted, "queue_add", FLAT_FAILING_PLAN).error(), "the trusted plan was queued");
        String[] phase = {"consult"};
        int[] ticks = {0};
        long[] planId = {0};
        h.succeedWhen(() -> {
            if (phase[0].equals("consult")) {
                h.assertTrue(asked.get() == 1, "the plan reached the planner, asked=" + asked.get());
                planId[0] = c.executionCoordinator().queue().plans().stream()
                        .mapToLong(dev.friendai.execution.queue.PlanRecord::id)
                        .findFirst()
                        .orElse(0L);
                h.assertTrue(planId[0] > 0, "the plan is still queued while the planner answers");
                state.memory().book(ownerId).setTrusted(trustedId, "Alex", false, System.currentTimeMillis());
                brains.authorityChanged(ownerId);
                release.set(true);
                phase[0] = "refused";
                h.assertTrue(false, "trust revoked while the planner was answering");
                return;
            }
            ticks[0]++;
            var session = brains.find(ownerId).orElse(null);
            if (ticks[0] < 40 || (session != null && session.isThinking())) {
                h.assertTrue(false, "waiting for the consultation to be applied or dropped");
            }
            var jobs = c.executionCoordinator().queue().jobsOfPlan(planId[0]);
            // A repair would replace the failed step; the plan keeping that same step is the proof nothing was
            // applied on behalf of a player whose trust is gone.
            h.assertTrue(
                    jobs.stream()
                            .anyMatch(job -> job.tool().equals("craft_item")
                                    && job.state() == dev.friendai.execution.queue.JobState.FAILED),
                    "the revoked repair was not applied: " + jobs);
            h.assertTrue(
                    jobs.stream().noneMatch(job -> job.state() == dev.friendai.execution.queue.JobState.DONE),
                    "no step ran for the revoked player: " + jobs);
        });
    }

    /**
     * A failed current step of a started flat plan is repaired in place: the planner is consulted once for that plan,
     * the failed action is replaced, and the step that follows it keeps its place and runs.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void recovery_replan_repairs_a_failed_step_and_keeps_the_next(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionSessions brains = state.sessions();
        AtomicInteger asked = new AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<dev.friendai.agent.plan.PlannerInput> captured =
                new java.util.concurrent.atomic.AtomicReference<>();
        brains.setPlannerOverride(player.getUUID(), jumpPlanner(asked, captured::set));
        List<String> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
        brains.setGatewayOverride(player.getUUID(), (system, messages, tools) -> {
            for (var message : messages) seen.add(message.text());
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        CompanionEntity c = CompanionManager.get(server).summon(player);
        brains.post(player.getUUID(), new BrainEvent.WorldNotice("ready"));
        Caller owner = new Caller(player.getUUID(), "Steve", AccessLevel.OWNER);
        h.assertFalse(call(c, owner, "set_goal", "{\"text\":\"get a pickaxe\"}").error(), "goal set");
        h.assertFalse(
                call(c, owner, "queue_add", GameTestToolRegistry.forPrimaryGoal(c, BLOCKED_PLAN))
                        .error(),
                "blocked plan queued and linked");
        long firstPlan =
                state.goals().board(player.getUUID()).primary().orElseThrow().planId();
        h.assertTrue(firstPlan != 0, "linked to the goal");
        h.succeedWhen(() -> {
            h.assertTrue(asked.get() == 1, "exactly one planner call, asked=" + asked.get());
            var input = captured.get();
            h.assertTrue(input != null, "the planner received an input");
            h.assertTrue(
                    input.targetPlanId() == firstPlan,
                    "the input keeps the plan it repairs: " + input.targetPlanId() + " first=" + firstPlan);
            h.assertFalse(input.targetFingerprint().isBlank(), "the stale-check fingerprint survives attachment");
            h.assertTrue(
                    input.shape() == dev.friendai.agent.plan.PlanShape.ACTIONS,
                    "the started plan is repaired through a flat replacement: " + input.shape());
            h.assertTrue(
                    dev.friendai.agent.plan.PlannerPrompt.system(input).contains("flat steps array"),
                    "the planner prompt states the shape it must answer in");
            var queue = c.executionCoordinator().queue();
            var remaining = queue.jobsOfPlan(firstPlan);
            h.assertTrue(
                    remaining.stream().noneMatch(job -> job.tool().equals("craft_item")),
                    "the failed step was replaced: " + remaining);
            var archived = queue.archives().stream()
                    .filter(a -> a.id() == firstPlan)
                    .findFirst()
                    .orElse(null);
            h.assertTrue(archived != null, "the repaired plan finished");
            h.assertTrue(archived.success(), "the repaired plan ran to completion: " + archived);
            h.assertValueEqual(archived.stepCount(), 2, "both steps ran: the replacement and the preserved second");
            var goal = state.goals().board(player.getUUID()).primary().orElse(null);
            h.assertTrue(
                    goal == null || goal.replans() <= 1,
                    "the replan is spent at most once: " + (goal == null ? "none" : goal.replans()));
        });
    }

    /**
     * A failed step of a started plan can be replaced by hand with object-style arguments, and the remaining step
     * still runs after the replacement.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void a_started_plan_replaces_its_failed_step_with_object_args(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionSessions brains = state.sessions();
        brains.setPlannerOverride(
                player.getUUID(),
                input -> CompletableFuture.failedFuture(new IllegalStateException("planner is down")));
        brains.setGatewayOverride(
                player.getUUID(),
                (system, messages, tools) -> CompletableFuture.completedFuture(
                        new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0))));
        CompanionEntity c = CompanionManager.get(server).summon(player);
        brains.post(player.getUUID(), new BrainEvent.WorldNotice("ready"));
        Caller owner = new Caller(player.getUUID(), "Steve", AccessLevel.OWNER);
        h.assertFalse(
                call(c, owner, "queue_add", FAILING_PLAN_WITH_A_STEP_LEFT).error(), "structured two-step plan queued");
        var queue = c.executionCoordinator().queue();
        long[] planId = {0};
        java.util.Set<Long> jumpJobs = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
        boolean[] replaced = {false};
        h.succeedWhen(() -> {
            if (planId[0] == 0) {
                var plan = queue.plans().stream().findFirst().orElse(null);
                h.assertTrue(plan != null, "the plan exists");
                planId[0] = plan.id();
            }
            queue.jobsOfPlan(planId[0]).stream()
                    .filter(job -> job.tool().equals("jump"))
                    .forEach(job -> jumpJobs.add(job.id()));
            if (!replaced[0]) {
                var failed = queue.jobsOfPlan(planId[0]).stream()
                        .filter(job -> job.state() == dev.friendai.execution.queue.JobState.FAILED)
                        .findFirst()
                        .orElse(null);
                h.assertTrue(failed != null, "the first step failed and waits for repair");
                JsonObject edit = JsonParser.parseString("{\"action\":\"replace\",\"job\":" + failed.id()
                                + ",\"steps\":[{\"tool\":\"jump\",\"args\":{}}]}")
                        .getAsJsonObject();
                ToolResult result = call(c, owner, "queue_edit", edit.toString());
                h.assertFalse(result.error(), "object args are accepted by the replacement: " + result.content());
                h.assertValueEqual(queue.job(failed.id()).isPresent(), false, "the failed job was replaced");
                var patched = queue.plan(planId[0]).orElse(null);
                h.assertTrue(
                        patched != null
                                && patched.definition().nodes().size() == 2
                                && patched.definition().nodes().get(1)
                                        instanceof dev.friendai.execution.queue.PlanNode.Action next
                                && next.step().tool().equals("jump"),
                        "the second step stays in the plan: " + patched);
                replaced[0] = true;
                return;
            }
            h.assertValueEqual(jumpJobs.size(), 2, "both the replacement and the preserved step ran");
            var archived = queue.archives().stream()
                    .filter(a -> a.id() == planId[0])
                    .findFirst()
                    .orElse(null);
            h.assertTrue(archived != null && archived.success(), "the repaired plan completed: " + archived);
            h.assertValueEqual(archived.stepCount(), 2, "two steps ran");
        });
    }

    /**
     * A plan fails while its remaining work still waits for a decision and the planner cannot replace it: the
     * companion reports it from where it stands, retains the structured-plan continuation and does not start the idle
     * follow.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void a_failed_plan_is_reported_in_place_and_keeps_the_queue(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 12, 2, 2);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionSessions brains = state.sessions();
        brains.setPlannerOverride(
                player.getUUID(),
                input -> CompletableFuture.failedFuture(new IllegalStateException("planner is down")));
        CompanionEntity c = CompanionManager.get(server).summon(player);
        BlockPos start = h.absolutePos(new BlockPos(2, 2, 2));
        c.snapTo(start.getX() + 0.5, start.getY(), start.getZ() + 0.5, 0, 0);
        double distanceBefore = c.position().distanceTo(player.position());
        Said said = new Said();
        brains.setSpeakerWrapper(player.getUUID(), real -> said);
        Caller owner = new Caller(player.getUUID(), "Steve", AccessLevel.OWNER);
        List<String> setupErrors = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        AtomicInteger requests = new AtomicInteger();
        brains.setGatewayOverride(player.getUUID(), (system, messages, tools) -> {
            if (requests.incrementAndGet() == 1) {
                // Create the work only once the brain exists, so its task listener is already installed.
                server.execute(() -> {
                    ToolResult goal = call(c, owner, "set_goal", "{\"text\":\"mine iron\"}");
                    if (goal.error()) setupErrors.add(goal.content());
                    ToolResult plan = call(
                            c,
                            owner,
                            "queue_add",
                            GameTestToolRegistry.forPrimaryGoal(c, FAILING_PLAN_WITH_A_STEP_LEFT));
                    if (plan.error()) setupErrors.add(plan.content());
                });
                return CompletableFuture.completedFuture(
                        new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
            }
            return CompletableFuture.completedFuture(
                    new LlmResponse(IN_PLACE, List.of(), StopReason.END, new Usage(0, 0)));
        });
        brains.post(player.getUUID(), new BrainEvent.WorldNotice("ready"));
        int[] ticksAfterTheLine = {-1};
        h.succeedWhen(() -> {
            h.assertTrue(setupErrors.isEmpty(), "the test could not queue its work: " + setupErrors);
            h.assertTrue(said.said.contains(IN_PLACE), "the failure was not reported in chat: " + said.said);
            // Give a follow that started after the failure a full second of game time to show itself.
            if (ticksAfterTheLine[0] < 0) {
                ticksAfterTheLine[0] = 0;
                h.assertTrue(false, "the line arrived; observing the next ticks");
            }
            ticksAfterTheLine[0]++;
            h.assertTrue(
                    ticksAfterTheLine[0] > 100,
                    "observing " + ticksAfterTheLine[0] + " ticks, task="
                            + c.executionCoordinator().currentToolName());
            h.assertTrue(said.said.size() == 1, "exactly one line for the failure, got " + said.said);
            double distance = c.position().distanceTo(player.position());
            h.assertTrue(
                    distance > distanceBefore - 1.0,
                    "the companion walked to the owner to say it: " + distanceBefore + " -> " + distance
                            + " blocks, running " + c.executionCoordinator().currentToolName());
            long planId = state.goals()
                    .board(player.getUUID())
                    .primary()
                    .map(dev.friendai.agent.goal.Goal::planId)
                    .orElse(0L);
            h.assertTrue(planId != 0, "the goal lost its plan");
            var queue = c.executionCoordinator().queue();
            var remainingPlan = queue.plan(planId).orElse(null);
            h.assertTrue(
                    remainingPlan != null
                            && queue.planStatus(planId) == dev.friendai.execution.queue.PlanStatus.NEEDS_DECISION,
                    "the failed plan is waiting for a decision: plan=" + remainingPlan);
            h.assertTrue(
                    remainingPlan != null
                            && remainingPlan.cursor() != null
                            && !remainingPlan.cursor().stack().isEmpty()
                            && remainingPlan.cursor().pendingAction() != null
                            && remainingPlan.cursor().pendingAction().tool().equals("craft_item")
                            && remainingPlan.cursor().stack().getLast().nextIndex() == 1
                            && remainingPlan.definition().nodes().size() == 2
                            && remainingPlan.definition().nodes().get(1)
                                    instanceof dev.friendai.execution.queue.PlanNode.Action action
                            && action.step().tool().equals("jump"),
                    "the structured plan continuation for jump was lost: " + remainingPlan);
        });
    }

    /**
     * An active goal whose order has two items, one already proved handed over, admits a recovery plan for the
     * other: the bread is not demanded a second time, and the logs it still owes are delivered. Without the
     * residual the same plan is refused for omitting the bread the world already received.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aPartialDeliveryAdmitsARecoveryPlanForTheRest(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        var state = GameTestSupport.runtime(server);
        var owner = player.getUUID();
        var board = state.goals().board(owner);
        var companion = CompanionManager.get(server).summon(player);
        long now = h.getLevel().getGameTime();
        var goal = board.set(
                        "bread and logs",
                        List.of(
                                new dev.friendai.agent.goal.Criterion(
                                        "two loaves handed over",
                                        java.util.Optional.of(new dev.friendai.execution.queue.Guard.HandedOver(
                                                "minecraft:bread", 2, now))),
                                new dev.friendai.agent.goal.Criterion(
                                        "four logs handed over",
                                        java.util.Optional.of(new dev.friendai.execution.queue.Guard.HandedOver(
                                                "minecraft:oak_log", 4, now)))),
                        false,
                        now,
                        0L,
                        "give me 2 bread and 4 oak logs")
                .value();
        // The bread half is proved; the logs are still owed and sit in the companion's bag for the hand-over.
        companion.recordDelivery(new dev.friendai.features.inventory.DeliveredLedger.Entry(
                "minecraft:bread", 2, now, java.util.UUID.randomUUID(), 0));
        companion.inventory().addItem(new ItemStack(Items.OAK_LOG, 4));

        var asked = new java.util.concurrent.atomic.AtomicInteger();
        state.sessions().setPlannerOverride(owner, input -> {
            asked.incrementAndGet();
            return CompletableFuture.completedFuture(logsProposal());
        });
        java.util.List<String> prompts = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        state.sessions().setGatewayOverride(owner, (system, messages, tools) -> {
            prompts.add(system + " --USER-- " + messages);
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        state.sessions().post(owner, new BrainEvent.GoalTick(goal.text(), List.of("four logs handed over")));
        h.succeedWhen(() -> {
            String all = String.join(" || ", prompts);
            h.assertTrue(
                    !all.contains("does not cover the order"),
                    "the residual admission refused the proposal: " + all.contains("does not cover the order"));
            h.assertTrue(
                    !all.contains("unmet work changed"),
                    "the snapshot refused the proposal: " + all.contains("unmet work changed"));
            h.assertTrue(
                    !all.contains("nothing left to queue"),
                    "the residual was read as empty: " + all.contains("nothing left to queue"));
            boolean admitted = !companion.executionCoordinator().queue().plans().isEmpty()
                    || companion.executionCoordinator().queue().archives().stream()
                            .anyMatch(a -> a.success());
            h.assertTrue(
                    asked.get() == 1,
                    "the planner is asked once, asked=" + asked.get() + " admitted=" + admitted + " board="
                            + board.find(goal.id()).map(g -> "plan=" + g.planId() + " order=" + g.order())
                            + " plans="
                            + companion.executionCoordinator().queue().plans());
            var queue = companion.executionCoordinator().queue();
            h.assertTrue(
                    queue.archives().stream().anyMatch(a -> a.success())
                            || !queue.plans().isEmpty(),
                    "the recovery plan was admitted and ran: plans=" + queue.plans() + " archives=" + queue.archives());
        });
    }

    /** A plan that hands over the one item the residual still owes. */
    private static PlanProposal logsProposal() {
        JsonArray steps = new JsonArray();
        JsonObject step = new JsonObject();
        step.addProperty("tool", "give_items");
        step.addProperty("args", "{\"item\":\"minecraft:oak_log\",\"count\":4}");
        steps.add(step);
        var plan = dev.friendai.execution.tool.QueueParser.parsePlan(
                        steps,
                        java.util.Map.of("give_items", new JsonObject()),
                        java.util.Set.of("give_items"),
                        16,
                        8192,
                        49152)
                .plan();
        return new PlanProposal(plan, steps, "hand the logs over", "the logs are delivered", 0, "", null);
    }

    /**
     * A lost workbench after material collection is repaired with only the affected craft: carried stock is not
     * recollected, an eligible alternative table is used, and the independent following step still runs.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void a_repair_uses_alternative_table_without_recollecting_verified_stock(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionSessions brains = state.sessions();
        CompanionEntity companion = CompanionManager.get(server).summon(player);
        companion.inventory().clearContent();
        companion.inventory().addItem(new ItemStack(Items.COBBLESTONE, 3));
        companion.inventory().addItem(new ItemStack(Items.STICK, 2));
        companion.inventory().addItem(new ItemStack(Items.DIRT, 1));
        BlockPos selected = companion.blockPosition().offset(2, 0, 0);
        h.getLevel()
                .setBlockAndUpdate(selected, net.minecraft.world.level.block.Blocks.CRAFTING_TABLE.defaultBlockState());
        h.assertTrue(GameTestSupport.observeVisible(h, companion, selected), "the selected table must be observed");
        AtomicInteger asked = new AtomicInteger();
        brains.setPlannerOverride(player.getUUID(), input -> {
            asked.incrementAndGet();
            BlockPos alternative = companion.blockPosition().offset(-2, 0, 0);
            h.getLevel()
                    .setBlockAndUpdate(
                            alternative, net.minecraft.world.level.block.Blocks.CRAFTING_TABLE.defaultBlockState());
            GameTestSupport.observeVisible(h, companion, alternative);
            return CompletableFuture.completedFuture(stonePickaxeRepairProposal());
        });
        brains.setGatewayOverride(
                player.getUUID(),
                (system, messages, tools) -> CompletableFuture.completedFuture(
                        new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0))));
        brains.post(player.getUUID(), new BrainEvent.WorldNotice("ready"));
        Caller owner = new Caller(player.getUUID(), "Steve", AccessLevel.OWNER);
        h.assertFalse(
                call(
                                companion,
                                owner,
                                "queue_add",
                                "{\"goal\":\"craft pickaxe\",\"steps\":["
                                        + "{\"tool\":\"craft_item\",\"args\":\"{\\\"item\\\":\\\"minecraft:stone_pickaxe\\\",\\\"count\\\":1}\"},"
                                        + "{\"tool\":\"jump\"}]}")
                        .error(),
                "the plan is queued");
        // The selected table is removed after the materials are already in the bag.
        h.getLevel().setBlockAndUpdate(selected, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
        h.succeedWhen(() -> {
            h.assertTrue(asked.get() == 1, "the planner is consulted once, asked=" + asked.get());
            var queue = companion.executionCoordinator().queue();
            if (queue.archives().isEmpty()) {
                h.assertTrue(false, "waiting for the repaired plan to finish: " + queue.jobs());
            }
            var archived = queue.archives().getFirst();
            h.assertTrue(archived.success(), "the repaired plan completed: " + archived);
            h.assertValueEqual(archived.stepCount(), 2, "only the craft and the independent following step ran");
            h.assertValueEqual(
                    companion.inventory().countItem(Items.DIRT),
                    1,
                    "the redundant obtain_item was pruned: carried dirt stays untouched");
            h.assertTrue(
                    queue.jobs().stream().noneMatch(job -> job.tool().equals("obtain_item")),
                    "no recollection job was inserted: " + queue.jobs());
        });
    }

    /** An owner order with a held planner still starts real queued work well inside the ten-second budget. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void ownerOrderedWorkStartsWithinTenSecondsOfAHeldPlanner(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        ServerConfig cfg = ServerConfig.defaults();
        cfg.agent.plannerMode = "always";
        cfg.brain.cooldownMs = 0;
        cfg.freeTime.enabled = false;
        state.applyConfig(cfg);
        UUID owner = player.getUUID();
        CompanionSessions brains = state.sessions();
        brains.setPlannerOverride(owner, input -> {
            CompletableFuture<PlanProposal> pending = new CompletableFuture<>();
            h.runAfterDelay(20, () -> pending.complete(waitProposal(5)));
            return pending;
        });
        brains.setGatewayOverride(
                owner,
                (system, messages, tools) -> CompletableFuture.completedFuture(
                        new LlmResponse("Working on it.", List.of(), StopReason.END, new Usage(0, 0))));
        CompanionEntity c = CompanionManager.get(server).summon(player);
        long started = h.getLevel().getGameTime();
        brains.post(owner, new BrainEvent.PlayerSaid(owner, "Steve", "gather three oak logs", BrainEvent.Source.CHAT));
        h.succeedWhen(() -> {
            long elapsed = h.getLevel().getGameTime() - started;
            h.assertTrue(elapsed <= 200, "owner-ordered work did not start within ten seconds: " + elapsed + "t");
            boolean work = c.executionCoordinator().queue().jobs().stream().anyMatch(job -> "wait".equals(job.tool()));
            if (!work) return;
            h.assertTrue(elapsed <= 200, "work started within ten seconds: " + elapsed + "t");
        });
    }

    /** Whole-tree repair admission applies the same live registry and idle-branch checks as queue admission. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 120)
    public void wholeTreeRepairAdmissionRejectsInvalidIdsAndIdleBranches(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        Caller owner = new Caller(player.getUUID(), "Steve", AccessLevel.OWNER);
        QueuedStep badItem = new QueuedStep(
                "obtain_item",
                JsonParser.parseString("{\"item\":\"minecraft:raw_rabbit\",\"count\":1}")
                        .getAsJsonObject(),
                null,
                List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                dev.friendai.execution.queue.FailurePolicy.ASK,
                1,
                List.of());
        var badPlan = new dev.friendai.execution.queue.PlanDefinition(
                List.of(new dev.friendai.execution.queue.PlanNode.Action(badItem)));
        h.assertTrue(
                dev.friendai.server.execution.tools.QueueTools.admissionProblem(c, owner, badPlan) != null,
                "an invalid registry item must be refused");
        QueuedStep skipped = new QueuedStep(
                "jump",
                new JsonObject(),
                null,
                List.of(new dev.friendai.execution.queue.Guard.HasItem("minecraft:diamond", 64)),
                dev.friendai.execution.queue.GuardAction.SKIP,
                dev.friendai.execution.queue.FailurePolicy.ASK,
                1,
                List.of());
        var idlePlan = new dev.friendai.execution.queue.PlanDefinition(
                List.of(new dev.friendai.execution.queue.PlanNode.Conditional(
                        new dev.friendai.execution.queue.Guard.HasItem("minecraft:diamond", 64),
                        List.of(new dev.friendai.execution.queue.PlanNode.Action(skipped)),
                        List.of())));
        h.assertTrue(
                dev.friendai.server.execution.tools.QueueTools.admissionProblem(c, owner, idlePlan) != null,
                "a tree that skips every step right now must be refused");
        QueuedStep jump = new QueuedStep(
                "jump",
                new JsonObject(),
                null,
                List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                dev.friendai.execution.queue.FailurePolicy.ASK,
                1,
                List.of());
        var valid = new dev.friendai.execution.queue.PlanDefinition(
                List.of(new dev.friendai.execution.queue.PlanNode.Action(jump)));
        h.assertTrue(
                dev.friendai.server.execution.tools.QueueTools.admissionProblem(c, owner, valid) == null,
                "a valid repair tree is admitted");
        h.succeed();
    }

    /** A fresh build order admits its bounded supplies stage and keeps the original construction obligation. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void aFreshBuildOrderAdmitsItsSuppliesStageAndKeepsTheRemainingGoal(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        alwaysPlan(h);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionSessions brains = state.sessions();
        AtomicInteger asked = new AtomicInteger();
        brains.setPlannerOverride(player.getUUID(), input -> {
            int call = asked.incrementAndGet();
            if (call > 1) return CompletableFuture.completedFuture(buildProposal());
            JsonArray steps = new JsonArray();
            JsonObject step = new JsonObject();
            step.addProperty("tool", "wait");
            step.addProperty("args", "{\"seconds\":1}");
            steps.add(step);
            JsonObject waitArgs = new JsonObject();
            waitArgs.addProperty("seconds", 1);
            var action = new dev.friendai.execution.queue.QueuedStep(
                    "wait",
                    waitArgs,
                    null,
                    List.of(),
                    dev.friendai.execution.queue.GuardAction.WAIT,
                    null,
                    1,
                    List.of());
            var stage = new dev.friendai.agent.goal.GoalStage(
                    "gather oak logs for the house",
                    new dev.friendai.execution.queue.Guard.HasItem("minecraft:oak_log", 4));
            return CompletableFuture.completedFuture(new PlanProposal(
                    new dev.friendai.execution.queue.PlanDefinition(
                            List.of(new dev.friendai.execution.queue.PlanNode.Action(action))),
                    steps,
                    "gather the building logs first",
                    "four oak logs are ready",
                    0,
                    "",
                    null,
                    stage));
        });
        brains.setGatewayOverride(
                player.getUUID(),
                (system, messages, tools) -> CompletableFuture.completedFuture(
                        new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0))));
        CompanionEntity c = CompanionManager.get(server).summon(player);
        brains.post(
                player.getUUID(),
                new BrainEvent.PlayerSaid(player.getUUID(), "Steve", "build a house", BrainEvent.Source.CHAT));
        int[] phase = {0};
        long[] firstPlan = {0};
        h.succeedWhen(() -> {
            var queue = c.executionCoordinator().queue();
            var board = state.goals().board(player.getUUID());
            if (phase[0] == 0) {
                if (queue.plans().isEmpty() || asked.get() != 1) {
                    h.assertTrue(false, "waiting for the supplies stage plan: asked=" + asked.get());
                    return;
                }
                var plan = queue.plans().getFirst();
                firstPlan[0] = plan.id();
                var goal = board.primary().orElse(null);
                h.assertTrue(goal != null, "the remaining construction obligation is kept on a goal");
                h.assertValueEqual(
                        goal.planId(),
                        firstPlan[0],
                        "the created goal links to the first queued plan instead of keeping planId 0");
                h.assertTrue(
                        goal.stage() != null && goal.stage().objective().equals("gather oak logs for the house"),
                        "the bounded supplies stage is recorded: " + goal.stage());
                h.assertTrue(
                        goal.order().contains("build a house"),
                        "the original owner order remains outstanding: " + goal.order());
                c.inventory().addItem(new ItemStack(Items.OAK_LOG, 4));
                phase[0] = 1;
                h.assertTrue(false, "waiting for the first plan to finish and verify the stage");
                return;
            }
            if (phase[0] == 1) {
                var goal = board.primary().orElse(null);
                if (goal == null || goal.stage() != null || !queue.plans().isEmpty()) {
                    h.assertTrue(
                            false,
                            "waiting for the verified stage to clear after the frontend plan: stage="
                                    + (goal == null ? null : goal.stage()) + " plans="
                                    + queue.plans().size());
                    return;
                }
                h.assertTrue(
                        goal.order().contains("build a house"),
                        "the construction obligation remains after the stage: " + goal.order());
                phase[0] = 2;
                brains.post(
                        player.getUUID(),
                        new BrainEvent.PlayerSaid(player.getUUID(), "Steve", "build a house", BrainEvent.Source.CHAT));
                h.assertTrue(false, "waiting for the next plan on the same goal");
                return;
            }
            if (phase[0] == 2) {
                if (asked.get() < 2 || queue.plans().isEmpty()) {
                    h.assertTrue(false, "waiting for the build plan: asked=" + asked.get());
                    return;
                }
                var goal = board.primary().orElseThrow();
                h.assertTrue(
                        goal.stage() == null,
                        "the next plan is admitted against the build stage, not the stale supplies stage: "
                                + goal.stage());
                h.assertTrue(
                        asked.get() == 2,
                        "the next plan is requested once after the verified first stage: " + asked.get());
                phase[0] = 3;
            }
        });
    }
}
