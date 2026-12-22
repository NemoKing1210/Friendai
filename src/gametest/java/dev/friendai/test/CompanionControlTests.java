package dev.friendai.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.entity.CompanionControlResult;
import dev.friendai.entity.CompanionCreateResult;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.history.TaskRecord;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.navigation.minecraft.task.GoToTask;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.companion.TurnPhase;
import dev.friendai.foundation.diagnostics.LogEntry;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.foundation.limits.RateLimiter;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.presentation.companion.CompanionSnapshot;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolView;
import dev.friendai.protocol.control.CompanionSnapshotProtocolCodec;
import dev.friendai.protocol.control.CompanionSnapshotView;
import dev.friendai.server.agent.CompanionSessions;
import dev.friendai.server.net.DebugStream;
import dev.friendai.server.net.Operators;
import dev.friendai.server.net.SnapshotBuilder;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.transport.protocol.CompanionSnapshotProtocolAdapter;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

public class CompanionControlTests {
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void teleportDoesNotReturnToTheCancelledWorkSite(GameTestHelper h) {
        int floor = 50;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer player = GameTestSupport.onlinePlayer(h, "test-teleport", 2, floor + 1, 2)
                .player();
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(player);
        Vec3 workSite = h.absoluteVec(new Vec3(12.5, floor + 1, 12.5));
        companion.teleportTo(workSite.x, workSite.y, workSite.z);
        Task cleanup = new GoToTask(workSite);
        boolean[] stopped = {false};
        companion
                .executionCoordinator()
                .start(
                        new Task() {
                            @Override
                            public String type() {
                                return "work_with_cleanup";
                            }

                            @Override
                            public void start(TaskContext c) {}

                            @Override
                            public TaskStatus tick(TaskContext c) {
                                return TaskStatus.RUNNING;
                            }

                            @Override
                            public void stop(TaskContext c) {
                                stopped[0] = true;
                            }

                            @Override
                            public String describe() {
                                return "working at the old site";
                            }

                            @Override
                            public String resultSummary() {
                                return "";
                            }

                            @Override
                            public Task cleanupAfterCancel(TaskContext c) {
                                return cleanup;
                            }
                        },
                        "work_with_cleanup");
        h.assertTrue(
                companion
                        .executionCoordinator()
                        .current()
                        .map(Task::type)
                        .orElse("")
                        .equals("work_with_cleanup"),
                "the old task must be active before teleport");
        TestMenuRequests.handle(player, TestMenuRequests.menuRequest(TestMenuRequests.Action.TELEPORT));
        h.assertTrue(stopped[0], "teleport must stop the old task");
        h.assertTrue(companion.position().distanceTo(player.position()) <= 4.0, "not teleported to the owner");
        h.assertTrue(
                companion.executionCoordinator().current().orElse(null) != cleanup,
                "teleport must not send the companion back to clean up the old work site");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void teleportAcrossDimensionsKeepsOneCompanion(GameTestHelper h) {
        var nether = h.getLevel().getServer().getLevel(Level.NETHER);
        if (nether == null) {
            // Some GameTest configurations have only the overworld.
            h.succeed();
            return;
        }
        int floor = 40;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, floor + 1, 2);
        BlockPos far = h.absolutePos(new BlockPos(12, floor + 1, 12));
        nether.getChunk(far);
        CompanionEntity original = FriendaiEntities.COMPANION.create(nether, EntitySpawnReason.COMMAND);
        original.setOwner(player.getUUID());
        original.snapTo(far.getX() + 0.5, far.getY(), far.getZ() + 0.5, 0, 0);
        nether.addFreshEntity(original);
        var manager = CompanionManager.get(h.getLevel().getServer());
        manager.register(original);
        Vec3 before = original.position();
        h.assertTrue(
                manager.summon(player) == original
                        && original.level() == nether
                        && original.position().distanceTo(before) < 0.01,
                "summon must leave a companion in another dimension in place");
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        state.sessions().currentPrompt(player.getUUID()); // Create entity-bound tools before the replacement.
        TestMenuRequests.handle(player, TestMenuRequests.menuRequest(TestMenuRequests.Action.TELEPORT));
        CompanionEntity moved = manager.find(player.getUUID()).orElse(null);
        h.assertTrue(
                moved != null && moved.level() == h.getLevel() && !moved.isRemoved(),
                "teleport must keep a live companion registered in the owner's dimension");
        h.assertTrue(moved.position().distanceTo(player.position()) <= 4.0, "not teleported to the owner");
        h.assertTrue(original.isRemoved(), "old entity must be removed after changing dimensions");
        h.assertTrue(
                manager.all().stream()
                                .filter(c -> player.getUUID().equals(c.ownerUuid()))
                                .count()
                        == 1,
                "exactly one companion must remain registered");
        state.sessions().runTool(player.getUUID(), "stay", "{}");
        h.assertTrue(
                moved.executionCoordinator()
                        .current()
                        .map(task -> task.type().equals("stay"))
                        .orElse(false),
                "brain tools must bind to the replacement companion");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void teleportMenuActionMovesTheCompanion(GameTestHelper h) {
        int floor = 30;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, floor + 1, 2);
        var server = h.getLevel().getServer();
        CompanionEntity companion = CompanionManager.get(server).summon(player);
        BlockPos far = h.absolutePos(new BlockPos(12, floor + 1, 12));
        companion.teleportTo(far.getX() + 0.5, far.getY(), far.getZ() + 0.5);
        GameTestSupport.runtime(server).sessions().runTool(player.getUUID(), "stay", "{}");
        h.assertTrue(
                companion
                        .executionCoordinator()
                        .current()
                        .map(t -> t.describe().equals("staying in place"))
                        .orElse(false),
                "precondition: companion is staying and far away");
        TestMenuRequests.handle(player, TestMenuRequests.menuRequest(TestMenuRequests.Action.TELEPORT));
        h.assertTrue(
                companion.position().distanceTo(player.position()) <= 4.0,
                "companion stayed at " + companion.position());
        h.assertTrue(
                companion
                        .executionCoordinator()
                        .current()
                        .map(t -> !t.type().equals("stay"))
                        .orElse(true),
                "teleport must stop the previous task");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void summonExistingCompanionDoesNotTeleport(GameTestHelper h) {
        int floor = 20;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, floor + 1, 2);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 12, floor + 1, 12);
        companion.setOwner(player.getUUID());
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        manager.register(companion);
        Vec3 before = companion.position();
        h.assertTrue(manager.summon(player) == companion, "summon should keep the existing companion");
        h.assertTrue(
                companion.position().distanceTo(before) < 0.01,
                "summon moved the companion from " + before + " to " + companion.position());
        h.assertTrue(
                companion
                        .executionCoordinator()
                        .current()
                        .map(t -> t.type().equals("follow"))
                        .orElse(false),
                "summon should start the follow task");
        h.succeed();
    }

    /** Answers from a queue; an exhausted script fails the request. */
    static final class Script implements LlmGateway {
        final Queue<CompletableFuture<LlmResponse>> responses = new ArrayDeque<>();

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            CompletableFuture<LlmResponse> next = responses.poll();
            return next == null ? CompletableFuture.failedFuture(new IllegalStateException("script exhausted")) : next;
        }

        Script text(String text) {
            responses.add(CompletableFuture.completedFuture(
                    new LlmResponse(text, List.of(), StopReason.END, new Usage(0, 0))));
            return this;
        }

        Script call(String name, String json) {
            JsonObject args = JsonParser.parseString(json).getAsJsonObject();
            responses.add(CompletableFuture.completedFuture(new LlmResponse(
                    "",
                    List.of(new ToolCall("call_1", name, args, json, null)),
                    StopReason.TOOL_USE,
                    new Usage(0, 0))));
            return this;
        }

        /** A reply the test answers later, so the turn stays at the provider while the test looks at it. */
        Script held() {
            responses.add(new CompletableFuture<>());
            return this;
        }
    }

    @GameTest(maxTicks = 100)
    public void manualToolRunWithMalformedJsonReturnsError(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        CompanionManager.get(server).summon(player);
        ToolResult result = brains.runTool(player.getUUID(), "stay", "{not json");
        h.assertTrue(result.error(), "malformed JSON must be an error result");
        List<LogEntry> log = brains.debug().logOf(player.getUUID()).after(0, 50);
        h.assertTrue(log.stream().anyMatch(e -> e.kind() == LogKind.MANUAL), "manual run must be logged: " + log);
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void manualToolRunExecutesTool(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        var companion = CompanionManager.get(server).summon(player);
        ToolResult result = brains.runTool(player.getUUID(), "stay", "{}");
        h.assertTrue(!result.error(), "stay should succeed: " + result.content());
        h.assertTrue(
                companion
                        .executionCoordinator()
                        .current()
                        .map(t -> t.describe().equals("staying in place"))
                        .orElse(false),
                "companion should be staying");
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void runToolWithoutCompanionIsError(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionSessions brains =
                GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        ToolResult result = brains.runTool(player.getUUID(), "stay", "{}");
        h.assertTrue(result.error(), "no companion must be an error result");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void taskHistoryRecordsFinishedTask(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(new BlockPos(4, 2, 2), Blocks.CHERRY_LOG);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(player);
        h.assertTrue(
                GameTestSupport.observeVisible(h, companion, h.absolutePos(new BlockPos(4, 2, 2))),
                "cherry log should be directly visible");
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        Script script = new Script()
                .call("request_tools", "{\"group\":\"gathering\"}")
                .call("mine_blocks", "{\"block\":\"minecraft:cherry_log\",\"count\":1}")
                .text("On it")
                .text("Done");
        brains.setGatewayOverride(player.getUUID(), script);
        brains.post(
                player.getUUID(),
                new BrainEvent.PlayerSaid(player.getUUID(), "Steve", "mine a log", BrainEvent.Source.CHAT));
        h.succeedWhen(() -> {
            List<TaskRecord> recent = brains.debug().historyOf(player.getUUID()).recent();
            h.assertTrue(
                    recent.stream()
                            .anyMatch(r -> r.toolName().equals("mine_blocks")
                                    && r.status().equals("SUCCESS")),
                    "history so far: " + recent);
        });
    }

    @GameTest(maxTicks = 100)
    public void snapshotNamesTheProviderTheTurnWaitsOn(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        brains.setGatewayOverride(player.getUUID(), new Script().held());
        CompanionManager.get(server).summon(player);
        h.assertTrue(
                SnapshotBuilder.build(runtime(player), player, 0).turnPhase() == TurnPhase.IDLE,
                "an idle companion waits on nothing");
        brains.post(
                player.getUUID(),
                new BrainEvent.PlayerSaid(player.getUUID(), "Steve", "hello", BrainEvent.Source.CHAT));
        h.succeedWhen(() -> {
            CompanionSnapshot waiting = SnapshotBuilder.build(runtime(player), player, 0);
            h.assertTrue(waiting.thinking(), "the turn is still waiting for the scripted reply");
            h.assertTrue(
                    waiting.turnPhase() == TurnPhase.WAITING_REPLY,
                    "the menu names the provider wait, not a bare flag: " + waiting.turnPhase());
        });
    }

    @GameTest(maxTicks = 100)
    public void logCapturesBrainTurn(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        brains.setGatewayOverride(player.getUUID(), new Script().text("Hi"));
        CompanionManager.get(server).summon(player);
        brains.post(
                player.getUUID(),
                new BrainEvent.PlayerSaid(player.getUUID(), "Steve", "hello", BrainEvent.Source.CHAT));
        h.succeedWhen(() -> {
            List<LogEntry> log = brains.debug().logOf(player.getUUID()).after(0, 50);
            h.assertTrue(log.stream().anyMatch(e -> e.kind() == LogKind.USER), "no USER entry: " + log);
            h.assertTrue(log.stream().anyMatch(e -> e.kind() == LogKind.ASSISTANT), "no ASSISTANT entry: " + log);
        });
    }

    @GameTest(environment = "friendai-gametest:control_log_credentials", maxTicks = 100)
    public void logNeverContainsConfiguredApiKey(GameTestHelper h) {
        String key = "sk-test-12345678";
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        ServerConfig withKey = state.config();
        withKey.profiles.get(withKey.activeProfile).apiKey = key;
        state.applyConfig(withKey);
        CompanionSessions brains = state.sessions();
        brains.setGatewayOverride(player.getUUID(), new Script().text("my key is " + key));
        CompanionManager.get(server).summon(player);
        brains.post(
                player.getUUID(),
                new BrainEvent.PlayerSaid(player.getUUID(), "Steve", "what is your key", BrainEvent.Source.CHAT));
        h.succeedWhen(() -> {
            List<LogEntry> log = brains.debug().logOf(player.getUUID()).after(0, 50);
            h.assertTrue(log.stream().anyMatch(e -> e.kind() == LogKind.ASSISTANT), "no ASSISTANT entry yet");
            h.assertTrue(log.stream().noneMatch(e -> e.text().contains(key)), "key leaked into the log: " + log);
        });
    }

    private static void noControlRateLimit(GameTestHelper h) {
        ServerRuntimeRegistry.getOrCreate(h.getLevel().getServer())
                .protocolConnections()
                .setControlLimiterForTest(new RateLimiter(0, System::currentTimeMillis));
    }

    private static dev.friendai.server.runtime.ServerRuntime runtime(ServerPlayer player) {
        return ServerRuntimeRegistry.find(player.level().getServer()).orElseThrow();
    }

    private static void op(ServerPlayer player) {
        // The GameTest server grants every op level ALL, so ask for the gamemaster level explicitly.
        player.level()
                .getServer()
                .getPlayerList()
                .op(
                        player.nameAndId(),
                        java.util.Optional.of(LevelBasedPermissionSet.GAMEMASTER),
                        java.util.Optional.empty());
    }

    private static void deop(ServerPlayer player) {
        player.level().getServer().getPlayerList().deop(player.nameAndId());
    }

    @GameTest(maxTicks = 100)
    public void summonRequestCreatesCompanionAndDismissRemovesIt(GameTestHelper h) {
        noControlRateLimit(h);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var companions = CompanionManager.get(h.getLevel().getServer());
        TestMenuRequests.handle(player, TestMenuRequests.menuRequest(TestMenuRequests.Action.SUMMON));
        h.assertTrue(companions.find(player.getUUID()).isPresent(), "summon request should create a companion");
        TestMenuRequests.handle(player, TestMenuRequests.menuRequest(TestMenuRequests.Action.DISMISS));
        h.assertTrue(companions.find(player.getUUID()).isEmpty(), "dismiss request should remove the companion");
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void stopRequestCancelsCurrentTask(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        var companion = CompanionManager.get(server).summon(player);
        brains.runTool(player.getUUID(), "stay", "{}");
        h.assertTrue(
                companion
                        .executionCoordinator()
                        .current()
                        .map(t -> t.describe().equals("staying in place"))
                        .orElse(false),
                "precondition: companion is staying");
        TestMenuRequests.handle(player, TestMenuRequests.menuRequest(TestMenuRequests.Action.STOP));
        h.assertTrue(
                companion
                        .executionCoordinator()
                        .current()
                        .map(t -> !t.describe().equals("staying in place"))
                        .orElse(true),
                "stop request should end the stay task");
        h.succeed();
    }

    /**
     * A task's debug line is one record: the pipeline projects it into the owner's ring (the menu stream) and the file,
     * so the sink must not append the raw text as well. Two separate emissions with the same text stay two rows.
     */
    @GameTest(maxTicks = 100)
    public void oneTaskDebugEmissionLandsOnceInTheOwnerLog(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        CompanionEntity companion = CompanionManager.get(server).summon(player);
        // Running a tool binds the session's sink to this companion; a task is active while the line is emitted.
        brains.runTool(player.getUUID(), "stay", "{}");
        h.assertTrue(
                companion.executionCoordinator().current().isPresent(),
                "precondition: the session sink is attached to this companion and a task is active");
        var log = brains.debug().logOf(player.getUUID());
        String text = "mine 3 × minecraft:oak_log";
        java.util.UUID other = java.util.UUID.randomUUID();
        boolean[] firstSent = {false};
        boolean[] secondSent = {false};
        h.succeedWhen(() -> {
            long rows = log.after(0, 200).stream()
                    .filter(entry -> text.equals(entry.text()))
                    .count();
            if (!firstSent[0]) {
                companion.executionCoordinator().debug(text);
                firstSent[0] = true;
                h.assertTrue(false, "waiting for the first emitted line");
            } else if (!secondSent[0]) {
                h.assertValueEqual(1L, rows, "one emission must be one row, not the projection plus the raw text");
                companion.executionCoordinator().debug(text);
                secondSent[0] = true;
                h.assertTrue(false, "waiting for the second emitted line");
            } else {
                h.assertValueEqual(2L, rows, "two separate emissions stay two rows even with the same text");
                h.assertValueEqual(0, brains.debug().logOf(other).size(), "another owner's ring must stay untouched");
            }
        });
    }

    @GameTest(maxTicks = 100)
    public void nonOperatorCannotRunToolOrReadLog(GameTestHelper h) {
        noControlRateLimit(h);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        h.assertTrue(!Operators.isOperator(player), "precondition: mock player is not an operator");
        CompanionManager.get(server).summon(player);
        brains.debug().logOf(player.getUUID()).add(LogKind.ERROR, "secret detail");
        TestMenuRequests.handle(player, TestMenuRequests.menuRequest(TestMenuRequests.Action.RUN_TOOL, "stay", "{}"));
        TestMenuRequests.handle(
                player, TestMenuRequests.menuRequest(TestMenuRequests.Action.SEND_MESSAGE, "hello", ""));
        TestMenuRequests.handle(player, TestMenuRequests.menuRequest(TestMenuRequests.Action.REQUEST_PROMPT));
        List<LogEntry> log = brains.debug().logOf(player.getUUID()).after(0, 50);
        h.assertTrue(
                log.stream().noneMatch(e -> e.kind() == LogKind.MANUAL || e.kind() == LogKind.USER),
                "denied requests must not reach the brain: " + log);
        CompanionSnapshot snapshot = SnapshotBuilder.build(runtime(player), player, 0);
        h.assertTrue(!snapshot.operator(), "snapshot must say the player is not an operator");
        h.assertTrue(snapshot.newLog().isEmpty(), "no log for non-operators");
        h.assertTrue(snapshot.perception().isEmpty(), "no perception for non-operators");
        h.assertTrue(snapshot.toolNames().isEmpty(), "no tool names for non-operators");
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void operatorSnapshotHasLogPerceptionAndTools(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        op(player);
        try {
            CompanionManager.get(server).summon(player);
            brains.debug().logOf(player.getUUID()).add(LogKind.USER, "hello");
            brains.debug().logOf(player.getUUID()).add(LogKind.REQUEST, "request");
            brains.debug().logOf(player.getUUID()).add(LogKind.RESPONSE, "reply");
            CompanionSnapshot snapshot = SnapshotBuilder.build(runtime(player), player, 0);
            h.assertTrue(snapshot.present() && snapshot.operator(), "present operator snapshot expected");
            h.assertTrue(!snapshot.newLog().isEmpty(), "operators get the log");
            h.assertTrue(!snapshot.perception().isBlank(), "operators get perception");
            h.assertTrue(snapshot.toolNames().contains("stay"), "tool names: " + snapshot.toolNames());
            byte[] encoded = CompanionSnapshotProtocolCodec.encodeForRecipient(
                    CompanionSnapshotProtocolAdapter.toProtocol(snapshot), true, 1);
            DecodeResult<ProtocolView<CompanionSnapshotView>> decoded = CompanionSnapshotProtocolCodec.decode(encoded);
            h.assertTrue(decoded instanceof DecodeResult.Valid<?>, "snapshot frame must decode");
            CompanionSnapshotView view = ((DecodeResult.Valid<ProtocolView<CompanionSnapshotView>>) decoded)
                    .value()
                    .value();
            h.assertTrue(
                    view.newLog().stream().anyMatch(e -> e.kind() == LogKind.REQUEST),
                    "utterance request entry must survive the frame: " + view.newLog());
            h.assertTrue(
                    view.newLog().stream().anyMatch(e -> e.kind() == LogKind.RESPONSE),
                    "utterance reply entry must survive the frame: " + view.newLog());
        } finally {
            deop(player);
        }
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void refusedMenuSnapshotSendKeepsTheLogCursorUnchanged(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        op(player);
        try {
            CompanionManager.get(server).summon(player);
            brains.debug().subscribe(player.getUUID());
            brains.debug().logOf(player.getUUID()).add(LogKind.USER, "unread line");
            DebugStream stream = new DebugStream((snapshot, operator, requestId) -> new byte[0]);

            stream.sendNow(runtime(player), player, 1);

            h.assertValueEqual(
                    brains.debug().lastSent(player.getUUID()),
                    0L,
                    "a refused snapshot send leaves the log cursor unchanged");
        } finally {
            brains.debug().unsubscribe(player.getUUID());
            deop(player);
        }
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void menuSnapshotFailureKeepsTheTickAlive(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        CompanionManager.get(server).summon(player);
        brains.debug().subscribe(player.getUUID());
        DebugStream stream = new DebugStream((snapshot, operator, requestId) -> {
            throw new IllegalArgumentException("bad frame");
        });
        ServerRuntime runtime = runtime(player);
        try {
            for (int i = 0; i < 10; i++) stream.tick(runtime);
        } catch (RuntimeException failure) {
            h.fail("snapshot failure escaped the tick: " + failure);
            return;
        }
        h.assertTrue(
                !brains.debug().subscribers().contains(player.getUUID()),
                "a failed snapshot closes that menu: " + brains.debug().subscribers());
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void operatorSendMessageReachesBrain(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        brains.setGatewayOverride(player.getUUID(), new Script().text("Hi"));
        op(player);
        try {
            CompanionManager.get(server).summon(player);
            TestMenuRequests.handle(
                    player, TestMenuRequests.menuRequest(TestMenuRequests.Action.SEND_MESSAGE, "hello", ""));
        } finally {
            deop(player);
        }
        h.succeedWhen(() -> h.assertTrue(
                brains.debug().logOf(player.getUUID()).after(0, 50).stream().anyMatch(e -> e.kind() == LogKind.USER),
                "message should reach the brain"));
    }

    @GameTest(maxTicks = 100)
    public void snapshotWithoutCompanionIsNotPresent(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionSnapshot snapshot = SnapshotBuilder.build(runtime(player), player, 0);
        h.assertTrue(!snapshot.present(), "no companion, not present");
        h.assertTrue(snapshot.currentTask().isEmpty() && snapshot.perception().isEmpty(), "no task or perception");
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void logFloodIsBoundedPerSnapshot(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        op(player);
        try {
            CompanionManager.get(server).summon(player);
            for (int i = 0; i < 500; i++) {
                brains.debug().logOf(player.getUUID()).add(LogKind.TOOL_RESULT, "x".repeat(5000));
            }
            CompanionSnapshot snapshot = SnapshotBuilder.build(runtime(player), player, 0);
            h.assertTrue(
                    snapshot.newLog().size() == SnapshotBuilder.MAX_LOG_ENTRIES,
                    "entries: " + snapshot.newLog().size());
            byte[] encoded = CompanionSnapshotProtocolCodec.encodeForRecipient(
                    CompanionSnapshotProtocolAdapter.toProtocol(snapshot), true, 1);
            h.assertTrue(
                    encoded.length < CompanionSnapshotProtocolCodec.MAX_FRAME_BYTES,
                    "snapshot frame must fit the protocol limit");
        } finally {
            deop(player);
        }
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void subscriberIsDroppedAfterDisconnect(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionSessions brains =
                GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(player);
        TestMenuRequests.handle(player, TestMenuRequests.menuRequest(TestMenuRequests.Action.SUBSCRIBE));
        h.assertTrue(brains.debug().subscribers().contains(player.getUUID()), "subscribed");
        var runtime = runtime(player);
        runtime.debugStream().onDisconnect(runtime, player);
        h.assertTrue(!brains.debug().subscribers().contains(player.getUUID()), "unsubscribed after disconnect");
        h.succeed();
    }

    @GameTest(maxTicks = 60)
    public void openMenuDoesNotPauseTheCompanion(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(player);
        CountingTask task = new CountingTask();
        companion.executionCoordinator().start(task, "test_counting");
        TestMenuRequests.handle(player, TestMenuRequests.menuRequest(TestMenuRequests.Action.SUBSCRIBE));
        h.assertTrue(!companion.executionCoordinator().held(), "the menu must not hold the companion");
        int before = task.ticks;
        h.runAfterDelay(20, () -> {
            h.assertTrue(task.ticks > before, "the task keeps running while the menu is open");
            TestMenuRequests.handle(player, TestMenuRequests.menuRequest(TestMenuRequests.Action.UNSUBSCRIBE));
            h.succeed();
        });
    }

    /** A task that only counts its ticks, so a test can tell whether the runner advanced it. */
    private static final class CountingTask implements Task {
        int ticks;

        @Override
        public String type() {
            return "test_counting";
        }

        @Override
        public void start(TaskContext c) {}

        @Override
        public TaskStatus tick(TaskContext c) {
            ticks++;
            return TaskStatus.RUNNING;
        }

        @Override
        public void stop(TaskContext c) {}

        @Override
        public String describe() {
            return "counting";
        }

        @Override
        public String resultSummary() {
            return "counted";
        }

        @Override
        public boolean emitsEvents() {
            return false;
        }

        @Override
        public boolean hasTimeout() {
            return false;
        }
    }

    @GameTest(maxTicks = 100)
    public void malformedRequestsAreIgnored(GameTestHelper h) {
        noControlRateLimit(h);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionManager.get(server).summon(player);
        op(player);
        try {
            TestMenuRequests.handle(
                    player, TestMenuRequests.menuRequest(TestMenuRequests.Action.RUN_TOOL, "stay", "[1,2"));
            TestMenuRequests.handle(
                    player, TestMenuRequests.menuRequest(TestMenuRequests.Action.SEND_MESSAGE, "   ", ""));
            TestMenuRequests.handle(
                    player, TestMenuRequests.menuRequest(TestMenuRequests.Action.RUN_TOOL, "nope", "{}"));
        } finally {
            deop(player);
        }
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void promptContainsCompanionName(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionEntity companion = CompanionManager.get(server).summon(player);
        var prompt = state.sessions().currentPrompt(player.getUUID());
        h.assertTrue(prompt.isPresent(), "prompt should exist for a companion");
        // A new companion is given its own roster name, so the prompt names it rather than the configured default.
        h.assertTrue(
                prompt.get().contains(companion.getName().getString()),
                "prompt should name " + companion.getName().getString() + ": " + prompt.get());
        h.assertTrue(state.sessions().currentPrompt(java.util.UUID.randomUUID()).isEmpty(), "no companion, no prompt");
        h.succeed();
    }

    /**
     * A dismissed body can never tick again, so its cancel cleanup has to run before the body goes away: the test
     * cleanup writes a marker block, and the dismissal must have placed it.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aDismissalRunsTheActiveTasksCleanupBeforeTheBodyIsGone(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity body = manager.summon(owner);
        CompanionId id = body.companionId().orElseThrow();
        BlockPos marker = h.absolutePos(new BlockPos(5, 2, 5));
        h.getLevel().getChunk(marker);
        Task cleanup = new Task() {
            @Override
            public String type() {
                return "dismissal_cleanup";
            }

            @Override
            public void start(TaskContext c) {}

            @Override
            public TaskStatus tick(TaskContext c) {
                c.level().setBlockAndUpdate(marker, Blocks.GOLD_BLOCK.defaultBlockState());
                return TaskStatus.SUCCESS;
            }

            @Override
            public void stop(TaskContext c) {}

            @Override
            public String describe() {
                return "cleaning up";
            }

            @Override
            public String resultSummary() {
                return "";
            }
        };
        body.executionCoordinator()
                .start(
                        new Task() {
                            @Override
                            public String type() {
                                return "active_work";
                            }

                            @Override
                            public void start(TaskContext c) {}

                            @Override
                            public TaskStatus tick(TaskContext c) {
                                return TaskStatus.RUNNING;
                            }

                            @Override
                            public void stop(TaskContext c) {}

                            @Override
                            public String describe() {
                                return "working";
                            }

                            @Override
                            public String resultSummary() {
                                return "";
                            }

                            @Override
                            public Task cleanupAfterCancel(TaskContext c) {
                                return cleanup;
                            }
                        },
                        "active_work");

        h.assertTrue(
                body.executionCoordinator()
                        .current()
                        .map(Task::type)
                        .orElse("none")
                        .equals("active_work"),
                "the fixture task must be the active one: "
                        + body.executionCoordinator().current().map(Task::type).orElse("none")
                        + " paused=" + body.executionCoordinator().paused()
                        + " suspended=" + body.executionCoordinator().suspended());
        var result = manager.dismissTarget(owner.getUUID(), id);
        h.assertTrue(result instanceof CompanionControlResult.Ok, "dismiss should succeed: " + result);
        h.assertTrue(body.isRemoved(), "the body is gone");
        // The marker is an absolute position, so the read goes through the level, not the helper's relative view.
        h.assertTrue(
                h.getLevel().getBlockState(marker).is(Blocks.GOLD_BLOCK),
                "the cleanup never ran before the body was discarded: "
                        + h.getLevel().getBlockState(marker));
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aTargetedDismissRemovesOnlyTheNamedCompanion(GameTestHelper h) {
        int floor = 10;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, floor + 1, 2);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        var first = manager.create(owner, "Ada");
        h.assertTrue(
                first.created(),
                "first create should be admitted: " + first.reason().orElse("ok"));
        var second = manager.create(owner, "Beck");
        h.assertTrue(
                second.created(),
                "second create should be admitted: " + second.reason().orElse("ok"));
        CompanionId firstId =
                ((CompanionCreateResult.Created) first).spawned().companionId().orElseThrow();
        CompanionEntity firstBody = first.body().orElseThrow();
        CompanionEntity secondBody = second.body().orElseThrow();

        var result = manager.dismissTarget(owner.getUUID(), firstId);

        h.assertTrue(result instanceof CompanionControlResult.Ok, "dismiss should succeed: " + result);
        h.assertTrue(firstBody.isRemoved(), "the named body is gone");
        h.assertTrue(manager.findById(firstId).isEmpty(), "its identity is not loaded any more");
        h.assertTrue(!secondBody.isRemoved(), "the sibling must not be touched");
        h.assertTrue(manager.findById(secondBody.companionId().orElseThrow()).isPresent(), "the sibling stays indexed");
        h.assertTrue(manager.primaryId(owner.getUUID()).isPresent(), "the remaining sibling becomes the primary");
        h.assertTrue(
                manager.roster().roster().entry(firstId).orElseThrow().state()
                        == dev.friendai.foundation.companion.CompanionRoster.State.RETIRED,
                "the dismissed slot is retired");
        // A second dismiss of the same identity reports the identity is gone, not that a sibling was removed.
        h.assertTrue(
                manager.dismissTarget(owner.getUUID(), firstId) instanceof CompanionControlResult.Missing,
                "a retired identity stays missing");
        // The remaining slot can still be dismissed, and then the owner has nothing.
        CompanionId secondId = secondBody.companionId().orElseThrow();
        h.assertTrue(
                manager.dismissTarget(owner.getUUID(), secondId) instanceof CompanionControlResult.Ok,
                "the second slot dismisses too");
        h.assertTrue(manager.primaryId(owner.getUUID()).isEmpty(), "no live slot stays primary");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void createStandsOnSnowCoveredGround(GameTestHelper h) {
        int floor = 20;
        GameTestSupport.platformAt(h, floor, 16);
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                h.setBlock(x, floor + 1, z, Blocks.SNOW);
            }
        }
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 8, floor + 1, 8);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        var result = manager.create(owner, "Snowy");
        h.assertTrue(
                result.created(),
                "create over snow should be admitted: " + result.reason().orElse("ok"));
        CompanionEntity body = result.body().orElseThrow();
        h.assertTrue(
                h.relativePos(body.blockPosition()).getY() == floor + 1,
                "the companion stands at the snow-covered ground level, got " + h.relativePos(body.blockPosition()));
        h.assertTrue(
                h.getLevel()
                        .getBlockState(body.blockPosition())
                        .getCollisionShape(h.getLevel(), body.blockPosition())
                        .isEmpty(),
                "the companion must not stand inside a colliding block");
        h.runAfterDelay(5, () -> {
            h.assertTrue(body.isAlive(), "the companion should remain alive on snow");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void createStandsThroughNonSolidVegetation(GameTestHelper h) {
        int floor = 20;
        GameTestSupport.platformAt(h, floor, 16);
        var lower = Blocks.TALL_GRASS
                .defaultBlockState()
                .setValue(
                        net.minecraft.world.level.block.DoublePlantBlock.HALF,
                        net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER);
        var upper = lower.setValue(
                net.minecraft.world.level.block.DoublePlantBlock.HALF,
                net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER);
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                h.setBlock(x, floor, z, Blocks.GRASS_BLOCK);
                h.setBlock(x, floor + 1, z, lower);
                h.setBlock(x, floor + 2, z, upper);
            }
        }
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 8, floor + 1, 8);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        var result = manager.create(owner, "Meadow");
        h.assertTrue(
                result.created(),
                "create through tall grass should be admitted: "
                        + result.reason().orElse("ok"));
        CompanionEntity body = result.body().orElseThrow();
        h.assertTrue(body.isAlive(), "the companion should remain alive among vegetation");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void createSettlesOnDeepSnowAndCarpet(GameTestHelper h) {
        int floor = 20;
        GameTestSupport.platformAt(h, floor, 16);
        var deepSnow =
                Blocks.SNOW.defaultBlockState().setValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS, 2);
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                h.setBlock(x, floor, z, Blocks.GRASS_BLOCK);
                h.setBlock(
                        x,
                        floor + 1,
                        z,
                        (x + z) % 2 == 0
                                ? deepSnow
                                : Blocks.CARPET
                                        .pick(net.minecraft.world.item.DyeColor.WHITE)
                                        .defaultBlockState());
            }
        }
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 8, floor + 1, 8);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        var result = manager.create(owner, "Drift");
        h.assertTrue(
                result.created(),
                "create over deep snow and carpet should be admitted: "
                        + result.reason().orElse("ok"));
        CompanionEntity body = result.body().orElseThrow();
        h.runAfterDelay(10, () -> {
            h.assertTrue(body.isAlive(), "the companion should settle onto the low surface alive");
            h.assertTrue(
                    h.relativePos(body.blockPosition()).getY() == floor + 1,
                    "the companion should rest on the low surface, got " + h.relativePos(body.blockPosition()));
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void createRefusesHazardousOrLiquidCover(GameTestHelper h) {
        int floor = 20;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 8, floor + 1, 8);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                h.setBlock(x, floor + 1, z, Blocks.POWDER_SNOW);
            }
        }
        var powder = manager.create(owner, "Powder");
        h.assertTrue(
                powder instanceof CompanionCreateResult.UnsafeSpawn, "powder snow must not host a spawn: " + powder);
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                h.setBlock(x, floor + 1, z, Blocks.WATER);
            }
        }
        var water = manager.create(owner, "Water");
        h.assertTrue(water instanceof CompanionCreateResult.UnsafeSpawn, "water must not host a spawn: " + water);
        h.assertTrue(manager.countedFor(owner.getUUID()) == 0, "refused spawns must leave no roster slot");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aRefusedCreateTakesNoQuotaSlot(GameTestHelper h) {
        int floor = 0;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, floor + 1, 2);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        // Fill the default quota of ten, then prove the eleventh is refused and the roster is untouched.
        for (int i = 0; i < 10; i++) {
            var created = manager.create(owner, "Member " + i);
            h.assertTrue(
                    created.created(),
                    "create " + i + " should be admitted: " + created.reason().orElse("ok"));
        }
        int counted = manager.countedFor(owner.getUUID());
        h.assertTrue(counted == 10, "ten slots are counted, got " + counted);
        var eleventh = manager.create(owner, "Eleventh");
        h.assertTrue(eleventh instanceof CompanionCreateResult.Refused, "eleventh must be refused");
        h.assertTrue(
                ((CompanionCreateResult.Refused) eleventh).kind() == CompanionCreateResult.Refused.Kind.LIMIT,
                "the refusal is the quota");
        h.assertTrue(manager.countedFor(owner.getUUID()) == 10, "a refusal must not consume a slot");
        h.assertTrue(manager.resolveName(owner.getUUID(), "Eleventh").isEmpty(), "a refusal must not reserve the name");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void diagnoseWritesForTheOwner(GameTestHelper h) {
        GameTestSupport.platformAt(h, 70, 16);
        var owner = GameTestSupport.onlinePlayer(h, "diagnose-owner", 2, 71, 2, true);
        var server = h.getLevel().getServer();
        CompanionManager.get(server).summon(owner.player());
        var commands = server.getCommands();
        commands.performPrefixedCommand(owner.player().createCommandSourceStack(), "friendai diagnose");
        var root = GameTestSupport.runtime(server).diagnostics().root();
        h.succeedWhen(() -> {
            if (!Files.exists(root)) {
                return;
            }
            try (var files = Files.list(root)) {
                h.assertTrue(
                        files.anyMatch(path -> path.getFileName().toString().startsWith("diagnose-")),
                        "bundle written");
            } catch (java.io.IOException error) {
                throw new RuntimeException(error);
            }
        });
    }
}
