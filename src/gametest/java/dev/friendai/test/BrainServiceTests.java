package dev.friendai.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.Role;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.route.IntentVocabulary;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.agent.turn.Speaker;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.agent.CompanionSessions;
import dev.friendai.server.agent.chat.ChatRouter;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import dev.friendai.world.block.BlockMatcher;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;

public class BrainServiceTests {
    /** Answers from a queue and records every request. A null entry means "never answer". */
    private static final class Script implements LlmGateway {
        final Queue<LlmResponse> responses = new ArrayDeque<>();
        final List<List<Message>> requests = Collections.synchronizedList(new ArrayList<>());
        final List<List<ToolSpec>> offeredTools = Collections.synchronizedList(new ArrayList<>());
        boolean hang;
        /** The future a hanging request returned, so a test can answer it late. */
        volatile CompletableFuture<LlmResponse> held;

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            requests.add(new ArrayList<>(messages));
            offeredTools.add(new ArrayList<>(tools));
            if (hang) {
                held = new CompletableFuture<>();
                return held;
            }
            LlmResponse next = responses.poll();
            return next == null
                    ? CompletableFuture.failedFuture(new IllegalStateException("script exhausted"))
                    : CompletableFuture.completedFuture(next);
        }

        Script text(String text) {
            responses.add(new LlmResponse(text, List.of(), StopReason.END, new Usage(0, 0)));
            return this;
        }

        Script call(String name, String json) {
            JsonObject args = JsonParser.parseString(json).getAsJsonObject();
            responses.add(new LlmResponse(
                    "", List.of(new ToolCall("call_1", name, args, json, null)), StopReason.TOOL_USE, new Usage(0, 0)));
            return this;
        }
    }

    private static final class Said implements Speaker {
        final List<String> said = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void say(String text) {
            said.add(text);
        }

        @Override
        public void say(UserMessage message) {}

        @Override
        public void thinking(boolean on) {}

        @Override
        public void error(UserMessage message) {}
    }

    @GameTest
    public void packagedIntentVocabularyLoadsBothLanguages(GameTestHelper h) {
        IntentVocabulary vocabulary = IntentVocabulary.load();
        h.assertTrue(vocabulary.startsWithQuestionMarker("what is nearby?", List.of("what")), "English intents loaded");
        h.assertTrue(vocabulary.startsWithQuestionMarker("что рядом?", List.of("что")), "Russian intents loaded");
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void chatAddressedMessageReachesBrain(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        Script script = new Script().text("Hi");
        Said said = new Said();
        brains.setGatewayOverride(player.getUUID(), script);
        brains.setSpeakerWrapper(player.getUUID(), real -> said);
        CompanionManager.get(server).summon(player);
        ChatRouter.onChat(ServerRuntimeRegistry.getOrCreate(server), player, "Friendai, hi");
        h.succeedWhen(() -> h.assertTrue(said.said.contains("Hi"), "said " + said.said));
    }

    @GameTest(maxTicks = 200)
    public void aStepCeilingKeepsOneBoundedContinuationForTheOwnerOrder(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        Script script = new Script();
        script.call("request_tools", "{\"group\":\"crafting\"}");
        for (int i = 0; i < 7; i++) {
            script.call("craft_item", "{\"item\":\"minecraft:stick\",\"count\":1}");
        }
        script.text("All parts of the order are handled.");
        Said said = new Said();
        brains.setGatewayOverride(player.getUUID(), script);
        brains.setSpeakerWrapper(player.getUUID(), real -> said);
        CompanionEntity companion = CompanionManager.get(server).summon(player);
        h.assertTrue(companion != null, "a companion is summoned");
        ChatRouter.onChat(ServerRuntimeRegistry.getOrCreate(server), player, "Friendai, prepare logs and tools");
        h.succeedWhen(() -> {
            h.assertTrue(
                    script.requests.size() >= 9,
                    "the continuation made one more bounded request after the ceiling: " + script.requests.size()
                            + " last="
                            + (script.requests.isEmpty()
                                    ? "none"
                                    : script.requests.getLast().stream()
                                            .filter(m -> m.role() == Role.TOOL)
                                            .map(Message::text)
                                            .toList()));
            h.assertTrue(
                    said.said.contains("All parts of the order are handled."),
                    "the owner hears the continuation result: " + said.said);
        });
    }

    @GameTest(maxTicks = 100)
    public void aVerifiedPlanCompletionUsesACompactTerminalTurn(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        Script script = new Script().text("The platform is finished.");
        Said said = new Said();
        brains.setGatewayOverride(player.getUUID(), script);
        brains.setSpeakerWrapper(player.getUUID(), real -> said);
        CompanionEntity companion = CompanionManager.get(server).summon(player);
        h.assertTrue(companion != null, "a companion is summoned");
        brains.post(
                player.getUUID(),
                new BrainEvent.PlanFinished(
                        7, "build a platform", dev.friendai.execution.TaskDisposition.SUCCESS, "four blocks placed"));
        h.succeedWhen(() -> {
            h.assertTrue(!script.requests.isEmpty(), "the completion turn reached the model");
            h.assertTrue(
                    script.offeredTools.getFirst().isEmpty(),
                    "routine verified completion sends no tool schemas: " + script.offeredTools.getFirst());
            h.assertTrue(
                    said.said.contains("The platform is finished."), "the owner hears the completion: " + said.said);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void chatStopIsSentToTheModelInsteadOfStoppingDirectly(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        Script script = new Script();
        script.hang = true;
        brains.setGatewayOverride(player.getUUID(), script);
        CompanionEntity companion = CompanionManager.get(server).summon(player);
        brains.runTool(player.getUUID(), "stay", "{}");
        h.assertTrue(
                companion
                        .executionCoordinator()
                        .current()
                        .map(task -> task.type().equals("stay"))
                        .orElse(false),
                "precondition: the companion is staying");
        ChatRouter.onChat(ServerRuntimeRegistry.getOrCreate(server), player, "Friendai, stop");
        h.runAfterDelay(20, () -> {
            h.assertTrue(
                    companion
                            .executionCoordinator()
                            .current()
                            .map(task -> task.type().equals("stay"))
                            .orElse(false),
                    "the chat line must not cancel the task before the model interprets it");
            h.assertTrue(!script.requests.isEmpty(), "the chat stop line reached the model");
            h.succeed();
        });
    }

    @GameTest(maxTicks = 100)
    public void renamedCompanionAnswersToItsNewName(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        Script script = new Script().text("Hi");
        Said said = new Said();
        brains.setGatewayOverride(player.getUUID(), script);
        brains.setSpeakerWrapper(player.getUUID(), real -> said);
        CompanionManager.get(server).summon(player);
        h.assertTrue(
                !brains.runTool(player.getUUID(), "set_name", "{\"name\":\"Bob\"}")
                        .error(),
                "set_name should work for the owner");
        ChatRouter.onChat(ServerRuntimeRegistry.getOrCreate(server), player, "Bob, hi");
        h.succeedWhen(() -> h.assertTrue(said.said.contains("Hi"), "said " + said.said));
    }

    @GameTest(maxTicks = 200)
    public void thinkingIsShownOnTheCompanion(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        Script script = new Script();
        script.hang = true;
        brains.setGatewayOverride(player.getUUID(), script);
        CompanionEntity companion = CompanionManager.get(server).summon(player);
        brains.post(
                player.getUUID(),
                new BrainEvent.PlayerSaid(player.getUUID(), "Steve", "hello", BrainEvent.Source.CHAT));
        h.succeedWhen(() -> h.assertTrue(
                companion.isThinking(), "the companion should carry the thinking flag for the client to draw"));
    }

    // The brain waits brain.cooldownMs (500 ms of real time) between turns, while a gametest tick is far shorter
    // than 50 ms: 900 ticks is only just over two cooldowns, so leave a wide budget.
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 3600)
    public void toolCallStartsQueuedTaskWithoutPerJobBrainEvent(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos log = new BlockPos(4, 2, 2);
        h.setBlock(log, Blocks.MANGROVE_LOG);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var companion = CompanionManager.get(h.getLevel().getServer()).summon(player);
        h.assertTrue(
                GameTestSupport.observeVisible(h, companion, h.absolutePos(log)),
                "mangrove log should be directly visible");
        h.assertTrue(
                GameTestSupport.runtime(h.getLevel().getServer())
                        .resourceCandidates()
                        .knownOrVisible(
                                companion,
                                BlockMatcher.parse("minecraft:mangrove_log").orElseThrow(),
                                8,
                                8)
                        .contains(h.absolutePos(log)),
                "the directly observed log should be queryable by the companion");
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        Script script = new Script()
                .call("request_tools", "{\"group\":\"gathering\"}")
                .call("mine_blocks", "{\"block\":\"minecraft:mangrove_log\",\"count\":1}")
                .text("On it")
                .text("Done");
        brains.setGatewayOverride(player.getUUID(), script);
        brains.post(
                player.getUUID(),
                new BrainEvent.PlayerSaid(player.getUUID(), "Steve", "mine a log", BrainEvent.Source.CHAT));
        h.succeedWhen(() -> {
            h.assertTrue(
                    h.getLevel().getBlockState(h.absolutePos(log)).isAir(),
                    "log should be mined; task="
                            + companion
                                    .executionCoordinator()
                                    .current()
                                    .map(task -> task.type() + ":" + task.resultSummary())
                            + ", history="
                            + brains.debug().historyOf(player.getUUID()).recent());
            // Social lines may arrive on their own; what this test pins is that the finished job posts no task event.
            long taskEvents = script.requests.stream()
                    .map(request -> request.get(request.size() - 1))
                    .filter(last -> last.role() == Role.USER && last.text().contains("[event] task"))
                    .count();
            h.assertValueEqual(taskEvents, 0L, "a successful queue job must not generate a task event");
        });
    }

    @GameTest(maxTicks = 3600)
    public void noticeReachesBrain(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        Script script = new Script().text("Hi").text("Noted");
        brains.setGatewayOverride(player.getUUID(), script);
        CompanionEntity companion = CompanionManager.get(server).summon(player);
        brains.sendMessage(player.getUUID(), "Steve", "hello");
        companion.executionCoordinator().notice("x");
        h.succeedWhen(() -> {
            h.assertTrue(script.requests.size() >= 2, "requests so far: " + script.requests.size());
            boolean seen = script.requests.stream().anyMatch(request -> {
                Message last = request.get(request.size() - 1);
                return last.role() == Role.USER && last.text().contains("[event] x");
            });
            h.assertTrue(seen, "no request carried the world notice");
        });
    }

    @GameTest(maxTicks = 100)
    public void disconnectCancelsBrain(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        Script script = new Script();
        script.hang = true;
        brains.setGatewayOverride(player.getUUID(), script);
        CompanionManager.get(server).summon(player);
        brains.post(
                player.getUUID(),
                new BrainEvent.PlayerSaid(player.getUUID(), "Steve", "hello", BrainEvent.Source.CHAT));
        h.assertTrue(brains.brainOf(player.getUUID()).get().isThinking(), "brain should be waiting for the LLM");
        brains.onOwnerLeft(player.getUUID());
        h.assertTrue(!brains.brainOf(player.getUUID()).get().isThinking(), "brain should have been cancelled");
        h.succeed();
    }

    @GameTest(maxTicks = 200)
    public void aLateReplyAfterCancelIsNeverSpoken(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        List<String> said = Collections.synchronizedList(new ArrayList<>());
        brains.setSpeakerWrapper(player.getUUID(), speaker -> new Speaker() {
            @Override
            public void say(String text) {
                said.add(text);
            }

            @Override
            public void say(UserMessage message) {}

            @Override
            public void thinking(boolean on) {}

            @Override
            public void error(UserMessage message) {}
        });
        Script script = new Script();
        script.hang = true;
        brains.setGatewayOverride(player.getUUID(), script);
        CompanionManager.get(server).summon(player);

        brains.post(
                player.getUUID(),
                new BrainEvent.PlayerSaid(player.getUUID(), "Steve", "hello", BrainEvent.Source.CHAT));
        h.assertTrue(brains.brainOf(player.getUUID()).get().isThinking(), "the brain should wait for the model");

        brains.cancel(player.getUUID());
        CompletableFuture<LlmResponse> late = script.held;
        h.assertTrue(late != null, "the request should have been held");
        late.complete(new LlmResponse("late answer", List.of(), StopReason.END, new Usage(0, 0)));

        h.runAfterDelay(20, () -> {
            h.assertTrue(
                    said.stream().noneMatch(text -> text.contains("late answer")),
                    "a cancelled turn must never speak, said=" + said);
            h.succeed();
        });
    }

    @GameTest(environment = "friendai-gametest:brain_reload_provider")
    public void reloadSwapsProvider(GameTestHelper h) {
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        ServerConfig original = state.config();
        ServerConfig changed = ServerConfig.defaults();
        changed.profiles.get(changed.activeProfile).model = "swapped-model";
        state.applyConfig(changed);
        h.assertTrue(
                "swapped-model".equals(state.sessions().activeModel()),
                "model was " + state.sessions().activeModel());
        state.applyConfig(original);
        h.assertTrue(!"swapped-model".equals(state.sessions().activeModel()), "original config should be restored");
        h.succeed();
    }
}
