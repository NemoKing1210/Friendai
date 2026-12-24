package dev.friendai.test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.PlanOptions;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.protocol.control.ControlRequest;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;

public class GoalTests {
    private static ToolResult call(CompanionEntity c, Caller caller, String name, String json) {
        ToolCall call = new ToolCall("1", name, JsonParser.parseString(json).getAsJsonObject(), json, null);
        return GameTestToolRegistry.create(c, () -> 32).bind(c).execute(call, caller);
    }

    private static ToolCall tool(String name, String json) {
        return new ToolCall("1", name, JsonParser.parseString(json).getAsJsonObject(), json, null);
    }

    private static QueuedStep step(String tool) {
        return new QueuedStep(
                tool, new JsonObject(), null, List.of(), GuardAction.WAIT, FailurePolicy.STOP_PLAN, 1, List.of());
    }

    private static Caller owner(ServerPlayer player) {
        return new Caller(player.getUUID(), "Steve", AccessLevel.OWNER);
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void set_goal_stores_the_goal_in_the_owner_record(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        ToolResult r = call(
                c,
                owner(player),
                "set_goal",
                "{\"text\":\"gather 12 logs\",\"criteria\":[{\"text\":\"12 logs\",\"type\":\"has_item\",\"item\":\"minecraft:oak_log\",\"count\":12},{\"text\":\"tell the owner\"}]}");
        h.assertFalse(r.error(), "error: " + r.content());
        var state = GameTestSupport.runtime(h.getLevel().getServer());
        var board = state.goals().board(player.getUUID());
        h.assertTrue(board.primary().isPresent(), "a primary goal exists");
        h.assertTrue(
                board.primary().get().criteria().get(0).check().isPresent(), "the guard criterion keeps its check");
        h.assertTrue(board.primary().get().criteria().get(1).check().isEmpty(), "the text criterion has no check");
        h.assertTrue(state.goalStore().status(player.getUUID()).currentRevision() > 0, "the goal record is dirty");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void goal_survives_dismiss_and_summon(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity c = manager.summon(player);
        h.assertFalse(
                call(c, owner(player), "set_goal", "{\"text\":\"build a house\"}")
                        .error(),
                "set_goal works");
        manager.dismiss(player);
        manager.summon(player);

        var state = GameTestSupport.runtime(h.getLevel().getServer());
        h.assertTrue(
                state.goals().board(player.getUUID()).primary().isPresent()
                        && state.goals()
                                .board(player.getUUID())
                                .primary()
                                .get()
                                .text()
                                .equals("build a house"),
                "the owner's board survives entity dismissal and summon");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void guest_cannot_set_goals(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        ToolResult r = call(
                c,
                new Caller(java.util.UUID.randomUUID(), "Gus", AccessLevel.GUEST),
                "set_goal",
                "{\"text\":\"take over\"}");
        h.assertTrue(r.error(), "a guest must be refused");
        h.assertTrue(
                GameTestSupport.runtime(h.getLevel().getServer())
                        .goals()
                        .board(player.getUUID())
                        .primary()
                        .isEmpty(),
                "no goal was stored");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void trusted_player_cannot_set_goals_because_goals_run_with_owner_authority(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        ToolResult r = call(
                c,
                new Caller(java.util.UUID.randomUUID(), "Tom", AccessLevel.TRUSTED),
                "set_goal",
                "{\"text\":\"kill the villagers\"}");
        h.assertTrue(r.error(), "a trusted player must be refused");
        h.assertTrue(
                GameTestSupport.runtime(h.getLevel().getServer())
                        .goals()
                        .board(player.getUUID())
                        .primary()
                        .isEmpty(),
                "no goal was stored");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void second_primary_goal_is_an_error_and_finish_frees_the_slot(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        Caller owner = owner(player);
        h.assertFalse(call(c, owner, "set_goal", "{\"text\":\"first\"}").error(), "first goal");
        h.assertTrue(call(c, owner, "set_goal", "{\"text\":\"second\"}").error(), "second primary is refused");
        long id = GameTestSupport.runtime(h.getLevel().getServer())
                .goals()
                .board(player.getUUID())
                .primary()
                .get()
                .id();
        h.assertFalse(
                call(c, owner, "finish_goal", "{\"id\":" + id + ",\"done\":true,\"reason\":\"ok\"}")
                        .error(),
                "finish works");
        h.assertFalse(call(c, owner, "set_goal", "{\"text\":\"second\"}").error(), "the slot is free again");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void abandoning_a_goal_keeps_its_reason_in_memory_and_frees_the_slot(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        Caller owner = owner(player);
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var board = runtime.goals().board(player.getUUID());
        h.assertFalse(
                call(c, owner, "set_goal", "{\"text\":\"Find a village\"}").error(), "sets a goal");
        long id = board.primary().orElseThrow().id();
        ToolResult finished = call(
                c,
                owner,
                "finish_goal",
                "{\"id\":" + id + ",\"done\":false,\"reason\":\"The owner asked to head home\"}");
        h.assertFalse(finished.error(), finished.content());
        var book = runtime.memory().book(player.getUUID());
        h.assertTrue(
                book.allFacts().stream()
                        .anyMatch(fact ->
                                fact.text().contains("abandoned, unverified; reason: The owner asked to head home")),
                "the abandonment reason reaches goal history");
        h.assertFalse(call(c, owner, "set_goal", "{\"text\":\"Go home\"}").error(), "reuses the primary slot");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void a_trusted_players_unrelated_plan_does_not_attach_to_the_owners_goal(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(player);
        h.assertFalse(
                call(companion, owner(player), "set_goal", "{\"text\":\"Build my house\"}")
                        .error(),
                "goal set");
        var trusted = new Caller(java.util.UUID.randomUUID(), "friend", AccessLevel.TRUSTED);
        ToolResult result =
                call(companion, trusted, "queue_add", "{\"goal\":\"Jump\",\"steps\":[{\"tool\":\"jump\"}]}");
        h.assertFalse(result.error(), result.content());
        var board = GameTestSupport.runtime(h.getLevel().getServer()).goals().board(player.getUUID());
        h.assertTrue(board.primary().orElseThrow().planId() == 0, "an unrelated trusted plan must remain unlinked");
        var unrelatedOwner = call(
                companion,
                owner(player),
                "queue_add",
                "{\"goal\":\"Walk somewhere else\",\"steps\":[{\"tool\":\"jump\"}]}");
        h.assertFalse(unrelatedOwner.error(), unrelatedOwner.content());
        long goalId = board.primary().orElseThrow().id();
        var mismatched = call(
                companion,
                owner(player),
                "queue_add",
                "{\"goal\":\"Jump\",\"goal_id\":" + goalId + ",\"steps\":[{\"tool\":\"jump\"}]}");
        h.assertTrue(mismatched.error(), "a mismatched objective is refused even with the goal ID");
        h.assertTrue(board.primary().orElseThrow().planId() == 0, "unrelated owner work leaves the goal alone");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void a_goal_and_plan_created_in_one_owner_turn_are_linked(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var owner = player.getUUID();
        var script = new CompanionControlTests.Script()
                .call("set_goal", "{\"text\":\"Wait here\"}")
                // The step outlives the assertion on purpose: a plan that ends releases its goal, so a plan short
                // enough to finish before this test observes the link would hide the very link it checks.
                .call(
                        "queue_add",
                        "{\"goal\":\"Wait here\",\"steps\":[{\"tool\":\"wait\",\"args\":\"{\\\"seconds\\\":30}\"}]}")
                .text("[silent]");
        runtime.sessions().setGatewayOverride(owner, script);
        CompanionManager.get(h.getLevel().getServer()).summon(player);
        runtime.sessions().post(owner, new BrainEvent.PlayerSaid(owner, "Steve", "Wait here", BrainEvent.Source.CHAT));
        h.succeedWhen(() -> {
            var goal = runtime.goals().board(owner).primary();
            h.assertTrue(goal.isPresent() && goal.orElseThrow().planId() > 0, "same-turn goal and plan must be linked");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void taskHistoryLinksTheAdmittingOwnerRequestNotALaterLine(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        UUID ownerId = owner.getUUID();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var script = new CompanionControlTests.Script()
                .call(
                        "queue_add",
                        "{\"goal\":\"Wait a moment\",\"steps\":[{\"tool\":\"wait\",\"args\":\"{\\\"seconds\\\":1}\"}]}")
                .text("[silent]")
                .text("[silent]");
        runtime.sessions().setGatewayOverride(ownerId, script);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        runtime.sessions()
                .post(ownerId, new BrainEvent.PlayerSaid(ownerId, "Steve", "hold on a second", BrainEvent.Source.CHAT));
        boolean[] staged = {false};
        long[] firstEntry = {0L};
        long[] secondEntry = {0L};
        h.succeedWhen(() -> {
            var queue = companion.executionCoordinator().queue();
            if (!staged[0]) {
                if (queue.planCount() == 0) return;
                firstEntry[0] = latestPlayerEntry(runtime, ownerId);
                h.assertTrue(firstEntry[0] > 0L, "the first request was transcripted");
                runtime.sessions()
                        .post(
                                ownerId,
                                new BrainEvent.PlayerSaid(
                                        ownerId, "Steve", "also unrelated chatter", BrainEvent.Source.CHAT));
                staged[0] = true;
                return;
            }
            secondEntry[0] = latestPlayerEntry(runtime, ownerId);
            if (secondEntry[0] <= firstEntry[0]) return;
            var row = runtime.sessions().debug().historyOf(ownerId).recent().stream()
                    .filter(record -> "wait".equals(record.toolName()))
                    .findFirst()
                    .orElse(null);
            if (row == null) return;
            h.assertValueEqual(firstEntry[0], row.sourceRequestId(), "the row opens the admitting request line");
            h.assertTrue(row.sourceRequestId() != secondEntry[0], "the later unrelated line is not its source");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void anAutonomousPlanCarriesNoUnrelatedOwnerRequest(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        UUID ownerId = owner.getUUID();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        runtime.sessions()
                .setGatewayOverride(
                        ownerId,
                        (system, messages, tools) -> CompletableFuture.completedFuture(
                                new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0))));
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        runtime.sessions()
                .post(
                        ownerId,
                        new BrainEvent.PlayerSaid(
                                ownerId, "Steve", "owner line before autonomous work", BrainEvent.Source.CHAT));
        h.succeedWhen(() -> {
            if (latestPlayerEntry(runtime, ownerId) == 0L) return;
            if (companion.executionCoordinator().queue().planCount() > 0) return;
            companion
                    .executionCoordinator()
                    .queue()
                    .addPlan(
                            "free time: wait",
                            List.of(new dev.friendai.execution.queue.QueuedStep(
                                    "wait",
                                    com.google.gson.JsonParser.parseString("{\"seconds\":1}")
                                            .getAsJsonObject(),
                                    null,
                                    List.of(),
                                    GuardAction.WAIT,
                                    null,
                                    1,
                                    List.of())),
                            PlanOptions.DEFAULT);
            h.runAfterDelay(
                    60,
                    () -> h.succeedWhen(() -> {
                        var row = runtime.sessions().debug().historyOf(ownerId).recent().stream()
                                .filter(record -> "wait".equals(record.toolName()))
                                .findFirst()
                                .orElse(null);
                        if (row == null) return;
                        h.assertValueEqual(0L, row.sourceRequestId(), "autonomous work links no unrelated owner line");
                    }));
        });
    }

    private static long latestPlayerEntry(ServerRuntime runtime, UUID owner) {
        return runtime.transcripts().book(owner).all(64, System.currentTimeMillis()).stream()
                .filter(entry -> entry.speaker() == dev.friendai.features.memory.transcript.Speaker.PLAYER
                        && owner.equals(entry.playerUuid()))
                .mapToLong(entry -> entry.id())
                .max()
                .orElse(0L);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void goalLinkRefusalsNameTheirDistinctCause(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        Caller owner = owner(player);
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var board = runtime.goals().board(player.getUUID());

        ToolResult missing =
                call(c, owner, "queue_add", "{\"goal\":\"Jump\",\"goal_id\":987654,\"steps\":[{\"tool\":\"jump\"}]}");
        h.assertTrue(missing.error(), "an unknown goal id is refused");
        h.assertTrue(
                missing.content().contains("was not found"),
                "the refusal names the missing goal: " + missing.content());
        h.assertTrue(
                missing.content().contains("goal_list"), "the refusal says how to find the id: " + missing.content());

        h.assertFalse(call(c, owner, "set_goal", "{\"text\":\"Bring logs\"}").error(), "goal set");
        long blockedId = board.primary().orElseThrow().id();
        h.assertFalse(
                call(c, owner, "update_goal", "{\"id\":" + blockedId + ",\"status\":\"blocked\"}")
                        .error(),
                "goal blocked");
        ToolResult inactive = call(
                c,
                owner,
                "queue_add",
                "{\"goal\":\"Bring logs\",\"goal_id\":" + blockedId + ",\"steps\":[{\"tool\":\"jump\"}]}");
        h.assertTrue(inactive.error(), "an inactive goal is refused");
        h.assertTrue(
                inactive.content().contains("not active"),
                "the refusal says the goal is not active: " + inactive.content());
        h.assertTrue(
                inactive.content().contains("Bring logs"),
                "the refusal names the stored objective: " + inactive.content());

        h.assertFalse(
                call(c, owner, "update_goal", "{\"id\":" + blockedId + ",\"text\":\"Wait here\",\"status\":\"active\"}")
                        .error(),
                "goal reactivated");
        long liveId = blockedId;
        ToolResult wrongText = call(
                c,
                owner,
                "queue_add",
                "{\"goal\":\"Wait\",\"goal_id\":" + liveId + ",\"steps\":[{\"tool\":\"jump\"}]}");
        h.assertTrue(wrongText.error(), "a paraphrased objective is refused");
        h.assertTrue(
                wrongText.content().contains("Wait here"),
                "the refusal gives the stored objective: " + wrongText.content());
        h.assertTrue(
                wrongText.content().contains("queue_show"),
                "the refusal gives an inspection hint: " + wrongText.content());
        ToolResult linked = call(
                c,
                owner,
                "queue_add",
                "{\"goal\":\"Wait here\",\"goal_id\":" + liveId
                        + ",\"steps\":[{\"tool\":\"wait\",\"args\":\"{\\\"seconds\\\":30}\"}]}");
        h.assertFalse(linked.error(), "the matching goal links its plan: " + linked.content());
        long planId = board.primary().orElseThrow().planId();
        h.assertTrue(planId > 0, "the goal has a live plan");
        ToolResult busy = call(
                c,
                owner,
                "queue_add",
                "{\"goal\":\"Wait here\",\"goal_id\":" + liveId + ",\"steps\":[{\"tool\":\"jump\"}]}");
        h.assertTrue(busy.error(), "a goal with a live plan is refused");
        h.assertTrue(
                busy.content().contains("already has live plan #" + planId),
                "the refusal names the plan: " + busy.content());
        h.assertTrue(busy.content().contains("Wait here"), "the refusal gives the stored objective: " + busy.content());
        h.assertTrue(busy.content().contains("queue_edit"), "the refusal gives a change hint: " + busy.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void queue_add_links_the_plan_to_the_primary_goal(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        Caller owner = owner(player);
        h.assertFalse(call(c, owner, "set_goal", "{\"text\":\"Jump once\"}").error(), "goal set");
        long goalId = GameTestSupport.runtime(h.getLevel().getServer())
                .goals()
                .board(player.getUUID())
                .primary()
                .orElseThrow()
                .id();
        ToolResult r = call(
                c,
                owner,
                "queue_add",
                "{\"goal\":\"Jump once\",\"goal_id\":" + goalId + ",\"steps\":[{\"tool\":\"jump\"}]}");
        h.assertFalse(r.error(), "queue_add error: " + r.content());
        var goal = GameTestSupport.runtime(h.getLevel().getServer())
                .goals()
                .board(player.getUUID())
                .primary()
                .get();
        h.assertTrue(goal.planId() != 0, "the plan is linked to the goal");
        h.succeedWhen(() -> h.assertTrue(
                c.executionCoordinator().queue().archives().stream()
                        .anyMatch(result -> result.id() == goal.planId() && result.success()),
                "the linked jump settles successfully under its own plan"));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void a_plan_that_ends_frees_its_goal_for_the_next_plan(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var owner = player.getUUID();
        // Running the tool through the session creates the brain whose task listener sees the plan's end.
        ToolResult set = runtime.sessions()
                .runTool(
                        owner,
                        tool(
                                "set_goal",
                                "{\"text\":\"Jump twice\",\"criteria\":[{\"text\":\"12 logs\",\"type\":\"has_item\",\"item\":\"minecraft:oak_log\",\"count\":12}]}"),
                        owner(player));
        h.assertFalse(set.error(), "set_goal error: " + set.content());
        var board = runtime.goals().board(owner);
        long goalId = board.primary().orElseThrow().id();
        long doomed = c.executionCoordinator()
                .enqueuePlan(
                        "Jump twice",
                        new PlanDefinition(List.of(new PlanNode.Action(step("missing_tool")))),
                        PlanOptions.DEFAULT,
                        Map.of(),
                        // The link lands before the plan's first step can run, as queue_add's own callback does.
                        planId -> board.linkPlan(goalId, planId));

        h.succeedWhen(() -> {
            h.assertTrue(
                    c.executionCoordinator().queue().archives().stream().anyMatch(result -> result.id() == doomed),
                    "the doomed plan reaches its terminal boundary");
            var goal = board.primary().orElseThrow();
            h.assertValueEqual(0L, goal.planId(), "the ended plan no longer pins the goal");
            h.assertValueEqual(1, goal.replans(), "the failed attempt charged exactly one replan");
            h.assertValueEqual(1, goal.criteria().size(), "the criteria the next plan must meet stay");
            ToolResult queued = runtime.sessions()
                    .runTool(
                            owner,
                            tool(
                                    "queue_add",
                                    "{\"goal\":\"Jump twice\",\"goal_id\":" + goalId
                                            + ",\"steps\":[{\"tool\":\"jump\"}]}"),
                            owner(player));
            h.assertFalse(queued.error(), "the freed goal accepts a new linked plan: " + queued.content());
            long relinked = board.primary().orElseThrow().planId();
            h.assertTrue(relinked > 0 && relinked != doomed, "the goal follows its new plan: " + relinked);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void a_goal_whose_plan_is_no_longer_queued_accepts_the_next_plan(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionManager.get(h.getLevel().getServer()).summon(player);
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var owner = player.getUUID();
        ToolResult set =
                runtime.sessions().runTool(owner, tool("set_goal", "{\"text\":\"Jump twice\"}"), owner(player));
        h.assertFalse(set.error(), "set_goal error: " + set.content());
        var board = runtime.goals().board(owner);
        long goalId = board.primary().orElseThrow().id();
        // A restart archives the plan a goal was following; the stored link outlives the queue row.
        board.linkPlan(goalId, 9999);

        ToolResult queued = runtime.sessions()
                .runTool(
                        owner,
                        tool(
                                "queue_add",
                                "{\"goal\":\"Jump twice\",\"goal_id\":" + goalId + ",\"steps\":[{\"tool\":\"jump\"}]}"),
                        owner(player));

        h.assertFalse(queued.error(), "the goal is free once its plan is gone: " + queued.content());
        long linked = board.primary().orElseThrow().planId();
        h.assertTrue(linked > 0 && linked != 9999, "the new plan replaces the stale link: " + linked);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void a_plan_queued_before_the_goal_links_by_its_id(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        Caller owner = owner(player);
        ToolResult queued = call(c, owner, "queue_add", "{\"goal\":\"Jump once\",\"steps\":[{\"tool\":\"jump\"}]}");
        h.assertFalse(queued.error(), "queue_add error: " + queued.content());
        long planId = planIdIn(queued.content());
        h.assertTrue(planId > 0, "the queue reports the plan id: " + queued.content());
        h.assertFalse(
                call(c, owner, "set_goal", "{\"text\":\"Jump once\",\"plan\":" + planId + "}")
                        .error(),
                "set_goal with the returned id links the queued plan");
        var goal = GameTestSupport.runtime(h.getLevel().getServer())
                .goals()
                .board(player.getUUID())
                .primary()
                .orElseThrow();
        h.assertTrue(planId == goal.planId(), "the goal follows the plan queued before it: goal " + goal.planId());
        h.succeed();
    }

    private static long planIdIn(String content) {
        var match = java.util.regex.Pattern.compile("plan #(\\d{1,9})").matcher(content == null ? "" : content);
        return match.find() ? Long.parseLong(match.group(1)) : 0L;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void finishingWithAnUnmetCriterionIsRefused(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        Caller owner = owner(player);
        h.assertFalse(
                call(
                                c,
                                owner,
                                "set_goal",
                                "{\"text\":\"get a diamond\",\"criteria\":[{\"text\":\"has a diamond\","
                                        + "\"type\":\"has_item\",\"item\":\"minecraft:diamond\",\"count\":1}]}")
                        .error(),
                "goal with a checkable criterion");
        long id = GameTestSupport.runtime(h.getLevel().getServer())
                .goals()
                .board(player.getUUID())
                .primary()
                .orElseThrow()
                .id();

        var refused = call(c, owner, "finish_goal", "{\"id\":" + id + ",\"done\":true,\"reason\":\"done\"}");
        h.assertTrue(refused.error(), "a completion claim the world cannot confirm must be refused");
        h.assertTrue(
                refused.content().contains("has a diamond"),
                "the refusal names the unmet criterion: " + refused.content());
        h.assertTrue(
                GameTestSupport.runtime(h.getLevel().getServer())
                        .goals()
                        .board(player.getUUID())
                        .primary()
                        .isPresent(),
                "the goal stays active after the refusal");

        c.inventory().addItem(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 1));
        h.assertFalse(
                call(c, owner, "finish_goal", "{\"id\":" + id + ",\"done\":true,\"reason\":\"done\"}")
                        .error(),
                "with the item in hand the claim holds");
        h.succeed();
    }

    /** A build is proved at the place its plan builds, not at a block that stood there before the goal. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aBuildCriterionMustCheckThePlansOwnSite(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        Caller owner = owner(player);
        // An old wall the goal's criterion is going to check, and a build the plan places somewhere else.
        var oldWall = h.absolutePos(new net.minecraft.core.BlockPos(6, 2, 6));
        var site = h.absolutePos(new net.minecraft.core.BlockPos(10, 2, 10));
        h.getLevel().setBlock(oldWall, net.minecraft.world.level.block.Blocks.OAK_PLANKS.defaultBlockState(), 3);
        String build = "{\"goal\":\"build a house\",\"steps\":[{\"tool\":\"build_structure\",\"args\":\""
                + "{\\\"generator\\\":\\\"{\\\\\\\"type\\\\\\\":\\\\\\\"house\\\\\\\"}\\\",\\\"x\\\":" + site.getX()
                + ",\\\"y\\\":" + site.getY() + ",\\\"z\\\":" + site.getZ() + "}\"}]}";
        ToolResult queued = call(c, owner, "queue_add", build);
        h.assertFalse(queued.error(), "the build plan is admitted: " + queued.content());
        long plan = planIdIn(queued.content());
        h.assertTrue(plan > 0, "the plan is queued: " + queued.content());
        h.assertFalse(
                call(
                                c,
                                owner,
                                "set_goal",
                                "{\"text\":\"build a house\",\"order\":\"build a house\",\"plan\":" + plan
                                        + ",\"criteria\":[{\"text\":\"a plank at the old wall\",\"type\":\"block_at\","
                                        + "\"block\":\"minecraft:oak_planks\",\"x\":" + oldWall.getX() + ",\"y\":"
                                        + oldWall.getY() + ",\"z\":" + oldWall.getZ() + "}]}")
                        .error(),
                "the goal is set");
        var goal = GameTestSupport.runtime(h.getLevel().getServer())
                .goals()
                .board(player.getUUID())
                .primary()
                .orElseThrow();
        h.assertValueEqual(goal.planId(), plan, "the goal follows the build plan");
        long id = goal.id();

        var refused = call(c, owner, "finish_goal", "{\"id\":" + id + ",\"done\":true,\"reason\":\"built\"}");
        h.assertTrue(
                refused.error()
                        && (refused.content().contains("build site")
                                || refused.content().contains("the world does not confirm")),
                "a block at another place cannot close this build: " + refused.content());
        h.assertTrue(
                GameTestSupport.runtime(h.getLevel().getServer())
                        .goals()
                        .board(player.getUUID())
                        .primary()
                        .isPresent(),
                "the goal stays active");
        h.succeed();
    }

    /**
     * The place a build was meant to stand stays with the goal after its plan ends: releasing the link must not turn a
     * criterion that checks some other block into proof of this build.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aBuildSiteSurvivesTheEndOfItsPlan(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        Caller owner = owner(player);
        var oldWall = h.absolutePos(new net.minecraft.core.BlockPos(6, 2, 6));
        var site = h.absolutePos(new net.minecraft.core.BlockPos(10, 2, 10));
        h.getLevel().setBlock(oldWall, net.minecraft.world.level.block.Blocks.OAK_PLANKS.defaultBlockState(), 3);
        String build = "{\"goal\":\"build a house\",\"steps\":[{\"tool\":\"build_structure\",\"args\":\""
                + "{\\\"generator\\\":\\\"{\\\\\\\"type\\\\\\\":\\\\\\\"house\\\\\\\"}\\\","
                + "\\\"x\\\":" + site.getX() + ",\\\"y\\\":" + site.getY() + ",\\\"z\\\":" + site.getZ()
                + "}\"}]}";
        ToolResult queued = call(c, owner, "queue_add", build);
        h.assertFalse(queued.error(), "the build plan is admitted: " + queued.content());
        long plan = planIdIn(queued.content());
        h.assertFalse(
                call(
                                c,
                                owner,
                                "set_goal",
                                "{\"text\":\"build a house\",\"order\":\"build a house\",\"plan\":" + plan
                                        + ",\"criteria\":[{\"text\":\"a plank at the old wall\","
                                        + "\"type\":\"block_at\",\"block\":\"minecraft:oak_planks\",\"x\":"
                                        + oldWall.getX() + ",\"y\":" + oldWall.getY() + ",\"z\":" + oldWall.getZ()
                                        + "}]}")
                        .error(),
                "the goal is set");
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var board = runtime.goals().board(player.getUUID());
        long id = board.primary().orElseThrow().id();

        // The plan ends without building: the queue archives it and the goal's link is released, exactly as
        // CompanionSessions does at settlement, and the recorded site must remain.
        c.executionCoordinator().queue().archivePlan(plan, false, "ended without building");
        board.releasePlan(plan);
        h.assertTrue(
                board.find(id).orElseThrow().planId() == 0,
                "the ended plan no longer pins the goal: " + board.find(id).orElseThrow());
        h.assertFalse(
                board.find(id).orElseThrow().sites().isEmpty(),
                "the goal keeps the place its build was meant to stand");

        var refused = call(c, owner, "finish_goal", "{\"id\":" + id + ",\"done\":true,\"reason\":\"built\"}");
        h.assertTrue(
                refused.error()
                        && (refused.content().contains("build site")
                                || refused.content().contains("the world does not confirm")),
                "a block elsewhere cannot close a released build: " + refused.content());

        // The real place still proves it once the goal checks it: a criterion at the recorded site, and the block
        // actually placed there, finish the build after the plan ended.
        h.assertFalse(
                call(
                                c,
                                owner,
                                "update_goal",
                                "{\"id\":" + id + ",\"criteria\":[{\"text\":\"a plank at the build site\","
                                        + "\"type\":\"block_at\",\"block\":\"minecraft:oak_planks\",\"x\":"
                                        + site.getX() + ",\"y\":" + site.getY() + ",\"z\":" + site.getZ()
                                        + "}]}")
                        .error(),
                "the goal is edited to check the real place");
        h.getLevel().setBlock(site, net.minecraft.world.level.block.Blocks.OAK_PLANKS.defaultBlockState(), 3);
        ToolResult finished = call(c, owner, "finish_goal", "{\"id\":" + id + ",\"done\":true,\"reason\":\"built\"}");
        h.assertFalse(
                finished.error(), "the recorded site proves the build after the plan ended: " + finished.content());
        h.succeed();
    }

    /**
     * A block criterion proves only the world it names: the same XYZ in the overhead of another dimension is a
     * different place, so the goal stays open until its own world really holds the block.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void a_block_criterion_only_proves_its_own_dimension(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        Caller owner = owner(player);
        String world = c.level().dimension().identifier().toString();
        var here = h.absolutePos(new net.minecraft.core.BlockPos(8, 2, 8));
        var elsewhere = h.absolutePos(new net.minecraft.core.BlockPos(9, 2, 9));
        h.getLevel().setBlock(here, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), 3);

        // The model may not point a criterion at a place it cannot inspect.
        ToolResult refused = call(
                c,
                owner,
                "set_goal",
                "{\"text\":\"check the nether\",\"criteria\":[{\"text\":\"stone there\",\"type\":\"block_at\","
                        + "\"block\":\"minecraft:stone\",\"x\":" + here.getX() + ",\"y\":" + here.getY() + ",\"z\":"
                        + here.getZ() + ",\"dimension\":\"minecraft:the_nether\"}]}");
        h.assertTrue(refused.error(), "a criterion in another dimension is refused: " + refused.content());
        h.assertTrue(
                refused.content().contains(world),
                "the refusal names the world the companion is in: " + refused.content());

        // A criterion set here is bound to this world, and the block here proves it.
        h.assertFalse(
                call(
                                c,
                                owner,
                                "set_goal",
                                "{\"text\":\"check the stone\",\"criteria\":[{\"text\":\"stone here\","
                                        + "\"type\":\"block_at\",\"block\":\"minecraft:stone\",\"x\":" + here.getX()
                                        + ",\"y\":" + here.getY() + ",\"z\":" + here.getZ() + "}]}")
                        .error(),
                "a criterion set in the companion's world is admitted");
        var board = GameTestSupport.runtime(h.getLevel().getServer()).goals().board(player.getUUID());
        var goal = board.primary().orElseThrow();
        var bound = (dev.friendai.execution.queue.Guard.BlockAt)
                goal.criteria().getFirst().check().orElseThrow();
        h.assertValueEqual(bound.dimension(), world, "the criterion took the companion's world");
        var facts = new dev.friendai.task.queue.CompanionGuardFacts(c);
        facts.refresh();
        h.assertTrue(board.unmet(goal.id(), facts).isEmpty(), "the block here proves the criterion here");

        // The same XYZ is not a place in another world: the bound guard is unknown from there, never satisfied.
        h.assertValueEqual(
                new dev.friendai.execution.queue.Guard.BlockAt(
                                "minecraft:stone", here.getX(), here.getY(), here.getZ(), "minecraft:the_nether")
                        .evaluate(facts),
                dev.friendai.execution.queue.Guard.Truth.UNKNOWN,
                "a position in another world cannot be inspected from here");
        h.assertFalse(
                new dev.friendai.execution.queue.Guard.BlockAt(
                                "minecraft:stone", here.getX(), here.getY(), here.getZ(), "minecraft:the_nether")
                        .holds(facts),
                "an unreadable position never proves the goal");

        // A build goal records its site in the companion's world, and a criterion at the same coordinates bound to
        // another world cannot close it.
        String build = "{\"goal\":\"build a house\",\"steps\":[{\"tool\":\"build_structure\",\"args\":\""
                + "{\\\"generator\\\":\\\"{\\\\\\\"type\\\\\\\":\\\\\\\"house\\\\\\\"}\\\",\\\"x\\\":"
                + elsewhere.getX()
                + ",\\\"y\\\":" + elsewhere.getY() + ",\\\"z\\\":" + elsewhere.getZ() + "}\"}]}";
        ToolResult queued = call(c, owner, "queue_add", build);
        h.assertFalse(queued.error(), "the build plan is admitted: " + queued.content());
        long plan = planIdIn(queued.content());
        h.assertFalse(
                call(c, owner, "finish_goal", "{\"id\":" + goal.id() + ",\"done\":false,\"reason\":\"superseded\"}")
                        .error(),
                "the first goal ends before the build goal takes its place");
        h.assertFalse(
                call(
                                c,
                                owner,
                                "set_goal",
                                "{\"text\":\"build a house\",\"order\":\"build a house\",\"plan\":" + plan
                                        + ",\"criteria\":[{\"text\":\"a wall\",\"type\":\"block_at\","
                                        + "\"block\":\"minecraft:oak_planks\",\"x\":" + elsewhere.getX() + ",\"y\":"
                                        + elsewhere.getY() + ",\"z\":" + elsewhere.getZ() + "}]}")
                        .error(),
                "the build goal is set");
        var built = board.primary().orElseThrow();
        h.assertValueEqual(
                built.sites().getFirst().dimension(), world, "the build site is recorded in the companion's world");
        h.succeed();
    }

    /** A set is four tools; a goal that records one of them must not finish the order. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void finishRefusesAFourToolOrderCoveredByOneItem(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        Caller owner = owner(player);
        h.assertFalse(
                call(
                                c,
                                owner,
                                "set_goal",
                                "{\"text\":\"one stone pickaxe\","
                                        + "\"order\":\"make one stone tool set for each of us\","
                                        + "\"criteria\":[{\"text\":\"a pickaxe\","
                                        + "\"type\":\"handed_over\",\"item\":\"minecraft:stone_pickaxe\",\"count\":1}]}")
                        .error(),
                "a narrow goal is still recorded, with a warning");
        long id = GameTestSupport.runtime(h.getLevel().getServer())
                .goals()
                .board(player.getUUID())
                .primary()
                .orElseThrow()
                .id();
        var refused = call(c, owner, "finish_goal", "{\"id\":" + id + ",\"done\":true,\"reason\":\"done\"}");
        h.assertTrue(refused.error(), "one tool cannot finish a four-tool order");
        h.assertTrue(
                refused.content().contains("minecraft:stone_axe"),
                "the refusal names a missing tool: " + refused.content());
        h.succeed();
    }

    /** Stock the owner already had is not a hand-over. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void existingOwnerStockDoesNotProveANewHandover(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        Caller owner = owner(player);
        player.getInventory().add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE_AXE));
        var facts = new dev.friendai.task.queue.CompanionGuardFacts(c);
        facts.refresh();
        h.assertTrue(facts.ownerCountItems("minecraft:stone_axe") >= 1, "the owner really holds an axe");
        h.assertValueEqual(
                facts.handedOverItems(
                        "minecraft:stone_axe", Math.max(0L, h.getLevel().getGameTime() - 100)),
                0,
                "held stock is not a hand-over");
        h.assertFalse(
                new dev.friendai.execution.queue.Guard.HandedOver(
                                "minecraft:stone_axe",
                                1,
                                Math.max(0L, h.getLevel().getGameTime() - 100))
                        .holds(facts),
                "a handed_over criterion cannot be satisfied by existing stock");
        h.assertTrue(
                new dev.friendai.execution.queue.Guard.Possesses("minecraft:stone_axe", 1).holds(facts),
                "the possession criterion still reads the owner's inventory");
        h.succeed();
    }

    /** A partial pickup and a reserved companion share are different numbers. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void partialPickupAndReservedStockStayDistinct(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        long now = h.getLevel().getGameTime();
        c.recordDelivery(new dev.friendai.features.inventory.DeliveredLedger.Entry(
                "minecraft:oak_log", 4, now, java.util.UUID.randomUUID(), 0));
        c.inventory().addItem(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.OAK_LOG, 4));
        player.getInventory().add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.OAK_LOG, 2));
        var facts = new dev.friendai.task.queue.CompanionGuardFacts(c);
        facts.refresh();
        h.assertValueEqual(facts.handedOverItems("minecraft:oak_log", now), 4, "four logs left the companion");
        h.assertValueEqual(facts.pickedUpItems("minecraft:oak_log", now), 2, "the owner picked up only two");
        h.assertValueEqual(facts.countItems("minecraft:oak_log"), 4, "the companion kept the reserved share");
        h.assertTrue(
                new dev.friendai.execution.queue.Guard.PickedUp("minecraft:oak_log", 2, now).holds(facts),
                "the partial pickup is proven");
        h.assertFalse(
                new dev.friendai.execution.queue.Guard.PickedUp("minecraft:oak_log", 4, now).holds(facts),
                "the partial pickup is not a full pickup");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void ownerPickupCreditsOnlyTheActualDeliveredDrop(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        long now = h.getLevel().getGameTime();
        net.minecraft.world.item.ItemStack deliveredStack =
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.OAK_LOG, 3);
        var delivered = new net.minecraft.world.entity.item.ItemEntity(
                h.getLevel(), player.getX(), player.getY(), player.getZ(), deliveredStack);
        delivered.setPickUpDelay(0);
        c.recordDelivery(new dev.friendai.features.inventory.DeliveredLedger.Entry(
                "minecraft:oak_log", 3, now, delivered.getUUID(), 0));

        var unrelated = new net.minecraft.world.entity.item.ItemEntity(
                h.getLevel(),
                player.getX(),
                player.getY(),
                player.getZ(),
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.OAK_LOG, 1));
        unrelated.setPickUpDelay(0);
        unrelated.playerTouch(player);
        var facts = new dev.friendai.task.queue.CompanionGuardFacts(c);
        facts.refresh();
        h.assertValueEqual(
                facts.pickedUpItems("minecraft:oak_log", now),
                0,
                "picking up unrelated matching stock is not picking up the delivered drop");
        h.assertFalse(
                new dev.friendai.execution.queue.Guard.PickedUp("minecraft:oak_log", 1, now).holds(facts),
                "unrelated owner stock cannot satisfy a pickup criterion");

        delivered.playerTouch(player);
        facts.refresh();
        h.assertValueEqual(
                facts.pickedUpItems("minecraft:oak_log", now),
                3,
                "the actual delivered drop credits its exact quantity once");
        h.assertTrue(
                new dev.friendai.execution.queue.Guard.PickedUp("minecraft:oak_log", 3, now).holds(facts),
                "confirmed pickup of the delivered drop proves the criterion");
        h.succeed();
    }

    /** "Do I have X" stays a possession question rather than becoming a delivery. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void possessionQuestionStillFinishes(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        Caller owner = owner(player);
        player.getInventory().add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 3));
        h.assertFalse(
                call(
                                c,
                                owner,
                                "set_goal",
                                "{\"text\":\"check diamonds\",\"order\":\"do I have 3 diamonds?\","
                                        + "\"criteria\":[{\"text\":\"owner holds 3 diamonds\","
                                        + "\"type\":\"possesses\",\"item\":\"minecraft:diamond\",\"count\":3}]}")
                        .error(),
                "the possession goal is accepted");
        long id = GameTestSupport.runtime(h.getLevel().getServer())
                .goals()
                .board(player.getUUID())
                .primary()
                .orElseThrow()
                .id();
        var before = call(c, owner, "finish_goal", "{\"id\":" + id + ",\"done\":true,\"reason\":\"checked\"}");
        if (before.error()) throw new IllegalStateException("possession refusal: " + before.content());
        var finished = before;
        h.assertFalse(finished.error(), "with the diamonds held, the question is answered: " + finished.content());
        h.succeed();
    }

    /** A build order that names a roof cannot be met by a plan that only lays a floor and walls. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void buildWithAMissingPartIsRefusedBeforeQueueing(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        Caller owner = owner(player);
        var refused = call(
                c,
                owner,
                "queue_add",
                "{\"goal\":\"build a small house with a roof and a door\","
                        + "\"steps\":[{\"tool\":\"build_structure\",\"args\":\"{\\\"generator\\\":"
                        + "\\\"{\\\\\\\"type\\\\\\\":\\\\\\\"house\\\\\\\",\\\\\\\"walls\\\\\\\":"
                        + "\\\\\\\"minecraft:oak_planks\\\\\\\"}\\\","
                        + "\\\"parts\\\":[\\\"floor\\\",\\\"walls\\\"]}\"}]}");
        h.assertTrue(refused.error(), "a plan that omits the roof must not enter the queue");
        h.assertTrue(refused.content().contains("roof"), "the refusal names the missing part: " + refused.content());
        h.assertValueEqual(c.executionCoordinator().queue().planCount(), 0, "nothing was queued");
        h.succeed();
    }

    /** A conditional that splits the roof and the entrance across its arms cannot cover either path. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void splitBuildAcrossConditionalArmsIsRefusedBeforeQueueing(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        Caller owner = owner(player);
        JsonObject when = new JsonObject();
        when.addProperty("type", "has_item");
        when.addProperty("item", "minecraft:oak_planks");
        when.addProperty("count", 1);
        JsonObject thenBuild = new JsonObject();
        thenBuild.addProperty("tool", "build_structure");
        thenBuild.addProperty("args", "{\"generator\":\"{\\\"type\\\":\\\"house\\\"}\",\"parts\":[\"roof\"]}");
        JsonObject elseBuild = new JsonObject();
        elseBuild.addProperty("tool", "build_structure");
        elseBuild.addProperty("args", "{\"generator\":\"{\\\"type\\\":\\\"house\\\"}\",\"parts\":[\"entrance\"]}");
        JsonObject conditional = new JsonObject();
        conditional.add("when", when);
        JsonArray thenSteps = new JsonArray();
        thenSteps.add(thenBuild);
        conditional.add("then", thenSteps);
        JsonArray elseSteps = new JsonArray();
        elseSteps.add(elseBuild);
        conditional.add("else", elseSteps);
        JsonArray steps = new JsonArray();
        steps.add(conditional);
        JsonObject plan = new JsonObject();
        plan.addProperty("goal", "build a small house with a roof and a door");
        plan.add("steps", steps);

        ToolResult refused = call(c, owner, "queue_add", plan.toString());

        h.assertTrue(refused.error(), "a split build cannot be approved: " + refused.content());
        h.assertTrue(refused.content().contains("roof"), "the refusal names the missing part: " + refused.content());
        h.assertTrue(
                refused.content().contains("entrance"), "the refusal names the missing part: " + refused.content());
        h.assertValueEqual(c.executionCoordinator().queue().planCount(), 0, "nothing was queued");
        h.succeed();
    }

    /** A queued delivery is intent: until the hand-over is recorded the order stays open. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aQueuedDeliveryPlanDoesNotFinishTheOrder(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(player);
        Caller owner = owner(player);
        h.assertFalse(
                call(
                                c,
                                owner,
                                "set_goal",
                                "{\"text\":\"bring two oak logs\",\"order\":\"give me 2 oak logs\","
                                        + "\"criteria\":[{\"text\":\"two logs handed over\","
                                        + "\"type\":\"handed_over\",\"item\":\"minecraft:oak_log\",\"count\":2}]}")
                        .error(),
                "the order is recorded");
        long id = GameTestSupport.runtime(h.getLevel().getServer())
                .goals()
                .board(player.getUUID())
                .primary()
                .orElseThrow()
                .id();
        h.assertFalse(
                call(
                                c,
                                owner,
                                "queue_add",
                                "{\"goal\":\"bring two oak logs\",\"goal_id\":" + id + ","
                                        + "\"steps\":[{\"tool\":\"give_items\",\"args\":"
                                        + "\"{\\\"item\\\":\\\"minecraft:oak_log\\\",\\\"count\\\":2}\"}]}")
                        .error(),
                "the plan that will deliver both logs is admitted");
        var refused = call(c, owner, "finish_goal", "{\"id\":" + id + ",\"done\":true,\"reason\":\"queued\"}");
        h.assertTrue(refused.error(), "a queued job is not a completed delivery");
        h.assertTrue(
                refused.content().contains("handed over"),
                "the refusal names the missing delivery: " + refused.content());
        h.succeed();
    }

    /**
     * The panel's goal box and the model's {@code update_goal} are one mutation path: a saved edit is scheduled for
     * the owner record, and a refused one (a goal that is gone, or a blank text) writes nothing.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void a_panel_goal_edit_is_written_to_the_owner_record(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        CompanionEntity c = CompanionManager.get(server).summon(player);
        h.assertFalse(
                call(c, owner(player), "set_goal", "{\"text\":\"gather 12 logs\"}")
                        .error(),
                "set_goal works");
        var state = GameTestSupport.runtime(server);
        var board = state.goals().board(player.getUUID());
        long goalId = board.primary().orElseThrow().id();
        state.goalStore().flushAll();
        h.succeedWhen(() -> {
            h.assertFalse(state.goalStore().status(player.getUUID()).dirty(), "the set_goal write landed");
            TestMenuRequests.handle(player, new ControlRequest.UpdateGoal(goalId + 1, "gone"));
            TestMenuRequests.handle(player, new ControlRequest.UpdateGoal(goalId, "  "));
            h.assertFalse(
                    state.goalStore().status(player.getUUID()).dirty(), "a refused panel edit schedules no write");
            TestMenuRequests.handle(player, new ControlRequest.UpdateGoal(goalId, "gather 12 oak logs"));
            h.assertValueEqual(
                    board.primary().orElseThrow().text(), "gather 12 oak logs", "the panel edit reached the board");
            h.assertTrue(
                    state.goalStore().status(player.getUUID()).dirty(),
                    "the accepted panel edit is scheduled for the owner record");
        });
    }
}
