package dev.friendai.test;

import dev.friendai.agent.autonomy.FreeTime;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Role;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.server.agent.chat.ChatRouter;
import dev.friendai.server.net.AuthenticatedRequestContext;
import dev.friendai.server.net.VoiceTranscriptHandler;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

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

    @GameTest(
            environment = "friendai-gametest:local_control_intents",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 200)
    public void optInLocalControlsStartWithoutTheModel(GameTestHelper h) {
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.chat.localControlIntents = true;
        runtime.applyConfig(config);
        var owner = online(h, "local-optin", 61);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        companion.setFollowMode(false);
        companion.executionCoordinator().stop("test idle");
        OrderGateway gateway = new OrderGateway();
        attach(h, companion, gateway);
        ChatRouter.onChat(runtime, owner, "@ follow me");
        h.succeedWhen(() -> {
            h.assertValueEqual(currentTask(companion), "follow", "opt-in local follow starts without the model");
            h.assertValueEqual(gateway.requests.size(), 0, "no model request is spent on a local control");
        });
    }

    @GameTest(
            environment = "friendai-gametest:local_control_intents",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 200)
    public void optInLocalStopCancelsThePendingReplyAndTask(GameTestHelper h) {
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.chat.localControlIntents = true;
        runtime.applyConfig(config);
        var owner = online(h, "local-optin-stop", 71);
        var companion = runtime.companions().summon(owner);
        OrderGateway gateway = new OrderGateway("why");
        attach(h, companion, gateway);
        ChatRouter.onChat(runtime, owner, "@ stay");
        h.startSequence()
                .thenWaitUntil(() -> h.assertValueEqual(currentTask(companion), "stay", "local stay starts first"))
                .thenExecute(() -> ChatRouter.onChat(runtime, owner, "@ why did you say stop?"))
                .thenWaitUntil(() -> h.assertTrue(gateway.held != null, "the question reaches the model"))
                .thenExecute(() -> ChatRouter.onChat(runtime, owner, "@ stop"))
                .thenWaitUntil(() -> {
                    h.assertFalse("stay".equals(currentTask(companion)), "local stop ends the stay task");
                    h.assertTrue(gateway.held.isCancelled(), "local stop cancels the pending model reply");
                    h.assertValueEqual(gateway.requests.size(), 1, "only the question reached the model");
                })
                .thenSucceed();
    }

    @GameTest(
            environment = "friendai-gametest:local_control_intents",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 300)
    public void optInLocalLayerLeavesOpenAndNegatedLinesToTheModel(GameTestHelper h) {
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.chat.localControlIntents = true;
        runtime.applyConfig(config);
        GameTestSupport.platformAt(h, 66, 16);
        var owned = GameTestSupport.onlinePlayer(h, "local-optin-open", 2, 67, 2, true);
        var owner = owned.player();
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        companion.setFollowMode(false);
        companion.executionCoordinator().stop("test idle");
        AtomicInteger calls = new AtomicInteger();
        runtime.sessions().setGatewayOverride(companion.companionId().orElseThrow(), (system, messages, tools) -> {
            calls.incrementAndGet();
            return CompletableFuture.completedFuture(
                    new LlmResponse("Okay.", List.of(), StopReason.END, new Usage(0, 0)));
        });
        ChatRouter.onChat(runtime, owner, "@ don't stop");
        ChatRouter.onChat(runtime, owner, "@ stop and come here");
        ChatRouter.onChat(runtime, owner, "@ where are you?");
        h.succeedWhen(() -> {
            h.assertValueEqual(calls.get(), 3, "negated, multi-clause and question lines reach the model");
            h.assertTrue(companion.executionCoordinator().current().isEmpty(), "no local control ran for those lines");
            h.assertTrue(
                    owned.drainSystemMessages().stream().noneMatch(message -> isLocalOrder(message)),
                    "no local acknowledgement was sent for model-routed lines");
        });
    }

    @GameTest(
            environment = "friendai-gametest:local_control_intents",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 200)
    public void guestsStayOnTheModelPathAndNeverGetCoordinates(GameTestHelper h) {
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.chat.localControlIntents = true;
        runtime.applyConfig(config);
        GameTestSupport.platformAt(h, 66, 16);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "local-optin-owner", 2, 67, 2, true);
        var guestOnline = GameTestSupport.onlinePlayer(h, "local-optin-guest", 3, 67, 3, true);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(ownerOnline.player());
        companion.setFollowMode(false);
        companion.executionCoordinator().stop("test idle");
        OrderGateway gateway = new OrderGateway();
        attach(h, companion, gateway);

        ChatRouter.onChat(runtime, ownerOnline.player(), "@ where are you");
        h.runAfterDelay(
                2,
                () -> h.assertTrue(
                        ownerOnline.drainSystemMessages().stream()
                                .anyMatch(message -> hasKey(message, "friendai.local_order.where")),
                        "the owner gets the localized where reply"));
        ChatRouter.onChat(runtime, guestOnline.player(), "@ where are you");
        h.runAfterDelay(20, () -> {
            h.assertValueEqual(gateway.requests.size(), 1, "the guest line reaches the model");
            h.assertTrue(
                    guestOnline.drainSystemMessages().stream()
                            .noneMatch(message -> hasKey(message, "friendai.local_order.where")),
                    "a guest never receives the coordinate reply");
            h.assertTrue(companion.executionCoordinator().current().isEmpty(), "no local task runs for a guest");
            h.succeed();
        });
    }

    @GameTest(
            environment = "friendai-gametest:local_control_intents",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 200)
    public void optInLocalControlWorksFromVoice(GameTestHelper h) {
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.chat.localControlIntents = true;
        runtime.applyConfig(config);
        var owner = online(h, "local-optin-voice", 61);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        companion.setFollowMode(false);
        companion.executionCoordinator().stop("test idle");
        OrderGateway gateway = new OrderGateway();
        attach(h, companion, gateway);
        runtime.protocolConnections().voiceLimiter().forget(owner.getUUID());
        VoiceTranscriptHandler.handle(
                new AuthenticatedRequestContext(owner, UUID.randomUUID(), 1, runtime), "follow me");
        h.succeedWhen(() -> {
            h.assertValueEqual(currentTask(companion), "follow", "voice follow runs locally");
            h.assertValueEqual(gateway.requests.size(), 0, "no model request is spent on a local voice control");
        });
    }

    @GameTest(
            environment = "friendai-gametest:local_control_intents",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 400)
    public void localStatusAndCapabilityQuestionsAnswerWithoutProviderAndRecordExchange(GameTestHelper h) {
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.chat.localControlIntents = true;
        config.memory.enabled = false;
        runtime.applyConfig(config);
        GameTestSupport.platformAt(h, 66, 16);
        var owned = GameTestSupport.onlinePlayer(h, "local-status-owner", 2, 67, 2, true);
        var owner = owned.player();
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        companion.setFollowMode(false);
        companion.executionCoordinator().stop("test idle");
        OrderGateway gateway = new OrderGateway();
        attach(h, companion, gateway);

        ChatRouter.onChat(runtime, owner, "@ stay");
        h.runAfterDelay(5, () -> {
            h.assertValueEqual(currentTask(companion), "stay", "local stay starts");
            owned.drainSystemMessages();
            ChatRouter.onChat(runtime, owner, "@ what are you doing?");
            ChatRouter.onChat(runtime, owner, "@ what can you do?");
            ChatRouter.onChat(runtime, owner, "@ where are you going?");
            h.runAfterDelay(5, () -> {
                var messages = owned.drainSystemMessages();
                h.assertTrue(
                        messages.stream().anyMatch(message -> hasKey(message, "friendai.local_order.status_busy")),
                        "an active task gets a live status reply: " + messages);
                h.assertTrue(
                        messages.stream().anyMatch(message -> hasKey(message, "friendai.local_order.capabilities")),
                        "the capability reply is bounded by enabled tools: " + messages);
                h.assertFalse(
                        messages.stream()
                                .anyMatch(message -> containsKey(message, "friendai.local_order.capability.memory")),
                        "a disabled memory toolset must not appear in capabilities: " + messages);
                h.assertTrue(
                        messages.stream().anyMatch(message -> hasKey(message, "friendai.local_order.going_busy")),
                        "the travel reply reflects the active task: " + messages);
                h.assertValueEqual(gateway.requests.size(), 0, "short local answers spend no provider request");
                ChatRouter.onChat(runtime, owner, "@ why did you choose that?");
                h.runAfterDelay(10, () -> {
                    ChatRouter.onChat(runtime, owner, "@ stop");
                    ChatRouter.onChat(runtime, owner, "@ what are you doing?");
                    h.runAfterDelay(5, () -> {
                        var after = owned.drainSystemMessages();
                        h.assertTrue(
                                after.stream().anyMatch(message -> hasKey(message, "friendai.local_order.status_idle")),
                                "the idle status is live after stop: " + after);
                        synchronized (gateway.requests) {
                            h.assertTrue(
                                    gateway.requests.stream()
                                            .flatMap(List::stream)
                                            .anyMatch(message -> message.role() == Role.USER
                                                    && message.text() != null
                                                    && message.text().contains("what are you doing?")),
                                    "the next model request includes the recorded owner line: " + gateway.requests);
                        }
                        h.succeed();
                    });
                });
            });
        });
    }

    @GameTest(
            environment = "friendai-gametest:local_control_intents",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 400)
    public void privateVoiceLocalExchangeStaysPrivateInTranscriptAndHistory(GameTestHelper h) {
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.chat.localControlIntents = true;
        runtime.applyConfig(config);
        GameTestSupport.platformAt(h, 66, 16);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "local-private-owner", 2, 67, 2, true);
        var owner = ownerOnline.player();
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        companion.setFollowMode(false);
        companion.executionCoordinator().stop("test idle");
        OrderGateway gateway = new OrderGateway();
        attach(h, companion, gateway);
        runtime.protocolConnections().voiceLimiter().forget(owner.getUUID());
        VoiceTranscriptHandler.handle(
                new AuthenticatedRequestContext(owner, UUID.randomUUID(), 1, runtime), "come here");
        h.assertValueEqual(gateway.requests.size(), 0, "the private local exchange spends no model request");
        var entries = runtime.transcripts().book(owner.getUUID()).all(64, System.currentTimeMillis());
        h.assertTrue(
                entries.stream()
                        .anyMatch(entry -> entry.text().contains("come here")
                                && entry.audience() == dev.friendai.foundation.conversation.Audience.PRIVATE),
                "the private voice local exchange is recorded with the private audience");
        h.assertFalse(
                entries.stream()
                        .anyMatch(entry -> entry.text().contains("come here")
                                && entry.audience() != dev.friendai.foundation.conversation.Audience.PRIVATE),
                "no public transcript row carries the private local line");
        ChatRouter.onChat(runtime, owner, "@ why did you choose that?");
        h.startSequence()
                .thenWaitUntil(
                        () -> h.assertValueEqual(gateway.requests.size(), 1, "the public question reaches the model"))
                .thenExecute(() -> {
                    h.assertFalse(
                            gatewayRequestsContain(gateway.requests, "come here"),
                            "the public model turn does not see the private local exchange");
                    runtime.protocolConnections().voiceLimiter().forget(owner.getUUID());
                    VoiceTranscriptHandler.handle(
                            new AuthenticatedRequestContext(owner, UUID.randomUUID(), 2, runtime),
                            "why did you do that?");
                })
                .thenWaitUntil(() ->
                        h.assertValueEqual(gateway.requests.size(), 2, "the private voice question reaches the model"))
                .thenExecute(() -> {
                    h.assertTrue(
                            gatewayRequestsContain(gateway.requests.subList(1, 2), "come here"),
                            "the next private model turn includes the recorded private exchange");
                    h.succeed();
                });
    }

    private static boolean gatewayRequestsContain(
            List<List<dev.friendai.agent.llm.model.Message>> requests, String text) {
        synchronized (requests) {
            return requests.stream()
                    .flatMap(List::stream)
                    .anyMatch(message -> message.role() == Role.USER
                            && message.text() != null
                            && message.text().contains(text));
        }
    }

    private static boolean isLocalOrder(Component component) {
        if (component.getContents() instanceof TranslatableContents translatable
                && translatable.getKey().startsWith("friendai.local_order.")) {
            return true;
        }
        for (Component sibling : component.getSiblings()) {
            if (isLocalOrder(sibling)) return true;
        }
        return false;
    }

    private static boolean hasKey(Component component, String key) {
        if (component.getContents() instanceof TranslatableContents translatable
                && translatable.getKey().equals(key)) {
            return true;
        }
        for (Component sibling : component.getSiblings()) {
            if (hasKey(sibling, key)) return true;
        }
        return false;
    }

    private static boolean containsKey(Component component, String key) {
        if (component.getContents() instanceof TranslatableContents translatable) {
            if (translatable.getKey().equals(key)) return true;
            for (Object argument : translatable.getArgs()) {
                if (argument instanceof Component child && containsKey(child, key)) return true;
            }
        }
        for (Component sibling : component.getSiblings()) {
            if (containsKey(sibling, key)) return true;
        }
        return false;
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

    @GameTest(
            environment = "friendai-gametest:local_control_intents",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 200)
    public void localCruiseCommandsRunLocallyWhileGuestsAndAmbiguityReachTheModel(GameTestHelper h) {
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.chat.localControlIntents = true;
        runtime.applyConfig(config);
        GameTestSupport.platformAt(h, 66, 16);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "local-cruise-owner", 2, 67, 2, true);
        var guestOnline = GameTestSupport.onlinePlayer(h, "local-cruise-guest", 3, 67, 3, true);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(ownerOnline.player());
        companion.setFollowMode(false);
        companion.executionCoordinator().stop("test idle");
        OrderGateway gateway = new OrderGateway();
        attach(h, companion, gateway);
        var cruise = dev.friendai.features.navigation.minecraft.task.RideVehicleTask.cruise(
                dev.friendai.features.navigation.minecraft.task.RideVehicleTask.Kind.BOAT, 0);
        companion.executionCoordinator().start(cruise, "cruise_boat");
        var target = companion.companionId().orElseThrow();
        h.assertTrue(
                companion.executionCoordinator().current().orElse(null)
                        instanceof dev.friendai.features.navigation.minecraft.task.RideVehicleTask,
                "precondition: the cruise task is active");
        h.assertTrue(
                dev.friendai.server.agent.chat.LocalOrderExecutor.tryRun(
                        runtime, ownerOnline.player(), ownerOnline.id(), "left 30", target),
                "owner steering runs locally during the active cruise");
        h.assertTrue(
                dev.friendai.server.agent.chat.LocalOrderExecutor.tryRun(
                        runtime, ownerOnline.player(), ownerOnline.id(), "pause", target),
                "pause runs locally during the active cruise");
        h.assertTrue(
                ownerOnline.drainSystemMessages().stream()
                        .anyMatch(message -> hasKey(message, "friendai.local_order.cruise.left")),
                "the owner gets the localized left reply");
        h.assertValueEqual(gateway.requests.size(), 0, "short cruise commands spend no provider request");
        h.assertFalse(
                dev.friendai.server.agent.chat.LocalOrderExecutor.tryRun(
                        runtime, guestOnline.player(), ownerOnline.id(), "right", target),
                "a guest line reaches the model");
        h.assertFalse(
                dev.friendai.server.agent.chat.LocalOrderExecutor.tryRun(
                        runtime, ownerOnline.player(), ownerOnline.id(), "left or right, maybe dock", target),
                "an ambiguous line reaches the model");
        h.succeed();
    }
}
