package dev.friendai.test;

import com.google.gson.JsonObject;
import dev.friendai.agent.coordination.TeamAssignment;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;

/** Crew talk, leader delegation, the team status view and a leader stop, isolated from the crew-order fixtures. */
public class TeamDelegationTests {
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
    public void theLeaderDelegatesToTwoCompanionsAndReportsTheTeam(GameTestHelper h) {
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
        h.setBlock(new BlockPos(6, 2, 6), Blocks.OAK_LOG);
        h.setBlock(new BlockPos(8, 2, 6), Blocks.OAK_LOG);
        JsonObject inner = new JsonObject();
        inner.addProperty("block", "minecraft:oak_log");
        inner.addProperty("count", 1);
        JsonObject assign = assignArgs("Second", "mine_blocks", inner);

        h.assertTrue(run(runtime, sibling, "assign_task", assign, owner).error(), "a non-leader cannot assign work");
        h.assertTrue(
                run(runtime, leader, "assign_task", assignArgs("Nobody", "mine_blocks", inner), owner)
                        .error(),
                "an unknown teammate is refused");
        ToolResult first = run(runtime, leader, "assign_task", assign, owner);
        h.assertFalse(first.error(), "the leader assigns the first task: " + first.content());
        ToolResult secondTask = run(runtime, leader, "assign_task", assignArgs("Third", "mine_blocks", inner), owner);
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

        h.succeedWhen(() -> {
            sibling.executionCoordinator().tick();
            other.executionCoordinator().tick();
            ownerOnline.channel().flushOutbound();
            TeamAssignment.Report report =
                    runtime.coordination().teamReport(owner.getUUID()).orElse(null);
            if (report == null || report.remaining() != 0) {
                return;
            }
            h.assertValueEqual(report.workers(), 2, "the aggregate counts both workers: " + report);
            boolean chatted = ownerOnline.drainSystemMessages().stream()
                    .anyMatch(message -> message.getContents() instanceof TranslatableContents text
                            && text.getKey().startsWith("friendai.team.delegation_"));
            h.assertFalse(chatted, "the team report is logged, not posted to chat");
        });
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

    private static JsonObject assignArgs(String name, String tool, JsonObject inner) {
        JsonObject args = new JsonObject();
        args.addProperty("name", name);
        args.addProperty("tool", tool);
        args.addProperty("arguments", inner.toString());
        return args;
    }

    private static ToolResult run(
            ServerRuntime runtime, CompanionEntity body, String tool, JsonObject args, ServerPlayer owner) {
        ToolCall call = new ToolCall("test-" + java.util.UUID.randomUUID(), tool, args, args.toString(), null);
        return runtime.sessions()
                .runTool(body, call, new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER));
    }
}
