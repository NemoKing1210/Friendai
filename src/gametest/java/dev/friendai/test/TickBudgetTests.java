package dev.friendai.test;

import dev.friendai.agent.perception.PerceptionSnapshot;
import dev.friendai.entity.CompanionManager;
import dev.friendai.features.survival.minecraft.task.SleepTask;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.server.agent.perception.PerceptionBuilder;
import dev.friendai.server.agent.perception.PerceptionContext;
import dev.friendai.server.agent.perception.PlayerRelation;
import dev.friendai.server.agent.perception.TeammateSource;
import dev.friendai.server.net.DebugStream;
import dev.friendai.server.net.Operators;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/** The per-tick bounds on menus, perception and passive observation. */
public final class TickBudgetTests {
    /** Several open menus no longer rebuild every snapshot on the same server tick. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void oneMenuSnapshotPerTickAndEveryViewerIsServed(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        ServerPlayer a =
                GameTestSupport.onlinePlayer(h, "budget-a", 2, 2, 2, true).player();
        ServerPlayer b =
                GameTestSupport.onlinePlayer(h, "budget-b", 5, 2, 5, true).player();
        AtomicInteger pushes = new AtomicInteger();
        DebugStream stream = new DebugStream((snapshot, operator, requestId) -> {
            pushes.incrementAndGet();
            return new byte[0];
        });
        try {
            stream.openMenu(runtime, a, 1);
            stream.openMenu(runtime, b, 1);
            h.assertValueEqual(pushes.get(), 2, "opening a menu sends its first snapshot at once");

            pushes.set(0);
            for (int tick = 0; tick < 9; tick++) stream.tick(runtime);
            h.assertValueEqual(pushes.get(), 0, "a viewer is not refreshed before its ten-tick interval");

            stream.tick(runtime);
            h.assertValueEqual(pushes.get(), 1, "one snapshot per server tick, not one per viewer");

            stream.tick(runtime);
            h.assertValueEqual(pushes.get(), 2, "the rotation serves the other viewer on the next tick");

            for (int tick = 0; tick < 10; tick++) stream.tick(runtime);
            h.assertValueEqual(pushes.get(), 4, "both viewers keep their cadence in rotation");
        } finally {
            stream.closeMenu(runtime, a.getUUID());
            stream.closeMenu(runtime, b.getUUID());
        }
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void deferredOpenUsesLatestIntentAndCurrentAuthority(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        ServerPlayer viewer =
                GameTestSupport.onlinePlayer(h, "deferred-menu", 2, 2, 2, true).player();
        var playerList = runtime.server().getPlayerList();
        List<Long> replies = new ArrayList<>();
        DebugStream stream = new DebugStream((snapshot, operator, requestId) -> {
            h.assertFalse(operator, "the snapshot rechecks the downgraded viewer");
            h.assertTrue(snapshot.newLog().isEmpty(), "no operator log is prepared");
            replies.add(requestId);
            return new byte[0];
        });
        try {
            playerList.op(viewer.nameAndId(), Optional.of(LevelBasedPermissionSet.GAMEMASTER), Optional.empty());
            h.assertTrue(Operators.isOperator(viewer), "fixture starts as operator");
            runtime.sessions().debug().logOf(viewer.getUUID()).add(LogKind.ERROR, "operator-only fixture log");
            stream.openMenu(runtime, viewer, 21, false);
            stream.closeMenu(runtime, viewer.getUUID());
            stream.openMenu(runtime, viewer, 23, false);
            h.assertTrue(replies.isEmpty(), "the deferred open does no snapshot work immediately");

            playerList.deop(viewer.nameAndId());
            h.assertFalse(Operators.isOperator(viewer), "fixture permission was downgraded");
            stream.tick(runtime);
            h.assertValueEqual(replies, List.of(23L), "only the final open receives its correlated snapshot");

            stream.openMenu(runtime, viewer, 24, false);
            stream.onDisconnect(runtime, viewer);
            for (int tick = 0; tick < 11; tick++) stream.tick(runtime);
            h.assertValueEqual(replies, List.of(23L), "the disconnected viewer receives no deferred snapshot");
            h.assertFalse(
                    runtime.sessions().debug().subscribers().contains(viewer.getUUID()), "disconnect closes the menu");
        } finally {
            playerList.deop(viewer.nameAndId());
            stream.closeMenu(runtime, viewer.getUUID());
        }
        h.succeed();
    }

    /** The menu and the perceive tool share one detailed build inside a tick and rebuild on the next. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void detailedPerceptionIsSharedWithinATickAndRebuiltAfterIt(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "perception-owner", 2, 2, 2, true)
                .player();
        var companion = CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        PerceptionContext context =
                new PerceptionContext(runtime.resourceCandidates(), runtime.settings(), runtime.freeTime());
        PerceptionSnapshot first = PerceptionBuilder.detailed(companion, context);
        h.assertTrue(
                PerceptionBuilder.detailed(companion, context) == first,
                "two consumers in one tick must share the detailed build");
        h.runAfterDelay(3, () -> {
            h.assertTrue(
                    PerceptionBuilder.detailed(companion, context) != first,
                    "a later tick must rebuild the detailed perception");
            h.succeed();
        });
    }

    /** Fresh contexts built from one runtime compare equal and share the detailed snapshot for a tick. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void freshContextsFromOneRuntimeShareTheDetailedSnapshot(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "perception-fresh-owner", 2, 2, 2, true)
                .player();
        var companion = CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        PerceptionContext first = productionContext(runtime);
        PerceptionContext second = productionContext(runtime);
        h.assertTrue(first.equals(second), "contexts built from the same runtime services must compare equal");
        h.assertTrue(
                first.teammates() == second.teammates(),
                "contexts must share the default teammate source so its observation window hits");
        PerceptionSnapshot snapshot = PerceptionBuilder.detailed(companion, first);
        h.assertTrue(
                PerceptionBuilder.detailed(companion, second) == snapshot,
                "fresh contexts in one tick must share the detailed build");
        h.succeed();
    }

    private static PerceptionContext productionContext(ServerRuntime runtime) {
        return new PerceptionContext(
                runtime.resourceCandidates(),
                runtime.settings(),
                runtime.freeTime(),
                PlayerRelation.of(runtime.trustAccess()));
    }

    /** Repeated teammate reads inside the observation window share one observation and the next window refreshes. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void teammateObservationWindowHitsWithinItsWindow(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "teammate-window-owner", 2, 2, 2, true)
                .player();
        var companion = CompanionManager.get(h.getLevel().getServer()).summon(owner);
        AtomicInteger reads = new AtomicInteger();
        TeammateSource source = new TeammateSource.Caching(observer -> {
            reads.incrementAndGet();
            return List.of();
        });
        source.near(companion);
        source.near(companion);
        h.assertValueEqual(reads.get(), 1, "two reads inside one window share one observation");
        h.runAfterDelay(TeammateSource.CACHE_TICKS + 1, () -> {
            source.near(companion);
            h.assertValueEqual(reads.get(), 2, "the next window refreshes the observation");
            h.succeed();
        });
    }

    /** Automatic bed search stays in a bounded vertical band and still finds a bed across its horizontal radius. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void bedSearchIsBoundedAndFindsTheNearestFloorBed(GameTestHelper h) {
        final int baseY = 280;
        GameTestSupport.platformAt(h, baseY, 16);
        var level = h.getLevel();
        BlockPos center = h.absolutePos(new BlockPos(2, baseY + 1, 2));
        // A bed eleven blocks above the companion (inside the old 16-block sphere) with a floor under it.
        for (int x = 7; x <= 9; x++) {
            for (int z = 6; z <= 9; z++) {
                h.setBlock(x, baseY + 11, z, Blocks.STONE);
            }
        }
        placeBed(h, 8, baseY + 12, 8);
        h.assertTrue(
                SleepTask.findNearbyBeds(level, center).isEmpty(),
                "a bed outside the bounded vertical band must not be searched");
        // A bed on the companion's floor twelve blocks away is found inside the per-search budget.
        placeBed(h, 14, baseY + 1, 2);
        h.assertValueEqual(
                SleepTask.findNearbyBeds(level, center),
                List.of(h.absolutePos(new BlockPos(14, baseY + 1, 2))),
                "a same-floor bed inside the horizontal radius is found");
        h.succeed();
    }

    private static void placeBed(GameTestHelper h, int x, int y, int z) {
        BlockState foot = Blocks.BED.red().defaultBlockState();
        h.setBlock(x, y, z, foot);
        h.setBlock(x, y, z - 1, foot.setValue(BlockStateProperties.BED_PART, BedPart.HEAD));
    }

    /** The observation scheduler still schedules and completes work now that setup counts against its deadline. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void observationStillMakesProgressWithSetupInsideTheBudget(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "observe-owner", 2, 2, 2, true).player();
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        h.succeedWhen(() -> {
            var metrics = runtime.observations().lastMetrics();
            if (metrics.tick() > 0
                    && metrics.companions() >= 1
                    && metrics.scheduledRays() > 0
                    && metrics.completedRays() > 0
                    && metrics.elapsedNanos() >= metrics.setupNanos()) {
                h.succeed();
            }
        });
    }
}
