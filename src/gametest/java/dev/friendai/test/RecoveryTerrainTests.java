package dev.friendai.test;

import com.google.gson.JsonObject;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolExecutor;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.acquisition.minecraft.task.CaveExitTask;
import dev.friendai.features.acquisition.minecraft.task.GuideToSightingTask;
import dev.friendai.features.knowledge.TerrainReading;
import dev.friendai.features.knowledge.minecraft.CaveTrailService;
import dev.friendai.features.knowledge.minecraft.SightingBook;
import dev.friendai.features.survival.OwnerDeathLog;
import dev.friendai.features.survival.OwnerDeathView;
import dev.friendai.features.survival.minecraft.task.GuideToDeathTask;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolCapabilities;
import dev.friendai.protocol.ProtocolView;
import dev.friendai.protocol.places.OwnerDeathProtocolViewCodec;
import dev.friendai.protocol.places.PlaceRequest;
import dev.friendai.server.agent.social.OwnerDeathStore;
import dev.friendai.server.net.AuthenticatedRequestContext;
import dev.friendai.server.net.CompanionRequestHandler;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/** Runtime integration checks for owner death recovery, cave trails and terrain sightings. */
public final class RecoveryTerrainTests {
    private static final String OVERWORLD = "minecraft:overworld";

    private static ToolExecutor tools(CompanionEntity companion) {
        return GameTestToolRegistry.create(companion, () -> 32).bind(companion);
    }

    private static ToolResult run(ToolExecutor tools, String name, String json, Caller caller) {
        JsonObject args = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
        return tools.execute(new ToolCall("1", name, args, json, null), caller);
    }

    private static Caller caller(ServerPlayer player, AccessLevel access) {
        return new Caller(player.getUUID(), player.getName().getString(), access);
    }

    private static OwnerDeathView decodeDeathFrame(byte[] frame) {
        DecodeResult<ProtocolView<OwnerDeathView>> decoded = OwnerDeathProtocolViewCodec.decode(frame);
        if (!(decoded instanceof DecodeResult.Valid<ProtocolView<OwnerDeathView>> valid)) {
            throw new AssertionError("recovery frame did not decode: " + decoded);
        }
        return valid.value().value();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void ownerDeathQueryForgetAndPrivateAccess(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 3, 2, 3);
        companion.setOwner(owner.getUUID());
        String dimension = h.getLevel().dimension().identifier().toString();
        OwnerDeathStore store = OwnerDeathStore.get(h.getLevel().getServer());
        store.record(
                owner.getUUID(),
                new OwnerDeathLog.Entry(dimension, 5, 6, 7, "fell from a high place", List.of("torch x4"), 1_000L));

        ToolExecutor tools = tools(companion);
        ToolResult guest = run(tools, "owner_deaths", "{}", caller(owner, AccessLevel.GUEST));
        h.assertTrue(guest.error() && guest.content().contains("not available"), "guest: " + guest.content());
        ToolResult trusted = run(tools, "owner_deaths", "{}", caller(owner, AccessLevel.TRUSTED));
        h.assertTrue(trusted.error(), "trusted must not read owner death coordinates: " + trusted.content());
        ToolResult ownerRead = run(tools, "owner_deaths", "{}", caller(owner, AccessLevel.OWNER));
        h.assertTrue(!ownerRead.error(), ownerRead.content());
        h.assertTrue(ownerRead.content().contains("5 6 7"), ownerRead.content());
        h.assertTrue(ownerRead.content().contains("fell from a high place"), ownerRead.content());

        ToolResult trustedForget =
                run(tools, "forget_death_place", "{\"index\":1}", caller(owner, AccessLevel.TRUSTED));
        h.assertTrue(trustedForget.error(), "trusted must not forget owner death places");
        ToolResult forgot = run(tools, "forget_death_place", "{\"index\":1}", caller(owner, AccessLevel.OWNER));
        h.assertTrue(!forgot.error(), forgot.content());
        h.assertTrue(store.entries(owner.getUUID()).isEmpty(), "owner forget removes the entry");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void deathGuideRefusesUnsupportedDimensionAndWaitsForLaggingOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "death-guide-owner", 2, 2, 2, true)
                .player();
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 3, 2, 3);
        companion.setOwner(owner.getUUID());
        TaskContext context = new TaskContext(companion, h.getLevel());

        GuideToDeathTask refused =
                new GuideToDeathTask(new OwnerDeathLog.Entry("mod:other", 1, 2, 3, "", List.of(), 1L));
        refused.start(context);
        h.assertTrue(refused.tick(context) == TaskStatus.FAILED, "an unsupported dimension must refuse");
        h.assertTrue(refused.resultSummary().contains("no supported portal route"), refused.resultSummary());

        String dimension = h.getLevel().dimension().identifier().toString();
        GuideToDeathTask waiting = new GuideToDeathTask(new OwnerDeathLog.Entry(dimension, 4, 2, 2, "", List.of(), 1L));
        waiting.start(context);
        var far = h.absoluteVec(new Vec3(90.0, 2.0, 2.0));
        owner.teleportTo(far.x, far.y, far.z);
        h.assertTrue(waiting.tick(context) == TaskStatus.RUNNING, "the guide keeps running while waiting");
        h.assertTrue(waiting.waitingTicks() > 0, "a lagging owner makes the guide wait");
        h.assertTrue(waiting.resultSummary().contains("waiting"), waiting.resultSummary());
        waiting.stop(context);
        h.getLevel().getServer().getPlayerList().remove(owner);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 120)
    public void recoveryViewIsOwnerScopedAndForgetRefreshes(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var first = GameTestSupport.onlinePlayer(h, "recovery-a", 2, 2, 2, true);
        var second = GameTestSupport.onlinePlayer(h, "recovery-b", 4, 2, 4, true);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        String dimension = h.getLevel().dimension().identifier().toString();
        OwnerDeathStore store = OwnerDeathStore.get(h.getLevel().getServer());
        store.record(first.id(), new OwnerDeathLog.Entry(dimension, 9, 8, 7, "lava", List.of("iron_ingot x2"), 2_000L));
        var connections = runtime.protocolConnections();
        connections.negotiateForTest(first.player(), ProtocolCapabilities.friendai());
        connections.negotiateForTest(second.player(), ProtocolCapabilities.friendai());
        List<byte[]> frames = new ArrayList<>();
        connections.setViewSenderForTest((player, frame) -> frames.add(frame));
        try {
            connections.controlLimiter().forget(first.id());
            CompanionRequestHandler.handle(
                    new AuthenticatedRequestContext(first.player(), UUID.randomUUID(), 51, runtime),
                    new PlaceRequest.RecoveryOpen());
            h.assertValueEqual(frames.size(), 1, "the owner receives one recovery frame");
            OwnerDeathView firstView = decodeDeathFrame(frames.getFirst());
            h.assertValueEqual(firstView.entries().size(), 1, "the owner sees their own death");
            h.assertTrue(firstView.entries().getFirst().describe().contains("9 8 7"), firstView.summary());

            frames.clear();
            connections.controlLimiter().forget(second.id());
            CompanionRequestHandler.handle(
                    new AuthenticatedRequestContext(second.player(), UUID.randomUUID(), 52, runtime),
                    new PlaceRequest.RecoveryOpen());
            OwnerDeathView secondView = decodeDeathFrame(frames.getFirst());
            h.assertTrue(secondView.entries().isEmpty(), "another player never sees the owner's death place");

            frames.clear();
            connections.controlLimiter().forget(first.id());
            CompanionRequestHandler.handle(
                    new AuthenticatedRequestContext(first.player(), UUID.randomUUID(), 53, runtime),
                    new PlaceRequest.RecoveryForget(1));
            h.assertValueEqual(frames.size(), 1, "forget refreshes the open view");
            h.assertTrue(decodeDeathFrame(frames.getFirst()).entries().isEmpty(), "the forgotten row disappears");
            h.assertTrue(store.entries(first.id()).isEmpty(), "the store forgot the row");
        } finally {
            connections.setViewSenderForTest(null);
            runtime.recoveryViewStream().close(runtime, first.player());
            runtime.recoveryViewStream().close(runtime, second.player());
            h.getLevel().getServer().getPlayerList().remove(first.player());
            h.getLevel().getServer().getPlayerList().remove(second.player());
        }
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 80)
    public void caveTrailServiceRecordsSharedDescentCollapsesLoopsAndClearsOnSurface(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        for (int x = 0; x <= 6; x++) {
            for (int z = 0; z <= 6; z++) {
                h.setBlock(new BlockPos(x, 4, z), Blocks.STONE);
            }
        }
        var owner = GameTestSupport.onlinePlayer(h, "cave-owner", 4, 2, 4, true);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.id());
        dev.friendai.entity.CompanionManager.get(h.getLevel().getServer()).register(companion);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        CaveTrailService service = runtime.caveTrails();
        service.clear(companion);

        service.tick(h.getLevel().getServer());
        h.assertTrue(service.trail(companion).isPresent(), "an underground companion near the owner is sampled");
        h.assertValueEqual(service.trail(companion).orElseThrow().nodes().size(), 1, "first descent node");
        moveTo(h, companion, 3.5, 2, 2.5);
        service.tick(h.getLevel().getServer());
        h.assertValueEqual(service.trail(companion).orElseThrow().nodes().size(), 2, "second descent node");
        moveTo(h, companion, 2.5, 2, 2.5);
        service.tick(h.getLevel().getServer());
        h.assertValueEqual(
                service.trail(companion).orElseThrow().nodes().size(),
                1,
                "revisiting the junction collapses the detour");

        moveTo(h, companion, 10.5, 2, 10.5);
        moveTo(h, owner.player(), 10.5, 2, 9.5);
        service.tick(h.getLevel().getServer());
        h.assertTrue(service.trail(companion).isEmpty(), "reaching open ground clears the recorded descent");
        h.getLevel().getServer().getPlayerList().remove(owner.player());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 80)
    public void caveExitRefusesWithoutARecordedTrailAndToolIsTrusted(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        for (int x = 0; x <= 6; x++) {
            for (int z = 0; z <= 6; z++) {
                h.setBlock(new BlockPos(x, 4, z), Blocks.STONE);
            }
        }
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        TaskContext context = new TaskContext(companion, h.getLevel());
        CaveExitTask task = new CaveExitTask();
        task.start(context);
        h.assertTrue(task.tick(context) == TaskStatus.FAILED, "no recorded trail must refuse");
        h.assertTrue(task.resultSummary().contains("NO_TRAIL"), task.resultSummary());

        ToolExecutor tools = tools(companion);
        ToolResult guest = run(tools, "find_cave_exit", "{}", caller(owner, AccessLevel.GUEST));
        h.assertTrue(guest.error(), "guests must not start cave exit");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 120)
    public void terrainReadingSightingsInvalidateAndGuideOutcomes(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var online = GameTestSupport.onlinePlayer(h, "terrain-owner", 2, 2, 2, true);
        ServerPlayer owner = online.player();
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 3, 2, 3);
        companion.setOwner(owner.getUUID());
        BlockPos ore = new BlockPos(6, 2, 5);
        h.setBlock(ore, Blocks.IRON_ORE);
        h.assertTrue(GameTestSupport.observeVisible(h, companion, h.absolutePos(ore)), "fixture must see the ore");

        ToolExecutor tools = tools(companion);
        ToolResult read = run(tools, "read_terrain", "{}", caller(owner, AccessLevel.TRUSTED));
        h.assertTrue(!read.error(), read.content());
        h.assertTrue(read.content().contains("Position "), read.content());
        h.assertTrue(read.content().contains("Surface is at y="), read.content());
        h.assertTrue(read.content().contains("iron_ore"), read.content());

        ToolResult remembered = run(
                tools, "remember_sighting", "{\"kind\":\"minecraft:iron_ore\"}", caller(owner, AccessLevel.TRUSTED));
        h.assertTrue(!remembered.error(), remembered.content());
        ToolResult listed = run(tools, "terrain_sightings", "{}", caller(owner, AccessLevel.TRUSTED));
        h.assertTrue(listed.content().contains("present"), listed.content());

        TaskContext context = new TaskContext(companion, h.getLevel());
        SightingBook book = context.sightings();
        TerrainReading.Sighting sighting = book.all(companion).getFirst();
        GuideToSightingTask found = new GuideToSightingTask(sighting.id(), "minecraft:iron_ore", sighting);
        found.start(context);
        h.assertTrue(found.tick(context) == TaskStatus.SUCCESS, found.resultSummary());
        h.assertTrue(found.outcome() == TerrainReading.EscortOutcome.FOUND, "outcome " + found.outcome());

        h.setBlock(ore, Blocks.AIR);
        ToolResult gone = run(tools, "terrain_sightings", "{}", caller(owner, AccessLevel.TRUSTED));
        h.assertTrue(gone.content().contains("gone"), gone.content());
        GuideToSightingTask disproved = new GuideToSightingTask(sighting.id(), "minecraft:iron_ore", sighting);
        disproved.start(context);
        h.assertTrue(disproved.tick(context) == TaskStatus.FAILED, disproved.resultSummary());
        h.assertTrue(disproved.outcome() == TerrainReading.EscortOutcome.DISPROVED, "outcome " + disproved.outcome());
        ToolResult guideGone = run(
                tools, "guide_to_sighting", "{\"kind\":\"minecraft:iron_ore\"}", caller(owner, AccessLevel.TRUSTED));
        h.assertTrue(guideGone.error(), "a disproved target must not be guided to: " + guideGone.content());
        TerrainReading.Sighting elsewhere = new TerrainReading.Sighting(
                "other-dim", "minecraft:iron_ore", "minecraft:the_nether", 1, 2, 3, 4, 5, 6, "iron", true);
        GuideToSightingTask unreachable = new GuideToSightingTask("other-dim", "", elsewhere);
        unreachable.start(context);
        h.assertTrue(unreachable.tick(context) == TaskStatus.FAILED, unreachable.resultSummary());
        h.assertTrue(
                unreachable.outcome() == TerrainReading.EscortOutcome.UNREACHABLE, "outcome " + unreachable.outcome());
        h.getLevel().getServer().getPlayerList().remove(owner);
        h.succeed();
    }

    private static void moveTo(
            GameTestHelper h, net.minecraft.world.entity.Entity entity, double x, double y, double z) {
        Vec3 pos = h.absoluteVec(new Vec3(x, y, z));
        entity.teleportTo(pos.x, pos.y, pos.z);
    }
}
