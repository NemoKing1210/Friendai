package dev.friendai.test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.turn.Speaker;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.server.agent.chat.ChatRouter;
import dev.friendai.server.agent.chat.CompanionSpeaker;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.task.TaskStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Crew talk, leader delegation, the team status view and a leader stop, isolated from the crew-order fixtures. */
public class TeamDelegationTests {
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aLongTeammateMessageIsShortenedInsteadOfRefused(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "team-long-message", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        var second = manager.create(owner, "Second");
        h.assertTrue(
                second.created(),
                "a second companion is admitted: " + second.reason().orElse("ok"));
        CompanionEntity sibling = second.body().orElseThrow();
        List<List<Message>> requests = java.util.Collections.synchronizedList(new ArrayList<>());
        runtime.sessions().setGatewayOverride(sibling.companionId().orElseThrow(), (system, messages, tools) -> {
            synchronized (requests) {
                requests.add(new ArrayList<>(messages));
            }
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        String longMessage = "Please bring the oak logs from the chest behind the house. ".repeat(6);
        h.assertTrue(longMessage.length() > 200, "the fixture message is over the 200-character limit");
        JsonObject args = new JsonObject();
        args.addProperty("name", "Second");
        args.addProperty("message", longMessage);
        args.addProperty("expects_reply", true);
        ToolResult sent = run(runtime, leader, "tell_teammate", args, owner);
        h.assertFalse(sent.error(), "a long message is shortened instead of rejected: " + sent.content());
        h.assertTrue(
                sent.content().contains("shortened"), "the result says the message was shortened: " + sent.content());
        h.succeedWhen(() -> {
            synchronized (requests) {
                String carried = requests.stream()
                        .flatMap(List::stream)
                        .map(Message::text)
                        .filter(java.util.Objects::nonNull)
                        .reduce("", (a, b) -> a + "\n" + b);
                h.assertTrue(carried.contains("Please bring the oak logs"), "the shortened line reaches the sibling");
                h.assertFalse(carried.contains(longMessage), "the full over-length line is not delivered");
            }
        });
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aTeammateMessageReachesTheNamedSiblingAndIsRateLimited(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "team-message", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        var second = manager.create(owner, "Second");
        h.assertTrue(
                second.created(),
                "a second companion is admitted: " + second.reason().orElse("ok"));
        CompanionEntity sibling = second.body().orElseThrow();
        List<List<Message>> requests = java.util.Collections.synchronizedList(new ArrayList<>());
        runtime.sessions().setGatewayOverride(sibling.companionId().orElseThrow(), (system, messages, tools) -> {
            synchronized (requests) {
                requests.add(new ArrayList<>(messages));
            }
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });

        for (int i = 1; i <= 6; i++) {
            JsonObject args = new JsonObject();
            args.addProperty("name", "Second");
            args.addProperty("message", "crew-message-" + i);
            args.addProperty("expects_reply", i == 1);
            ToolResult sent = run(runtime, leader, "tell_teammate", args, owner);
            h.assertFalse(sent.error(), "message " + i + ": " + sent.content());
        }
        JsonObject seventh = new JsonObject();
        seventh.addProperty("name", "Second");
        seventh.addProperty("message", "crew-message-7");
        h.assertTrue(run(runtime, leader, "tell_teammate", seventh, owner).error(), "the window limits messages");
        JsonObject unknown = new JsonObject();
        unknown.addProperty("name", "Nobody");
        unknown.addProperty("message", "hello");
        h.assertTrue(run(runtime, leader, "tell_teammate", unknown, owner).error(), "an unknown name is refused");

        h.succeedWhen(() -> {
            synchronized (requests) {
                h.assertTrue(
                        requests.stream()
                                .flatMap(List::stream)
                                .anyMatch(message -> message.text().contains("crew-message-1")),
                        "the first message reached the sibling: " + requests);
            }
        });
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void theLeaderDelegatesToTwoCompanionsQuietly(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "team-assign", 2, 2, 2, true);
        ServerPlayer owner = ownerOnline.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        var second = manager.create(owner, "Second");
        h.assertTrue(
                second.created(),
                "a second companion is admitted: " + second.reason().orElse("ok"));
        CompanionEntity sibling = second.body().orElseThrow();
        var third = manager.create(owner, "Third");
        h.assertTrue(
                third.created(),
                "a third companion is admitted: " + third.reason().orElse("ok"));
        CompanionEntity other = third.body().orElseThrow();
        BlockPos firstTarget = new BlockPos(6, 2, 6);
        BlockPos secondTarget = new BlockPos(8, 2, 6);
        h.setBlock(firstTarget, Blocks.BIRCH_LOG);
        h.setBlock(secondTarget, Blocks.JUNGLE_LOG);
        JsonObject inner = new JsonObject();
        inner.addProperty("block", "minecraft:birch_log");
        inner.addProperty("count", 1);
        JsonObject assign = assignArgs("Second", "mine_blocks", inner);

        h.assertTrue(run(runtime, sibling, "assign_task", assign, owner).error(), "a non-leader cannot assign work");
        h.assertTrue(
                run(runtime, leader, "assign_task", assignArgs("Nobody", "mine_blocks", inner), owner)
                        .error(),
                "an unknown teammate is refused");
        runtime.sessions()
                .setGatewayOverride(
                        sibling.companionId().orElseThrow(),
                        (system, messages, tools) -> workerAck(leader.getName().getString(), "taking the birch log."));
        runtime.sessions()
                .setGatewayOverride(
                        other.companionId().orElseThrow(),
                        (system, messages, tools) -> workerAck(leader.getName().getString(), "taking the jungle log."));
        ToolResult first = run(runtime, leader, "assign_task", assign, owner);
        h.assertFalse(first.error(), "the leader assigns the first task: " + first.content());
        JsonObject otherTarget = inner.deepCopy();
        otherTarget.addProperty("block", "minecraft:jungle_log");
        ToolResult secondTask =
                run(runtime, leader, "assign_task", assignArgs("Third", "mine_blocks", otherTarget), owner);
        h.assertFalse(secondTask.error(), "the leader assigns the second task: " + secondTask.content());
        h.assertTrue(
                sibling.executionCoordinator().queue().jobs().stream()
                        .anyMatch(candidate -> "mine_blocks".equals(candidate.tool()) && !JobQueue.terminal(candidate)),
                "the first sibling queued its job");
        h.assertTrue(
                other.executionCoordinator().queue().jobs().stream()
                        .anyMatch(candidate -> "mine_blocks".equals(candidate.tool()) && !JobQueue.terminal(candidate)),
                "the second sibling queued its job");
        ToolResult status = run(runtime, leader, "team_status", new JsonObject(), owner);
        h.assertFalse(status.error(), "team_status reads the plan: " + status.content());
        h.assertTrue(status.content().contains("Second"), "the status names the first sibling: " + status.content());
        h.assertTrue(status.content().contains("Third"), "the status names the second sibling: " + status.content());
        h.assertTrue(status.content().contains("job #"), "the status names the running jobs: " + status.content());

        List<net.minecraft.network.chat.Component> delivered = new ArrayList<>();
        TaskTrace.of(h, sibling.executionCoordinator(), sibling).succeedWhen(() -> {
            sibling.executionCoordinator().tick();
            other.executionCoordinator().tick();
            var report = runtime.coordination().teamReport(owner.getUUID()).orElseThrow();
            h.assertTrue(report.complete() && report.workers() == 2, "both assigned jobs finished");
            h.assertTrue(h.getBlockState(firstTarget).isAir(), "the first sibling mined its block");
            h.assertTrue(h.getBlockState(secondTarget).isAir(), "the second sibling mined its block");
            ownerOnline.channel().flushOutbound();
            delivered.addAll(ownerOnline.drainSystemMessages());
            String leaderName = leader.getName().getString();
            boolean answeredSecond = delivered.stream()
                    .anyMatch(message -> message.getString().startsWith("<Second>")
                            && message.getString().contains(leaderName + ", taking the birch log."));
            boolean answeredThird = delivered.stream()
                    .anyMatch(message -> message.getString().startsWith("<Third>")
                            && message.getString().contains(leaderName + ", taking the jungle log."));
            h.assertTrue(answeredSecond && answeredThird, "each worker's own reply reaches chat: " + delivered);
            h.assertFalse(
                    delivered.stream()
                            .anyMatch(message -> hasKey(message, "friendai.team.assignment_request")
                                    || hasKey(message, "friendai.team.assignment_accepted")),
                    "no canned team request or acknowledgement line is posted: " + delivered);
            boolean reported = delivered.stream()
                    .anyMatch(message -> message.getContents() instanceof TranslatableContents text
                            && text.getKey().startsWith("friendai.team.delegation_"));
            h.assertFalse(reported, "routine delegated successes need not interrupt the owner");
        });
    }

    private static CompletableFuture<LlmResponse> workerAck(String leaderName, String message) {
        JsonObject args = new JsonObject();
        args.addProperty("name", leaderName);
        args.addProperty("message", message);
        args.addProperty("expects_reply", false);
        ToolCall call = new ToolCall("ack-1", "tell_teammate", args, args.toString(), null);
        return CompletableFuture.completedFuture(
                new LlmResponse("", List.of(call), StopReason.TOOL_USE, new Usage(0, 0)));
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void theLeaderSeesTheLastTeamResultInItsNextPrompt(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "team-result", 2, 2, 2, true);
        ServerPlayer owner = ownerOnline.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity sibling = manager.create(owner, "Second").body().orElseThrow();
        BlockPos target = new BlockPos(6, 2, 6);
        h.setBlock(target, Blocks.BIRCH_LOG);
        JsonObject inner = new JsonObject();
        inner.addProperty("block", "minecraft:birch_log");
        inner.addProperty("count", 1);
        h.assertTrue(
                !run(runtime, leader, "assign_task", assignArgs("Second", "mine_blocks", inner), owner)
                        .error(),
                "the leader assigns the task");
        java.util.List<String> leaderPrompts = java.util.Collections.synchronizedList(new ArrayList<>());
        java.util.List<String> siblingPrompts = java.util.Collections.synchronizedList(new ArrayList<>());
        runtime.sessions().setGatewayOverride(leader.companionId().orElseThrow(), (system, messages, tools) -> {
            leaderPrompts.add(system);
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        runtime.sessions().setGatewayOverride(sibling.companionId().orElseThrow(), (system, messages, tools) -> {
            siblingPrompts.add(system);
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        boolean[] posted = {false};
        h.succeedWhen(() -> {
            if (!posted[0]) {
                leader.executionCoordinator().tick();
                sibling.executionCoordinator().tick();
                var report = runtime.coordination().teamReport(owner.getUUID()).orElse(null);
                h.assertTrue(report != null && report.complete(), "the delegated work finished");
                h.assertTrue(
                        runtime.coordination().teamSummary(owner.getUUID()).contains("Last team plan"),
                        "the summary is recorded");
                runtime.sessions()
                        .post(owner.getUUID(), leader.companionId().orElseThrow(), new BrainEvent.WorldNotice("ready"));
                runtime.sessions()
                        .post(
                                owner.getUUID(),
                                sibling.companionId().orElseThrow(),
                                new BrainEvent.WorldNotice("ready"));
                posted[0] = true;
                h.assertTrue(false, "wait for the next prompts");
            }
            h.assertTrue(!leaderPrompts.isEmpty(), "the leader received a prompt");
            h.assertTrue(!siblingPrompts.isEmpty(), "the sibling received a prompt");
            h.assertTrue(
                    leaderPrompts.getFirst().contains("Last team plan"),
                    "the leader reads the verified team result: " + leaderPrompts.getFirst());
            h.assertTrue(
                    leaderPrompts.getFirst().contains("verified"),
                    "the leader summary names verified counts: " + leaderPrompts.getFirst());
            h.assertFalse(
                    siblingPrompts.getFirst().contains("Last team plan"),
                    "a member never receives the team result: " + siblingPrompts.getFirst());
            boolean reported = false;
            for (var message : ownerOnline.drainSystemMessages()) {
                if (message.getContents() instanceof TranslatableContents text
                        && (text.getKey().contains("team_report")
                                || text.getKey().contains("delegation_"))) {
                    reported = true;
                    break;
                }
            }
            h.assertFalse(reported, "the team result stays out of chat");
        });
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void teammateLineReachesNearbyPlayersAndNotFarOnes(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "team-hear-owner", 2, 2, 2, true);
        var nearOnline = GameTestSupport.onlinePlayer(h, "team-hear-near", 3, 2, 2, true);
        var farOnline = GameTestSupport.onlinePlayer(h, "team-hear-far", 14, 2, 14, true);
        ServerPlayer owner = ownerOnline.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity sibling = manager.create(owner, "Second").body().orElseThrow();
        var config = dev.friendai.infrastructure.config.ServerConfig.defaults();
        config.chat.hearingRadius = 10;
        runtime.applyConfig(config);

        CompanionSpeaker.teammateLine(
                leader,
                sibling,
                dev.friendai.foundation.text.UserMessage.of("friendai.team.assignment_request", "Second"),
                config.chat.hearingRadius);
        ownerOnline.channel().flushOutbound();
        nearOnline.channel().flushOutbound();
        farOnline.channel().flushOutbound();
        h.assertTrue(
                ownerOnline.drainSystemMessages().stream().anyMatch(m -> hasKey(m, "friendai.team.assignment_request")),
                "the owner hears the teammate line");
        h.assertTrue(
                nearOnline.drainSystemMessages().stream().anyMatch(m -> hasKey(m, "friendai.team.assignment_request")),
                "another nearby player hears the teammate line");
        h.assertFalse(
                farOnline.drainSystemMessages().stream().anyMatch(m -> hasKey(m, "friendai.team.assignment_request")),
                "a player outside the hearing radius does not receive the line");
        h.succeed();
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aLeaderStopStopsTheDelegatedJobs(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "team-stop-delegated", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        var second = manager.create(owner, "Second");
        h.assertTrue(
                second.created(),
                "a second companion is admitted: " + second.reason().orElse("ok"));
        CompanionEntity sibling = second.body().orElseThrow();
        h.setBlock(new BlockPos(10, 2, 10), Blocks.OAK_LOG);
        JsonObject inner = new JsonObject();
        inner.addProperty("block", "minecraft:oak_log");
        inner.addProperty("count", 1);

        ToolResult assigned = run(runtime, leader, "assign_task", assignArgs("Second", "mine_blocks", inner), owner);
        h.assertFalse(assigned.error(), assigned.content());
        Job job = sibling.executionCoordinator().queue().jobs().stream()
                .filter(candidate -> "mine_blocks".equals(candidate.tool()) && !JobQueue.terminal(candidate))
                .findFirst()
                .orElseThrow();
        ToolResult stopped = run(runtime, leader, "stop", new JsonObject(), owner);
        h.assertFalse(stopped.error(), stopped.content());
        Job after = sibling.executionCoordinator().queue().job(job.id()).orElse(null);
        h.assertTrue(
                after == null || Job.TEAM_STOPPED.equals(after.result()),
                "the leader stop closes the delegated job: after="
                        + (after == null ? "removed" : after.state() + "/" + after.result()));
        h.succeed();
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aWorkerCorrectsAnEndedAssignmentOnceAndAControlIsRefused(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "team-ended-correction", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        String[] names = {"EndedFailed", "EndedDone", "EndedCancelled"};
        String[] states = {"failed", "done", "cancelled"};
        String leaderName = leader.getName().getString();
        for (int index = 0; index < names.length; index++) {
            CompanionEntity worker = manager.create(owner, names[index]).body().orElseThrow();
            JsonObject wait = new JsonObject();
            wait.addProperty("seconds", 10);
            ToolResult assigned = run(runtime, leader, "assign_task", assignArgs(names[index], "wait", wait), owner);
            h.assertFalse(assigned.error(), "the assignment is admitted: " + assigned.content());
            var queue = worker.executionCoordinator().queue();
            Job job = queue.jobs().stream()
                    .filter(candidate -> "wait".equals(candidate.tool()))
                    .max(java.util.Comparator.comparingLong(Job::id))
                    .orElseThrow();
            switch (states[index]) {
                case "failed" -> queue.failPermanently(job.id(), "test failure");
                case "done" -> queue.finish(job.id(), "test completion");
                default -> queue.cancel(job.id(), "test cancellation");
            }
            JsonObject promise = new JsonObject();
            promise.addProperty("name", leaderName);
            promise.addProperty("message", "I will start on it now.");
            promise.addProperty("expects_reply", false);
            ToolResult stale = run(runtime, worker, "tell_teammate", promise, owner);
            h.assertTrue(
                    stale.error() && stale.content().contains("expects_reply=false"),
                    states[index] + " assignment refuses a stale promise with guidance: " + stale.content());
            JsonObject correction = new JsonObject();
            correction.addProperty("name", leaderName);
            correction.addProperty("message", "It did not finish: " + states[index] + ".");
            correction.addProperty("expects_reply", false);
            ToolResult fact = run(runtime, worker, "tell_teammate", correction, owner);
            h.assertFalse(
                    fact.error(), states[index] + " assignment accepts the factual correction: " + fact.content());
            JsonObject question = new JsonObject();
            question.addProperty("name", leaderName);
            question.addProperty("message", "Want me to try again?");
            question.addProperty("expects_reply", true);
            ToolResult after = run(runtime, worker, "tell_teammate", question, owner);
            h.assertFalse(
                    after.error(),
                    states[index] + " assignment consumed the pending reply after the correction: " + after.content());
        }
        h.succeed();
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void delegatedAcquisitionVerifiesCarriedStockWithoutAnnouncingRoutineSuccess(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "team-obtain", 2, 2, 2, true);
        ServerPlayer owner = ownerOnline.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        var second = manager.create(owner, "Second");
        h.assertTrue(
                second.created(),
                "a second companion is admitted: " + second.reason().orElse("ok"));
        CompanionEntity sibling = second.body().orElseThrow();
        sibling.inventory().setItem(0, new ItemStack(Items.BIRCH_LOG, 3));
        JsonObject inner = new JsonObject();
        inner.addProperty("item", "minecraft:birch_log");
        inner.addProperty("count", 2);
        JsonObject assign = assignArgs("Second", "obtain_item", inner);

        h.assertTrue(run(runtime, sibling, "assign_task", assign, owner).error(), "a non-leader cannot assign work");
        h.assertTrue(
                run(runtime, leader, "assign_task", assignArgs("Nobody", "obtain_item", inner), owner)
                        .error(),
                "an unknown teammate is refused");
        ToolResult assigned = run(runtime, leader, "assign_task", assign, owner);
        h.assertFalse(assigned.error(), "the leader assigns one task: " + assigned.content());
        Job job = sibling.executionCoordinator().queue().jobs().stream()
                .filter(candidate -> "obtain_item".equals(candidate.tool()) && !JobQueue.terminal(candidate))
                .findFirst()
                .orElse(null);
        h.assertTrue(job != null, "the assignment queued a job on the sibling");
        ToolResult status = run(runtime, leader, "team_status", new JsonObject(), owner);
        h.assertFalse(status.error(), "team_status reads the plan: " + status.content());
        h.assertTrue(status.content().contains("Second"), "the status names the sibling: " + status.content());
        h.assertTrue(status.content().contains("job #"), "the status names the running job: " + status.content());

        TaskTrace.of(h, sibling.executionCoordinator(), sibling).succeedWhen(() -> {
            sibling.executionCoordinator().tick();
            var report = runtime.coordination().teamReport(owner.getUUID()).orElseThrow();
            h.assertTrue(
                    report.complete() && report.verified() == 2 && report.workers() == 1,
                    "the successful acquisition verifies the assigned share without counting surplus");
            var receipt = runtime.coordination().teamOutcomes(owner.getUUID()).getFirst();
            h.assertTrue(
                    receipt.evidence() == TaskWorkResult.Evidence.CARRIED,
                    "stock in the worker's bag is carrying evidence");
            ToolResult finished = run(runtime, leader, "team_status", new JsonObject(), owner);
            h.assertTrue(
                    finished.content().contains("2/2 minecraft:birch_log carried"),
                    "the leader can still answer what the worker did: " + finished.content());
            ownerOnline.channel().flushOutbound();
            boolean reported = ownerOnline.drainSystemMessages().stream()
                    .anyMatch(message -> message.getContents() instanceof TranslatableContents text
                            && text.getKey().startsWith("friendai.team.delegation_"));
            h.assertFalse(reported, "routine delegated success need not interrupt the owner");
            h.assertTrue(
                    runtime.socialDirector()
                                    .teammateBondScore(
                                            owner.getUUID(),
                                            leader.companionId().orElseThrow(),
                                            sibling.companionId().orElseThrow(),
                                            (int) (runtime.server().overworld().getGameTime() / 24_000L))
                            >= 2,
                    "the verified team assignment credits the leader and worker pair");
        });
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void savedTeamAssignmentHasQuietSuccessAndCanStillBeStopped(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "team-restored", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        var second = manager.create(owner, "Second");
        h.assertTrue(second.created(), "a second companion is admitted");
        CompanionEntity sibling = second.body().orElseThrow();
        sibling.inventory().setItem(0, new ItemStack(Items.JUNGLE_LOG));
        JsonObject inner = new JsonObject();
        inner.addProperty("item", "minecraft:jungle_log");
        inner.addProperty("count", 1);

        ToolResult started = run(runtime, sibling, "obtain_item", inner, owner);
        h.assertFalse(started.error(), started.content());
        var queue = sibling.executionCoordinator().queue();
        Job job = queue.jobs().stream()
                .filter(candidate -> "obtain_item".equals(candidate.tool()) && !JobQueue.terminal(candidate))
                .findFirst()
                .orElseThrow();
        // Recreate the world-load shape: the job still has its saved team token, with no in-memory TeamRun.
        queue.tagTeam(job.id(), "restored-team-test");
        var worker = sibling.companionId().orElseThrow();
        String status =
                run(runtime, leader, "team_status", new JsonObject(), owner).content();
        h.assertTrue(
                status.contains("Saved team plan") && status.contains("Second"),
                "the saved assignment is still visible");
        var restoredPlan = runtime.coordination().teamPlan(owner.getUUID());
        h.assertTrue(
                restoredPlan.present()
                        && restoredPlan.active()
                        && restoredPlan.rows().stream()
                                .anyMatch(row -> row.worker().equals("Second")
                                        || row.itemId().equals("obtain_item")),
                "the team plan view is reconstructed from saved team-tagged jobs");
        h.assertTrue(
                runtime.coordination().teamSummary(owner.getUUID()).contains("restored from saved jobs"),
                "the leader summary also reads the saved team objective");
        h.assertTrue(
                runtime.coordination()
                        .onTeamJobFinished(
                                owner.getUUID(), worker, job.id(), TaskDisposition.SUCCESS, java.util.Optional.empty()),
                "the stored assignment owns its success line");
        h.assertFalse(
                runtime.coordination()
                        .onTeamJobFinished(
                                owner.getUUID(), worker, job.id(), TaskDisposition.FAILED, java.util.Optional.empty()),
                "a recovered failure can still reach the owner without an aggregate collector");
        h.assertTrue(
                runtime.coordination().stopTeamAssignments(owner.getUUID()),
                "an owner stop finds the restored assignment");
        Job after = queue.job(job.id()).orElse(null);
        h.assertTrue(after == null || Job.TEAM_STOPPED.equals(after.result()), "the saved job actually stops");
        h.succeed();
    }

    /** Queues one long-running plan on a body, tagged as free time or owner work, and starts it. */
    private static long busyPlan(
            GameTestHelper h, ServerRuntime runtime, CompanionEntity body, java.util.UUID owner, boolean freeTime) {
        var runner = body.executionCoordinator();
        var step = new dev.friendai.execution.queue.QueuedStep(
                "wait",
                new JsonObject(),
                null,
                List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                dev.friendai.execution.queue.FailurePolicy.STOP_PLAN,
                1,
                List.of());
        String goal = freeTime ? dev.friendai.server.agent.FreeTimeDriver.PLAN_PREFIX + "busy test" : "owner busy test";
        long plan = runner.enqueuePlan(
                goal,
                List.of(step),
                List.of(ctx -> new dev.friendai.features.interaction.minecraft.task.WaitTask(6000)),
                new dev.friendai.execution.queue.PlanOptions(
                        -10, dev.friendai.execution.queue.FailurePolicy.STOP_PLAN, 0));
        if (freeTime) {
            runner.markAutonomousPlan(plan);
            var service = runtime.freeTime();
            service.beginShift(
                    owner,
                    body.companionId().orElseThrow(),
                    "busy test",
                    List.of(),
                    "test",
                    dev.friendai.agent.autonomy.NeedKind.EXPLORE,
                    false,
                    0,
                    Long.MAX_VALUE);
            service.linkPlan(owner, body.companionId().orElseThrow(), plan);
        }
        runner.tick();
        return plan;
    }

    private static dev.friendai.execution.queue.PlanStatus planStatus(CompanionEntity body, long planId) {
        var queue = body.executionCoordinator().queue();
        return queue.plan(planId).map(plan -> queue.planStatus(plan.id())).orElse(null);
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void anOwnerSharePreemptsBusyFreeTimePlansAndCompletesTheHandover(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "crew-share-free", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity giver = manager.summon(owner);
        CompanionEntity recipient = manager.create(owner, "Receiver").body().orElseThrow();
        var giverSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(3.0, 2, 3.0));
        giver.teleportTo(giverSpot.x, giverSpot.y, giverSpot.z);
        var recipientSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(6.0, 2, 3.0));
        recipient.teleportTo(recipientSpot.x, recipientSpot.y, recipientSpot.z);
        giver.inventory().addItem(new ItemStack(Items.JUNGLE_LOG, 5));
        long giverPlan = busyPlan(h, runtime, giver, owner.getUUID(), true);
        long recipientPlan = busyPlan(h, runtime, recipient, owner.getUUID(), true);
        h.assertTrue(
                planStatus(giver, giverPlan) == dev.friendai.execution.queue.PlanStatus.ACTIVE
                        && planStatus(recipient, recipientPlan) == dev.friendai.execution.queue.PlanStatus.ACTIVE,
                "both free-time plans are running before the share");

        var matcher = dev.friendai.task.inventory.ItemMatcher.parse("minecraft:jungle_log")
                .orElseThrow();
        JsonObject args = new JsonObject();
        args.addProperty("name", "Receiver");
        args.addProperty("item", "minecraft:jungle_log");
        args.addProperty("count", 3);
        ToolResult started = run(runtime, giver, "share_items", args, owner);
        h.assertFalse(started.error(), "the owner's share order preempts free time: " + started.content());
        h.assertTrue(
                planStatus(giver, giverPlan) != dev.friendai.execution.queue.PlanStatus.ACTIVE
                        && planStatus(recipient, recipientPlan) != dev.friendai.execution.queue.PlanStatus.ACTIVE,
                "the free-time plans were stopped for the handover");
        h.assertValueEqual(
                dev.friendai.task.inventory.InventoryOps.count(recipient.inventory(), matcher),
                0,
                "no immediate credit");
        TaskTrace.of(h, giver.executionCoordinator(), giver).succeedWhen(() -> {
            giver.executionCoordinator().tick();
            recipient.executionCoordinator().tick();
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(recipient.inventory(), matcher),
                    3,
                    "the receiver picked up its share: " + started.content());
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(giver.inventory(), matcher),
                    2,
                    "the giver kept the remainder");
        });
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void anOwnerShareDoesNotPreemptOwnerOrderedWork(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "crew-share-owner-work", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity giver = manager.summon(owner);
        CompanionEntity recipient = manager.create(owner, "Receiver").body().orElseThrow();
        giver.inventory().addItem(new ItemStack(Items.JUNGLE_LOG, 5));
        long ownerPlan = busyPlan(h, runtime, recipient, owner.getUUID(), false);
        JsonObject args = new JsonObject();
        args.addProperty("name", "Receiver");
        args.addProperty("item", "minecraft:jungle_log");
        args.addProperty("count", 3);
        ToolResult refused = run(runtime, giver, "share_items", args, owner);
        h.assertTrue(refused.error(), "an owner-ordered job is not preempted: " + refused.content());
        h.assertTrue(refused.content().contains("must be free"), refused.content());
        h.assertTrue(
                planStatus(recipient, ownerPlan) == dev.friendai.execution.queue.PlanStatus.ACTIVE,
                "the owner's own plan stays active");
        h.assertValueEqual(
                dev.friendai.task.inventory.InventoryOps.count(
                        giver.inventory(),
                        dev.friendai.task.inventory.ItemMatcher.parse("minecraft:jungle_log")
                                .orElseThrow()),
                5,
                "no handover started, the giver still holds all five logs");
        h.succeed();
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void teammatesShareThroughAWorldDrop(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "crew-share", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity giver = manager.summon(owner);
        CompanionEntity recipient = manager.create(owner, "Receiver").body().orElseThrow();
        var giverSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(3.0, 2, 3.0));
        giver.teleportTo(giverSpot.x, giverSpot.y, giverSpot.z);
        var recipientSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(6.0, 2, 3.0));
        recipient.teleportTo(recipientSpot.x, recipientSpot.y, recipientSpot.z);
        giver.inventory().addItem(new ItemStack(Items.JUNGLE_LOG, 5));
        var matcher = dev.friendai.task.inventory.ItemMatcher.parse("minecraft:jungle_log")
                .orElseThrow();
        JsonObject args = new JsonObject();
        args.addProperty("name", "Receiver");
        args.addProperty("item", "minecraft:jungle_log");
        args.addProperty("count", 3);
        ToolResult started = run(runtime, giver, "share_items", args, owner);
        h.assertFalse(started.error(), started.content());
        h.assertValueEqual(
                dev.friendai.task.inventory.InventoryOps.count(giver.inventory(), matcher), 5, "no immediate debit");
        h.assertValueEqual(
                dev.friendai.task.inventory.InventoryOps.count(recipient.inventory(), matcher),
                0,
                "no immediate credit");
        boolean[] sawDrop = {false};
        TaskTrace.of(h, giver.executionCoordinator(), giver).succeedWhen(() -> {
            giver.executionCoordinator().tick();
            recipient.executionCoordinator().tick();
            sawDrop[0] |= !h.getLevel()
                    .getEntitiesOfClass(
                            net.minecraft.world.entity.item.ItemEntity.class,
                            giver.getBoundingBox().inflate(10),
                            entity -> entity.getItem().is(Items.JUNGLE_LOG))
                    .isEmpty();
            h.assertTrue(sawDrop[0], "the transferred items existed in the world");
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(recipient.inventory(), matcher),
                    3,
                    "the receiver collected its share");
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(giver.inventory(), matcher),
                    2,
                    "the giver retained the remainder");
            h.assertTrue(
                    runtime.socialDirector()
                                    .teammateBondScore(
                                            owner.getUUID(),
                                            giver.companionId().orElseThrow(),
                                            recipient.companionId().orElseThrow(),
                                            (int) (runtime.server().overworld().getGameTime() / 24_000L))
                            >= 2,
                    "the confirmed teammate handoff credits their relationship");
        });
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aWorkerAnswersAnAssignmentInItsOwnWords(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "assign-own-words", 2, 2, 2, true);
        ServerPlayer owner = ownerOnline.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity worker = manager.create(owner, "Second").body().orElseThrow();
        h.setBlock(new BlockPos(5, 2, 5), Blocks.BIRCH_LOG);
        String leaderName = leader.getName().getString();
        List<String> systems = java.util.Collections.synchronizedList(new ArrayList<>());
        runtime.sessions().setGatewayOverride(worker.companionId().orElseThrow(), (system, messages, tools) -> {
            systems.add(system);
            JsonObject args = new JsonObject();
            args.addProperty("name", leaderName);
            args.addProperty("message", "I can take that.");
            args.addProperty("expects_reply", false);
            ToolCall call = new ToolCall("reply-1", "tell_teammate", args, args.toString(), null);
            return CompletableFuture.completedFuture(
                    new LlmResponse("", List.of(call), StopReason.TOOL_USE, new Usage(0, 0)));
        });
        var connections = runtime.protocolConnections();
        connections.negotiateForTest(owner, dev.friendai.protocol.ProtocolCapabilities.friendai());
        List<byte[]> speechFrames = java.util.Collections.synchronizedList(new ArrayList<>());
        connections.setViewSenderForTest((player, frame) -> speechFrames.add(frame));
        try {
            JsonObject inner = new JsonObject();
            inner.addProperty("block", "minecraft:birch_log");
            inner.addProperty("count", 1);
            ToolResult assigned =
                    run(runtime, leader, "assign_task", assignArgs("Second", "mine_blocks", inner), owner);
            h.assertFalse(assigned.error(), assigned.content());
            List<net.minecraft.network.chat.Component> seen = new ArrayList<>();
            h.succeedWhen(() -> {
                leader.executionCoordinator().tick();
                worker.executionCoordinator().tick();
                ownerOnline.channel().flushOutbound();
                seen.addAll(ownerOnline.drainSystemMessages());
                boolean own = seen.stream()
                        .anyMatch(message -> message.getString().contains(leaderName + ", I can take that."));
                if (!own) return;
                h.assertFalse(
                        seen.stream().anyMatch(message -> hasKey(message, "friendai.team.assignment_accepted")),
                        "the worker's own words replace the template");
                h.assertTrue(
                        systems.stream().anyMatch(system -> system.contains("assigned you")),
                        "the worker saw the assignment prompt: " + systems);
                boolean spoke = false;
                synchronized (speechFrames) {
                    for (byte[] frame : speechFrames) {
                        var decoded = dev.friendai.protocol.speech.CompanionSpeechProtocolViewCodec.decode(frame);
                        if (decoded
                                        instanceof
                                        dev.friendai.protocol.DecodeResult.Valid<
                                                        dev.friendai.protocol.ProtocolView<
                                                                dev.friendai.protocol.speech.CompanionSpeechView>>
                                                valid
                                && (leaderName + ", I can take that.")
                                        .equals(valid.value().value().text())) {
                            spoke = true;
                            h.assertValueEqual(
                                    "Second", valid.value().value().companion(), "the speech view names the worker");
                        }
                    }
                }
                h.assertTrue(spoke, "the owner gets the worker's own speech view");
            });
        } finally {
            connections.setViewSenderForTest(null);
        }
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void aWorkerAcknowledgesAnAssignmentWhenTheOwnerWindowIsFull(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "assign-window-full", 2, 2, 2, true);
        ServerPlayer owner = ownerOnline.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity second = manager.create(owner, "Second").body().orElseThrow();
        CompanionEntity worker = manager.create(owner, "Third").body().orElseThrow();
        h.setBlock(new BlockPos(5, 2, 5), Blocks.BIRCH_LOG);

        for (int i = 1; i <= 6; i++) {
            JsonObject chat = new JsonObject();
            chat.addProperty("name", "Second");
            chat.addProperty("message", "owner-window-" + i);
            chat.addProperty("expects_reply", false);
            ToolResult sent = run(runtime, leader, "tell_teammate", chat, owner);
            h.assertFalse(sent.error(), "message " + i + " fills the owner window: " + sent.content());
        }
        JsonObject seventh = new JsonObject();
        seventh.addProperty("name", "Second");
        seventh.addProperty("message", "owner-window-7");
        h.assertTrue(
                run(runtime, leader, "tell_teammate", seventh, owner).error(),
                "unsolicited chatter is still throttled when the window is full");
        JsonObject workerChat = new JsonObject();
        workerChat.addProperty("name", "Second");
        workerChat.addProperty("message", "worker-unsolicited");
        h.assertTrue(
                run(runtime, worker, "tell_teammate", workerChat, owner).error(),
                "the worker's unsolicited chatter is throttled before the assignment");

        String leaderName = leader.getName().getString();
        List<String> systems = java.util.Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.atomic.AtomicInteger turns = new java.util.concurrent.atomic.AtomicInteger();
        runtime.sessions().setGatewayOverride(worker.companionId().orElseThrow(), (system, messages, tools) -> {
            turns.incrementAndGet();
            systems.add(system);
            JsonObject args = new JsonObject();
            args.addProperty("name", leaderName);
            args.addProperty("message", "worker-window-reply-346");
            args.addProperty("expects_reply", false);
            ToolCall call = new ToolCall("reply-1", "tell_teammate", args, args.toString(), null);
            return CompletableFuture.completedFuture(
                    new LlmResponse("", List.of(call), StopReason.TOOL_USE, new Usage(0, 0)));
        });
        JsonObject inner = new JsonObject();
        inner.addProperty("block", "minecraft:birch_log");
        inner.addProperty("count", 1);
        ToolResult assigned = run(runtime, leader, "assign_task", assignArgs("Third", "mine_blocks", inner), owner);
        h.assertFalse(assigned.error(), "the assignment is admitted: " + assigned.content());

        List<net.minecraft.network.chat.Component> seen = new ArrayList<>();
        h.succeedWhen(() -> {
            leader.executionCoordinator().tick();
            second.executionCoordinator().tick();
            worker.executionCoordinator().tick();
            ownerOnline.channel().flushOutbound();
            seen.addAll(ownerOnline.drainSystemMessages());
            h.assertTrue(
                    seen.stream().anyMatch(message -> message.getString().contains("worker-window-reply-346")),
                    "the worker's assignment reply reaches the owner: " + seen);
            h.assertFalse(
                    seen.stream().anyMatch(message -> hasKey(message, "friendai.team.assignment_accepted")),
                    "the worker's own reply replaces the localized fallback");
            h.assertTrue(
                    systems.stream().anyMatch(system -> system.contains("assigned you")),
                    "the worker saw the assignment prompt: " + systems);
            h.assertValueEqual(turns.get(), 1, "the assignment reply succeeded on its first attempt: " + systems);
            JsonObject after = new JsonObject();
            after.addProperty("name", "Second");
            after.addProperty("message", "owner-window-8");
            h.assertTrue(
                    run(runtime, leader, "tell_teammate", after, owner).error(),
                    "the reply does not refill or widen the unsolicited window");
        });
    }

    /** A question, a clarification question and a final reply carry context and stay bounded to the pair. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void teammatesHoldABoundedMultiTurnConversation(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "crew-thread", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity worker = manager.create(owner, "ThreadSecond").body().orElseThrow();
        CompanionEntity other = manager.create(owner, "ThreadThird").body().orElseThrow();
        List<String> workerPrompts = java.util.Collections.synchronizedList(new ArrayList<>());
        List<String> leaderPrompts = java.util.Collections.synchronizedList(new ArrayList<>());
        runtime.sessions().setGatewayOverride(worker.companionId().orElseThrow(), (system, messages, tools) -> {
            workerPrompts.add(system + "\n" + messages);
            JsonObject args = new JsonObject();
            args.addProperty("name", leader.getName().getString());
            args.addProperty("message", "How many should I bring?");
            args.addProperty("expects_reply", true);
            ToolCall call = new ToolCall("clarify", "tell_teammate", args, args.toString(), null);
            return CompletableFuture.completedFuture(
                    new LlmResponse("", List.of(call), StopReason.TOOL_USE, new Usage(0, 0)));
        });
        runtime.sessions().setGatewayOverride(leader.companionId().orElseThrow(), (system, messages, tools) -> {
            leaderPrompts.add(system + "\n" + messages);
            JsonObject args = new JsonObject();
            args.addProperty("name", worker.getName().getString());
            args.addProperty("message", "Bring eight, thanks.");
            args.addProperty("expects_reply", false);
            ToolCall call = new ToolCall("final", "tell_teammate", args, args.toString(), null);
            return CompletableFuture.completedFuture(
                    new LlmResponse("", List.of(call), StopReason.TOOL_USE, new Usage(0, 0)));
        });
        // The leader starts with a question that expects one answer.
        JsonObject first = new JsonObject();
        first.addProperty("name", worker.getName().getString());
        first.addProperty("message", "Could you bring the wood?");
        first.addProperty("expects_reply", true);
        h.assertFalse(run(runtime, leader, "tell_teammate", first, owner).error(), "the first question is sent");
        h.succeedWhen(() -> {
            leader.executionCoordinator().tick();
            worker.executionCoordinator().tick();
            other.executionCoordinator().tick();
            h.assertTrue(
                    workerPrompts.stream().anyMatch(prompt -> prompt.contains("Could you bring the wood?")),
                    "the worker sees the question: " + workerPrompts);
            h.assertTrue(
                    leaderPrompts.stream().anyMatch(prompt -> prompt.contains("How many should I bring?")),
                    "the leader sees the clarification: " + leaderPrompts);
            h.assertTrue(
                    leaderPrompts.stream().anyMatch(prompt -> prompt.contains("Could you bring the wood?")),
                    "the lead sees the earlier exchange context: " + leaderPrompts);
        });
    }

    /** A failed delegated assignment is handed once to an eligible sibling and completes the original receipt. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void failedDelegationRecoversOnceOnAnEligibleSibling(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "team-recover", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity first = manager.create(owner, "RecoverOne").body().orElseThrow();
        CompanionEntity second = manager.create(owner, "RecoverTwo").body().orElseThrow();
        var firstSpot = h.absolutePos(new net.minecraft.core.BlockPos(3, 2, 3));
        first.snapTo(firstSpot.getX() + 0.5, 2, firstSpot.getZ() + 0.5, 0, 0);
        var secondSpot = h.absolutePos(new net.minecraft.core.BlockPos(12, 2, 12));
        second.snapTo(secondSpot.getX() + 0.5, 2, secondSpot.getZ() + 0.5, 0, 0);
        BlockPos block = new BlockPos(12, 2, 13);
        h.setBlock(block, Blocks.DIRT);
        JsonObject inner = new JsonObject();
        inner.addProperty("block", "minecraft:dirt");
        inner.addProperty("count", 1);
        inner.addProperty("radius", 4);
        ToolResult assigned =
                run(runtime, leader, "assign_task", assignArgs("RecoverOne", "mine_blocks", inner), owner);
        h.assertFalse(assigned.error(), assigned.content());
        TaskTrace.of(h, first.executionCoordinator(), first).succeedWhen(() -> {
            leader.executionCoordinator().tick();
            first.executionCoordinator().tick();
            second.executionCoordinator().tick();
            var report = runtime.coordination().teamReport(owner.getUUID()).orElse(null);
            if (report == null || !report.complete()) return;
            h.assertTrue(h.getBlockState(block).isAir(), "the recovered assignment actually mined the block");
            h.assertTrue(
                    second.executionCoordinator().queue().jobs().stream()
                            .anyMatch(job -> "mine_blocks".equals(job.tool())),
                    "the sibling received the recovered work");
        });
    }

    /** A shared objective settles its receipts while an overlapping crew order is active for the same owner. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void sharedObjectiveReceiptsSettleWhileACrewOrderRuns(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "team-overlap", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity gatherer =
                manager.create(owner, "OverlapGatherer").body().orElseThrow();
        CompanionEntity crafter = manager.create(owner, "OverlapCrafter").body().orElseThrow();
        CompanionEntity woodcutter = manager.create(owner, "OverlapWood").body().orElseThrow();
        gatherer.inventory().addItem(new ItemStack(Items.OAK_LOG, 2));
        crafter.inventory().addItem(new ItemStack(Items.OAK_PLANKS, 2));
        for (int y = 2; y <= 6; y++) {
            h.setBlock(new BlockPos(14, y, 14), Blocks.OAK_LOG);
        }
        var woodSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(12.0, 2, 12.0));
        woodcutter.teleportTo(woodSpot.x, woodSpot.y, woodSpot.z);
        JsonObject planks = new JsonObject();
        planks.addProperty("item", "minecraft:oak_planks");
        planks.addProperty("count", 4);
        JsonObject sticks = new JsonObject();
        sticks.addProperty("item", "minecraft:stick");
        sticks.addProperty("count", 4);
        h.assertTrue(
                runtime.coordination()
                        .startCrewOrder(
                                owner,
                                List.of(woodcutter),
                                new dev.friendai.agent.chat.TeamWorkload.Parsed(
                                        dev.friendai.agent.coordination.TeamAssignment.Workload.TREE_FELLING, "", 1)),
                "the crew order is active alongside the objective");
        h.assertTrue(
                runtime.coordination()
                        .startSharedObjective(
                                owner,
                                "overlapping planks then sticks",
                                List.of(
                                        new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                                                dev.friendai.agent.coordination.TeamObjective.Role.CRAFT,
                                                "craft oak planks",
                                                "OverlapGatherer",
                                                "craft_item",
                                                planks,
                                                -1,
                                                4),
                                        new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                                                dev.friendai.agent.coordination.TeamObjective.Role.CRAFT,
                                                "craft sticks after planks",
                                                "OverlapCrafter",
                                                "craft_item",
                                                sticks,
                                                0,
                                                4))),
                "the shared objective is admitted beside the crew order");
        boolean[] duplicate = {false};
        h.succeedWhen(() -> {
            leader.executionCoordinator().tick();
            gatherer.executionCoordinator().tick();
            crafter.executionCoordinator().tick();
            woodcutter.executionCoordinator().tick();
            var shared = runtime.coordination().sharedObjectiveBranches(owner.getUUID());
            if (!runtime.coordination().sharedObjectiveComplete(owner.getUUID())) return;
            h.assertTrue(
                    shared.stream()
                            .allMatch(branch ->
                                    branch.state() == dev.friendai.agent.coordination.TeamObjective.State.VERIFIED),
                    "both shared branches verified: " + shared);
            h.assertValueEqual(crafter.inventory().countItem(Items.STICK), 4, "the dependent branch crafted sticks");
            var crew = runtime.coordination().teamReport(owner.getUUID()).orElse(null);
            if (!duplicate[0]) {
                duplicate[0] = true;
                var first = shared.getFirst();
                // A repeated callback for the already-settled shared branch must not credit it again.
                runtime.coordination()
                        .onTeamJobFinished(
                                owner.getUUID(),
                                first.worker(),
                                first.jobId(),
                                TaskDisposition.SUCCESS,
                                java.util.Optional.empty());
                h.assertTrue(crew != null, "the crew order is still tracked beside the objective");
            }
            if (crew == null || !crew.complete()) return;
            h.assertTrue(crew.workers() >= 1, "the crew order credits its own receipt");
            h.assertValueEqual(
                    runtime.coordination().sharedObjectiveBranches(owner.getUUID()).stream()
                            .filter(branch ->
                                    branch.state() == dev.friendai.agent.coordination.TeamObjective.State.VERIFIED)
                            .count(),
                    2L,
                    "the duplicate callback does not reopen or double-credit a shared branch");
            runtime.coordination().stopSharedObjective(owner.getUUID());
        });
    }

    /** A partial shared-objective receipt reissues only the outstanding count and releases its dependent once. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void sharedObjectiveRetriesOnlyTheOutstandingRemainder(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "team-partial", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        manager.summon(owner);
        CompanionEntity miner = manager.create(owner, "PartialMiner").body().orElseThrow();
        CompanionEntity builder = manager.create(owner, "PartialBuilder").body().orElseThrow();
        JsonObject logs = new JsonObject();
        logs.addProperty("item", "minecraft:oak_log");
        logs.addProperty("count", 5);
        JsonObject wait = new JsonObject();
        wait.addProperty("seconds", 1);
        h.assertTrue(
                runtime.coordination()
                        .startSharedObjective(
                                owner,
                                "five logs then a dependent step",
                                List.of(
                                        new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                                                dev.friendai.agent.coordination.TeamObjective.Role.GATHER,
                                                "gather five oak logs",
                                                "PartialMiner",
                                                "obtain_item",
                                                logs,
                                                -1,
                                                5),
                                        new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                                                dev.friendai.agent.coordination.TeamObjective.Role.BUILD,
                                                "finish after the logs",
                                                "PartialBuilder",
                                                "wait",
                                                wait,
                                                0,
                                                0))),
                "the shared objective is admitted");
        var branches = runtime.coordination().sharedObjectiveBranches(owner.getUUID());
        long firstJob = branches.getFirst().jobId();
        h.assertTrue(firstJob > 0, "the gather branch has a job");
        var firstQueue = miner.executionCoordinator().queue();
        int[] stage = {0};
        long[] retryJob = {0};
        h.succeedWhen(() -> {
            if (stage[0] == 0) {
                firstQueue.finish(firstJob, "partial");
                runtime.coordination()
                        .onTeamJobFinished(
                                owner.getUUID(),
                                miner.companionId().orElseThrow(),
                                firstJob,
                                TaskDisposition.SUCCESS,
                                java.util.Optional.of(new dev.friendai.execution.TaskWorkResult(
                                        java.util.List.of(new dev.friendai.execution.TaskWorkResult.Line(
                                                "minecraft:oak_log",
                                                5,
                                                2,
                                                dev.friendai.execution.TaskWorkResult.Evidence.CARRIED)),
                                        "completed",
                                        "",
                                        "continue")));
                var partial = runtime.coordination()
                        .sharedObjectiveBranches(owner.getUUID())
                        .getFirst();
                h.assertValueEqual(partial.verified(), 2, "two of five logs are credited");
                h.assertFalse(partial.terminal(), "the branch remains outstanding");
                // Free the body from the test's manual completion so the autonomous retry can dispatch the rest.
                miner.executionCoordinator().cancelJob(firstJob, "test free worker");
                stage[0] = 1;
                h.assertTrue(false, "waiting for the outstanding branch retry");
            }
            miner.executionCoordinator().tick();
            builder.executionCoordinator().tick();
            runtime.coordination().tickTeams();
            if (stage[0] == 1) {
                var pending = firstQueue.jobs().stream()
                        .filter(job -> "obtain_item".equals(job.tool()) && !JobQueue.terminal(job))
                        .toList();
                if (pending.isEmpty()) {
                    h.assertTrue(
                            false,
                            "waiting for the remaining job: branches="
                                    + runtime.coordination().sharedObjectiveBranches(owner.getUUID())
                                    + " hasWork=" + miner.executionCoordinator().hasWork()
                                    + " jobs=" + firstQueue.jobs());
                    return;
                }
                retryJob[0] = pending.getFirst().id();
                h.assertValueEqual(
                        pending.getFirst().args().get("count").getAsInt(),
                        3,
                        "only the remaining three logs are requested");
                h.assertValueEqual(
                        builder.executionCoordinator().queue().jobs().stream()
                                .filter(job -> "wait".equals(job.tool()))
                                .count(),
                        0L,
                        "the dependent branch waits for the full count");
                firstQueue.finish(retryJob[0], "done");
                runtime.coordination()
                        .onTeamJobFinished(
                                owner.getUUID(),
                                miner.companionId().orElseThrow(),
                                retryJob[0],
                                TaskDisposition.SUCCESS,
                                java.util.Optional.of(new dev.friendai.execution.TaskWorkResult(
                                        java.util.List.of(new dev.friendai.execution.TaskWorkResult.Line(
                                                "minecraft:oak_log",
                                                3,
                                                3,
                                                dev.friendai.execution.TaskWorkResult.Evidence.CARRIED)),
                                        "completed",
                                        "",
                                        "continue")));
                stage[0] = 2;
                h.assertTrue(false, "waiting for the dependent branch");
            }
            if (stage[0] == 2) {
                var dependent = builder.executionCoordinator().queue().jobs().stream()
                        .filter(job -> "wait".equals(job.tool()))
                        .toList();
                if (dependent.isEmpty()) h.assertTrue(false, "waiting for the dependent branch");
                h.assertValueEqual(dependent.size(), 1, "the dependent branch dispatches exactly once");
                builder.executionCoordinator()
                        .queue()
                        .finish(dependent.getFirst().id(), "done");
                runtime.coordination()
                        .onTeamJobFinished(
                                owner.getUUID(),
                                builder.companionId().orElseThrow(),
                                dependent.getFirst().id(),
                                TaskDisposition.SUCCESS,
                                java.util.Optional.empty());
                stage[0] = 3;
                h.assertTrue(false, "waiting for completion");
            }
            if (!runtime.coordination().sharedObjectiveComplete(owner.getUUID())) {
                h.assertTrue(false, "waiting for completion");
                return;
            }
            runtime.coordination()
                    .onTeamJobFinished(
                            owner.getUUID(),
                            miner.companionId().orElseThrow(),
                            retryJob[0],
                            TaskDisposition.SUCCESS,
                            java.util.Optional.empty());
            h.assertValueEqual(
                    builder.executionCoordinator().queue().jobs().stream()
                            .filter(job -> "wait".equals(job.tool()))
                            .count(),
                    1L,
                    "a duplicate callback credits no extra job");
        });
    }

    /** A cancelled branch settles its dependents while an independent branch still runs and completes. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void sharedObjectiveCancellationSettlesDependentsButNotIndependentWork(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "team-settle", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        manager.summon(owner);
        CompanionEntity first = manager.create(owner, "SettleFirst").body().orElseThrow();
        CompanionEntity second = manager.create(owner, "SettleSecond").body().orElseThrow();
        CompanionEntity third = manager.create(owner, "SettleThird").body().orElseThrow();
        JsonObject logs = new JsonObject();
        logs.addProperty("item", "minecraft:oak_log");
        logs.addProperty("count", 2);
        JsonObject wait = new JsonObject();
        wait.addProperty("seconds", 1);
        h.assertTrue(
                runtime.coordination()
                        .startSharedObjective(
                                owner,
                                "cancel settles only dependents",
                                List.of(
                                        new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                                                dev.friendai.agent.coordination.TeamObjective.Role.GATHER,
                                                "gather logs",
                                                "SettleFirst",
                                                "obtain_item",
                                                logs,
                                                -1,
                                                2),
                                        new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                                                dev.friendai.agent.coordination.TeamObjective.Role.BUILD,
                                                "depends on logs",
                                                "SettleSecond",
                                                "wait",
                                                wait,
                                                0,
                                                0),
                                        new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                                                dev.friendai.agent.coordination.TeamObjective.Role.BUILD,
                                                "independent work",
                                                "SettleThird",
                                                "wait",
                                                wait,
                                                -1,
                                                0))),
                "the three-branch objective is admitted");
        var branches = runtime.coordination().sharedObjectiveBranches(owner.getUUID());
        long firstJob = branches.getFirst().jobId();
        first.executionCoordinator().cancelJob(firstJob, "owner refused");
        var after = runtime.coordination().sharedObjectiveBranches(owner.getUUID());
        h.assertValueEqual(
                after.getFirst().state(),
                dev.friendai.agent.coordination.TeamObjective.State.CANCELLED,
                "the cancelled branch settles terminally");
        h.assertValueEqual(
                after.get(1).state(),
                dev.friendai.agent.coordination.TeamObjective.State.CANCELLED,
                "its dependent settles with a visible blocker: " + after.get(1));
        h.assertTrue(
                after.get(1).blocker().contains("prerequisite"), after.get(1).blocker());
        var independent = third.executionCoordinator().queue().jobs().stream()
                .filter(job -> "wait".equals(job.tool()))
                .toList();
        h.assertValueEqual(independent.size(), 1, "the independent branch still runs");
        third.executionCoordinator().cancelJob(independent.getFirst().id(), "test independent receipt");
        runtime.coordination()
                .onTeamJobFinished(
                        owner.getUUID(),
                        third.companionId().orElseThrow(),
                        independent.getFirst().id(),
                        TaskDisposition.SUCCESS,
                        java.util.Optional.empty());
        var finalBranches = runtime.coordination().sharedObjectiveBranches(owner.getUUID());
        h.assertTrue(
                finalBranches.isEmpty() || finalBranches.stream().allMatch(branch -> branch.terminal()),
                "the objective settles without leaving work hanging: " + finalBranches);
        h.assertFalse(runtime.coordination().hasRunningSharedObjective(owner.getUUID()), "the run left the live map");
        h.succeed();
    }

    /** A crew order larger than one wave issues the left-over target automatically when its worker frees up. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void crewOrderIssuesFurtherWavesUntilTheOriginalQuantityIsDone(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "team-waves", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity worker = manager.summon(owner);
        BlockPos first = new BlockPos(5, 2, 5);
        BlockPos second = new BlockPos(9, 2, 10);
        ReservedWorkRestartFixtures.oak(h, first);
        ReservedWorkRestartFixtures.oak(h, second);
        h.assertTrue(
                runtime.coordination()
                        .startCrewOrder(
                                owner,
                                List.of(worker),
                                new dev.friendai.agent.chat.TeamWorkload.Parsed(
                                        dev.friendai.agent.coordination.TeamAssignment.Workload.TREE_FELLING, "", 2)),
                "the two-tree crew order is admitted");
        TaskTrace.of(h, worker.executionCoordinator(), worker).succeedWhen(() -> {
            worker.executionCoordinator().tick();
            var report = runtime.coordination().teamReport(owner.getUUID()).orElse(null);
            if (report == null || !report.complete()) return;
            h.assertTrue(
                    h.getBlockState(first).isAir() && h.getBlockState(second).isAir(), "both waves felled their trees");
            h.assertTrue(report.workers() >= 1, "the worker's receipts stay counted once");
        });
    }

    /** An under-equipped worker declines before admission and the equipped sibling receives the job once. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void assignmentReadinessRefusesAnUnpreparedWorkerBeforeQueueing(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "team-ready", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity unprepared = manager.create(owner, "Unprepared").body().orElseThrow();
        CompanionEntity prepared = manager.create(owner, "Prepared").body().orElseThrow();
        prepared.inventory().addItem(new ItemStack(Items.STONE_PICKAXE));
        BlockPos stone = new BlockPos(6, 2, 6);
        h.setBlock(stone, Blocks.STONE);
        h.assertTrue(
                GameTestSupport.observeVisible(h, prepared, h.absolutePos(stone)),
                "the equipped worker can see the stone");
        JsonObject inner = new JsonObject();
        inner.addProperty("block", "minecraft:stone");
        inner.addProperty("count", 1);
        inner.addProperty("radius", 6);
        ToolResult refused = run(runtime, leader, "assign_task", assignArgs("Unprepared", "mine_blocks", inner), owner);
        h.assertTrue(refused.error(), "the under-equipped worker is refused before admission");
        h.assertTrue(
                refused.content().contains("pickaxe") || refused.content().contains("tool"),
                "the refusal names the missing prerequisite: " + refused.content());
        h.assertFalse(
                unprepared.executionCoordinator().queue().jobs().stream()
                        .anyMatch(job -> "mine_blocks".equals(job.tool())),
                "nothing was queued on the unprepared worker");
        ToolResult accepted = run(runtime, leader, "assign_task", assignArgs("Prepared", "mine_blocks", inner), owner);
        h.assertFalse(accepted.error(), "the equipped worker accepts: " + accepted.content());
        h.assertValueEqual(
                prepared.executionCoordinator().queue().jobs().stream()
                        .filter(job -> "mine_blocks".equals(job.tool()))
                        .count(),
                1L,
                "the accepted job is queued exactly once");
        h.succeed();
    }

    /** Verified work experience stored for one sibling softly prefers it over an equally equipped sibling. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void verifiedExperiencePrefersAnOtherwiseEqualSiblingForMining(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "team-experience", 2, 2, 2, true)
                .player();
        var config = dev.friendai.infrastructure.config.ServerConfig.defaults();
        config.tasks.treeSearchRadius = 8;
        runtime.applyConfig(config);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity fresh = manager.summon(owner);
        CompanionEntity experienced =
                manager.create(owner, "Experienced").body().orElseThrow();
        var experiencedId = experienced.companionId().orElseThrow();
        var book = runtime.memory().book(owner.getUUID());
        var trained = dev.friendai.agent.coordination.WorkExperience.EMPTY;
        for (int i = 0; i < 4; i++) {
            trained = dev.friendai.agent.coordination.WorkExperience.credit(trained, "mine_blocks", 3);
        }
        book.setCompanionExperience(experiencedId, trained);
        BlockPos dirt = new BlockPos(5, 2, 5);
        h.setBlock(dirt, Blocks.DIRT);
        h.assertTrue(
                runtime.coordination()
                        .startCrewOrder(
                                owner,
                                List.of(fresh, experienced),
                                new dev.friendai.agent.chat.TeamWorkload.Parsed(
                                        dev.friendai.agent.coordination.TeamAssignment.Workload.BLOCK_MINING,
                                        "minecraft:dirt",
                                        1)),
                "the one-block crew order is admitted");
        TaskTrace.of(h, fresh.executionCoordinator(), fresh).succeedWhen(() -> {
            fresh.executionCoordinator().tick();
            experienced.executionCoordinator().tick();
            var report = runtime.coordination().teamReport(owner.getUUID()).orElse(null);
            if (report == null || !report.complete()) return;
            var outcomes = runtime.coordination().teamOutcomes(owner.getUUID());
            h.assertTrue(!outcomes.isEmpty(), "a verified receipt exists");
            h.assertValueEqual(
                    outcomes.getFirst().ref().worker(),
                    experiencedId,
                    "the experienced sibling is preferred for an equal mining job");
            h.assertTrue(h.getBlockState(dirt).isAir(), "the block was actually mined");
        });
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aWorkerWithoutAProviderStaysSilentWithoutACannedAcknowledgement(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "assign-fallback", 2, 2, 2, true);
        ServerPlayer owner = ownerOnline.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity worker = manager.create(owner, "Second").body().orElseThrow();
        h.setBlock(new BlockPos(5, 2, 5), Blocks.BIRCH_LOG);
        boolean[] tried = {false};
        runtime.sessions().setGatewayOverride(worker.companionId().orElseThrow(), (system, messages, tools) -> {
            tried[0] = true;
            return CompletableFuture.failedFuture(new IllegalStateException("no provider configured"));
        });
        var connections = runtime.protocolConnections();
        connections.negotiateForTest(owner, dev.friendai.protocol.ProtocolCapabilities.friendai());
        List<byte[]> speechFrames = java.util.Collections.synchronizedList(new ArrayList<>());
        connections.setViewSenderForTest((player, frame) -> speechFrames.add(frame));
        List<net.minecraft.network.chat.Component> seen = new ArrayList<>();
        try {
            JsonObject inner = new JsonObject();
            inner.addProperty("block", "minecraft:birch_log");
            inner.addProperty("count", 1);
            ToolResult assigned =
                    run(runtime, leader, "assign_task", assignArgs("Second", "mine_blocks", inner), owner);
            h.assertFalse(assigned.error(), assigned.content());
            h.succeedWhen(() -> {
                leader.executionCoordinator().tick();
                worker.executionCoordinator().tick();
                ownerOnline.channel().flushOutbound();
                seen.addAll(ownerOnline.drainSystemMessages());
                h.assertTrue(tried[0], "waiting for the worker's live assignment turn");
                h.assertFalse(
                        seen.stream()
                                .anyMatch(message -> hasKey(message, "friendai.team.assignment_accepted")
                                        || hasKey(message, "friendai.team.assignment_request")),
                        "no canned team acknowledgement or request is substituted: " + seen);
                synchronized (speechFrames) {
                    for (byte[] frame : speechFrames) {
                        var decoded = dev.friendai.protocol.speech.CompanionTextSpeechProtocolViewCodec.decode(frame);
                        h.assertFalse(
                                decoded
                                                instanceof
                                                dev.friendai.protocol.DecodeResult.Valid<
                                                                dev.friendai.protocol.ProtocolView<
                                                                        dev.friendai.protocol.speech
                                                                                .CompanionTextSpeechView>>
                                                        valid
                                        && valid.value()
                                                .value()
                                                .message()
                                                .key()
                                                .startsWith("friendai.team.assignment_"),
                                "no localized canned speech view is sent");
                    }
                }
                h.assertTrue(
                        worker.executionCoordinator().queue().jobs().stream()
                                .anyMatch(job -> "mine_blocks".equals(job.tool())),
                        "the job is still queued unchanged");
            });
        } finally {
            connections.setViewSenderForTest(null);
        }
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aNonDivisibleCrewOrderReachesTheLeaderAsOneOwnerLine(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "crew-handoff", 2, 2, 2, true);
        ServerPlayer owner = ownerOnline.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity sibling = manager.create(owner, "Second").body().orElseThrow();
        List<List<Message>> prompts = java.util.Collections.synchronizedList(new ArrayList<>());
        runtime.sessions().setGatewayOverride(leader.companionId().orElseThrow(), (system, messages, tools) -> {
            prompts.add(new ArrayList<>(messages));
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        runtime.sessions()
                .setGatewayOverride(
                        sibling.companionId().orElseThrow(),
                        (system, messages, tools) -> CompletableFuture.completedFuture(
                                new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0))));

        ChatRouter.onChat(runtime, owner, "everyone craft stone tools");
        ChatRouter.onChat(runtime, owner, "everyone craft stone tools");

        h.succeedWhen(() -> {
            synchronized (prompts) {
                if (prompts.isEmpty()) return;
                h.assertValueEqual(
                        1, prompts.size(), "a repeated relay of the same owner order must not start two turns");
                h.assertTrue(
                        prompts.getFirst().stream()
                                .anyMatch(message -> message.text().contains("craft stone tools")),
                        "the leader reads the authenticated owner request verbatim");
            }
            ownerOnline.channel().flushOutbound();
            List<net.minecraft.network.chat.Component> seen = new ArrayList<>(ownerOnline.drainSystemMessages());
            h.assertTrue(
                    seen.stream().anyMatch(message -> hasKey(message, "friendai.team.handed_off")),
                    "the owner hears that the coordinator took the order: " + seen);
            h.assertTrue(
                    sibling.executionCoordinator().queue().jobs().isEmpty(),
                    "no plain chat relay queues a duplicate task on a sibling");
        });
    }

    /** A persistent site blocker is not blindly replayed by another body during delegated recovery. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void aPersistentDelegatedSiteBlockerIsNotReplayedOnASibling(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "team-persistent", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity first = manager.create(owner, "BuilderOne").body().orElseThrow();
        CompanionEntity second = manager.create(owner, "BuilderTwo").body().orElseThrow();
        BlockPos site = new BlockPos(5, 2, 5);
        h.setBlock(site, Blocks.CHEST);
        JsonObject inner = new JsonObject();
        inner.addProperty("generator", "{\"type\":\"platform\",\"width\":3,\"depth\":3,\"block\":\"minecraft:stone\"}");
        BlockPos absolute = h.absolutePos(site);
        inner.addProperty("x", absolute.getX());
        inner.addProperty("y", absolute.getY());
        inner.addProperty("z", absolute.getZ());
        inner.addProperty("clear_site", true);
        ToolResult assigned =
                run(runtime, leader, "assign_task", assignArgs("BuilderOne", "build_structure", inner), owner);
        h.assertFalse(assigned.error(), "the delegated build starts: " + assigned.content());
        h.succeedWhen(() -> {
            leader.executionCoordinator().tick();
            first.executionCoordinator().tick();
            second.executionCoordinator().tick();
            var report = runtime.coordination().teamReport(owner.getUUID()).orElse(null);
            if (report == null || report.blocked() == 0) return;
            h.assertTrue(h.getBlockState(site).is(Blocks.CHEST), "the obstructing player block is preserved");
            h.assertTrue(
                    second.executionCoordinator().queue().jobs().stream()
                            .noneMatch(job -> "build_structure".equals(job.tool())),
                    "the same persistent site blocker is not replayed on a sibling");
            h.assertTrue(
                    runtime.coordination().teamOutcomes(owner.getUUID()).stream()
                            .anyMatch(outcome ->
                                    outcome.blocked() && !outcome.blocker().isBlank()),
                    "the blocked original branch keeps its concrete reason");
        });
    }

    /** A teammate request preempts a donor's autonomous free-time plan and completes the physical handover. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void aTeammateRequestPreemptsADonorFreeTimePlan(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "team-request-preempt", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity donor = manager.summon(owner);
        CompanionEntity receiver = manager.create(owner, "Receiver").body().orElseThrow();
        var donorSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(4.0, 2, 4.0));
        donor.teleportTo(donorSpot.x, donorSpot.y, donorSpot.z);
        var receiverSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(7.0, 2, 4.0));
        receiver.teleportTo(receiverSpot.x, receiverSpot.y, receiverSpot.z);
        donor.inventory().addItem(new ItemStack(Items.JUNGLE_LOG, 5));
        long plan = busyPlan(h, runtime, donor, owner.getUUID(), true);
        h.assertTrue(
                planStatus(donor, plan) == dev.friendai.execution.queue.PlanStatus.ACTIVE,
                "the donor's free-time plan is running before the request");
        JsonObject args = new JsonObject();
        args.addProperty("name", donor.getName().getString());
        args.addProperty("item", "minecraft:jungle_log");
        args.addProperty("count", 3);
        ToolResult requested = run(runtime, receiver, "request_team_item", args, owner);
        h.assertFalse(requested.error(), "the request preempts free time: " + requested.content());
        h.assertTrue(
                planStatus(donor, plan) != dev.friendai.execution.queue.PlanStatus.ACTIVE,
                "the donor's autonomous plan was stopped for the handoff");
        var matcher = dev.friendai.task.inventory.ItemMatcher.parse("minecraft:jungle_log")
                .orElseThrow();
        TaskTrace.of(h, donor.executionCoordinator(), donor).succeedWhen(() -> {
            donor.executionCoordinator().tick();
            receiver.executionCoordinator().tick();
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(receiver.inventory(), matcher),
                    3,
                    "the requester picked up the exact amount");
        });
    }

    /** Owner-ordered donor work is not preempted: the refusal names the blocking task or plan. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aTeammateRequestNamesOwnerOrderedBlocker(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "team-request-blocker", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity donor = manager.summon(owner);
        CompanionEntity receiver = manager.create(owner, "Receiver").body().orElseThrow();
        donor.inventory().addItem(new ItemStack(Items.JUNGLE_LOG, 5));
        long ownerPlan = busyPlan(h, runtime, donor, owner.getUUID(), false);
        JsonObject args = new JsonObject();
        args.addProperty("name", donor.getName().getString());
        args.addProperty("item", "minecraft:jungle_log");
        args.addProperty("count", 3);
        ToolResult refused = run(runtime, receiver, "request_team_item", args, owner);
        h.assertTrue(refused.error(), "owner-ordered work is protected");
        h.assertTrue(refused.content().contains("donor_busy"), refused.content());
        h.assertTrue(
                refused.content().contains("busy with task")
                        || refused.content().contains("busy with plan #"),
                "the refusal names the blocker: " + refused.content());
        h.assertTrue(refused.content().contains("retry"), "the refusal gives a retry hint: " + refused.content());
        h.assertTrue(
                planStatus(donor, ownerPlan) == dev.friendai.execution.queue.PlanStatus.ACTIVE,
                "the owner's plan stays active");
        h.succeed();
    }

    /** The leader's assignment preempts a teammate's free-time plan and names an owner-ordered blocker. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aLeaderAssignmentPreemptsFreeTimeAndNamesOwnerWork(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "team-assign-preempt", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity worker = manager.create(owner, "Worker").body().orElseThrow();
        long freePlan = busyPlan(h, runtime, worker, owner.getUUID(), true);
        runtime.sessions()
                .setGatewayOverride(
                        worker.companionId().orElseThrow(),
                        (system, messages, tools) -> workerAck(leader.getName().getString(), "taking the wait."));
        JsonObject args = new JsonObject();
        args.addProperty("seconds", 1);
        ToolResult assigned = run(runtime, leader, "assign_task", assignArgs("Worker", "wait", args), owner);
        h.assertFalse(assigned.error(), "the leader's assignment preempts free time: " + assigned.content());
        h.assertTrue(
                planStatus(worker, freePlan) != dev.friendai.execution.queue.PlanStatus.ACTIVE,
                "the worker's autonomous plan is stopped for the assignment");

        // An owner-ordered plan stays protected and the refusal names it.
        long ownerPlan = busyPlan(h, runtime, worker, owner.getUUID(), false);
        ToolResult refused = run(runtime, leader, "assign_task", assignArgs("Worker", "wait", args), owner);
        h.assertTrue(refused.error(), "an owner-ordered plan is not preempted");
        h.assertTrue(
                refused.content().contains("busy with task")
                        || refused.content().contains("busy with plan #"),
                "the refusal names the blocking work: " + refused.content());
        h.assertTrue(
                planStatus(worker, ownerPlan) == dev.friendai.execution.queue.PlanStatus.ACTIVE,
                "the owner's plan stays active");
        h.succeed();
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void aTeammateRequestReceivesTheExactDroppedStackNormally(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "team-request", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity donor = manager.summon(owner);
        CompanionEntity receiver = manager.create(owner, "Receiver").body().orElseThrow();
        var donorSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(4.0, 2, 4.0));
        donor.teleportTo(donorSpot.x, donorSpot.y, donorSpot.z);
        var receiverSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(7.0, 2, 4.0));
        receiver.teleportTo(receiverSpot.x, receiverSpot.y, receiverSpot.z);
        donor.inventory().addItem(new ItemStack(Items.JUNGLE_LOG, 5));
        JsonObject args = new JsonObject();
        args.addProperty("name", donor.getName().getString());
        args.addProperty("item", "minecraft:jungle_log");
        args.addProperty("count", 3);
        ToolResult requested = run(runtime, receiver, "request_team_item", args, owner);
        h.assertFalse(requested.error(), requested.content());
        var matcher = dev.friendai.task.inventory.ItemMatcher.parse("minecraft:jungle_log")
                .orElseThrow();
        h.assertValueEqual(
                dev.friendai.task.inventory.InventoryOps.count(receiver.inventory(), matcher),
                0,
                "a request does not move items immediately");
        boolean[] sawDrop = {false};
        TaskTrace.of(h, donor.executionCoordinator(), donor).succeedWhen(() -> {
            donor.executionCoordinator().tick();
            receiver.executionCoordinator().tick();
            sawDrop[0] |= !h.getLevel()
                    .getEntitiesOfClass(
                            net.minecraft.world.entity.item.ItemEntity.class,
                            donor.getBoundingBox().inflate(10),
                            entity -> entity.getItem().is(Items.JUNGLE_LOG))
                    .isEmpty();
            h.assertTrue(sawDrop[0], "the donor physically tossed the stack");
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(receiver.inventory(), matcher),
                    3,
                    "the requester picked up the exact amount");
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(donor.inventory(), matcher),
                    2,
                    "the donor kept the remainder");
        });
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void leaderSplitsOwnerDeliveryOrderAcrossIdleTeammate(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "team-split-order", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        var second = manager.create(owner, "Second");
        h.assertTrue(
                second.created(),
                "a second companion is admitted: " + second.reason().orElse("ok"));
        CompanionEntity sibling = second.body().orElseThrow();
        leader.inventory().setItem(0, new ItemStack(Items.BIRCH_LOG, 1));
        sibling.inventory().setItem(0, new ItemStack(Items.JUNGLE_LOG, 1));

        JsonArray items = new JsonArray();
        for (String item : List.of("minecraft:birch_log", "minecraft:jungle_log")) {
            JsonObject entry = new JsonObject();
            entry.addProperty("item", item);
            entry.addProperty("count", 1);
            items.add(entry);
        }
        JsonObject batch = new JsonObject();
        batch.add("items", items);
        batch.addProperty("use_containers", false);
        batch.addProperty("explore", false);
        batch.addProperty("scope", "local");
        JsonArray steps = new JsonArray();
        steps.add(step("obtain_items", batch));
        for (String item : List.of("minecraft:birch_log", "minecraft:jungle_log")) {
            JsonObject give = new JsonObject();
            give.addProperty("item", item);
            give.addProperty("count", 1);
            give.addProperty("strict", true);
            steps.add(step("give_items", give));
        }
        JsonObject args = new JsonObject();
        args.addProperty("goal", "two logs for the owner");
        args.add("steps", steps);
        java.util.Set<Long> leaderPlansBefore = new java.util.HashSet<>();
        for (var plan : leader.executionCoordinator().queue().plans()) leaderPlansBefore.add(plan.id());

        ToolResult queued = run(runtime, leader, "queue_add", args, owner);

        h.assertFalse(queued.error(), "the leader queues the order: " + queued.content());
        long leaderPlan = leader.executionCoordinator().queue().plans().stream()
                .map(plan -> plan.id())
                .filter(id -> !leaderPlansBefore.contains(id))
                .findFirst()
                .orElseThrow();
        var leaderRecord =
                leader.executionCoordinator().queue().plan(leaderPlan).orElseThrow();
        h.assertValueEqual(
                leaderRecord.definition().nodes().size(), 2, "the leader keeps only its own share and delivery");
        List<Job> leaderJobs = leader.executionCoordinator().queue().jobsOfPlan(leaderPlan);
        Job leaderObtain = leaderJobs.stream()
                .filter(job -> "obtain_items".equals(job.tool()))
                .findFirst()
                .orElseThrow();
        h.assertValueEqual(
                leaderObtain.args().getAsJsonArray("items").size(), 1, "one owner share stayed with the leader");
        h.assertValueEqual(
                sibling.executionCoordinator().queue().plans().size(),
                1,
                "the idle teammate got an ordinary plan of its own");
        long siblingPlan =
                sibling.executionCoordinator().queue().plans().getFirst().id();
        List<Job> siblingJobs = sibling.executionCoordinator().queue().jobsOfPlan(siblingPlan);
        h.assertValueEqual(siblingJobs.size(), 2, "the teammate obtains its share and hands it to the owner");
        h.assertTrue(
                siblingJobs.stream().allMatch(job -> !job.team().isBlank()),
                "the teammate jobs carry the shared team token");
        String summary = runtime.coordination().teamSummary(owner.getUUID());
        h.assertTrue(summary.contains("Active team plan"), "the leader sees the active team plan: " + summary);
        h.assertTrue(summary.contains("Second working"), "the active worker is named: " + summary);

        TaskTrace.of(h, leader.executionCoordinator(), leader).succeedWhen(() -> {
            leader.executionCoordinator().tick();
            sibling.executionCoordinator().tick();
            for (ItemEntity drop :
                    h.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(owner.blockPosition()).inflate(32))) {
                if (drop.getItem().is(Items.BIRCH_LOG) || drop.getItem().is(Items.JUNGLE_LOG)) {
                    drop.setPickUpDelay(0);
                    drop.playerTouch(owner);
                }
            }
            boolean delivered = owner.getInventory().countItem(Items.BIRCH_LOG) == 1
                    && owner.getInventory().countItem(Items.JUNGLE_LOG) == 1;
            boolean settled = runtime.coordination()
                    .teamReport(owner.getUUID())
                    .map(report -> report.complete())
                    .orElse(false);
            boolean archived = leader.executionCoordinator().queue().plans().isEmpty()
                    && sibling.executionCoordinator().queue().plans().isEmpty();
            if (!delivered || !settled || !archived) return;
            h.assertValueEqual(leader.inventory().countItem(Items.BIRCH_LOG), 0, "the leader handed its share over");
            h.assertValueEqual(
                    sibling.inventory().countItem(Items.JUNGLE_LOG), 0, "the teammate handed its share over");
            h.assertTrue(
                    leader.delivered().entries().stream()
                            .anyMatch(entry -> entry.itemId().equals("minecraft:jungle_log") && entry.count() == 1),
                    "the teammate delivery is mirrored into the leader's evidence");
        });
    }

    private static JsonObject step(String tool, JsonObject args) {
        JsonObject step = new JsonObject();
        step.addProperty("tool", tool);
        step.addProperty("args", args.toString());
        return step;
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void aSharedObjectiveAdmitsADependentBranchAfterVerifiedProgress(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "team-objective", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        manager.summon(owner);
        CompanionEntity gatherer = manager.create(owner, "Gatherer").body().orElseThrow();
        CompanionEntity crafter = manager.create(owner, "Crafter").body().orElseThrow();
        CompanionEntity builder = manager.create(owner, "Builder").body().orElseThrow();
        gatherer.inventory().addItem(new ItemStack(Items.OAK_LOG, 2));
        crafter.inventory().addItem(new ItemStack(Items.OAK_PLANKS, 2));
        builder.inventory().addItem(new ItemStack(Items.COBBLESTONE, 4));
        var builderSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(7.0, 2, 8.0));
        builder.teleportTo(builderSpot.x, builderSpot.y, builderSpot.z);
        BlockPos site = h.absolutePos(new BlockPos(8, 2, 8));
        JsonObject platform = new JsonObject();
        platform.addProperty(
                "generator", "{\"type\":\"platform\",\"width\":2,\"depth\":2,\"block\":\"minecraft:cobblestone\"}");
        platform.addProperty("x", site.getX());
        platform.addProperty("y", site.getY());
        platform.addProperty("z", site.getZ());
        platform.addProperty("clear_site", true);
        JsonObject planks = new JsonObject();
        planks.addProperty("item", "minecraft:oak_planks");
        planks.addProperty("count", 4);
        JsonObject sticks = new JsonObject();
        sticks.addProperty("item", "minecraft:stick");
        sticks.addProperty("count", 4);
        boolean started = runtime.coordination()
                .startSharedObjective(
                        owner,
                        "turn logs into planks, then sticks",
                        List.of(
                                new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                                        dev.friendai.agent.coordination.TeamObjective.Role.CRAFT,
                                        "craft oak planks",
                                        "Gatherer",
                                        "craft_item",
                                        planks,
                                        -1,
                                        4),
                                new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                                        dev.friendai.agent.coordination.TeamObjective.Role.CRAFT,
                                        "craft sticks after planks",
                                        "Crafter",
                                        "craft_item",
                                        sticks,
                                        0,
                                        4),
                                new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                                        dev.friendai.agent.coordination.TeamObjective.Role.BUILD,
                                        "build a small floor after the sticks",
                                        "Builder",
                                        "build_structure",
                                        platform,
                                        1,
                                        4)));
        h.assertTrue(started, "the shared objective is admitted");
        var branches = runtime.coordination().sharedObjectiveBranches(owner.getUUID());
        h.assertValueEqual(3, branches.size(), "all complementary branches are present");
        h.assertTrue(
                branches.getFirst().worker() != null
                        && branches.getFirst().state() == dev.friendai.agent.coordination.TeamObjective.State.ADMITTED,
                "the independent branch is admitted immediately");
        h.assertTrue(
                branches.get(1).state() != dev.friendai.agent.coordination.TeamObjective.State.ADMITTED,
                "the dependent branch waits for its prerequisite");
        h.succeedWhen(() -> {
            gatherer.executionCoordinator().tick();
            crafter.executionCoordinator().tick();
            builder.executionCoordinator().tick();
            if (!runtime.coordination().sharedObjectiveComplete(owner.getUUID())) return;
            for (int dx = 0; dx <= 1; dx++) {
                for (int dz = 0; dz <= 1; dz++) {
                    h.assertTrue(
                            h.getLevel().getBlockState(site.offset(dx, 0, dz)).is(Blocks.COBBLESTONE),
                            "the dependent build placed its real block at " + dx + "," + dz);
                }
            }
            h.assertValueEqual(gatherer.inventory().countItem(Items.OAK_LOG), 0, "logs were consumed");
            h.assertValueEqual(gatherer.inventory().countItem(Items.OAK_PLANKS), 4, "planks were crafted once");
            h.assertValueEqual(
                    crafter.inventory().countItem(Items.STICK),
                    4,
                    "the dependent branch crafted its real sticks after the prerequisite verified");
            h.assertValueEqual(
                    crafter.inventory().countItem(Items.OAK_PLANKS), 0, "the dependent branch consumed its planks");
        });
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void aCompletedSharedObjectiveAdmitsTheNextOne(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "team-objective-next", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        manager.summon(owner);
        CompanionEntity gatherer = manager.create(owner, "Gatherer").body().orElseThrow();
        gatherer.inventory().addItem(new ItemStack(Items.OAK_LOG, 2));
        JsonObject planks = new JsonObject();
        planks.addProperty("item", "minecraft:oak_planks");
        planks.addProperty("count", 4);
        var branch = new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                dev.friendai.agent.coordination.TeamObjective.Role.CRAFT,
                "craft oak planks",
                "Gatherer",
                "craft_item",
                planks,
                -1,
                4);
        h.assertTrue(
                runtime.coordination().startSharedObjective(owner, "first planks objective", List.of(branch)),
                "the first objective is admitted");
        boolean[] restarted = {false};
        h.succeedWhen(() -> {
            gatherer.executionCoordinator().tick();
            if (!restarted[0]) {
                if (!runtime.coordination().sharedObjectiveComplete(owner.getUUID())) {
                    h.assertTrue(false, "waiting for the first objective to complete");
                }
                h.assertTrue(
                        runtime.coordination().startSharedObjective(owner, "second planks objective", List.of(branch)),
                        "a completed shared objective must free its owner for the next one");
                restarted[0] = true;
            }
            h.assertTrue(
                    runtime.coordination()
                                    .sharedObjectiveBranches(owner.getUUID())
                                    .size()
                            == 1,
                    "the second objective is the live one");
            runtime.coordination().stopSharedObjective(owner.getUUID());
        });
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void aCraftBranchIsCreditedFromItsRealReceipt(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity crafter = h.spawn(FriendaiEntities.COMPANION, 2, 3, 2);
        crafter.inventory().addItem(new ItemStack(Items.OAK_LOG, 8));
        ExecutionCoordinator runner = new ExecutionCoordinator(crafter, () -> 300, () -> false);
        var crafterTask = new dev.friendai.features.crafting.minecraft.task.CraftTask(
                "minecraft:oak_planks", 8, dev.friendai.features.crafting.StationPolicy.AUTO);
        boolean[] done = {false};
        runner.setEventSink(new TaskEventSink() {
            @Override
            public void onFinished(int id, String toolName, TaskStatus status, String summary) {
                done[0] = true;
            }

            @Override
            public void onCancelled(int id, String toolName, String reason) {}
        });
        runner.start(crafterTask, "craft_item");
        h.succeedWhen(() -> {
            runner.tick();
            if (!done[0]) return;
            h.assertValueEqual(crafter.inventory().countItem(Items.OAK_PLANKS), 8, "the recipe produced its planks");
            var receipt = crafterTask.workResult().orElseThrow(() -> new AssertionError("a craft reports a receipt"));
            var evidence = dev.friendai.execution.BranchEvidence.of(
                    dev.friendai.agent.coordination.TeamObjective.Role.CRAFT,
                    8,
                    "craft_item",
                    "minecraft:oak_planks",
                    true,
                    java.util.Optional.of(receipt));
            h.assertValueEqual(
                    dev.friendai.execution.BranchEvidence.Verdict.COMPLETE,
                    evidence.verdict(),
                    "a real craft proves the requested planks: " + receipt.compact());
            h.assertValueEqual(8, evidence.verified(), "the receipt measures the crafted count");
        });
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void anAlreadyHeldItemCraftsNothingAndIsNotCredited(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity crafter = h.spawn(FriendaiEntities.COMPANION, 2, 3, 2);
        // Enough planks are carried, so the craft finishes without producing anything.
        crafter.inventory().addItem(new ItemStack(Items.OAK_PLANKS, 8));
        ExecutionCoordinator runner = new ExecutionCoordinator(crafter, () -> 300, () -> false);
        var crafterTask = new dev.friendai.features.crafting.minecraft.task.CraftTask(
                "minecraft:oak_planks", 8, dev.friendai.features.crafting.StationPolicy.AUTO);
        boolean[] done = {false};
        runner.setEventSink(new TaskEventSink() {
            @Override
            public void onFinished(int id, String toolName, TaskStatus status, String summary) {
                done[0] = true;
            }

            @Override
            public void onCancelled(int id, String toolName, String reason) {}
        });
        runner.start(crafterTask, "craft_item");
        h.succeedWhen(() -> {
            runner.tick();
            if (!done[0]) return;
            var receipt = crafterTask.workResult().orElseThrow(() -> new AssertionError("a craft reports a receipt"));
            var evidence = dev.friendai.execution.BranchEvidence.of(
                    dev.friendai.agent.coordination.TeamObjective.Role.CRAFT,
                    8,
                    "craft_item",
                    "minecraft:oak_planks",
                    true,
                    java.util.Optional.of(receipt));
            h.assertValueEqual(
                    dev.friendai.execution.BranchEvidence.Verdict.NO_EVIDENCE,
                    evidence.verdict(),
                    "carrying the item is not crafting it: " + receipt.compact());
            h.assertValueEqual(0, evidence.verified(), "no requested quantity is credited without real work");
        });
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void theLeaderTellsOneTeammatePerStepInItsOwnTurn(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "team-staged", 2, 2, 2, true);
        ServerPlayer owner = ownerOnline.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity second = manager.create(owner, "Second").body().orElseThrow();
        CompanionEntity third = manager.create(owner, "Third").body().orElseThrow();
        BlockPos firstTarget = new BlockPos(6, 2, 6);
        BlockPos secondTarget = new BlockPos(8, 2, 6);
        h.setBlock(firstTarget, Blocks.BIRCH_LOG);
        h.setBlock(secondTarget, Blocks.JUNGLE_LOG);

        JsonObject birch = new JsonObject();
        birch.addProperty("block", "minecraft:birch_log");
        birch.addProperty("count", 1);
        JsonObject jungle = new JsonObject();
        jungle.addProperty("block", "minecraft:jungle_log");
        jungle.addProperty("count", 1);
        JsonObject firstAssign = assignArgs("Second", "mine_blocks", birch);
        firstAssign.addProperty("message", "Second, take the birch log.");
        JsonObject secondAssign = assignArgs("Third", "mine_blocks", jungle);
        secondAssign.addProperty("message", "Third, take the jungle log.");
        int[] requests = {0};
        runtime.sessions().setGatewayOverride(leader.companionId().orElseThrow(), (system, messages, tools) -> {
            requests[0]++;
            if (requests[0] == 1) {
                return CompletableFuture.completedFuture(new LlmResponse(
                        "I'll hand the logs out one at a time.",
                        List.of(new ToolCall("a1", "assign_task", firstAssign, firstAssign.toString(), null)),
                        StopReason.TOOL_USE,
                        new Usage(0, 0)));
            }
            if (requests[0] == 2) {
                return CompletableFuture.completedFuture(new LlmResponse(
                        "Second has the birch log; now Third.",
                        List.of(new ToolCall("a2", "assign_task", secondAssign, secondAssign.toString(), null)),
                        StopReason.TOOL_USE,
                        new Usage(0, 0)));
            }
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        runtime.sessions()
                .setGatewayOverride(
                        second.companionId().orElseThrow(),
                        (system, messages, tools) -> CompletableFuture.completedFuture(
                                new LlmResponse("Doing it.", List.of(), StopReason.END, new Usage(0, 0))));
        runtime.sessions()
                .setGatewayOverride(
                        third.companionId().orElseThrow(),
                        (system, messages, tools) -> CompletableFuture.completedFuture(
                                new LlmResponse("Doing it.", List.of(), StopReason.END, new Usage(0, 0))));
        runtime.sessions()
                .post(
                        owner.getUUID(),
                        leader.companionId().orElseThrow(),
                        new BrainEvent.PlayerSaid(
                                owner.getUUID(),
                                owner.getName().getString(),
                                "split the logs between Second and Third",
                                BrainEvent.Source.CHAT));
        List<String> ownerLines = new ArrayList<>();
        String leaderName = leader.getName().getString();
        h.succeedWhen(() -> {
            leader.executionCoordinator().tick();
            second.executionCoordinator().tick();
            third.executionCoordinator().tick();
            ownerOnline.channel().flushOutbound();
            for (var message : ownerOnline.drainSystemMessages()) {
                String text = message.getString();
                if (text.startsWith("<" + leaderName + ">")
                        && (text.contains("take the birch log") || text.contains("take the jungle log"))) {
                    ownerLines.add(text);
                }
            }
            var report = runtime.coordination().teamReport(owner.getUUID()).orElse(null);
            if (report == null || !report.complete()) return;
            h.assertTrue(h.getBlockState(firstTarget).isAir(), "the first worker mined its block");
            h.assertTrue(h.getBlockState(secondTarget).isAir(), "the second worker mined its block");
            h.assertValueEqual(requests[0], 3, "one model step per teammate plus the closing silent step");
            h.assertValueEqual(ownerLines.size(), 2, "both order lines reached the owner: " + ownerLines);
            h.assertTrue(
                    ownerLines.getFirst().contains("take the birch log")
                            && ownerLines.get(1).contains("take the jungle log"),
                    "the leader told one teammate, then the next: " + ownerLines);
            h.assertTrue(
                    runtime.sessions().debug().logOf(owner.getUUID()).after(0, 100).stream()
                            .noneMatch(entry -> entry.text().contains("One teammate is handed a part per step")),
                    "a well-behaved step made no deferred assign_task refusal");
        });
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void assignmentLineReachesTheOwnerBeforeTheWorkerJobActivates(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "team-order-line", 2, 2, 2, true);
        ServerPlayer owner = ownerOnline.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity worker = manager.create(owner, "Second").body().orElseThrow();
        h.setBlock(new BlockPos(6, 2, 6), Blocks.BIRCH_LOG);
        JsonObject inner = new JsonObject();
        inner.addProperty("block", "minecraft:birch_log");
        inner.addProperty("count", 1);
        JsonObject assign = assignArgs("Second", "mine_blocks", inner);
        assign.addProperty("message", "Second, mine the birch log.");

        ToolResult assigned = run(runtime, leader, "assign_task", assign, owner);
        h.assertFalse(assigned.error(), assigned.content());
        ownerOnline.channel().flushOutbound();
        List<net.minecraft.network.chat.Component> beforeTick = ownerOnline.drainSystemMessages();
        String leaderName = leader.getName().getString();
        h.assertTrue(
                beforeTick.stream()
                        .anyMatch(message -> message.getString().startsWith("<" + leaderName + ">")
                                && message.getString().contains("mine the birch log")),
                "the leader's order line reaches the owner before the worker starts: " + beforeTick);
        Job job = worker.executionCoordinator().queue().jobs().stream()
                .filter(candidate -> "mine_blocks".equals(candidate.tool()))
                .findFirst()
                .orElseThrow();
        h.assertValueEqual(
                job.state(),
                dev.friendai.execution.queue.JobState.PENDING,
                "the worker's job is held pending until its announcement and assignment event were posted");
        h.assertTrue(
                worker.executionCoordinator().queue().active().isEmpty(),
                "no worker activation exists before the order line");
        worker.executionCoordinator().tick();
        h.assertTrue(
                worker.executionCoordinator().queue().active().isPresent()
                        || worker.executionCoordinator()
                                .queue()
                                .job(job.id())
                                .map(candidate -> candidate.state() == dev.friendai.execution.queue.JobState.RUNNING)
                                .orElse(false),
                "the worker's job activates on the next coordinator tick");
        h.succeed();
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aHeldQueueAddWaitsForReleaseAndPauseKeepsItWaiting(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "queue-announce-hold", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity companion = manager.summon(owner);
        h.setBlock(new BlockPos(6, 2, 6), Blocks.BIRCH_LOG);
        JsonObject args = queueAddArgs();

        companion.executionCoordinator().beginAnnouncement();
        ToolResult queued = run(runtime, companion, "queue_add", args, owner);
        h.assertFalse(queued.error(), "the plan is admitted while the announcement is pending: " + queued.content());
        h.assertFalse(companion.executionCoordinator().queue().plans().isEmpty(), "the plan entered the queue");
        h.assertTrue(
                companion.executionCoordinator().queue().active().isEmpty(),
                "the companion has no active activation while the hold is open");
        h.assertTrue(
                companion.executionCoordinator().queue().jobs().stream()
                        .noneMatch(job -> job.state() == dev.friendai.execution.queue.JobState.RUNNING),
                "no plan job starts before the announcement hold is released: "
                        + companion.executionCoordinator().queue().jobs());

        companion.executionCoordinator().setManualPause(true);
        companion.executionCoordinator().tick();
        h.assertTrue(
                companion.executionCoordinator().queue().active().isEmpty(),
                "a pause after admission keeps the held work waiting instead of starting it");
        companion.executionCoordinator().setManualPause(false);
        companion.executionCoordinator().tick();
        h.assertTrue(
                companion.executionCoordinator().queue().active().isPresent()
                        || companion.executionCoordinator().queue().jobs().stream()
                                .anyMatch(job -> job.state() == dev.friendai.execution.queue.JobState.RUNNING),
                "resuming after pause lets the admitted plan start");
        h.succeed();
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aPreemptedAnnouncementCancelsTheHeldQueuedPlan(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "queue-announce-cancel", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity companion = manager.summon(owner);
        h.setBlock(new BlockPos(6, 2, 6), Blocks.BIRCH_LOG);
        JsonObject args = queueAddArgs();

        companion.executionCoordinator().beginAnnouncement();
        ToolResult queued = run(runtime, companion, "queue_add", args, owner);
        h.assertFalse(queued.error(), "the plan is admitted while the announcement is pending: " + queued.content());
        h.assertFalse(companion.executionCoordinator().queue().plans().isEmpty(), "the plan entered the queue");

        companion.executionCoordinator().cancelAnnouncement();
        companion.executionCoordinator().tick();
        h.assertTrue(
                companion.executionCoordinator().queue().active().isEmpty(),
                "a preempted announcement leaves no active activation");
        h.assertTrue(
                companion.executionCoordinator().queue().jobs().stream()
                        .allMatch(dev.friendai.execution.queue.JobQueue::terminal),
                "a preempted announcement leaves no non-terminal job: "
                        + companion.executionCoordinator().queue().jobs());
        h.assertTrue(
                companion.executionCoordinator().queue().plans().stream()
                        .noneMatch(
                                plan -> companion.executionCoordinator().queue().planStatus(plan.id())
                                        == dev.friendai.execution.queue.PlanStatus.ACTIVE),
                "the held plan is no longer active");
        h.assertTrue(h.getBlockState(new BlockPos(6, 2, 6)).is(Blocks.BIRCH_LOG), "nothing started mining");
        h.succeed();
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void aScriptedQueueAddLineReachesTheOwnerBeforeThePlanStarts(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "queue-scripted-line", 2, 2, 2, true);
        ServerPlayer owner = ownerOnline.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity companion = manager.summon(owner);
        BlockPos target = new BlockPos(6, 2, 6);
        h.setBlock(target, Blocks.BIRCH_LOG);
        boolean[] lineDelivered = {false};
        boolean[] lineBeforeActivation = {false};
        runtime.sessions().setSpeakerWrapper(owner.getUUID(), real -> new Speaker() {
            private void probe() {
                if (!lineDelivered[0]) {
                    lineDelivered[0] = true;
                    lineBeforeActivation[0] = companion
                                    .executionCoordinator()
                                    .queue()
                                    .active()
                                    .isEmpty()
                            && !companion.executionCoordinator().queue().plans().isEmpty();
                }
            }

            @Override
            public boolean canDeliver() {
                return real.canDeliver();
            }

            @Override
            public void say(String text) {
                probe();
                real.say(text);
            }

            @Override
            public void say(String text, Audience audience, java.util.UUID addressee) {
                probe();
                real.say(text, audience, addressee);
            }

            @Override
            public void sayChat(String text, Audience audience, java.util.UUID addressee) {
                probe();
                real.sayChat(text, audience, addressee);
            }

            @Override
            public void say(UserMessage message) {
                real.say(message);
            }

            @Override
            public void say(UserMessage message, Audience audience, java.util.UUID addressee) {
                real.say(message, audience, addressee);
            }

            @Override
            public void thinking(boolean on) {
                real.thinking(on);
            }

            @Override
            public void error(UserMessage message) {
                real.error(message);
            }
        });
        JsonObject args = queueAddArgs();
        runtime.sessions()
                .setGatewayOverride(
                        owner.getUUID(),
                        (system, messages, tools) -> CompletableFuture.completedFuture(new LlmResponse(
                                "Mining the birch log now.",
                                List.of(new ToolCall("q1", "queue_add", args, args.toString(), null)),
                                StopReason.TOOL_USE,
                                new Usage(0, 0))));
        runtime.sessions()
                .post(
                        owner.getUUID(),
                        new BrainEvent.PlayerSaid(
                                owner.getUUID(),
                                owner.getName().getString(),
                                "mine the birch log",
                                BrainEvent.Source.CHAT));
        List<String> chat = new ArrayList<>();
        h.succeedWhen(() -> {
            ownerOnline.channel().flushOutbound();
            for (var message : ownerOnline.drainSystemMessages()) {
                chat.add(message.getString());
            }
            if (!lineDelivered[0]) return;
            companion.executionCoordinator().tick();
            if (!h.getBlockState(target).isAir()) return;
            h.assertTrue(
                    lineBeforeActivation[0],
                    "the reply line was delivered while the admitted plan was still pending, not active");
            h.assertTrue(
                    chat.stream().anyMatch(text -> text.contains("Mining the birch log now.")),
                    "the owner's chat received the reply line: " + chat);
        });
    }

    private static JsonObject queueAddArgs() {
        JsonObject step = new JsonObject();
        step.addProperty("tool", "mine_blocks");
        JsonObject inner = new JsonObject();
        inner.addProperty("block", "minecraft:birch_log");
        inner.addProperty("count", 1);
        step.addProperty("args", inner.toString());
        JsonArray steps = new JsonArray();
        steps.add(step);
        JsonObject args = new JsonObject();
        args.addProperty("goal", "mine a birch log");
        args.add("steps", steps);
        return args;
    }

    /**
     * The shared objective is reachable through the ordinary leader tool, not only a direct call: the tool admits the
     * branches, a non-leader is refused, and a malformed branch array changes nothing.
     */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void theLeaderToolCommissionsASharedObjective(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "team-shared-tool", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity worker = manager.create(owner, "Worker").body().orElseThrow();

        JsonObject branch = new JsonObject();
        branch.addProperty("role", "GATHER");
        branch.addProperty("tool", "mine_blocks");
        branch.addProperty("worker", "Worker");
        JsonObject inner = new JsonObject();
        inner.addProperty("block", "minecraft:birch_log");
        inner.addProperty("count", 1);
        branch.addProperty("arguments", inner.toString());
        JsonArray branches = new JsonArray();
        branches.add(branch);
        JsonObject args = new JsonObject();
        args.addProperty("objective", "gather one birch log as a crew");
        args.add("branches", branches);

        ToolResult started = run(runtime, leader, "start_shared_objective", args, owner);
        h.assertTrue(!started.error(), "the leader tool commissions the objective: " + started.content());
        h.assertValueEqual(
                runtime.coordination().sharedObjectiveBranches(owner.getUUID()).size(),
                1,
                "the tool admitted one branch");

        // A non-leader cannot commission a shared objective.
        ToolResult notLeader = run(runtime, worker, "start_shared_objective", args, owner);
        h.assertTrue(notLeader.error(), "only the leader commissions a shared objective: " + notLeader.content());

        // A malformed branch array is refused and changes nothing.
        runtime.coordination().stopSharedObjective(owner.getUUID());
        JsonObject broken = new JsonObject();
        broken.addProperty("objective", "broken");
        JsonArray badBranches = new JsonArray();
        JsonObject badBranch = new JsonObject();
        badBranch.addProperty("role", "NOT_A_ROLE");
        badBranch.addProperty("tool", "mine_blocks");
        badBranch.addProperty("arguments", "{}");
        badBranches.add(badBranch);
        broken.add("branches", badBranches);
        ToolResult refused = run(runtime, leader, "start_shared_objective", broken, owner);
        h.assertTrue(refused.error(), "a malformed branch is refused: " + refused.content());
        h.assertTrue(refused.content().contains("role"), "the refusal names the bad field: " + refused.content());
        h.assertValueEqual(
                runtime.coordination().sharedObjectiveBranches(owner.getUUID()).size(),
                0,
                "a refused objective stores no board");
        h.succeed();
    }

    /** Object arguments, derived requested counts and distinct refusal causes for shared objectives. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void sharedObjectiveToolAcceptsObjectArgumentsAndNamesRefusalCauses(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "team-shared-objects", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        manager.create(owner, "Worker").body().orElseThrow();

        JsonObject branch = new JsonObject();
        branch.addProperty("role", "GATHER");
        branch.addProperty("tool", "mine_blocks");
        branch.addProperty("worker", "Worker");
        JsonObject arguments = new JsonObject();
        arguments.addProperty("block", "minecraft:birch_log");
        arguments.addProperty("count", 3);
        branch.add("arguments", arguments);
        JsonArray branches = new JsonArray();
        branches.add(branch);
        JsonObject args = new JsonObject();
        args.addProperty("objective", "gather three birch logs");
        args.add("branches", branches);

        ToolResult started = run(runtime, leader, "start_shared_objective", args, owner);
        h.assertTrue(!started.error(), "object arguments are accepted: " + started.content());
        var stored = runtime.coordination().sharedObjectiveBranches(owner.getUUID());
        h.assertValueEqual(stored.size(), 1, "one branch admitted");
        h.assertValueEqual(stored.getFirst().requested(), 3, "requested is read from the branch arguments");

        ToolResult running = run(runtime, leader, "start_shared_objective", args, owner);
        h.assertTrue(running.error(), "a second objective while one runs is refused");
        h.assertTrue(
                running.content().contains("already running"),
                "the refusal names the running objective: " + running.content());
        runtime.coordination().stopSharedObjective(owner.getUUID());

        JsonObject forward = new JsonObject();
        forward.addProperty("objective", "forward prerequisite");
        JsonArray bad = new JsonArray();
        JsonObject first = new JsonObject();
        first.addProperty("role", "GATHER");
        first.addProperty("tool", "mine_blocks");
        first.addProperty("arguments", "{}");
        bad.add(first);
        JsonObject second = new JsonObject();
        second.addProperty("role", "CRAFT");
        second.addProperty("tool", "craft_item");
        second.addProperty("arguments", "{}");
        JsonArray prerequisites = new JsonArray();
        prerequisites.add(1);
        second.add("prerequisites", prerequisites);
        bad.add(second);
        forward.add("branches", bad);
        ToolResult malformed = run(runtime, leader, "start_shared_objective", forward, owner);
        h.assertTrue(malformed.error(), "a forward prerequisite is refused");
        h.assertTrue(
                malformed.content().contains("prerequisite index 1"),
                "the refusal names the bad prerequisite: " + malformed.content());
        h.assertValueEqual(
                runtime.coordination().sharedObjectiveBranches(owner.getUUID()).size(),
                0,
                "a refused objective stores no board");
        h.succeed();
    }

    /**
     * A sibling's answer to the leader's question wakes nothing by itself but reaches the leader as grounded context:
     * the leader's next turn carries the answer, marked verify-before-use, so its plan can target the named place.
     */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aSiblingsAnswerWakesTheAskerAsVerifiedContextOnly(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "crew-answer", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity sibling = manager.create(owner, "Scout").body().orElseThrow();
        var leaderId = leader.companionId().orElseThrow();
        List<String> leaderPrompts = java.util.Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.atomic.AtomicReference<String> chosenTarget =
                new java.util.concurrent.atomic.AtomicReference<>();
        runtime.sessions().setGatewayOverride(leaderId, (system, messages, tools) -> {
            leaderPrompts.add(system);
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });

        // The Scout answers with one line and closes the exchange (expects_reply=false).
        runtime.sessions().setGatewayOverride(sibling.companionId().orElseThrow(), (system, messages, tools) -> {
            JsonObject reply = new JsonObject();
            reply.addProperty("name", leader.getName().getString());
            reply.addProperty("message", "spruce trees by the river at 30 70 12");
            reply.addProperty("expects_reply", false);
            return CompletableFuture.completedFuture(new LlmResponse(
                    "",
                    List.of(new ToolCall("answer-1", "tell_teammate", reply, reply.toString(), null)),
                    StopReason.END,
                    new Usage(0, 0)));
        });

        JsonObject ask = new JsonObject();
        ask.addProperty("name", "Scout");
        ask.addProperty("message", "Do you see any trees nearby?");
        ask.addProperty("expects_reply", true);
        ToolResult asked = run(runtime, leader, "tell_teammate", ask, owner);
        h.assertTrue(!asked.error(), "the leader's question was sent: " + asked.content());

        h.succeedWhen(() -> {
            h.assertTrue(
                    leaderPrompts.stream().anyMatch(prompt -> prompt.contains("spruce trees by the river")),
                    "the sibling's grounded answer wakes the asker's turn: " + leaderPrompts);
            h.assertTrue(
                    leaderPrompts.stream().anyMatch(prompt -> prompt.contains("Verify it before using")),
                    "it stays context only, not authority: " + leaderPrompts);
        });
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aGroundedTeammateAnswerWakesTheAskerAndFeedsItsPlan(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "crew-ground", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity scout = manager.create(owner, "Scout").body().orElseThrow();
        var leaderId = leader.companionId().orElseThrow();
        // The spruce tree is visible to the Scout only; the leader never observed it.
        var leaderSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(2.5, 2, 2.5));
        leader.teleportTo(leaderSpot.x, leaderSpot.y, leaderSpot.z);
        var scoutSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(10.5, 2, 10.5));
        scout.teleportTo(scoutSpot.x, scoutSpot.y, scoutSpot.z);
        BlockPos base = new BlockPos(12, 2, 12);
        for (int y = 2; y <= 5; y++) {
            h.setBlock(new BlockPos(12, y, 12), net.minecraft.world.level.block.Blocks.SPRUCE_LOG.defaultBlockState());
        }
        for (int y = 2; y <= 5; y++) {
            h.assertTrue(
                    GameTestSupport.observeVisible(h, scout, h.absolutePos(new BlockPos(12, y, 12))),
                    "the Scout must observe the spruce log at height " + y);
        }

        runtime.sessions().setGatewayOverride(scout.companionId().orElseThrow(), (system, messages, tools) -> {
            boolean findResult = messages.stream()
                    .anyMatch(message -> message.role() == dev.friendai.agent.llm.model.Role.TOOL
                            && message.text() != null
                            && message.text().contains("spruce_log"));
            JsonObject reply = new JsonObject();
            reply.addProperty("name", leader.getName().getString());
            reply.addProperty("expects_reply", false);
            if (!findResult) {
                JsonObject find = new JsonObject();
                find.addProperty("block", "minecraft:spruce_log");
                find.addProperty("radius", 16);
                return CompletableFuture.completedFuture(new LlmResponse(
                        "",
                        List.of(new ToolCall("find-1", "find_blocks", find, find.toString(), null)),
                        StopReason.TOOL_USE,
                        new Usage(0, 0)));
            }
            String evidence = messages.stream()
                    .filter(message -> message.role() == dev.friendai.agent.llm.model.Role.TOOL)
                    .map(Message::text)
                    .filter(java.util.Objects::nonNull)
                    .filter(text -> text.contains("spruce_log"))
                    .findFirst()
                    .orElse("");
            java.util.regex.Matcher coordinates = java.util.regex.Pattern.compile("(-?\\d+) (-?\\d+) (-?\\d+) \\(")
                    .matcher(evidence);
            if (!coordinates.find()) {
                reply.addProperty("message", "I haven't seen any spruce logs nearby");
            } else {
                reply.addProperty(
                        "message",
                        "I see spruce logs at " + coordinates.group(1) + " " + coordinates.group(2) + " "
                                + coordinates.group(3));
            }
            return CompletableFuture.completedFuture(new LlmResponse(
                    "",
                    List.of(new ToolCall("answer-1", "tell_teammate", reply, reply.toString(), null)),
                    StopReason.TOOL_USE,
                    new Usage(0, 0)));
        });
        List<String> leaderPrompts = java.util.Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.atomic.AtomicReference<String> chosenTarget =
                new java.util.concurrent.atomic.AtomicReference<>();
        runtime.sessions().setGatewayOverride(leaderId, (system, messages, tools) -> {
            String joined = system + "\n"
                    + messages.stream()
                            .map(Message::text)
                            .filter(java.util.Objects::nonNull)
                            .reduce("", (a, b) -> a + "\n" + b);
            leaderPrompts.add(joined);
            java.util.regex.Matcher answer = java.util.regex.Pattern.compile(
                            "spruce logs at (-?\\d+) (-?\\d+) (-?\\d+)")
                    .matcher(joined);
            if (answer.find()) {
                JsonObject target = new JsonObject();
                target.addProperty("x", Integer.parseInt(answer.group(1)));
                target.addProperty("y", Integer.parseInt(answer.group(2)));
                target.addProperty("z", Integer.parseInt(answer.group(3)));
                chosenTarget.set(answer.group(1) + " " + answer.group(2) + " " + answer.group(3));
                return CompletableFuture.completedFuture(new LlmResponse(
                        "",
                        List.of(new ToolCall("go-1", "go_to", target, target.toString(), null)),
                        StopReason.TOOL_USE,
                        new Usage(0, 0)));
            }
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });

        JsonObject ask = new JsonObject();
        ask.addProperty("name", "Scout");
        ask.addProperty("message", "Do you see any spruce trees nearby?");
        ask.addProperty("expects_reply", true);
        ToolResult asked = run(runtime, leader, "tell_teammate", ask, owner);
        h.assertTrue(!asked.error(), "the leader's question was sent: " + asked.content());
        BlockPos absoluteBase = h.absolutePos(base);

        java.util.List<String> seenJobs = java.util.Collections.synchronizedList(new ArrayList<>());
        h.succeedWhen(() -> {
            for (Job j : leader.executionCoordinator().queue().jobs()) {
                String row = j.tool() + " " + j.args();
                if (!seenJobs.contains(row)) seenJobs.add(row);
            }
            if (leader.executionCoordinator().current().isPresent()) {
                String row = "active:"
                        + leader.executionCoordinator().current().get().type();
                if (!seenJobs.contains(row)) seenJobs.add(row);
            }
            h.assertTrue(
                    leaderPrompts.stream()
                            .anyMatch(prompt -> prompt.contains("I see spruce logs at " + absoluteBase.getX() + " "
                                    + absoluteBase.getY() + " " + absoluteBase.getZ())),
                    "the Scout's answer names its own observed tree and wakes the leader: " + leaderPrompts);
            h.assertValueEqual(
                    chosenTarget.get(),
                    absoluteBase.getX() + " " + absoluteBase.getY() + " " + absoluteBase.getZ(),
                    "the leader's next action targets the named tree coordinates");
            h.assertTrue(
                    seenJobs.contains("active:go_to"), "the leader started walking toward the named tree: " + seenJobs);
        });
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aTeammateWithoutEvidenceSaysSoInsteadOfInventingATree(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "crew-no-evidence", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity scout = manager.create(owner, "Scout").body().orElseThrow();
        var leaderId = leader.companionId().orElseThrow();
        runtime.sessions().setGatewayOverride(scout.companionId().orElseThrow(), (system, messages, tools) -> {
            boolean findResult = messages.stream()
                    .anyMatch(message -> message.role() == dev.friendai.agent.llm.model.Role.TOOL
                            && message.text() != null
                            && message.text().contains("no minecraft:spruce_log"));
            JsonObject reply = new JsonObject();
            reply.addProperty("name", leader.getName().getString());
            reply.addProperty("expects_reply", false);
            if (!findResult) {
                JsonObject find = new JsonObject();
                find.addProperty("block", "minecraft:spruce_log");
                find.addProperty("radius", 16);
                return CompletableFuture.completedFuture(new LlmResponse(
                        "",
                        List.of(new ToolCall("find-1", "find_blocks", find, find.toString(), null)),
                        StopReason.TOOL_USE,
                        new Usage(0, 0)));
            }
            reply.addProperty("message", "I haven't seen any spruce logs nearby");
            return CompletableFuture.completedFuture(new LlmResponse(
                    "",
                    List.of(new ToolCall("answer-1", "tell_teammate", reply, reply.toString(), null)),
                    StopReason.TOOL_USE,
                    new Usage(0, 0)));
        });
        List<String> leaderPrompts = java.util.Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.atomic.AtomicReference<String> chosenTarget =
                new java.util.concurrent.atomic.AtomicReference<>();
        runtime.sessions().setGatewayOverride(leaderId, (system, messages, tools) -> {
            leaderPrompts.add(system + "\n"
                    + messages.stream()
                            .map(Message::text)
                            .filter(java.util.Objects::nonNull)
                            .reduce("", (a, b) -> a + "\n" + b));
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        JsonObject ask = new JsonObject();
        ask.addProperty("name", "Scout");
        ask.addProperty("message", "Do you see any spruce trees nearby?");
        ask.addProperty("expects_reply", true);
        ToolResult asked = run(runtime, leader, "tell_teammate", ask, owner);
        h.assertTrue(!asked.error(), "the leader's question was sent: " + asked.content());
        h.succeedWhen(() -> {
            h.assertTrue(
                    leaderPrompts.stream().anyMatch(prompt -> prompt.contains("haven't seen any spruce logs")),
                    "an evidence-free teammate says so honestly: " + leaderPrompts);
            h.assertTrue(
                    leader.executionCoordinator().queue().jobs().stream().noneMatch(job -> "go_to".equals(job.tool())),
                    "no plan is made on an invented location");
        });
    }

    private static JsonObject assignArgs(String name, String tool, JsonObject inner) {
        JsonObject args = new JsonObject();
        args.addProperty("name", name);
        args.addProperty("tool", tool);
        args.addProperty("arguments", inner.toString());
        return args;
    }

    /** One owner share carries a mixed bundle resolved from a tag in one approach with exact per-item receipts. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void anOwnerShareSendsAMixedBundleInOneApproachWithPerItemReceipts(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "crew-bundle", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity giver = manager.summon(owner);
        CompanionEntity recipient = manager.create(owner, "Receiver").body().orElseThrow();
        var giverSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(3.0, 2, 3.0));
        giver.teleportTo(giverSpot.x, giverSpot.y, giverSpot.z);
        var recipientSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(6.0, 2, 3.0));
        recipient.teleportTo(recipientSpot.x, recipientSpot.y, recipientSpot.z);
        giver.inventory().setItem(0, new ItemStack(Items.JUNGLE_LOG, 2));
        giver.inventory().setItem(1, new ItemStack(Items.OAK_LOG, 3));
        giver.inventory().setItem(2, new ItemStack(Items.STONE, 4));
        var jungle = dev.friendai.task.inventory.ItemMatcher.parse("minecraft:jungle_log")
                .orElseThrow();
        var oak = dev.friendai.task.inventory.ItemMatcher.parse("minecraft:oak_log")
                .orElseThrow();
        var stone =
                dev.friendai.task.inventory.ItemMatcher.parse("minecraft:stone").orElseThrow();
        JsonArray items = new JsonArray();
        JsonObject logs = new JsonObject();
        logs.addProperty("item", "#minecraft:logs");
        logs.addProperty("count", 3);
        items.add(logs);
        JsonObject stoneEntry = new JsonObject();
        stoneEntry.addProperty("item", "minecraft:stone");
        stoneEntry.addProperty("count", 2);
        items.add(stoneEntry);
        JsonObject args = new JsonObject();
        args.addProperty("name", "Receiver");
        args.add("items", items);
        ToolResult started = run(runtime, giver, "share_items", args, owner);
        h.assertFalse(started.error(), started.content());
        h.assertValueEqual(
                dev.friendai.task.inventory.InventoryOps.count(recipient.inventory(), jungle),
                0,
                "no credit before pickup");
        h.assertValueEqual(
                dev.friendai.task.inventory.InventoryOps.count(giver.inventory(), stone), 4, "no debit before throw");
        TaskTrace.of(h, giver.executionCoordinator(), giver).succeedWhen(() -> {
            giver.executionCoordinator().tick();
            recipient.executionCoordinator().tick();
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(recipient.inventory(), jungle),
                    2,
                    "the receiver got the concrete jungle logs resolved from the tag");
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(recipient.inventory(), oak),
                    1,
                    "the tag bundle filled its remainder with the concrete oak log");
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(recipient.inventory(), stone),
                    2,
                    "the exact stone line arrived in the same handoff");
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(giver.inventory(), jungle),
                    0,
                    "giver kept no jungle");
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(giver.inventory(), oak),
                    2,
                    "giver kept the remainder");
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(giver.inventory(), stone),
                    2,
                    "giver kept its remainder");
        });
    }

    /** An accepted swap runs both physical directions only after both sides pass all-or-nothing validation. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void anOwnerSwapTransfersBothDirectionsOnlyAfterValidation(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "crew-swap", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner);
        CompanionEntity second = manager.create(owner, "Second").body().orElseThrow();
        var firstSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(3.0, 2, 3.0));
        first.teleportTo(firstSpot.x, firstSpot.y, firstSpot.z);
        var secondSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(6.0, 2, 3.0));
        second.teleportTo(secondSpot.x, secondSpot.y, secondSpot.z);
        first.inventory().setItem(0, new ItemStack(Items.JUNGLE_LOG, 5));
        second.inventory().setItem(0, new ItemStack(Items.COBBLESTONE, 6));
        var jungle = dev.friendai.task.inventory.ItemMatcher.parse("minecraft:jungle_log")
                .orElseThrow();
        var cobble = dev.friendai.task.inventory.ItemMatcher.parse("minecraft:cobblestone")
                .orElseThrow();
        JsonArray give = new JsonArray();
        JsonObject giveEntry = new JsonObject();
        giveEntry.addProperty("item", "minecraft:jungle_log");
        giveEntry.addProperty("count", 3);
        give.add(giveEntry);
        JsonArray want = new JsonArray();
        JsonObject wantEntry = new JsonObject();
        wantEntry.addProperty("item", "minecraft:cobblestone");
        wantEntry.addProperty("count", 4);
        want.add(wantEntry);
        JsonObject args = new JsonObject();
        args.addProperty("name", "Second");
        args.add("give", give);
        args.add("want", want);
        ToolResult started = run(runtime, first, "swap_items", args, owner);
        h.assertFalse(started.error(), started.content());
        h.assertValueEqual(
                dev.friendai.task.inventory.InventoryOps.count(first.inventory(), jungle),
                5,
                "no debit before approach");
        h.assertValueEqual(
                dev.friendai.task.inventory.InventoryOps.count(second.inventory(), cobble),
                6,
                "no debit before approach");
        TaskTrace.of(h, first.executionCoordinator(), first).succeedWhen(() -> {
            first.executionCoordinator().tick();
            second.executionCoordinator().tick();
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(first.inventory(), jungle),
                    2,
                    "first gave its logs");
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(first.inventory(), cobble),
                    4,
                    "first picked up the wanted cobblestone");
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(second.inventory(), cobble),
                    2,
                    "second gave its cobblestone");
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(second.inventory(), jungle),
                    3,
                    "second picked up the received logs");
        });
    }

    /** A refused swap changes no bag and starts no task on either body. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aRefusedSwapChangesNoBagOrTask(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "crew-swap-refuse", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner);
        CompanionEntity second = manager.create(owner, "Second").body().orElseThrow();
        first.inventory().setItem(0, new ItemStack(Items.JUNGLE_LOG, 5));
        second.inventory().setItem(0, new ItemStack(Items.COBBLESTONE, 2));
        var jungle = dev.friendai.task.inventory.ItemMatcher.parse("minecraft:jungle_log")
                .orElseThrow();
        var cobble = dev.friendai.task.inventory.ItemMatcher.parse("minecraft:cobblestone")
                .orElseThrow();
        JsonArray give = new JsonArray();
        JsonObject giveEntry = new JsonObject();
        giveEntry.addProperty("item", "minecraft:jungle_log");
        giveEntry.addProperty("count", 3);
        give.add(giveEntry);
        JsonArray want = new JsonArray();
        JsonObject wantEntry = new JsonObject();
        wantEntry.addProperty("item", "minecraft:cobblestone");
        wantEntry.addProperty("count", 4);
        want.add(wantEntry);
        JsonObject args = new JsonObject();
        args.addProperty("name", "Second");
        args.add("give", give);
        args.add("want", want);
        ToolResult refused = run(runtime, first, "swap_items", args, owner);
        h.assertTrue(refused.error(), "the short side refuses the whole swap: " + refused.content());
        h.assertTrue(refused.content().contains("only 2 minecraft:cobblestone"), refused.content());
        h.assertValueEqual(
                dev.friendai.task.inventory.InventoryOps.count(first.inventory(), jungle), 5, "first bag unchanged");
        h.assertValueEqual(
                dev.friendai.task.inventory.InventoryOps.count(second.inventory(), cobble), 2, "second bag unchanged");
        h.assertTrue(!first.executionCoordinator().hasWork(), "no task started on the first body");
        h.assertTrue(!second.executionCoordinator().hasWork(), "no task started on the second body");
        h.succeed();
    }

    /** A request with deliver_to=owner receives from the donor and drops only the received amount at the owner. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void aRelayTakesFromATeammateAndBringsTheReceivedAmountToTheOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "crew-relay", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity donor = manager.summon(owner);
        CompanionEntity courier = manager.create(owner, "Courier").body().orElseThrow();
        var donorSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(4.0, 2, 4.0));
        donor.teleportTo(donorSpot.x, donorSpot.y, donorSpot.z);
        var courierSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(7.0, 2, 4.0));
        courier.teleportTo(courierSpot.x, courierSpot.y, courierSpot.z);
        donor.inventory().setItem(0, new ItemStack(Items.JUNGLE_LOG, 5));
        donor.inventory().setItem(1, new ItemStack(Items.COBBLESTONE, 4));
        var jungle = dev.friendai.task.inventory.ItemMatcher.parse("minecraft:jungle_log")
                .orElseThrow();
        var cobble = dev.friendai.task.inventory.ItemMatcher.parse("minecraft:cobblestone")
                .orElseThrow();
        JsonArray items = new JsonArray();
        JsonObject logs = new JsonObject();
        logs.addProperty("item", "minecraft:jungle_log");
        logs.addProperty("count", 3);
        items.add(logs);
        JsonObject stones = new JsonObject();
        stones.addProperty("item", "minecraft:cobblestone");
        stones.addProperty("count", 2);
        items.add(stones);
        JsonObject args = new JsonObject();
        args.addProperty("name", donor.getName().getString());
        args.add("items", items);
        args.addProperty("deliver_to", "owner");
        ToolResult started = run(runtime, courier, "request_team_item", args, owner);
        h.assertFalse(started.error(), started.content());
        h.assertValueEqual(
                dev.friendai.task.inventory.InventoryOps.count(donor.inventory(), jungle), 5, "no immediate debit");
        h.assertValueEqual(
                dev.friendai.task.inventory.InventoryOps.count(courier.inventory(), jungle), 0, "no immediate credit");
        TaskTrace.of(h, donor.executionCoordinator(), donor).succeedWhen(() -> {
            donor.executionCoordinator().tick();
            courier.executionCoordinator().tick();
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(donor.inventory(), jungle),
                    2,
                    "the donor paid the exact received amount");
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(donor.inventory(), cobble),
                    2,
                    "donor kept remainder");
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(courier.inventory(), jungle),
                    0,
                    "the courier delivered what it received");
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(courier.inventory(), cobble),
                    0,
                    "the courier did not keep the relayed stack");
            int logsOnGround = h
                    .getLevel()
                    .getEntitiesOfClass(
                            ItemEntity.class,
                            new AABB(owner.blockPosition()).inflate(10),
                            entity -> entity.getItem().is(Items.JUNGLE_LOG))
                    .stream()
                    .mapToInt(entity -> entity.getItem().getCount())
                    .sum();
            int cobbleOnGround = h
                    .getLevel()
                    .getEntitiesOfClass(
                            ItemEntity.class,
                            new AABB(owner.blockPosition()).inflate(10),
                            entity -> entity.getItem().is(Items.COBBLESTONE))
                    .stream()
                    .mapToInt(entity -> entity.getItem().getCount())
                    .sum();
            h.assertValueEqual(logsOnGround, 3, "the owner got the exact relayed logs at their feet");
            h.assertValueEqual(cobbleOnGround, 2, "the owner got the exact relayed cobblestone");
        });
    }

    /** A relay can deliver its verified receipt to another named teammate through the same throw and receive pair. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void aRelayTakesFromATeammateAndDeliversToAnotherTeammate(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "crew-relay-dest", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity donor = manager.summon(owner);
        CompanionEntity courier = manager.create(owner, "Courier").body().orElseThrow();
        CompanionEntity destination = manager.create(owner, "Dest").body().orElseThrow();
        var donorSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(4.0, 2, 4.0));
        donor.teleportTo(donorSpot.x, donorSpot.y, donorSpot.z);
        var courierSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(7.0, 2, 4.0));
        courier.teleportTo(courierSpot.x, courierSpot.y, courierSpot.z);
        var destSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(10.0, 2, 4.0));
        destination.teleportTo(destSpot.x, destSpot.y, destSpot.z);
        donor.inventory().setItem(0, new ItemStack(Items.JUNGLE_LOG, 4));
        var jungle = dev.friendai.task.inventory.ItemMatcher.parse("minecraft:jungle_log")
                .orElseThrow();
        JsonObject args = new JsonObject();
        args.addProperty("name", donor.getName().getString());
        args.addProperty("item", "minecraft:jungle_log");
        args.addProperty("count", 2);
        args.addProperty("deliver_to", "Dest");
        ToolResult started = run(runtime, courier, "request_team_item", args, owner);
        h.assertFalse(started.error(), started.content());
        TaskTrace.of(h, donor.executionCoordinator(), donor).succeedWhen(() -> {
            donor.executionCoordinator().tick();
            courier.executionCoordinator().tick();
            destination.executionCoordinator().tick();
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(donor.inventory(), jungle),
                    2,
                    "the donor gave the exact requested amount");
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(courier.inventory(), jungle),
                    0,
                    "the courier handed the whole receipt to the destination");
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(destination.inventory(), jungle),
                    2,
                    "the destination picked up the relayed amount");
        });
    }

    /** A blocked pickup records exact leftovers and a follow-up collect order retrieves them once room returns. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void aPartialPickupReportsExactLeftoversAndFollowUpCollectsThem(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "crew-leftover", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity giver = manager.summon(owner);
        CompanionEntity receiver = manager.create(owner, "Receiver").body().orElseThrow();
        var giverSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(3.0, 2, 3.0));
        giver.teleportTo(giverSpot.x, giverSpot.y, giverSpot.z);
        var receiverSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(6.0, 2, 3.0));
        receiver.teleportTo(receiverSpot.x, receiverSpot.y, receiverSpot.z);
        giver.inventory().setItem(0, new ItemStack(Items.JUNGLE_LOG, 5));
        var jungle = dev.friendai.task.inventory.ItemMatcher.parse("minecraft:jungle_log")
                .orElseThrow();
        JsonObject args = new JsonObject();
        args.addProperty("name", "Receiver");
        args.addProperty("item", "minecraft:jungle_log");
        args.addProperty("count", 3);
        ToolResult started = run(runtime, giver, "share_items", args, owner);
        h.assertFalse(started.error(), started.content());
        int[] stage = {0};
        TaskTrace.of(h, giver.executionCoordinator(), giver).succeedWhen(() -> {
            giver.executionCoordinator().tick();
            receiver.executionCoordinator().tick();
            if (stage[0] == 0) {
                List<ItemEntity> placed = h.getLevel()
                        .getEntitiesOfClass(
                                ItemEntity.class,
                                receiver.getBoundingBox().inflate(10),
                                entity -> entity.getItem().is(Items.JUNGLE_LOG));
                h.assertTrue(!placed.isEmpty(), "the giver has not placed the drop yet");
                // The drop exists with vanilla pickup delay; fill the receiver's bag before it can be taken.
                for (int slot = 0; slot < receiver.inventory().getContainerSize(); slot++) {
                    receiver.inventory().setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
                }
                stage[0] = 1;
                h.assertTrue(false, "waiting for the blocked pickup to settle");
                return;
            }
            if (stage[0] == 1) {
                boolean receiving = receiver.executionCoordinator()
                        .current()
                        .map(task -> task.type().equals("handoff_receive"))
                        .orElse(false);
                h.assertTrue(!receiving, "waiting for the blocked receiver to finish its round");
                h.assertValueEqual(
                        dev.friendai.task.inventory.InventoryOps.count(receiver.inventory(), jungle),
                        0,
                        "a full bag is not credited with the drop");
                boolean logged = runtime
                        .sessions()
                        .debug()
                        .logOf(owner.getUUID())
                        .query(new dev.friendai.foundation.diagnostics.DebugLog.Query(
                                java.util.Set.of(dev.friendai.foundation.diagnostics.LogKind.TASK), 0, 0, 500, false))
                        .stream()
                        .anyMatch(entry -> entry.text().contains("friendai.coordination.handoff_leftovers")
                                && entry.text().contains("3 minecraft:jungle_log"));
                h.assertTrue(logged, "the debug log records the exact leftover item and count");
                receiver.inventory().setItem(0, ItemStack.EMPTY);
                JsonObject collect = new JsonObject();
                ToolResult collecting = run(runtime, receiver, "collect_leftovers", collect, owner);
                h.assertFalse(collecting.error(), collecting.content());
                stage[0] = 2;
                h.assertTrue(false, "waiting for the follow-up collection task");
                return;
            }
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(receiver.inventory(), jungle),
                    3,
                    "the follow-up order collected the exact recorded leftover");
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(giver.inventory(), jungle),
                    2,
                    "the giver paid exactly once");
            h.assertTrue(
                    h.getLevel()
                            .getEntitiesOfClass(
                                    ItemEntity.class,
                                    receiver.getBoundingBox().inflate(10),
                                    entity -> entity.getItem().is(Items.JUNGLE_LOG))
                            .isEmpty(),
                    "no recorded leftover drop remains in the world");
        });
    }

    /** Two free siblings take distinct complementary branches of one milestone, the builder waiting for verification. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void autonomousObjectiveGivesSiblingsComplementaryBranchesAndWaitsForVerifiedPrerequisite(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "objective-branches", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity second = manager.create(owner, "Second").body().orElseThrow();
        JsonObject supply = waitArgs(30);
        JsonObject build = waitArgs(30);
        List<dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch> branches = List.of(
                new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                        dev.friendai.agent.coordination.TeamObjective.Role.CRAFT,
                        "gather the station material",
                        second.getName().getString(),
                        "wait",
                        supply,
                        -1,
                        0,
                        List.of()),
                new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                        dev.friendai.agent.coordination.TeamObjective.Role.BUILD,
                        "place the station once supplied",
                        leader.getName().getString(),
                        "wait",
                        build,
                        0,
                        0,
                        List.of()));
        ToolResult started = runtime.coordination()
                .startAutonomousObjective(owner.getUUID(), "development milestone: workshop", branches);
        h.assertFalse(started.error(), started.content());
        var afterStart = runtime.coordination().sharedObjectiveBranches(owner.getUUID());
        h.assertValueEqual(afterStart.size(), 2, "one objective has its two branches");
        h.assertTrue(teamJobCount(second) >= 1, "the supplier has the independent branch");
        h.assertValueEqual(teamJobCount(leader), 0L, "the dependent builder has not started yet");
        h.assertTrue(
                afterStart.stream()
                        .anyMatch(branch -> branch.state()
                                        == dev.friendai.agent.coordination.TeamObjective.State.PENDING
                                || branch.state() == dev.friendai.agent.coordination.TeamObjective.State.BLOCKED),
                "the dependent branch waits for its prerequisite: " + afterStart);
        h.succeedWhen(() -> {
            leader.executionCoordinator().tick();
            second.executionCoordinator().tick();
            runtime.coordination().tickTeams();
            var now = runtime.coordination().sharedObjectiveBranches(owner.getUUID());
            if (!runtime.coordination().sharedObjectiveComplete(owner.getUUID())) {
                // Before the supply branch verifies, the dependent builder still has no job.
                boolean supplyDone = now.stream()
                        .filter(branch -> branch.description().contains("gather"))
                        .allMatch(branch ->
                                branch.state() == dev.friendai.agent.coordination.TeamObjective.State.VERIFIED);
                if (!supplyDone) h.assertValueEqual(teamJobCount(leader), 0L, "the builder waits for verified supply");
                h.assertTrue(teamJobCount(second) + teamJobCount(leader) >= 1, "a complementary branch is running");
                h.assertValueEqual(now.size(), 2, "retries and ticks never duplicate a branch");
                h.assertTrue(false, "waiting for the two branches to verify");
            }
            h.assertValueEqual(teamJobCount(second) + teamJobCount(leader), 0L, "no duplicate job stays active");
        });
    }

    /** An unavailable sibling defers an unstarted branch; freeing the sibling admits it once without duplicate claims. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void autonomousObjectiveDefersUnavailableWorkerAndRetriesWithoutDuplicates(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "objective-retry", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner);
        CompanionEntity second = manager.create(owner, "Second").body().orElseThrow();
        long busy = busyPlan(h, runtime, second, owner.getUUID(), false);
        List<dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch> branches = List.of(
                new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                        dev.friendai.agent.coordination.TeamObjective.Role.GATHER,
                        "fetch cobblestone for the station",
                        "",
                        "wait",
                        waitStockArgs(30, "minecraft:cobblestone", 2),
                        -1,
                        2,
                        List.of()),
                new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                        dev.friendai.agent.coordination.TeamObjective.Role.BUILD,
                        "prepare the workshop site",
                        "",
                        "wait",
                        waitArgs(30),
                        -1,
                        0,
                        List.of()));
        ToolResult started = runtime.coordination()
                .startAutonomousObjective(owner.getUUID(), "development milestone: workshop", branches);
        h.assertFalse(started.error(), started.content());
        h.assertValueEqual(teamJobCount(first), 1L, "the available sibling takes one independent branch");
        h.assertValueEqual(teamJobCount(second), 0L, "the busy sibling gets no branch yet");
        var deferred = runtime.coordination().sharedObjectiveBranches(owner.getUUID());
        h.assertTrue(
                deferred.stream()
                        .anyMatch(
                                branch -> branch.state() == dev.friendai.agent.coordination.TeamObjective.State.BLOCKED
                                        && branch.blocker().contains("no eligible worker")),
                "the second branch is deferred with its concrete blocker: " + deferred);
        second.executionCoordinator().cancelPlan(busy, "test frees the sibling");
        h.succeedWhen(() -> {
            first.executionCoordinator().tick();
            second.executionCoordinator().tick();
            runtime.coordination().tickTeams();
            var now = runtime.coordination().sharedObjectiveBranches(owner.getUUID());
            if (now.size() != 2) return;
            if (now.stream()
                    .anyMatch(branch -> branch.state() == dev.friendai.agent.coordination.TeamObjective.State.BLOCKED
                            && branch.blocker().contains("no eligible worker"))) {
                h.assertTrue(false, "waiting for the freed sibling to be retried");
            }
            h.assertValueEqual(now.size(), 2, "no duplicate branch was created on retry");
            h.assertTrue(teamJobCount(first) + teamJobCount(second) == 2L, "exactly one job per branch");
            runtime.coordination().tickTeams();
            h.assertValueEqual(
                    teamJobCount(first) + teamJobCount(second), 2L, "a repeated retry creates no duplicate job");
            long revision = runtime.objectives().status(owner.getUUID()).currentRevision();
            for (int i = 0; i < 25; i++) {
                first.executionCoordinator().tick();
                second.executionCoordinator().tick();
                runtime.coordination().tickTeams();
            }
            h.assertValueEqual(
                    runtime.objectives().status(owner.getUUID()).currentRevision(),
                    revision,
                    "an unchanged autonomous retry performs no objective save");
            h.assertTrue(
                    runtime.coordination().stopAutonomousObjective(owner.getUUID()), "the autonomous objective stops");
            h.assertTrue(
                    runtime.coordination()
                            .sharedObjectiveBranches(owner.getUUID())
                            .isEmpty(),
                    "the board is gone");
            h.assertValueEqual(teamJobCount(first) + teamJobCount(second), 0L, "stopping cancels its jobs once");
        });
    }

    /**
     * A generated development objective binds a real site and quantity, uses distinct supplier and builder with an
     * observed physical throw and pickup, verifies the placed blocks and retries only the remaining deficit after a
     * recoverable blocked placement.
     */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void developmentMilestoneObjectiveUsesRealSuppliesHandoverAndVerifiedPlacement(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "objective-sites", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity supplier = manager.summon(owner);
        CompanionEntity builder = manager.create(owner, "Builder").body().orElseThrow();
        supplier.inventory().addItem(new ItemStack(Items.TORCH, 4));
        BlockPos anchor = h.absolutePos(new BlockPos(8, 2, 8));
        runtime.placeService()
                .book(supplier)
                .remember(
                        new dev.friendai.foundation.places.PlaceValues(
                                "hut",
                                dev.friendai.foundation.places.PlaceKind.HOUSE,
                                "",
                                supplier.level().dimension().identifier().toString(),
                                new dev.friendai.foundation.spatial.Pos(anchor.getX(), anchor.getY(), anchor.getZ()),
                                2,
                                java.util.Set.of(),
                                dev.friendai.foundation.places.PlaceSource.MANUAL,
                                owner.getUUID(),
                                ""),
                        h.getLevel().getGameTime());
        runtime.sessions()
                .setGatewayOverride(
                        owner.getUUID(),
                        (system, messages, tools) -> CompletableFuture.completedFuture(
                                new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0))));
        var driver = runtime.sessions().freeTime();
        var free = runtime.freeTime();
        driver.start(supplier, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        free.setDevelopment(
                owner.getUUID(),
                supplier.companionId().orElseThrow(),
                new dev.friendai.agent.autonomy.DevelopmentPlan.State("LIGHTING", System.currentTimeMillis(), "", ""));
        dev.friendai.server.agent.FreeTimeTickTestAccess.tick(driver, supplier, System.currentTimeMillis());
        h.assertTrue(
                runtime.coordination().hasRunningSharedObjective(owner.getUUID()),
                "the generated development objective started");
        var first = runtime.coordination().sharedObjectiveBranches(owner.getUUID());
        h.assertValueEqual(first.size(), 4, "obtain, handover and one placement per required torch");
        List<BlockPos> firstTargets = objectivePlacementTargets(first);
        h.assertValueEqual(firstTargets.size(), 2, "two torches are needed for the two-person crew");
        BlockPos blockedTarget = firstTargets.getFirst();
        h.getLevel().setBlockAndUpdate(blockedTarget, Blocks.STONE.defaultBlockState());
        List<BlockPos> requiredTargets = new ArrayList<>();
        boolean[] sawDrop = {false};
        boolean[] sawPickup = {false};
        int[] phase = {0};
        h.succeedWhen(() -> {
            supplier.executionCoordinator().tick();
            builder.executionCoordinator().tick();
            runtime.coordination().tickTeams();
            if (h.getLevel()
                            .getEntitiesOfClass(
                                    ItemEntity.class,
                                    supplier.getBoundingBox().inflate(8),
                                    entity -> entity.getItem().is(Items.TORCH))
                            .size()
                    > 0) {
                sawDrop[0] = true;
            }
            if (builder.inventory().countItem(Items.TORCH) >= 2) sawPickup[0] = true;
            for (BlockPos target : firstTargets) {
                h.assertTrue(
                        !h.getLevel().getBlockState(target).is(Blocks.TORCH) || sawPickup[0],
                        "a torch was placed before the physical handover was picked up");
            }
            if (phase[0] == 0) {
                if (runtime.coordination().hasRunningSharedObjective(owner.getUUID())) {
                    h.assertTrue(
                            false,
                            "waiting for the first lighting attempt to settle; branches="
                                    + runtime.coordination().sharedObjectiveBranches(owner.getUUID())
                                    + " supplierTorches=" + supplier.inventory().countItem(Items.TORCH)
                                    + " builderTorches=" + builder.inventory().countItem(Items.TORCH)
                                    + " targets="
                                    + firstTargets.stream()
                                            .map(target -> target + "="
                                                    + h.getLevel()
                                                            .getBlockState(target)
                                                            .getBlock())
                                            .toList());
                    return;
                }
                h.assertTrue(sawDrop[0], "the supplier threw real torch drops");
                h.assertTrue(sawPickup[0], "the builder picked up the handover");
                h.assertValueEqual(supplier.inventory().countItem(Items.TORCH), 2, "the supplier handed over two");
                long placed = firstTargets.stream()
                        .filter(target -> h.getLevel().getBlockState(target).is(Blocks.TORCH))
                        .count();
                h.assertValueEqual(placed, 1L, "the blocked placement failed while the other torch placed");
                h.assertFalse(
                        runtime.coordination().sharedObjectiveComplete(owner.getUUID()),
                        "a partial first attempt cannot close the milestone");
                for (BlockPos target : firstTargets) {
                    if (h.getLevel().getBlockState(target).is(Blocks.TORCH)) requiredTargets.add(target);
                }
                h.getLevel().setBlockAndUpdate(blockedTarget, Blocks.AIR.defaultBlockState());
                dev.friendai.server.agent.FreeTimeTickTestAccess.tick(
                        driver, supplier, System.currentTimeMillis() + 120_000L);
                h.assertTrue(
                        runtime.coordination().hasRunningSharedObjective(owner.getUUID()),
                        "the remaining lighting deficit retried in a new objective");
                var retried = runtime.coordination().sharedObjectiveBranches(owner.getUUID());
                h.assertValueEqual(retried.size(), 3, "only the remaining torch is obtained, handed over and placed");
                requiredTargets.addAll(objectivePlacementTargets(retried));
                phase[0] = 1;
                h.assertTrue(false, "waiting for the remaining torch objective to finish");
                return;
            }
            if (phase[0] == 1) {
                if (runtime.coordination().hasRunningSharedObjective(owner.getUUID())) {
                    h.assertTrue(false, "waiting for the remaining torch objective to settle");
                    return;
                }
                h.assertTrue(
                        runtime.coordination().sharedObjectiveComplete(owner.getUUID()),
                        "the remaining torch objective completed");
                for (BlockPos target : requiredTargets) {
                    h.assertTrue(
                            h.getLevel().getBlockState(target).is(Blocks.TORCH),
                            "every required torch stands at its approved site " + target);
                }
                h.assertValueEqual(requiredTargets.size(), 2, "two verified torches satisfy the milestone");
                dev.friendai.server.agent.FreeTimeTickTestAccess.tick(
                        driver, supplier, System.currentTimeMillis() + 360_000L);
                var after = free.state(owner.getUUID())
                        .developmentFor(supplier.companionId().orElseThrow());
                h.assertTrue(
                        after == null || !"LIGHTING".equals(after.milestoneId()),
                        "verified torches advanced the development milestone: " + after);
                phase[0] = 2;
            }
        });
    }

    /** A successful placement task outside the approved site or in a protected place cannot verify its branch. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void developmentPlacementOutsideApprovedSiteCannotCloseTheObjective(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "objective-wrong-site", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity worker = manager.summon(owner);
        worker.inventory().addItem(new ItemStack(Items.TORCH, 1));
        BlockPos anchor = h.absolutePos(new BlockPos(8, 2, 8));
        runtime.placeService()
                .book(worker)
                .remember(
                        new dev.friendai.foundation.places.PlaceValues(
                                "hut",
                                dev.friendai.foundation.places.PlaceKind.HOUSE,
                                "",
                                worker.level().dimension().identifier().toString(),
                                new dev.friendai.foundation.spatial.Pos(anchor.getX(), anchor.getY(), anchor.getZ()),
                                2,
                                java.util.Set.of(),
                                dev.friendai.foundation.places.PlaceSource.MANUAL,
                                owner.getUUID(),
                                ""),
                        h.getLevel().getGameTime());
        BlockPos insideHouse = anchor.east();
        var args = new JsonObject();
        args.addProperty("block", "minecraft:torch");
        args.addProperty("x", insideHouse.getX());
        args.addProperty("y", insideHouse.getY());
        args.addProperty("z", insideHouse.getZ());
        var branches = List.of(new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                dev.friendai.agent.coordination.TeamObjective.Role.BUILD,
                "place a torch inside the protected house",
                worker.getName().getString(),
                "place_block",
                args,
                -1,
                1,
                List.of()));
        ToolResult started = runtime.coordination()
                .startAutonomousObjective(owner.getUUID(), "development milestone: wrong site", branches);
        h.assertFalse(started.error(), started.content());
        h.succeedWhen(() -> {
            worker.executionCoordinator().tick();
            runtime.coordination().tickTeams();
            if (runtime.coordination().hasRunningSharedObjective(owner.getUUID())) {
                h.assertTrue(false, "waiting for the protected placement branch to settle");
                return;
            }
            h.assertFalse(
                    runtime.coordination().sharedObjectiveComplete(owner.getUUID()),
                    "a placement in a protected place cannot close the objective");
            h.getLevel().setBlockAndUpdate(insideHouse, Blocks.AIR.defaultBlockState());
        });
    }

    private static List<BlockPos> objectivePlacementTargets(
            List<dev.friendai.agent.coordination.TeamObjective.Branch> branches) {
        List<BlockPos> targets = new ArrayList<>();
        for (var branch : branches) {
            String description = branch.description();
            if (!description.startsWith("place ")) continue;
            String[] parts = description.split(" ");
            int at = -1;
            for (int i = 0; i < parts.length; i++) {
                if ("at".equals(parts[i])) {
                    at = i;
                    break;
                }
            }
            if (at < 0 || at + 3 >= parts.length) continue;
            targets.add(new BlockPos(
                    Integer.parseInt(parts[at + 1]), Integer.parseInt(parts[at + 2]), Integer.parseInt(parts[at + 3])));
        }
        return targets;
    }

    /** Stopping a shared objective while its physical handover walks leaves both bags untouched. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void stoppingASharedObjectiveMidHandoffLeavesBagsUnchanged(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "team-handoff-stop", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity giver = manager.summon(owner);
        CompanionEntity receiver = manager.create(owner, "Receiver").body().orElseThrow();
        giver.setFollowMode(false);
        giver.executionCoordinator().stop("test idle");
        receiver.executionCoordinator().stop("test idle");
        giver.executionCoordinator().tick();
        receiver.executionCoordinator().tick();
        giver.inventory().addItem(new ItemStack(Items.OAK_LOG, 3));
        giver.setMaterialReserve(dev.friendai.foundation.spatial.MaterialReserve.EMPTY);
        var giverSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(4.0, 2, 4.0));
        var receiverSpot = h.absoluteVec(new net.minecraft.world.phys.Vec3(12.0, 2, 12.0));
        giver.teleportTo(giverSpot.x, giverSpot.y, giverSpot.z);
        receiver.teleportTo(receiverSpot.x, receiverSpot.y, receiverSpot.z);
        JsonObject gatherArgs = new JsonObject();
        gatherArgs.addProperty("item", "minecraft:oak_log");
        gatherArgs.addProperty("count", 1);
        JsonObject args = new JsonObject();
        args.addProperty("name", receiver.getName().getString());
        args.addProperty("item", "minecraft:oak_log");
        args.addProperty("count", 2);
        h.assertTrue(
                runtime.coordination()
                        .startSharedObjective(
                                owner,
                                "hand oak logs to Receiver",
                                List.of(
                                        new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                                                dev.friendai.agent.coordination.TeamObjective.Role.GATHER,
                                                "collect the oak logs",
                                                giver.getName().getString(),
                                                "obtain_item",
                                                gatherArgs,
                                                -1,
                                                0),
                                        new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                                                dev.friendai.agent.coordination.TeamObjective.Role.DELIVER,
                                                "hand two oak logs to Receiver",
                                                giver.getName().getString(),
                                                "share_items",
                                                args,
                                                0,
                                                2))),
                "the handover objective is admitted");
        boolean handoffSeen = false;
        for (int i = 0; i < 100 && !handoffSeen; i++) {
            giver.executionCoordinator().tick();
            receiver.executionCoordinator().tick();
            runtime.coordination().tickTeams();
            handoffSeen = giver.executionCoordinator()
                    .current()
                    .map(task -> "handoff_throw".equals(task.type()))
                    .orElse(false);
        }
        h.assertTrue(
                handoffSeen,
                "the giver is walking with the handover task; branches="
                        + runtime.coordination().sharedObjectiveBranches(owner.getUUID()) + " current="
                        + giver.executionCoordinator()
                                .current()
                                .map(task -> task.type())
                                .orElse("none"));
        var beforeStop = runtime.coordination().sharedObjectiveBranches(owner.getUUID());
        h.assertTrue(
                beforeStop.stream()
                        .anyMatch(branch ->
                                branch.state() == dev.friendai.agent.coordination.TeamObjective.State.ADMITTED),
                "the handoff branch is admitted: " + beforeStop);
        h.assertTrue(runtime.coordination().stopSharedObjective(owner.getUUID()), "the objective stops");
        h.assertFalse(
                runtime.coordination().hasRunningSharedObjective(owner.getUUID()),
                "no shared objective remains after the stop");
        for (int i = 0; i < 20; i++) {
            giver.executionCoordinator().tick();
            receiver.executionCoordinator().tick();
            runtime.coordination().tickTeams();
        }
        h.assertValueEqual(giver.inventory().countItem(Items.OAK_LOG), 3, "no log left the giver after the stop");
        h.assertValueEqual(receiver.inventory().countItem(Items.OAK_LOG), 0, "the receiver got no log");
        h.succeed();
    }

    /** A restored owner-ordered objective waits while its owner is away and dispatches once on join. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void restoredOwnerOrderedObjectiveDispatchesOnceWhenOwnerJoins(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "team-join-late", 2, 2, 2, true);
        java.util.UUID ownerId = ownerOnline.player().getUUID();
        var profile = ownerOnline.player().getGameProfile();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity worker = manager.summon(ownerOnline.player());
        String workerName = worker.getName().getString();
        JsonObject waitArgs = new JsonObject();
        waitArgs.addProperty("seconds", 1);
        dev.friendai.agent.coordination.ObjectiveSave.Objective saved =
                new dev.friendai.agent.coordination.ObjectiveSave.Objective(
                        "wait after the owner joins",
                        "team",
                        false,
                        List.of(new dev.friendai.agent.coordination.ObjectiveSave.Branch(
                                java.util.UUID.randomUUID(),
                                dev.friendai.agent.coordination.TeamObjective.Role.GATHER,
                                "wait for the owner",
                                workerName,
                                "wait",
                                waitArgs,
                                List.of(),
                                0,
                                0,
                                dev.friendai.agent.coordination.TeamObjective.State.PENDING,
                                "",
                                null,
                                0L)),
                        java.util.Map.of());
        runtime.objectives().save(ownerId, saved);
        var server = h.getLevel().getServer();
        runtime.onOwnerLeft(ownerOnline.player());
        server.getPlayerList().remove(ownerOnline.player());
        dev.friendai.server.agent.coordination.ObjectiveRestoreTestAccess.forgetLoaded(runtime, ownerId);
        runtime.coordination().tickTeams();
        var branches = runtime.coordination().sharedObjectiveBranches(ownerId);
        h.assertValueEqual(branches.size(), 1, "the saved objective is restored while its owner is away");
        h.assertTrue(
                branches.getFirst().state() != dev.friendai.agent.coordination.TeamObjective.State.ADMITTED,
                "an owner-ordered objective does not dispatch without its owner: " + branches);
        h.assertTrue(
                worker.executionCoordinator().queue().jobs().stream().noneMatch(job -> "wait".equals(job.tool())),
                "no branch job was queued before the owner joined");
        var online = GameTestSupport.onlinePlayer(h, profile, 2, 2, 2);
        runtime.onOwnerJoined(online.player());
        h.succeedWhen(() -> {
            worker.executionCoordinator().tick();
            runtime.coordination().tickTeams();
            var current = runtime.coordination().sharedObjectiveBranches(ownerId);
            h.assertTrue(
                    !current.isEmpty()
                            && current.getFirst().state()
                                    == dev.friendai.agent.coordination.TeamObjective.State.ADMITTED,
                    "the restored branch dispatches after the owner joins: " + current);
            long waits = worker.executionCoordinator().queue().jobs().stream()
                    .filter(job -> "wait".equals(job.tool()))
                    .count();
            h.assertValueEqual(waits, 1L, "the restored branch queued its wait job exactly once");
        });
    }

    /**
     * A shared objective saved after a verified collection restores its dependency board, worker attribution and
     * waiting reason; the remaining handover and placement resume once after the restart with no duplicate effect.
     */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 1800)
    public void restoredSharedObjectiveResumesRemainingWorkOnceWithStockAndWorkerIntact(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "objective-restore", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity gatherer = manager.summon(owner);
        gatherer.inventory().addItem(new ItemStack(Items.OAK_LOG, 2));
        CompanionEntity builder = manager.create(owner, "Builder").body().orElseThrow();
        long busy = busyPlan(h, runtime, builder, owner.getUUID(), false);
        BlockPos site = h.absolutePos(new BlockPos(8, 2, 8));
        JsonObject gatherArgs = new JsonObject();
        gatherArgs.addProperty("item", "minecraft:oak_log");
        gatherArgs.addProperty("count", 2);
        JsonObject handoverArgs = new JsonObject();
        handoverArgs.addProperty("name", builder.getName().getString());
        handoverArgs.addProperty("item", "minecraft:oak_log");
        handoverArgs.addProperty("count", 2);
        JsonObject placeArgs = new JsonObject();
        placeArgs.addProperty("block", "minecraft:oak_log");
        placeArgs.addProperty("x", site.getX());
        placeArgs.addProperty("y", site.getY());
        placeArgs.addProperty("z", site.getZ());
        var branches = List.of(
                new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                        dev.friendai.agent.coordination.TeamObjective.Role.GATHER,
                        "gather two oak logs",
                        gatherer.getName().getString(),
                        "obtain_item",
                        gatherArgs,
                        -1,
                        2,
                        List.of()),
                new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                        dev.friendai.agent.coordination.TeamObjective.Role.DELIVER,
                        "hand two oak logs to Builder",
                        gatherer.getName().getString(),
                        "share_items",
                        handoverArgs,
                        0,
                        0,
                        List.of()),
                new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                        dev.friendai.agent.coordination.TeamObjective.Role.BUILD,
                        "place an oak log at the site",
                        builder.getName().getString(),
                        "place_block",
                        placeArgs,
                        1,
                        0,
                        List.of()));
        ToolResult started =
                runtime.coordination().startAutonomousObjective(owner.getUUID(), "gather logs then place", branches);
        h.assertFalse(started.error(), started.content());
        int[] phase = {0};
        h.succeedWhen(() -> {
            gatherer.executionCoordinator().tick();
            builder.executionCoordinator().tick();
            runtime.coordination().tickTeams();
            if (phase[0] == 0) {
                var live = runtime.coordination().sharedObjectiveBranches(owner.getUUID());
                if (live.size() != 3
                        || live.getFirst().state() != dev.friendai.agent.coordination.TeamObjective.State.VERIFIED) {
                    h.assertTrue(false, "waiting for the verified collection branch");
                    return;
                }
                h.assertTrue(
                        live.get(1).state() == dev.friendai.agent.coordination.TeamObjective.State.BLOCKED
                                && live.get(1).blocker().contains("no eligible worker"),
                        "the handover waits for the busy builder: " + live);
                h.assertTrue(
                        live.get(2).state() == dev.friendai.agent.coordination.TeamObjective.State.PENDING,
                        "the placement waits for the handover prerequisite: " + live);
                h.assertValueEqual(gatherer.inventory().countItem(Items.OAK_LOG), 2, "nothing transferred yet");
                h.assertTrue(h.getLevel().getBlockState(site).isAir(), "nothing placed before the restart");

                // Simulated restart: in-memory objective is dropped and restored from the owner record.
                dev.friendai.server.agent.coordination.ObjectiveRestoreTestAccess.forgetLoaded(
                        runtime, owner.getUUID());
                runtime.coordination().tickTeams();
                var restored = runtime.coordination().sharedObjectiveBranches(owner.getUUID());
                h.assertValueEqual(restored.size(), 3, "all restored branches return");
                h.assertValueEqual(
                        restored.getFirst().state(),
                        dev.friendai.agent.coordination.TeamObjective.State.VERIFIED,
                        "verified collection progress survived");
                h.assertValueEqual(
                        restored.getFirst().worker(),
                        gatherer.companionId().orElseThrow(),
                        "collection worker attribution survived");
                h.assertValueEqual(restored.getFirst().verified(), 2, "measured collection progress survived");
                h.assertValueEqual(
                        restored.get(1).state(),
                        dev.friendai.agent.coordination.TeamObjective.State.BLOCKED,
                        "the waiting handover blocker survived");
                h.assertValueEqual(
                        restored.get(2).state(),
                        dev.friendai.agent.coordination.TeamObjective.State.PENDING,
                        "the dependent placement still waits");
                var plan = runtime.coordination().teamPlan(owner.getUUID());
                h.assertTrue(plan.present() && plan.active(), "the restored objective renders in the team plan");
                h.assertTrue(
                        plan.rows().stream()
                                .anyMatch(row ->
                                        row.worker().equals(gatherer.getName().getString())
                                                && row.verified() == 2
                                                && row.requested() == 2
                                                && row.state().equals("done")
                                                && row.evidence().equals("verified")),
                        "the plan shows the verified collection with its worker: " + plan.rows());
                h.assertTrue(
                        plan.rows().stream()
                                .anyMatch(row -> row.state().equals("blocked")
                                        && row.blocked()
                                        && row.evidence().contains("no eligible worker")),
                        "the plan names the waiting worker blocker: " + plan.rows());
                h.assertTrue(
                        plan.rows().stream()
                                .anyMatch(row -> row.state().equals("queued")
                                        && row.evidence().equals("waiting_for_prerequisite")),
                        "the plan shows the restored dependency: " + plan.rows());
                h.assertValueEqual(gatherer.inventory().countItem(Items.OAK_LOG), 2, "stock stayed with its carrier");
                builder.executionCoordinator().cancelPlan(busy, "test frees the builder");
                phase[0] = 1;
                h.assertTrue(false, "waiting for the restored handover and placement to finish");
                return;
            }
            if (phase[0] == 1) {
                if (runtime.coordination().hasRunningSharedObjective(owner.getUUID())) {
                    h.assertTrue(false, "waiting for the restored objective to settle");
                    return;
                }
                h.assertTrue(
                        runtime.coordination().sharedObjectiveComplete(owner.getUUID()),
                        "the restored objective completed exactly once");
                h.assertTrue(h.getLevel().getBlockState(site).is(Blocks.OAK_LOG), "the approved site got its block");
                h.assertValueEqual(gatherer.inventory().countItem(Items.OAK_LOG), 0, "the logs transferred once");
                h.assertValueEqual(
                        builder.inventory().countItem(Items.OAK_LOG), 1, "one log placed, one remains carried");
                h.assertTrue(
                        runtime.objectives().load(owner.getUUID()).isEmpty(),
                        "the finished objective is cleared from the owner record");
                phase[0] = 2;
            }
        });
    }

    /**
     * Repeatable provider-free base scenario: fixed base, two companions, a physical torch build through the real
     * supply and handover chain, a simulated restart between handover and placement, one recoverable blocked
     * placement and progression to the next development milestone. Fixed inputs produce comparable counters.
     */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 2600)
    public void providerFreeAutonomyTeamworkScenarioProducesComparableCounters(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "autonomy-scenario", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity supplier = manager.summon(owner);
        CompanionEntity builder = manager.create(owner, "Builder").body().orElseThrow();
        final int initialTorches = 4;
        supplier.inventory().addItem(new ItemStack(Items.TORCH, initialTorches));
        BlockPos anchor = h.absolutePos(new BlockPos(8, 2, 8));
        runtime.placeService()
                .book(supplier)
                .remember(
                        new dev.friendai.foundation.places.PlaceValues(
                                "base",
                                dev.friendai.foundation.places.PlaceKind.HOUSE,
                                "",
                                supplier.level().dimension().identifier().toString(),
                                new dev.friendai.foundation.spatial.Pos(anchor.getX(), anchor.getY(), anchor.getZ()),
                                2,
                                java.util.Set.of(),
                                dev.friendai.foundation.places.PlaceSource.MANUAL,
                                owner.getUUID(),
                                ""),
                        h.getLevel().getGameTime());
        java.util.concurrent.atomic.AtomicInteger fakeModelRequests = new java.util.concurrent.atomic.AtomicInteger();
        runtime.sessions().setGatewayOverride(owner.getUUID(), (system, messages, tools) -> {
            fakeModelRequests.incrementAndGet();
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        var driver = runtime.sessions().freeTime();
        var free = runtime.freeTime();
        driver.start(supplier, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        free.setDevelopment(
                owner.getUUID(),
                supplier.companionId().orElseThrow(),
                new dev.friendai.agent.autonomy.DevelopmentPlan.State("LIGHTING", System.currentTimeMillis(), "", ""));
        dev.friendai.server.agent.FreeTimeTickTestAccess.tick(driver, supplier, System.currentTimeMillis());
        h.assertTrue(
                runtime.coordination().hasRunningSharedObjective(owner.getUUID()),
                "the fixed-base lighting objective starts without a provider");
        var firstBranches = runtime.coordination().sharedObjectiveBranches(owner.getUUID());
        List<BlockPos> firstTargets = objectivePlacementTargets(firstBranches);
        h.assertValueEqual(firstTargets.size(), 2, "fixed input: two lights for a two-person crew");
        String initialSignature = objectiveSignature(firstBranches);
        BlockPos blockedTarget = firstTargets.getFirst();
        h.getLevel().setBlockAndUpdate(blockedTarget, Blocks.STONE.defaultBlockState());

        List<BlockPos> knownTargets = new ArrayList<>(firstTargets);
        java.util.Map<BlockPos, Boolean> wasTorch = new java.util.HashMap<>();
        for (BlockPos target : knownTargets) wasTorch.put(target, false);
        List<BlockPos> requiredTargets = new ArrayList<>();
        java.util.Set<java.util.UUID> verifiedBranchIds = new java.util.HashSet<>();
        java.util.Set<java.util.UUID> failedBranchIds = new java.util.HashSet<>();
        java.util.Map<String, String> attemptSignatures = new java.util.HashMap<>();
        attemptSignatures.put(initialSignature, "0:" + initialTorches + ":0");
        boolean[] wasRunning = {true};
        List<Double> sessionMicros = new ArrayList<>();
        int[] counters = new int[10]; // 0 ticks, 1 placementTransitions, 2 ownerInterventions, 3 restarts,
        // 4 repeatedWithoutEvidence, 5 failedBranches, 6 verifiedBranches, 7 verifiedWork, 8 providerRequests, 9 phase
        boolean[] sawDrop = {false};
        boolean[] sawPickup = {false};
        boolean[] interrupted = {false};
        counters[2] = 1; // the owner started free time once; no further order is needed
        h.succeedWhen(() -> {
            long started = System.nanoTime();
            supplier.executionCoordinator().tick();
            builder.executionCoordinator().tick();
            runtime.coordination().tickTeams();
            sessionMicros.add((System.nanoTime() - started) / 1000.0);
            counters[0]++;
            if (h.getLevel()
                            .getEntitiesOfClass(
                                    ItemEntity.class,
                                    supplier.getBoundingBox().inflate(8),
                                    entity -> entity.getItem().is(Items.TORCH))
                            .size()
                    > 0) {
                sawDrop[0] = true;
            }
            if (builder.inventory().countItem(Items.TORCH) >= 2) sawPickup[0] = true;
            for (BlockPos target : List.copyOf(knownTargets)) {
                boolean torch = h.getLevel().getBlockState(target).is(Blocks.TORCH);
                if (torch && !Boolean.TRUE.equals(wasTorch.get(target))) {
                    counters[1]++;
                    wasTorch.put(target, true);
                }
                h.assertTrue(
                        !torch || sawPickup[0], "a physical placement never precedes the observed handover pickup");
            }
            var branches = runtime.coordination().sharedObjectiveBranches(owner.getUUID());
            for (var branch : branches) {
                if (branch.state() == dev.friendai.agent.coordination.TeamObjective.State.VERIFIED
                        && verifiedBranchIds.add(branch.id())) {
                    counters[6]++;
                    counters[7] += Math.max(1, branch.verified());
                }
                if (branch.state() == dev.friendai.agent.coordination.TeamObjective.State.CANCELLED
                        && failedBranchIds.add(branch.id())) {
                    counters[5]++;
                }
            }
            boolean runningNow = runtime.coordination().hasRunningSharedObjective(owner.getUUID());
            if (runningNow && !wasRunning[0] && !branches.isEmpty()) {
                String signature = objectiveSignature(branches);
                String evidence =
                        torchCount(h, anchor, 6) + ":" + supplier.inventory().countItem(Items.TORCH) + ":"
                                + builder.inventory().countItem(Items.TORCH);
                String previous = attemptSignatures.putIfAbsent(signature, evidence);
                if (previous != null && previous.equals(evidence)) counters[4]++;
            }
            wasRunning[0] = runningNow;
            if (counters[9] == 0) {
                boolean collectionVerified = branches.size() >= 4
                        && branches.stream()
                                .filter(branch -> branch.description().startsWith("obtain "))
                                .allMatch(branch ->
                                        branch.state() == dev.friendai.agent.coordination.TeamObjective.State.VERIFIED);
                boolean handoverVerified = branches.stream()
                        .filter(branch -> branch.description().startsWith("hand "))
                        .allMatch(branch ->
                                branch.state() == dev.friendai.agent.coordination.TeamObjective.State.VERIFIED);
                boolean placementRunning = branches.stream()
                        .filter(branch -> branch.description().startsWith("place "))
                        .anyMatch(branch ->
                                branch.state() == dev.friendai.agent.coordination.TeamObjective.State.ADMITTED);
                if (!interrupted[0]
                        && collectionVerified
                        && handoverVerified
                        && placementRunning
                        && torchCount(h, anchor, 6) == 0) {
                    // Simulated restart between the verified handover and any placement.
                    dev.friendai.server.agent.coordination.ObjectiveRestoreTestAccess.forgetLoaded(
                            runtime, owner.getUUID());
                    runtime.coordination().tickTeams();
                    counters[3]++;
                    interrupted[0] = true;
                    h.assertTrue(
                            runtime.coordination().hasRunningSharedObjective(owner.getUUID()),
                            "the objective restores from its owner record");
                    h.assertTrue(false, "waiting after the simulated restart");
                    return;
                }
                if (runtime.coordination().hasRunningSharedObjective(owner.getUUID())) {
                    h.assertTrue(false, "waiting for the interrupted first attempt to settle");
                    return;
                }
                h.assertTrue(sawDrop[0] && sawPickup[0], "the first attempt observed a real throw and pickup");
                h.assertTrue(counters[3] == 1, "the restart happened while the placement was pending");
                long placed = firstTargets.stream()
                        .filter(target -> h.getLevel().getBlockState(target).is(Blocks.TORCH))
                        .count();
                h.assertValueEqual(placed, 1L, "the blocked first attempt placed one of two torches");
                h.assertFalse(
                        runtime.coordination().sharedObjectiveComplete(owner.getUUID()),
                        "a partial first attempt never closes the milestone");
                h.assertTrue(counters[5] >= 1, "the blocked placement is recorded as a failed branch");
                for (BlockPos target : firstTargets) {
                    if (h.getLevel().getBlockState(target).is(Blocks.TORCH)) requiredTargets.add(target);
                }
                h.getLevel().setBlockAndUpdate(blockedTarget, Blocks.AIR.defaultBlockState());
                dev.friendai.server.agent.FreeTimeTickTestAccess.tick(
                        driver, supplier, System.currentTimeMillis() + 120_000L);
                h.assertTrue(
                        runtime.coordination().hasRunningSharedObjective(owner.getUUID()),
                        "only the remaining deficit retries");
                var retried = runtime.coordination().sharedObjectiveBranches(owner.getUUID());
                List<BlockPos> retryTargets = objectivePlacementTargets(retried);
                requiredTargets.addAll(retryTargets);
                knownTargets.addAll(retryTargets);
                for (BlockPos target : retryTargets) wasTorch.putIfAbsent(target, false);
                counters[9] = 1;
                h.assertTrue(false, "waiting for the retried lightning objective to finish");
                return;
            }
            if (counters[9] == 1) {
                if (runtime.coordination().hasRunningSharedObjective(owner.getUUID())) {
                    h.assertTrue(false, "waiting for the retried objective to settle");
                    return;
                }
                h.assertTrue(
                        runtime.coordination().sharedObjectiveComplete(owner.getUUID()),
                        "the remaining deficit objective completed");
                for (BlockPos target : requiredTargets) {
                    h.assertTrue(
                            h.getLevel().getBlockState(target).is(Blocks.TORCH),
                            "every required block stands at its approved site: " + target);
                }
                h.assertValueEqual(requiredTargets.size(), 2, "the fixed build requires exactly two torches");
                h.assertValueEqual(torchCount(h, anchor, 6), 2, "no torch was placed at a wrong site");
                h.assertValueEqual(counters[1], 2, "no placement was repeated or duplicated");
                h.assertTrue(
                        counters[4] <= 1,
                        "repeated attempts without new evidence stay bounded: " + counters[4] + " signatures="
                                + attemptSignatures);
                int totalTorches = supplier.inventory().countItem(Items.TORCH)
                        + builder.inventory().countItem(Items.TORCH)
                        + torchCount(h, anchor, 6);
                h.assertValueEqual(
                        totalTorches, initialTorches, "materials are conserved across handover, placement and retry");
                dev.friendai.server.agent.FreeTimeTickTestAccess.tick(
                        driver, supplier, System.currentTimeMillis() + 360_000L);
                var next = free.state(owner.getUUID())
                        .developmentFor(supplier.companionId().orElseThrow());
                h.assertTrue(
                        next != null && next.active() && !"LIGHTING".equals(next.milestoneId()),
                        "a verified build advances to the next eligible milestone: " + next);
                counters[8] = fakeModelRequests.get();
                h.assertTrue(counters[8] <= 8, "local fake-gateway model requests stay bounded: " + counters[8]);
                writeAutonomyScenarioReport(
                        h,
                        counters,
                        next.milestoneId(),
                        fakeModelRequests.get(),
                        sessionMicros,
                        supplier.inventory().countItem(Items.TORCH),
                        builder.inventory().countItem(Items.TORCH));
                counters[9] = 2;
            }
        });
    }

    private static java.nio.file.Path scenarioOutputDirectory() {
        java.nio.file.Path cwd = java.nio.file.Path.of("").toAbsolutePath();
        for (java.nio.file.Path candidate = cwd; candidate != null; candidate = candidate.getParent()) {
            if (java.nio.file.Files.isRegularFile(candidate.resolve("settings.gradle"))) {
                return candidate.resolve("build");
            }
        }
        return cwd.resolve("build");
    }

    private static String objectiveSignature(List<dev.friendai.agent.coordination.TeamObjective.Branch> branches) {
        return branches.stream()
                .map(branch -> branch.description() + "/" + branch.requested())
                .sorted()
                .reduce("", (left, right) -> left + "|" + right);
    }

    private static int torchCount(GameTestHelper h, BlockPos center, int radius) {
        int count = 0;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dy = -2; dy <= 4; dy++) {
                    if (h.getLevel().getBlockState(center.offset(dx, dy, dz)).is(Blocks.TORCH)) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    private static void writeAutonomyScenarioReport(
            GameTestHelper h,
            int[] counters,
            String nextMilestone,
            int modelRequests,
            List<Double> sessionMicros,
            int supplierTorches,
            int builderTorches) {
        var report = new JsonObject();
        report.addProperty("format", 1);
        report.addProperty("scenario", "autonomy-teamwork-v1");
        var inputs = new JsonObject();
        inputs.addProperty("base", "8,2,8");
        inputs.addProperty("crew", 2);
        inputs.addProperty("initialTorches", 4);
        inputs.addProperty("milestone", "LIGHTING");
        inputs.addProperty("siteRadius", 6);
        inputs.addProperty("obstacle", "first-target");
        inputs.addProperty("restart", "after-handover");
        report.add("fixedInputs", inputs);
        report.addProperty("ticks", counters[0]);
        report.addProperty("physicalPlacements", counters[1]);
        report.addProperty("ownerInterventions", counters[2]);
        report.addProperty("restarts", counters[3]);
        report.addProperty("repeatedAttemptsWithoutNewEvidence", counters[4]);
        report.addProperty("failedBranches", counters[5]);
        report.addProperty("verifiedBranches", counters[6]);
        report.addProperty("verifiedWork", counters[7]);
        report.addProperty("providerFree", true);
        report.addProperty("fakeGatewayRequests", modelRequests);
        report.addProperty("liveProviderRequests", 0);
        report.addProperty("nextMilestone", nextMilestone);
        report.addProperty("supplierTorchesLeft", supplierTorches);
        report.addProperty("builderTorchesLeft", builderTorches);
        var distribution = dev.friendai.agent.eval.EvaluationMetrics.distribution(
                sessionMicros.stream().map(Double::longValue).toList());
        report.add("sessionStageMicros", new com.google.gson.Gson().toJsonTree(distribution));
        try {
            java.nio.file.Path dir = scenarioOutputDirectory();
            java.nio.file.Files.createDirectories(dir);
            String json = new com.google.gson.GsonBuilder()
                    .serializeNulls()
                    .setPrettyPrinting()
                    .create()
                    .toJson(report);
            java.nio.file.Files.writeString(
                    dir.resolve("autonomy-scenario.json"), json, java.nio.charset.StandardCharsets.UTF_8);
            String md = "# Autonomy teamwork scenario\n\n"
                    + "- ticks: " + counters[0] + "\n"
                    + "- physical placements: " + counters[1] + "\n"
                    + "- verified work: " + counters[7] + " across " + counters[6] + " branches\n"
                    + "- repeated attempts without new evidence: " + counters[4] + "\n"
                    + "- owner interventions: " + counters[2] + "\n"
                    + "- restarts: " + counters[3] + "\n"
                    + "- next milestone: " + nextMilestone + "\n"
                    + "- fake gateway requests: " + modelRequests + " (no live provider)\n"
                    + "- session-stage micros p50: " + distribution.p50() + ", observed: " + distribution.observed()
                    + "\n";
            java.nio.file.Files.writeString(
                    dir.resolve("autonomy-scenario.md"), md, java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException failure) {
            h.fail("scenario report: " + failure.getMessage());
        }
    }

    /**
     * A worker without an explicit owner follow choice regroups with the assigning leader after successful delegated
     * work, finishes other queued work first, keeps an explicit owner choice, and never auto-regroups after a failed,
     * cancelled or owner-stopped assignment.
     */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 1600)
    public void delegatedWorkerAutoRegroupsWithLeaderAfterVerifiedWork(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "auto-regroup", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity worker = manager.create(owner, "Worker").body().orElseThrow();
        dev.friendai.foundation.companion.CompanionId leaderId =
                leader.companionId().orElseThrow();
        worker.inventory().setItem(0, new ItemStack(Items.BIRCH_LOG, 3));
        leader.teleportTo(
                h.absoluteVec(new Vec3(11.5, 2.0, 11.5)).x,
                h.absoluteVec(new Vec3(11.5, 2.0, 11.5)).y,
                h.absoluteVec(new Vec3(11.5, 2.0, 11.5)).z);
        worker.teleportTo(
                h.absoluteVec(new Vec3(5.5, 2.0, 8.5)).x,
                h.absoluteVec(new Vec3(5.5, 2.0, 8.5)).y,
                h.absoluteVec(new Vec3(5.5, 2.0, 8.5)).z);
        JsonObject inner = new JsonObject();
        inner.addProperty("item", "minecraft:birch_log");
        inner.addProperty("count", 2);
        ToolResult assigned = run(runtime, leader, "assign_task", assignArgs("Worker", "obtain_item", inner), owner);
        h.assertFalse(assigned.error(), assigned.content());
        int[] phase = {0};
        h.succeedWhen(() -> {
            leader.executionCoordinator().tick();
            worker.executionCoordinator().tick();
            if (phase[0] == 0) {
                if (!leaderId.equals(worker.autoRegroupLeader())) {
                    h.assertTrue(false, "waiting for the verified delegated job to set regroup");
                    return;
                }
                h.assertTrue(worker.explicitFollowTarget().isEmpty(), "no explicit owner choice was stored");
                // Another queued job runs before the idle regroup follow.
                worker.executionCoordinator()
                        .enqueue(
                                new dev.friendai.execution.queue.QueuedStep(
                                        "wait",
                                        new JsonObject(),
                                        null,
                                        List.of(),
                                        dev.friendai.execution.queue.GuardAction.WAIT,
                                        dev.friendai.execution.queue.FailurePolicy.ASK,
                                        1,
                                        List.of(),
                                        owner.getUUID(),
                                        false),
                                context -> new dev.friendai.features.interaction.minecraft.task.WaitTask(30));
                phase[0] = 1;
                h.assertTrue(false, "waiting for the queued job to run first");
                return;
            }
            if (phase[0] == 1) {
                if (!"wait"
                        .equals(
                                worker.currentTask() == null
                                        ? ""
                                        : worker.currentTask().type())) {
                    h.assertTrue(false, "waiting for the queued job to take the body");
                    return;
                }
                h.assertTrue(leaderId.equals(worker.autoRegroupLeader()), "regroup survives queued work");
                phase[0] = 2;
                h.assertTrue(false, "waiting for queued work to finish and regroup follow to start");
                return;
            }
            if (phase[0] == 2) {
                var follow =
                        worker.currentTask() instanceof dev.friendai.features.navigation.minecraft.task.FollowTask f
                                ? f
                                : null;
                if (follow == null || !leaderId.equals(follow.targetCompanion())) {
                    h.assertTrue(false, "waiting for the worker to follow the assigning leader");
                    return;
                }
                // An owner stop clears the automatic regroup target.
                worker.executionCoordinator().stop("owner stop");
                h.assertTrue(worker.autoRegroupLeader() == null, "an owner stop clears auto regroup");
                // An explicit owner choice is kept across later delegated work.
                worker.setFollowTarget(dev.friendai.agent.chat.FollowTargetSetting.OWNER_SETTING);
                ToolResult second =
                        run(runtime, leader, "assign_task", assignArgs("Worker", "obtain_item", inner), owner);
                h.assertFalse(second.error(), second.content());
                phase[0] = 3;
                h.assertTrue(false, "waiting for the second verified delegated job");
                return;
            }
            if (phase[0] == 3) {
                if (!runtime.coordination().teamOutcomes(owner.getUUID()).isEmpty()
                        && worker.executionCoordinator().queue().jobs().stream()
                                .anyMatch(job -> !JobQueue.terminal(job))) {
                    h.assertTrue(false, "waiting for the second delegated job to settle");
                    return;
                }
                h.assertValueEqual(
                        worker.explicitFollowTarget().orElse(null),
                        dev.friendai.agent.chat.FollowTargetSetting.OWNER_SETTING,
                        "the explicit owner choice remains");
                h.assertTrue(worker.autoRegroupLeader() == null, "explicit choice blocks automatic regroup");
                // A failed delegated job never sets automatic regroup.
                worker.setFollowTarget(null);
                JsonObject missing = new JsonObject();
                missing.addProperty("block", "minecraft:stone");
                BlockPos target = h.absolutePos(new BlockPos(6, 2, 8));
                missing.addProperty("x", target.getX());
                missing.addProperty("y", target.getY());
                missing.addProperty("z", target.getZ());
                ToolResult failing =
                        run(runtime, leader, "assign_task", assignArgs("Worker", "place_block", missing), owner);
                h.assertFalse(failing.error(), failing.content());
                phase[0] = 4;
                h.assertTrue(false, "waiting for the failing delegated job to settle");
                return;
            }
            if (phase[0] == 4) {
                if (worker.executionCoordinator().queue().jobs().stream().anyMatch(job -> !JobQueue.terminal(job))) {
                    h.assertTrue(false, "waiting for the failing job to settle");
                    return;
                }
                h.assertTrue(worker.autoRegroupLeader() == null, "a failed delegated job never sets automatic regroup");
                phase[0] = 5;
            }
        });
    }

    private static JsonObject waitArgs(int seconds) {
        JsonObject args = new JsonObject();
        args.addProperty("seconds", seconds);
        return args;
    }

    private static JsonObject waitStockArgs(int seconds, String item, int count) {
        JsonObject args = waitArgs(seconds);
        args.addProperty("item", item);
        args.addProperty("count", count);
        return args;
    }

    private static long teamJobCount(CompanionEntity body) {
        return body.executionCoordinator().queue().jobs().stream()
                .filter(job -> !job.team().isBlank() && !JobQueue.terminal(job))
                .count();
    }

    private static ToolResult run(
            ServerRuntime runtime, CompanionEntity body, String tool, JsonObject args, ServerPlayer owner) {
        ToolCall call = new ToolCall("test-" + java.util.UUID.randomUUID(), tool, args, args.toString(), null);
        return runtime.sessions()
                .runTool(body, call, new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER));
    }

    private static boolean hasKey(net.minecraft.network.chat.Component component, String key) {
        if (component.getContents() instanceof TranslatableContents translatable
                && translatable.getKey().equals(key)) {
            return true;
        }
        for (net.minecraft.network.chat.Component sibling : component.getSiblings()) {
            if (hasKey(sibling, key)) return true;
        }
        return false;
    }

    /** A competing request can promise only crew surplus, and stopping the objective releases its claim. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void crewReservationLimitsCompetingRequestToSurplusAndReleasesOnStop(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "team-reserved", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity carrier = manager.summon(owner);
        CompanionEntity worker = manager.create(owner, "Worker").body().orElseThrow();
        CompanionEntity requester = manager.create(owner, "Requester").body().orElseThrow();
        carrier.inventory().addItem(new ItemStack(Items.OAK_LOG, 5));
        List<dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch> branches =
                List.of(new dev.friendai.server.agent.coordination.ServerCoordination.ObjectiveBranch(
                        dev.friendai.agent.coordination.TeamObjective.Role.GATHER,
                        "gather oak logs",
                        worker.getName().getString(),
                        "wait",
                        waitStockArgs(30, "minecraft:oak_log", 3),
                        -1,
                        3,
                        List.of()));
        h.assertTrue(
                runtime.coordination().startSharedObjective(owner, "reserved logs", branches),
                "the objective is admitted with its stock claim");
        ToolResult refused = runtime.coordination()
                .requestTeamItem(requester, carrier.getName().getString(), "minecraft:oak_log", 3);
        h.assertTrue(
                refused.error(), "the reserved three logs cannot be promised to competing work: " + refused.content());
        h.assertTrue(refused.content().contains("reserved") || refused.content().contains("free"), refused.content());
        h.assertTrue(runtime.coordination().stopSharedObjective(owner.getUUID()), "the objective is stopped");
        ToolResult allowed = runtime.coordination()
                .requestTeamItem(requester, carrier.getName().getString(), "minecraft:oak_log", 3);
        h.assertFalse(allowed.error(), "stopping releases exactly the objective's reservation: " + allowed.content());
        h.succeed();
    }

    /** A live sibling route report hides one remembered site until an opening report supersedes it. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void sharedRouteObservationHidesBlockedSiteUntilOpened(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "team-observations", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner);
        CompanionEntity second = manager.create(owner, "Second").body().orElseThrow();
        var context = new dev.friendai.task.TaskContext(first, h.getLevel());
        var book = context.ownerKnowledge();
        long now = h.getLevel().getServer().overworld().getGameTime();
        String dimension = h.getLevel().dimension().identifier().toString();
        BlockPos firstPos = first.blockPosition().offset(5, 0, 5);
        BlockPos secondPos = first.blockPosition().offset(-5, 0, -5);
        long firstSite = book.observe(
                new dev.friendai.features.knowledge.ResourceObservation(
                        "minecraft:oak_log",
                        new dev.friendai.features.knowledge.ResourceObservation.Location(
                                dimension,
                                new dev.friendai.foundation.spatial.Pos(
                                        firstPos.getX(), firstPos.getY(), firstPos.getZ())),
                        new dev.friendai.foundation.spatial.Pos(
                                second.blockPosition().getX(),
                                second.blockPosition().getY(),
                                second.blockPosition().getZ()),
                        now),
                "minecraft:oak_log");
        long secondSite = book.observe(
                new dev.friendai.features.knowledge.ResourceObservation(
                        "minecraft:oak_log",
                        new dev.friendai.features.knowledge.ResourceObservation.Location(
                                dimension,
                                new dev.friendai.foundation.spatial.Pos(
                                        secondPos.getX(), secondPos.getY(), secondPos.getZ())),
                        new dev.friendai.foundation.spatial.Pos(
                                second.blockPosition().getX(),
                                second.blockPosition().getY(),
                                second.blockPosition().getZ()),
                        now),
                "minecraft:oak_log");
        var before = runtime.resourceCandidates().plannerCandidates(second, 4).stream()
                .map(dev.friendai.features.acquisition.ResourceCandidate::siteId)
                .toList();
        h.assertTrue(before.contains(firstSite) && before.contains(secondSite), "both sites are offered: " + before);
        h.assertTrue(first.companionId().isPresent() && second.companionId().isPresent(), "both ids exist");
        book.shareObservation(new dev.friendai.features.knowledge.ResourceKnowledge.SharedObservation(
                "route",
                dimension,
                new dev.friendai.foundation.spatial.Pos(firstPos.getX(), firstPos.getY(), firstPos.getZ()),
                first.companionId().orElseThrow(),
                now,
                now + 600,
                true,
                "farm entrance blocked"));
        var blocked = runtime.resourceCandidates().plannerCandidates(second, 4).stream()
                .map(dev.friendai.features.acquisition.ResourceCandidate::siteId)
                .toList();
        h.assertTrue(blocked.contains(secondSite), "the alternate site stays eligible: " + blocked);
        h.assertFalse(blocked.contains(firstSite), "the sibling report hides the blocked entrance: " + blocked);
        book.shareObservation(new dev.friendai.features.knowledge.ResourceKnowledge.SharedObservation(
                "route",
                dimension,
                new dev.friendai.foundation.spatial.Pos(firstPos.getX(), firstPos.getY(), firstPos.getZ()),
                second.companionId().orElseThrow(),
                now + 10,
                now + 700,
                false,
                "entrance opened"));
        var reopened = runtime.resourceCandidates().plannerCandidates(second, 4).stream()
                .map(dev.friendai.features.acquisition.ResourceCandidate::siteId)
                .toList();
        h.assertTrue(reopened.contains(firstSite), "opening the entrance supersedes the stale report: " + reopened);
        h.succeed();
    }

    /** A clear work order keeps the crew tools available to the leader on its very first request. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void leaderKeepsCrewToolsOnAClearWorkOrder(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "leader-tools", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        List<List<String>> offered = java.util.Collections.synchronizedList(new ArrayList<>());
        runtime.sessions().setGatewayOverride(leader.companionId().orElseThrow(), (system, messages, tools) -> {
            offered.add(tools.stream()
                    .map(dev.friendai.agent.llm.model.ToolSpec::name)
                    .toList());
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        runtime.sessions()
                .post(
                        owner.getUUID(),
                        leader.companionId().orElseThrow(),
                        new BrainEvent.PlayerSaid(
                                owner.getUUID(),
                                owner.getName().getString(),
                                "mine some stone",
                                BrainEvent.Source.CHAT));
        h.succeedWhen(() -> {
            leader.executionCoordinator().tick();
            synchronized (offered) {
                if (offered.isEmpty()) return;
                List<String> first = offered.getFirst();
                h.assertTrue(first.contains("assign_task"), "the leader sees assign_task on a clear order: " + first);
                h.assertTrue(
                        first.contains("start_shared_objective"),
                        "the leader sees start_shared_objective on a clear order: " + first);
                h.assertTrue(first.contains("team_status"), "the leader sees team_status on a clear order: " + first);
            }
        });
    }

    /** The leader can hand work to an idle same-dimension teammate outside its hearing radius. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void leaderAssignsWorkToAFarSameDimensionTeammate(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "leader-far-assign", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity worker = manager.create(owner, "FarWorker").body().orElseThrow();
        var workerId = worker.companionId().orElseThrow();
        runtime.sessions()
                .setGatewayOverride(
                        workerId,
                        (system, messages, tools) -> CompletableFuture.completedFuture(
                                new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0))));
        GameTestSupport.keepLoaded(h, 2, 2, 76, 4);
        var far = h.absoluteVec(new Vec3(74.0, 2.0, 2.0));
        worker.teleportTo(far.x, far.y, far.z);
        h.assertFalse(
                CompanionSpeaker.canHearTeammate(leader, worker, runtime.config().chat.hearingRadius),
                "precondition: the teammate is out of hearing range");
        h.assertTrue(manager.findById(workerId).isPresent(), "precondition: the far teammate stays loaded");
        JsonObject wait = new JsonObject();
        wait.addProperty("seconds", 30);
        ToolResult assigned = run(runtime, leader, "assign_task", assignArgs("FarWorker", "wait", wait), owner);
        h.assertFalse(assigned.error(), "a far loaded teammate accepts the assignment: " + assigned.content());
        h.assertTrue(
                worker.executionCoordinator().queue().jobs().stream()
                        .anyMatch(job -> "wait".equals(job.tool()) && !JobQueue.terminal(job)),
                "the far teammate queued the assigned job");
        runtime.coordination().stopSharedObjective(owner.getUUID());
        h.succeed();
    }

    /** The leader's active free-time development shift immediately enlists an idle sibling on another milestone. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void leaderFreeTimeDevelopmentEnlistsAnIdleSibling(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "leader-crew-dev", 2, 2, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity sibling = manager.create(owner, "Helper").body().orElseThrow();
        int[] proposals = {0};
        runtime.sessions().setPlannerOverride(owner.getUUID(), input -> {
            proposals[0]++;
            return CompletableFuture.completedFuture(waitProposal());
        });
        runtime.sessions()
                .setGatewayOverride(
                        leader.companionId().orElseThrow(),
                        (system, messages, tools) -> CompletableFuture.completedFuture(
                                new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0))));
        runtime.sessions()
                .setGatewayOverride(
                        sibling.companionId().orElseThrow(),
                        (system, messages, tools) -> CompletableFuture.completedFuture(
                                new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0))));
        var driver = runtime.sessions().freeTime();
        var leaderId = leader.companionId().orElseThrow();
        var siblingId = sibling.companionId().orElseThrow();
        driver.start(leader, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        long now = System.currentTimeMillis() + 120_000L;
        dev.friendai.server.agent.FreeTimeTickTestAccess.tick(driver, leader, now);
        h.assertTrue(
                driver.state(owner.getUUID()).awaitingChoiceFor(leaderId),
                "the leader chooses its first free-time activity");
        ToolResult chosen = driver.choose(leader, "build a shelter", List.of(), "", 5, "BUILD");
        h.assertFalse(chosen.error(), "the leader starts its development shift: " + chosen.content());
        h.succeedWhen(() -> {
            dev.friendai.server.agent.FreeTimeTickTestAccess.tick(driver, leader, now + 1_000L);
            var state = driver.state(owner.getUUID());
            var leaderMilestone = state.developmentFor(leaderId);
            var siblingMilestone = state.developmentFor(siblingId);
            h.assertTrue(leaderMilestone != null, "the leader resolved its milestone: " + state);
            h.assertTrue(siblingMilestone != null, "the idle sibling got its own milestone: " + state);
            h.assertTrue(
                    !leaderMilestone.milestoneId().equals(siblingMilestone.milestoneId()),
                    "the crew advances different milestones: " + leaderMilestone + " / " + siblingMilestone);
            h.assertTrue(
                    state.shiftFor(siblingId) != null, "the idle sibling received a free-time shift at once: " + state);
            h.assertTrue(proposals[0] >= 2, "both the leader and the sibling got planner work: " + proposals[0]);
            driver.stop(owner.getUUID(), "test over");
            runtime.sessions().setPlannerOverride(owner.getUUID(), null);
        });
    }

    /** One wait step, the smallest plan a free-time shift can queue in tests. */
    private static dev.friendai.agent.plan.PlanProposal waitProposal() {
        JsonObject args = new JsonObject();
        args.addProperty("seconds", 30);
        var step = new dev.friendai.execution.queue.QueuedStep(
                "wait",
                args.deepCopy(),
                null,
                List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                null,
                1,
                List.of());
        JsonArray steps = new JsonArray();
        JsonObject node = new JsonObject();
        node.addProperty("tool", "wait");
        node.add("args", args.deepCopy());
        steps.add(node);
        return new dev.friendai.agent.plan.PlanProposal(
                new dev.friendai.execution.queue.PlanDefinition(
                        List.of(new dev.friendai.execution.queue.PlanNode.Action(step))),
                steps,
                "",
                "");
    }

    /** An idle worker's work request reaches its leader, who can queue one authorized task for it. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void workRequestReachesLeaderAndQueuesOneAssignment(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "work-request", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity worker = manager.create(owner, "Worker").body().orElseThrow();
        JsonObject wait = new JsonObject();
        wait.addProperty("seconds", 30);
        JsonObject assign = assignArgs("Worker", "wait", wait);
        assign.addProperty("message", "Worker, wait here a moment.");
        List<List<dev.friendai.agent.llm.model.Message>> leaderRequests =
                java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        int[] requests = {0};
        runtime.sessions().setGatewayOverride(leader.companionId().orElseThrow(), (system, messages, tools) -> {
            leaderRequests.add(new ArrayList<>(messages));
            requests[0]++;
            if (requests[0] == 1) {
                return CompletableFuture.completedFuture(new LlmResponse(
                        "I have a small task for Worker.",
                        List.of(new ToolCall("w1", "assign_task", assign, assign.toString(), null)),
                        StopReason.TOOL_USE,
                        new Usage(0, 0)));
            }
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        runtime.sessions()
                .setGatewayOverride(
                        worker.companionId().orElseThrow(),
                        (system, messages, tools) -> CompletableFuture.completedFuture(
                                new LlmResponse("Waiting as asked.", List.of(), StopReason.END, new Usage(0, 0))));
        runtime.sessions()
                .post(
                        owner.getUUID(),
                        leader.companionId().orElseThrow(),
                        new BrainEvent.TeammateOpening(
                                worker.companionId().orElseThrow(),
                                worker.getName().getString(),
                                dev.friendai.features.social.TopicBank.WORK_REQUEST_TOPIC));
        h.succeedWhen(() -> {
            leader.executionCoordinator().tick();
            worker.executionCoordinator().tick();
            synchronized (leaderRequests) {
                if (leaderRequests.isEmpty()) return;
                h.assertTrue(
                        leaderRequests.getFirst().stream()
                                .anyMatch(message -> message.text() != null
                                        && message.text().contains("ask for work or a next task")),
                        "the leader receives the work request event: " + leaderRequests.getFirst());
            }
            var jobs = worker.executionCoordinator().queue().jobs().stream()
                    .filter(job -> "wait".equals(job.tool()) && !JobQueue.terminal(job))
                    .toList();
            if (jobs.isEmpty()) return;
            h.assertValueEqual(jobs.size(), 1, "the leader queued exactly one assignment for the requester");
            h.assertTrue(
                    jobs.getFirst().team() != null && !jobs.getFirst().team().isBlank(),
                    "the assignment is tagged as crew work");
        });
    }
}
