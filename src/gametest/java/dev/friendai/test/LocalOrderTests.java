package dev.friendai.test;

import dev.friendai.agent.autonomy.FreeTime;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.server.agent.chat.ChatRouter;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

/** Exact owner orders run through the tool registry even when the model is unavailable. */
public class LocalOrderTests {
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void followOrderStartsWithoutAModel(GameTestHelper h) {
        var owner = online(h, "local-follow", 61);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        offline(h, owner);
        ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ follow me");
        h.assertValueEqual(currentTask(companion), "follow", "the order must start the follow task");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void theOwnerCanHandLeadershipOverWithoutAModel(GameTestHelper h) {
        var owner = online(h, "local-leader", 75);
        var runtime = GameTestSupport.runtime(h);
        var manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner);
        var second = manager.create(owner, null);
        h.assertTrue(
                second.created(),
                "the second companion must be admitted: " + second.reason().orElse("ok"));
        CompanionEntity secondBody = second.body().orElseThrow();
        var secondId = secondBody.companionId().orElseThrow();
        h.assertTrue(manager.roster().rename(secondId, "Beck").admitted(), "the second body gets a name");
        h.assertValueEqual(
                manager.roster().roster().primaryId(owner.getUUID()),
                java.util.Optional.of(first.companionId().orElseThrow()),
                "the first body leads before the order");

        ChatRouter.onChat(runtime, owner, "Beck, теперь ты главный");

        h.assertValueEqual(
                manager.roster().roster().primaryId(owner.getUUID()),
                java.util.Optional.of(secondId),
                "the named companion becomes the leader without a model");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void stayAndComeUseTheirTasks(GameTestHelper h) {
        var owner = online(h, "local-stay", 63);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        offline(h, owner);
        ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ stay");
        h.assertValueEqual(currentTask(companion), "stay", "stay");
        companion.executionCoordinator().stop("test");
        ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ come here");
        h.assertValueEqual(currentTask(companion), "go_to", "come");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void stopEndsTheCurrentOrder(GameTestHelper h) {
        var owner = online(h, "local-stop", 65);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        offline(h, owner);
        ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ stay");
        h.assertValueEqual(currentTask(companion), "stay", "stay first");
        ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ stop");
        String after = currentTask(companion);
        h.assertTrue(!"stay".equals(after), "stop must end the stay task, was " + after);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void ownerStopCancelsFreeTimeAndThePendingReply(GameTestHelper h) {
        var owner = online(h, "local-stop-pending", 71);
        var runtime = GameTestSupport.runtime(h);
        var companion = runtime.companions().summon(owner);
        var requested = new AtomicBoolean();
        var reply = new CompletableFuture<LlmResponse>();
        runtime.sessions().setGatewayOverride(owner.getUUID(), (system, messages, tools) -> {
            requested.set(true);
            return reply;
        });
        ChatRouter.onChat(runtime, owner, "@ stay");
        ChatRouter.onChat(runtime, owner, "@ why did you say stop?");
        h.assertValueEqual(currentTask(companion), "stay", "a question that mentions stop leaves the task running");
        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(requested.get(), "the question reaches the model"))
                .thenExecute(() -> {
                    runtime.freeTime().start(owner.getUUID(), FreeTime.Origin.COMMAND, "", System.currentTimeMillis());
                    runtime.freeTime().awaitChoice(owner.getUUID());
                    h.assertTrue(
                            runtime.freeTime().state(owner.getUUID()).awaitingChoice(), "free time awaits a choice");
                    h.assertFalse(reply.isDone(), "the model is still answering");
                    ChatRouter.onChat(runtime, owner, "@ stop");
                    h.assertFalse(runtime.freeTime().state(owner.getUUID()).on(), "the owner's stop ends free time");
                    h.assertFalse("stay".equals(currentTask(companion)), "the owner's stop ends the task");
                    h.assertTrue(reply.isCancelled(), "the owner's stop cancels the pending model reply");
                })
                .thenSucceed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void onlyTheOwnerStopEndsFreeTime(GameTestHelper h) {
        var owner = online(h, "local-stop-owner", 73);
        var guest = GameTestSupport.onlinePlayer(h, "local-stop-guest", 3, 73, 3, true)
                .player();
        var runtime = GameTestSupport.runtime(h);
        var companion = runtime.companions().summon(owner);
        offline(h, owner);
        ChatRouter.onChat(runtime, owner, "@ stay");
        runtime.freeTime().start(owner.getUUID(), FreeTime.Origin.COMMAND, "", System.currentTimeMillis());

        ChatRouter.onChat(runtime, guest, "@ stop");
        h.assertValueEqual(currentTask(companion), "stay", "a guest cannot stop the task");
        h.assertTrue(runtime.freeTime().state(owner.getUUID()).on(), "a guest cannot turn off free time");

        runtime.memory()
                .book(owner.getUUID())
                .setTrusted(guest.getUUID(), guest.getName().getString(), true, h.getTick());
        ChatRouter.onChat(runtime, guest, "@ stop");
        h.assertFalse("stay".equals(currentTask(companion)), "a trusted player can still stop the task");
        h.assertTrue(runtime.freeTime().state(owner.getUUID()).on(), "a trusted player's stop leaves free time on");
        runtime.sessions().freeTime().stop(owner.getUUID(), "test over");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aGuestCannotOrderTheCompanion(GameTestHelper h) {
        GameTestSupport.platformAt(h, 66, 16);
        var owner = GameTestSupport.onlinePlayer(h, "local-owner", 2, 67, 2, true);
        var guest = GameTestSupport.onlinePlayer(h, "local-guest", 3, 67, 3, true);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner.player());
        offline(h, owner.player());
        ChatRouter.onChat(GameTestSupport.runtime(h), guest.player(), "@ follow me");
        h.assertTrue(companion.executionCoordinator().current().isEmpty(), "a guest must not start work");
        h.assertTrue(
                guest.drainSystemMessages().stream()
                        .anyMatch(message -> message.getString().contains("access")),
                "a guest must be told they have no access");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aQuestionIsNotAnOrder(GameTestHelper h) {
        var owner = online(h, "local-question", 69);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        offline(h, owner);
        ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ why did you follow me?");
        h.assertTrue(companion.executionCoordinator().current().isEmpty(), "a question must not start a task");
        h.succeed();
    }

    private static net.minecraft.server.level.ServerPlayer online(GameTestHelper h, String name, int y) {
        GameTestSupport.platformAt(h, y - 1, 16);
        return GameTestSupport.onlinePlayer(h, name, 2, y, 2, true).player();
    }

    private static void offline(GameTestHelper h, net.minecraft.server.level.ServerPlayer owner) {
        GameTestSupport.runtime(h)
                .sessions()
                .setGatewayOverride(
                        owner.getUUID(),
                        (system, messages, tools) ->
                                CompletableFuture.failedFuture(new IllegalStateException("offline in test")));
    }

    private static String currentTask(CompanionEntity companion) {
        return companion
                .executionCoordinator()
                .current()
                .map(task -> task.type())
                .orElse("");
    }
}
