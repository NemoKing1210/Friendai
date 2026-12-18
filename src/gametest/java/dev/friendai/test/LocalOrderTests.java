package dev.friendai.test;

import dev.friendai.agent.autonomy.FreeTime;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Role;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.server.agent.chat.ChatRouter;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

/** Exact owner orders run through the model route and the tool registry; guests cannot start work. */
public class LocalOrderTests {
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void followOrderStartsWithoutAModel(GameTestHelper h) {
        var owner = online(h, "local-follow", 61);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        attach(h, companion, new OrderGateway());
        ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ follow me");
        h.succeedWhen(
                () -> h.assertValueEqual(currentTask(companion), "follow", "the order must start the follow task"));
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

        OrderGateway gateway = new OrderGateway();
        attach(h, first, gateway);
        attach(h, secondBody, gateway);
        ChatRouter.onChat(runtime, owner, "Beck, теперь ты главный");

        h.succeedWhen(() -> h.assertValueEqual(
                manager.roster().roster().primaryId(owner.getUUID()),
                java.util.Optional.of(secondId),
                "the named companion becomes the leader; requests=" + gateway.requests.size()));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void stayAndComeUseTheirTasks(GameTestHelper h) {
        var owner = online(h, "local-stay", 63);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        attach(h, companion, new OrderGateway());
        ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ stay");
        boolean[] came = {false};
        h.succeedWhen(() -> {
            if (!came[0]) {
                if (!"stay".equals(currentTask(companion))) return;
                companion.executionCoordinator().stop("test");
                ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ come here");
                came[0] = true;
                return;
            }
            h.assertValueEqual(currentTask(companion), "go_to", "come");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void stopEndsTheCurrentOrder(GameTestHelper h) {
        var owner = online(h, "local-stop", 65);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        attach(h, companion, new OrderGateway());
        ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ stay");
        boolean[] stopped = {false};
        h.succeedWhen(() -> {
            if (!stopped[0]) {
                if (!"stay".equals(currentTask(companion))) return;
                ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ stop");
                stopped[0] = true;
                return;
            }
            String after = currentTask(companion);
            h.assertTrue(!"stay".equals(after), "stop must end the stay task, was " + after);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void ownerStopCancelsFreeTimeAndThePendingReply(GameTestHelper h) {
        var owner = online(h, "local-stop-pending", 71);
        var runtime = GameTestSupport.runtime(h);
        var companion = runtime.companions().summon(owner);
        OrderGateway gateway = new OrderGateway("why");
        attach(h, companion, gateway);
        ChatRouter.onChat(runtime, owner, "@ stay");
        h.startSequence()
                .thenWaitUntil(() -> h.assertValueEqual(currentTask(companion), "stay", "the stay order starts first"))
                .thenExecute(() -> ChatRouter.onChat(runtime, owner, "@ why did you say stop?"))
                .thenWaitUntil(() -> h.assertTrue(gateway.held != null, "the question reaches the model"))
                .thenExecute(() -> {
                    runtime.freeTime().start(owner.getUUID(), FreeTime.Origin.COMMAND, "", System.currentTimeMillis());
                    runtime.freeTime().awaitChoice(owner.getUUID());
                    h.assertTrue(
                            runtime.freeTime().state(owner.getUUID()).awaitingChoice(), "free time awaits a choice");
                    CompletableFuture<LlmResponse> pending = gateway.held;
                    h.assertFalse(pending.isDone(), "the model is still answering");
                    ChatRouter.onChat(runtime, owner, "@ stop");
                })
                .thenWaitUntil(() -> {
                    h.assertFalse(runtime.freeTime().state(owner.getUUID()).on(), "the owner's stop ends free time");
                    h.assertFalse("stay".equals(currentTask(companion)), "the owner's stop ends the task");
                    h.assertTrue(gateway.held.isCancelled(), "the owner's stop cancels the pending model reply");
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
        attach(h, companion, new OrderGateway());
        ChatRouter.onChat(runtime, owner, "@ stay");
        h.startSequence()
                .thenWaitUntil(() -> h.assertValueEqual(currentTask(companion), "stay", "owner stay starts"))
                .thenExecute(() -> runtime.freeTime()
                        .start(owner.getUUID(), FreeTime.Origin.COMMAND, "", System.currentTimeMillis()))
                .thenExecute(() -> ChatRouter.onChat(runtime, guest, "@ stop"))
                .thenWaitUntil(() -> {
                    h.assertValueEqual(currentTask(companion), "stay", "a guest cannot stop the task");
                    h.assertTrue(runtime.freeTime().state(owner.getUUID()).on(), "a guest cannot turn off free time");
                })
                .thenExecute(() -> {
                    runtime.memory()
                            .book(owner.getUUID())
                            .setTrusted(guest.getUUID(), guest.getName().getString(), true, h.getTick());
                    ChatRouter.onChat(runtime, guest, "@ stop");
                })
                .thenWaitUntil(() -> {
                    h.assertFalse("stay".equals(currentTask(companion)), "a trusted player can still stop the task");
                    h.assertTrue(
                            runtime.freeTime().state(owner.getUUID()).on(),
                            "a trusted player's stop leaves free time on");
                })
                .thenExecute(() -> runtime.sessions().freeTime().stop(owner.getUUID(), "test over"))
                .thenSucceed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aGuestCannotOrderTheCompanion(GameTestHelper h) {
        GameTestSupport.platformAt(h, 66, 16);
        var owner = GameTestSupport.onlinePlayer(h, "local-owner", 2, 67, 2, true);
        var guest = GameTestSupport.onlinePlayer(h, "local-guest", 3, 67, 3, true);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner.player());
        companion.setFollowMode(false);
        companion.executionCoordinator().stop("test idle");
        OrderGateway gateway = new OrderGateway();
        attach(h, companion, gateway);
        ChatRouter.onChat(GameTestSupport.runtime(h), guest.player(), "@ follow me");
        h.runAfterDelay(20, () -> {
            h.assertTrue(
                    companion.executionCoordinator().current().isEmpty(),
                    "a guest must not start work; task=" + currentTask(companion) + " requests="
                            + gateway.requests.size() + " msgs="
                            + (gateway.requests.stream()
                                    .flatMap(List::stream)
                                    .filter(m -> m.role() == Role.TOOL || m.role() == Role.USER)
                                    .map(m -> m.role() + ":" + m.text().replace("\n", " "))
                                    .toList()));
            h.assertTrue(!gateway.requests.isEmpty(), "the guest line reaches the model route");
            h.assertTrue(
                    gateway.requests.stream()
                            .flatMap(List::stream)
                            .filter(message -> message.role() == Role.TOOL)
                            .anyMatch(message -> message.text().contains("not offered")
                                    || message.text().contains("not available")),
                    "the model's attempted order is refused for a guest");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aQuestionIsNotAnOrder(GameTestHelper h) {
        var owner = online(h, "local-question", 69);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        companion.setFollowMode(false);
        companion.executionCoordinator().stop("test idle");
        attach(h, companion, new OrderGateway());
        ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ why did you follow me?");
        h.runAfterDelay(20, () -> {
            h.assertTrue(companion.executionCoordinator().current().isEmpty(), "a question must not start a task");
            h.succeed();
        });
    }

    private static net.minecraft.server.level.ServerPlayer online(GameTestHelper h, String name, int y) {
        GameTestSupport.platformAt(h, y - 1, 16);
        return GameTestSupport.onlinePlayer(h, name, 2, y, 2, true).player();
    }

    private static void attach(GameTestHelper h, CompanionEntity companion, OrderGateway gateway) {
        GameTestSupport.runtime(h)
                .sessions()
                .setGatewayOverride(companion.companionId().orElseThrow(), gateway);
    }

    private static String currentTask(CompanionEntity companion) {
        return companion
                .executionCoordinator()
                .current()
                .map(task -> task.type())
                .orElse("");
    }
}
