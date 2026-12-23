package dev.friendai.test;

import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.server.agent.chat.ChatRouter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

public class VoiceTests {
    private static final class Recorder implements LlmGateway {
        final List<List<Message>> requests = Collections.synchronizedList(new ArrayList<>());

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            requests.add(new ArrayList<>(messages));
            return CompletableFuture.completedFuture(new LlmResponse("ok", List.of(), StopReason.END, new Usage(0, 0)));
        }
    }

    private static Recorder setUp(GameTestHelper h, ServerPlayer player) {
        var server = h.getLevel().getServer();
        Recorder recorder = new Recorder();
        GameTestSupport.runtime(server).sessions().setGatewayOverride(player.getUUID(), recorder);
        CompanionManager.get(server).summon(player);
        return recorder;
    }

    @GameTest(maxTicks = 100)
    public void voiceTranscriptReachesBrain(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        Recorder recorder = setUp(h, player);
        // A line the local-order grammar does not claim, so the test keeps measuring the voice-to-brain path.
        TestMenuRequests.voice(player, "hello there");
        String expected = "[" + player.getName().getString() + " (owner), by voice]: hello there";
        h.succeedWhen(() -> {
            h.assertTrue(!recorder.requests.isEmpty(), "no LLM request yet");
            List<Message> first = recorder.requests.get(0);
            h.assertTrue(
                    first.get(first.size() - 1).text().equals(expected),
                    "message was " + first.get(first.size() - 1).text());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aSpokenStopOrderStopsTheStay(GameTestHelper h) {
        var owner = online(h, "voice-stop", 71);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        OrderGateway gateway = new OrderGateway();
        GameTestSupport.runtime(h).sessions().setGatewayOverride(owner.getUUID(), gateway);
        ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ stay");
        h.startSequence()
                .thenWaitUntil(
                        () -> h.assertValueEqual(currentTask(companion), "stay", "the chat order starts the stay"))
                .thenExecute(() -> TestMenuRequests.voice(owner, "стоп"))
                .thenWaitUntil(
                        () -> h.assertTrue(!"stay".equals(currentTask(companion)), "the spoken stop must end the stay"))
                .thenExecute(
                        () -> h.assertTrue(!gateway.requests.isEmpty(), "the spoken order reached the model route"))
                .thenSucceed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aSpokenQuestionStaysConversation(GameTestHelper h) {
        var owner = online(h, "voice-question", 73);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        Recorder recorder = new Recorder();
        GameTestSupport.runtime(h).sessions().setGatewayOverride(owner.getUUID(), recorder);
        TestMenuRequests.voice(owner, "why did you stop?");
        h.succeedWhen(() -> h.assertTrue(!recorder.requests.isEmpty(), "a near-miss question never reached the model"));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aGuestsSpokenOrderIsRefused(GameTestHelper h) {
        GameTestSupport.platformAt(h, 75, 16);
        var owner = GameTestSupport.onlinePlayer(h, "voice-owner", 2, 75, 2, true);
        var guest = GameTestSupport.onlinePlayer(h, "voice-guest", 3, 75, 3, true);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner.player());
        companion.setFollowMode(false);
        companion.executionCoordinator().stop("test idle");
        OrderGateway gateway = new OrderGateway();
        GameTestSupport.runtime(h).sessions().setGatewayOverride(owner.player().getUUID(), gateway);
        TestMenuRequests.voice(guest.player(), "остановись");
        h.runAfterDelay(20, () -> {
            h.assertTrue(
                    companion.executionCoordinator().current().isEmpty(), "a guest's spoken order must not start work");
            h.assertTrue(!gateway.requests.isEmpty(), "the guest line reaches the model route");
            h.assertTrue(
                    gateway.requests.stream()
                            .flatMap(List::stream)
                            .filter(message -> message.role() == dev.friendai.agent.llm.model.Role.TOOL)
                            .anyMatch(message -> message.text().contains("not offered")
                                    || message.text().contains("not available")),
                    "the model's attempted order is refused for a guest");
            h.succeed();
        });
    }

    private static ServerPlayer online(GameTestHelper h, String name, int y) {
        GameTestSupport.platformAt(h, y - 1, 16);
        return GameTestSupport.onlinePlayer(h, name, 2, y, 2, true).player();
    }

    private static String currentTask(CompanionEntity companion) {
        return companion
                .executionCoordinator()
                .current()
                .map(task -> task.type())
                .orElse("");
    }

    @GameTest(maxTicks = 100)
    public void foreignThreadTrustAnswerIsDeferred(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        // Only a companion close enough to hear the answer may consume it; without one the line
        // becomes an ordinary guest message to whichever companion is nearby.
        setUp(h, player);
        var state = GameTestSupport.runtime(h.getLevel().getServer());
        UUID target = UUID.randomUUID();
        state.trust().request(player, target, "Bob", true);
        Thread caller = new Thread(() -> TestMenuRequests.voice(player, "yes"), "voice-test-caller");
        caller.start();
        try {
            caller.join();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
        h.assertTrue(
                !state.memory().book(player.getUUID()).isTrusted(target),
                "the trust answer was applied on the calling thread");
        h.succeedWhen(() -> h.assertTrue(
                state.memory().book(player.getUUID()).isTrusted(target),
                "the trust answer never reached the server thread"));
    }

    @GameTest(maxTicks = 100)
    public void rateLimitedSecondMessageIgnored(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        Recorder recorder = setUp(h, player);
        // Plain chat: a planning line would add planner requests of its own and the count would stop measuring the
        // throttle.
        TestMenuRequests.voice(player, "hello");
        TestMenuRequests.voice(player, "again");
        h.runAfterDelay(20, () -> {
            h.assertTrue(recorder.requests.size() == 1, "requests: " + recorder.requests.size());
            h.succeed();
        });
    }

    @GameTest(maxTicks = 100)
    public void lowConfidenceCrewOrderDoesNotReachTheBrain(GameTestHelper h) {
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        Recorder recorder = setUp(h, owner);
        TestMenuRequests.voice(owner, "everyone stay here", List.of(), 20);
        h.runAfterDelay(5, () -> {
            h.assertTrue(recorder.requests.isEmpty(), "an uncertain crew order must wait for clarification");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void recognizerTokensAreStrippedBeforeTheBrainAndChatLine(GameTestHelper h) {
        GameTestSupport.platformAt(h, 78, 16);
        var online = GameTestSupport.onlinePlayer(h, "voice-tokens", 2, 79, 2, true);
        ServerPlayer owner = online.player();
        var server = h.getLevel().getServer();
        Recorder recorder = new Recorder();
        GameTestSupport.runtime(server).sessions().setGatewayOverride(owner.getUUID(), recorder);
        CompanionManager.get(server).summon(owner);
        String cleaned = "Ну и ч ты за мной ходишь?";
        TestMenuRequests.voice(owner, "Ну и ч<unk> ты за мной ходишь?");
        String expected = "[" + owner.getName().getString() + " (owner), by voice]: " + cleaned;
        List<Component> chat = new ArrayList<>();
        h.succeedWhen(() -> {
            chat.addAll(online.drainSystemMessages());
            h.assertTrue(!recorder.requests.isEmpty(), "no LLM request yet");
            List<Message> first = recorder.requests.get(0);
            h.assertTrue(
                    first.get(first.size() - 1).text().equals(expected),
                    "message was " + first.get(first.size() - 1).text());
            h.assertTrue(
                    chat.stream()
                            .anyMatch(line -> line.getString().contains(cleaned)
                                    && !line.getString().contains("<unk>")),
                    "the chat echo must show the cleaned voice line: " + chat);
        });
    }

    @GameTest(
            environment = "friendai-gametest:local_control_intents",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 200)
    public void aHighConfidenceShortControlStaysLocal(GameTestHelper h) {
        GameTestSupport.platformAt(h, 82, 16);
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.chat.localControlIntents = true;
        runtime.applyConfig(config);
        var online = GameTestSupport.onlinePlayer(h, "voice-confidence", 2, 83, 2, true);
        ServerPlayer owner = online.player();
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        companion.setFollowMode(false);
        companion.executionCoordinator().stop("test idle");
        Recorder recorder = new Recorder();
        runtime.sessions().setGatewayOverride(owner.getUUID(), recorder);

        // A clear, high-confidence short control still runs locally without spending a model request.
        TestMenuRequests.voice(owner, "follow me", List.of(), 96);
        h.succeedWhen(() -> {
            h.assertValueEqual(currentTask(companion), "follow", "a clear high-confidence control starts locally");
            h.assertValueEqual(recorder.requests.size(), 0, "no model request is spent on a clear local control");
        });
    }

    @GameTest(
            environment = "friendai-gametest:local_control_intents",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 200)
    public void lowConfidenceMisheardOrderWaitForTheBrain(GameTestHelper h) {
        GameTestSupport.platformAt(h, 86, 16);
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.chat.localControlIntents = true;
        runtime.applyConfig(config);
        var online = GameTestSupport.onlinePlayer(h, "voice-uncertain", 2, 87, 2, true);
        ServerPlayer owner = online.player();
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        companion.setFollowMode(false);
        companion.executionCoordinator().stop("test idle");
        Recorder recorder = new Recorder();
        runtime.sessions().setGatewayOverride(owner.getUUID(), recorder);

        TestMenuRequests.voice(owner, "follow me", List.of("follow MD"), 35);
        h.succeedWhen(() -> {
            h.assertTrue(!recorder.requests.isEmpty(), "a low-confidence order is handed to the brain to clarify");
            h.assertTrue(
                    companion.executionCoordinator().current().isEmpty(),
                    "an uncertain short order must not start a task locally");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void anAmbiguousSpokenItemStillReachesTheBrainToBeClarified(GameTestHelper h) {
        GameTestSupport.platformAt(h, 78, 16);
        var online = GameTestSupport.onlinePlayer(h, "voice-ambiguous", 2, 79, 2, true);
        ServerPlayer owner = online.player();
        var server = h.getLevel().getServer();
        Recorder recorder = new Recorder();
        GameTestSupport.runtime(server).sessions().setGatewayOverride(owner.getUUID(), recorder);
        CompanionManager.get(server).summon(owner);
        // "irn" is one slip from "iron", shared by iron_ore and iron_ingot: ambiguous, so it is clarified by the brain,
        // never run locally as a wrong order and never silently dropped.
        TestMenuRequests.voice(owner, "bring me an irn ingot");
        h.succeedWhen(() -> {
            h.assertTrue(!recorder.requests.isEmpty(), "an ambiguous line still reaches the brain to be clarified");
            List<Message> first = recorder.requests.get(0);
            h.assertTrue(
                    first.get(first.size() - 1).text().contains("bring me an irn ingot"),
                    "the spoken line is preserved for clarification: "
                            + first.get(first.size() - 1).text());
        });
    }

    @GameTest(maxTicks = 100)
    public void emptyAndOversizedTranscriptsAreIgnored(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        Recorder recorder = setUp(h, player);
        TestMenuRequests.voice(player, "   ");
        TestMenuRequests.voice(player, "x".repeat(501));
        h.runAfterDelay(10, () -> {
            h.assertTrue(recorder.requests.isEmpty(), "nothing should have reached the brain");
            h.succeed();
        });
    }
}
