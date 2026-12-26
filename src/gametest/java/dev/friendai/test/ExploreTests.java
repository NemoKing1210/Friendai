package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.log.TaskLogEvent;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.PlanOptions;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.features.acquisition.WorldFacts;
import dev.friendai.features.acquisition.minecraft.search.WorldScan;
import dev.friendai.features.exploration.minecraft.task.ExploreTask;
import dev.friendai.features.knowledge.ResourceObservation;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.foundation.places.PlaceSource;
import dev.friendai.foundation.places.PlaceValues;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.block.BlockMatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

public final class ExploreTests {
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 80)
    public void ignoresStaleNearestMemoryWhenAnotherResourceIsVisible(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        var level = h.getLevel();
        var resources = GameTestSupport.runtime(level.getServer()).resourceCandidates();
        h.setBlock(6, 2, 2, Blocks.ACACIA_LOG);
        BlockPos stale = h.absolutePos(new BlockPos(4, 2, 2));
        BlockPos visible = h.absolutePos(new BlockPos(6, 2, 2));
        for (BlockPos pos : java.util.List.of(stale, visible)) {
            resources.observe(
                    companion,
                    new ResourceObservation(
                            "minecraft:acacia_log",
                            new ResourceObservation.Location(
                                    level.dimension().identifier().toString(),
                                    new Pos(pos.getX(), pos.getY(), pos.getZ())),
                            new Pos(
                                    companion.blockPosition().getX(),
                                    companion.blockPosition().getY(),
                                    companion.blockPosition().getZ()),
                            level.getServer().overworld().getGameTime() - 300));
        }
        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 200, () -> false);
        runner.setEventSink(result);
        runner.start(
                new ExploreTask(BlockMatcher.parse("#minecraft:logs").orElseThrow(), false, 0, 16, 128, 600),
                "explore");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.SUCCESS, "visible log should be found despite stale nearer memory");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 60)
    public void surfaceExploreSkipsAnAlreadyCoveredSector(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var owner = GameTestSupport.mockPlayerAt(h, 12, 2, 12);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        var state = GameTestSupport.runtime(h.getLevel().getServer());
        BlockPos origin = companion.blockPosition();
        state.knowledge()
                .book(owner.getUUID())
                .recordCoverage(
                        h.getLevel().dimension().identifier().toString(),
                        new Pos(origin.getX() + 16, origin.getY(), origin.getZ()),
                        "earlier-search",
                        dev.friendai.features.knowledge.search.ResourceSearchProfile.Strategy.SURFACE,
                        dev.friendai.features.knowledge.search.SearchCoverage.Outcome.INSPECTED,
                        h.getLevel().getGameTime());
        ExploreTask task = new ExploreTask(BlockMatcher.parse("#minecraft:logs").orElseThrow(), false, 0, 32, 128, 600);
        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 200, () -> false);
        runner.setEventSink(result);
        runner.start(task, "explore");
        for (int i = 0; i < 5; i++) runner.tick();
        var next = task.debugWorkSets().getFirst().cells().stream()
                .filter(cell -> cell.status() == dev.friendai.debug.WorkStatus.NEXT)
                .findFirst()
                .orElseThrow(
                        () -> new AssertionError("no next waypoint; status=" + result.status + " " + result.summary));
        h.assertValueEqual(next.x(), origin.getX() + 16, "skipped first leg keeps the same x");
        h.assertValueEqual(next.z(), origin.getZ() - 16, "the first covered sector was skipped");
        runner.stop("test over");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 60)
    public void repeatedSurfaceExploreReportsExhaustedRememberedSectors(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var owner = GameTestSupport.mockPlayerAt(h, 12, 2, 12);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        BlockPos origin = companion.blockPosition();
        GameTestSupport.runtime(h.getLevel().getServer())
                .knowledge()
                .book(owner.getUUID())
                .recordCoverage(
                        h.getLevel().dimension().identifier().toString(),
                        new Pos(origin.getX() + 16, origin.getY(), origin.getZ()),
                        "earlier-search",
                        dev.friendai.features.knowledge.search.ResourceSearchProfile.Strategy.SURFACE,
                        dev.friendai.features.knowledge.search.SearchCoverage.Outcome.INSPECTED,
                        h.getLevel().getGameTime());
        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 200, () -> false);
        runner.setEventSink(result);
        runner.start(
                new ExploreTask(BlockMatcher.parse("#minecraft:logs").orElseThrow(), false, 0, 16, 128, 60), "explore");
        for (int i = 0; i < 20 && result.status == null; i++) runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "status " + result.status);
        h.assertTrue(result.summary.contains("already inspected"), "summary " + result.summary);
        h.succeed();
    }

    /** A visible protected source is skipped and the search reports the next usable one. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 80)
    public void surfaceExploreSkipsProtectedVisibleSourceForAnAccessibleOne(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        h.setBlock(5, 2, 2, Blocks.ACACIA_LOG);
        h.setBlock(9, 2, 2, Blocks.ACACIA_LOG);
        BlockPos protectedAbs = h.absolutePos(new BlockPos(5, 2, 2));
        companion.hands().overrideProtection(protectedAbs::equals);
        h.assertTrue(GameTestSupport.observeVisible(h, companion, protectedAbs), "the protected log is visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, companion, h.absolutePos(new BlockPos(9, 2, 2))),
                "the accessible log is visible");
        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 200, () -> false);
        runner.setEventSink(result);
        runner.start(
                new ExploreTask(BlockMatcher.parse("#minecraft:logs").orElseThrow(), false, 0, 16, 128, 600),
                "explore");
        runner.tick();
        h.assertTrue(
                result.status == TaskStatus.SUCCESS,
                "the accessible log is found: " + result.status + " " + result.summary);
        BlockPos accessibleAbs = h.absolutePos(new BlockPos(9, 2, 2));
        h.assertTrue(
                result.summary.contains(accessibleAbs.getX() + " " + accessibleAbs.getY() + " " + accessibleAbs.getZ()),
                "the accessible log is named: " + result.summary);
        h.succeed();
    }

    /** An area whose only matching blocks are refused reports the typed reason instead of a generic miss. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 160)
    public void anAllRefusedExploreReportsTheTypedRefusal(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        h.setBlock(5, 2, 2, Blocks.ACACIA_LOG);
        BlockPos protectedAbs = h.absolutePos(new BlockPos(5, 2, 2));
        companion.hands().overrideProtection(protectedAbs::equals);
        h.assertTrue(GameTestSupport.observeVisible(h, companion, protectedAbs), "the protected log is visible");
        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 200, () -> false);
        runner.setEventSink(result);
        runner.start(
                new ExploreTask(BlockMatcher.parse("#minecraft:logs").orElseThrow(), false, 0, 16, 128, 20), "explore");
        for (int i = 0; i < 60 && result.status == null; i++) runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "the search fails honestly: " + result.status);
        h.assertTrue(
                result.summary.contains("unusable-source") && result.summary.contains("server protection"),
                "the typed refusal and candidate evidence are reported: " + result.summary);
        h.succeed();
    }

    private static final class Result implements TaskEventSink {
        TaskStatus status;
        String summary;
        String debug;
        final List<TaskLogEvent> diagnostics = new ArrayList<>();

        @Override
        public void onDiagnostic(TaskLogEvent event) {
            diagnostics.add(event);
        }

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {
            this.status = status;
            this.summary = summary;
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {}

        @Override
        public void onDebug(String text) {
            debug = text;
        }
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void autonomousUndergroundExploreInsideAProtectedPlaceFailsOnceWithoutWalkRetries(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var owner = GameTestSupport.mockPlayerAt(h, 12, 2, 12);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        companion.inventory().addItem(new ItemStack(Items.IRON_PICKAXE));
        dev.friendai.entity.CompanionManager.get(h.getLevel().getServer()).register(companion);
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        BlockPos anchor = h.absolutePos(new BlockPos(2, 2, 2));
        runtime.placeService()
                .book(companion)
                .remember(
                        new PlaceValues(
                                "base",
                                PlaceKind.HOUSE,
                                "",
                                h.getLevel().dimension().identifier().toString(),
                                new Pos(anchor.getX(), anchor.getY(), anchor.getZ()),
                                8,
                                Set.of(),
                                PlaceSource.MANUAL,
                                owner.getUUID(),
                                ""),
                        h.getLevel().getGameTime());
        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 600, () -> false);
        runner.setEventSink(result);
        QueuedStep step = new QueuedStep(
                "explore_test",
                new com.google.gson.JsonObject(),
                null,
                List.of(),
                GuardAction.WAIT,
                FailurePolicy.STOP_PLAN,
                1,
                List.of());
        long planId = runner.enqueuePlan(
                "protected explore",
                List.of(step),
                List.of(ctx ->
                        new ExploreTask(BlockMatcher.parse("minecraft:stone").orElseThrow(), true, -20, 4, 64, 200)),
                new PlanOptions(-10, FailurePolicy.STOP_PLAN, 0));
        runner.markAutonomousPlan(planId);
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == null || result.status == TaskStatus.RUNNING) return;
            h.assertTrue(
                    result.status == TaskStatus.FAILED,
                    "protected explore must fail: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary != null && result.summary.contains("place_protected"),
                    "summary names place protection: " + result.summary);
            long refusals = result.diagnostics.stream()
                    .filter(event -> event.event().equals(LogEvents.RESOURCE_DECISION)
                            && "diagnostic".equals(event.facts().get("reason"))
                            && "refused-place_protected".equals(event.facts().get("diagnostic")))
                    .count();
            h.assertValueEqual(refusals, 1L, "one place-protection diagnostic");
            long walks = result.diagnostics.stream()
                    .filter(event -> "diagnostic".equals(event.facts().get("reason"))
                            && "walk-failed".equals(event.facts().get("diagnostic")))
                    .count();
            h.assertValueEqual(walks, 0L, "no walk-failed retries");
            BlockPos floor = h.absolutePos(new BlockPos(2, 1, 2));
            h.assertTrue(h.getLevel().getBlockState(floor).is(Blocks.STONE), "protected floor stays intact");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 80)
    public void failedUndergroundExploreLogsMiningFailureDetails(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 200, () -> false);
        runner.setEventSink(result);
        runner.start(
                new ExploreTask(BlockMatcher.parse("minecraft:diamond_ore").orElseThrow(), true, -20, 8, 64, 60),
                "explore");
        for (int i = 0; i < 80 && result.status == null; i++) {
            runner.tick();
        }
        h.assertTrue(result.status == TaskStatus.FAILED, "underground search should fail: " + result.summary);
        h.assertTrue(result.debug != null && result.debug.contains("why="), "missing mining reason: " + result.debug);
        h.assertTrue(
                result.debug.contains("state=") && result.debug.contains("phase="),
                "missing mining state/phase: " + result.debug);
        h.assertTrue(result.debug.contains("broken=0"), "missing broken block count: " + result.debug);
        h.succeed();
    }

    /**
     * The bug behind a companion that walked about instead of digging: a downward explore must actually open the
     * ground once the body has landed, and the stone hidden under the dirt must be found from the companion's own
     * dig rather than from an earlier sighting.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void undergroundExploreDigsDownWhenTheCompanionSettles(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 2; x <= 8; x++) {
            for (int z = 2; z <= 8; z++) {
                h.setBlock(x, 1, z, Blocks.STONE);
                h.setBlock(x, 2, z, Blocks.DIRT);
                h.setBlock(x, 3, z, Blocks.DIRT);
            }
        }
        var owner = GameTestSupport.mockPlayerAt(h, 12, 2, 12);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 5, 4, 5);
        companion.setOwner(owner.getUUID());
        companion.inventory().addItem(new ItemStack(Items.IRON_PICKAXE));
        companion.inventory().addItem(new ItemStack(Items.IRON_SHOVEL));
        double startY = companion.getY();
        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 2000, () -> false);
        runner.setEventSink(result);
        runner.start(
                new ExploreTask(BlockMatcher.parse("minecraft:stone").orElseThrow(), true, 1, 8, 64, 900), "explore");
        TaskTrace.of(h, runner, companion).succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status != null && result.status != TaskStatus.RUNNING, "explore is still running");
            h.assertTrue(
                    result.status == TaskStatus.SUCCESS, "the stone under the dirt was not found: " + result.summary);
            h.assertTrue(
                    companion.getY() < startY - 0.5,
                    "the search never descended: y=" + companion.getY() + " from " + startY);
        });
    }

    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 80,
            environment = "friendai-gametest:explore_observation_radius")
    public void surfaceExploreRecordsARememberedLogAsARecentSighting(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        var level = h.getLevel();
        h.setBlock(10, 2, 2, Blocks.ACACIA_LOG);
        BlockPos log = h.absolutePos(new BlockPos(10, 2, 2));
        var state = GameTestSupport.runtime(level.getServer());
        var config = state.config();
        config.tasks.resources.observationRadius = 1;
        state.applyConfig(config);
        state.observations().unregister(companion);
        // Remembered but outside the recent window: only ExploreTask can turn this into a recent sighting.
        state.resourceCandidates()
                .observe(
                        companion,
                        new ResourceObservation(
                                "minecraft:acacia_log",
                                new ResourceObservation.Location(
                                        level.dimension().identifier().toString(),
                                        new Pos(log.getX(), log.getY(), log.getZ())),
                                new Pos(2, 2, 2),
                                level.getServer().overworld().getGameTime() - 300));
        h.assertTrue(
                state.resourceCandidates().confirmedRecent(companion, 16).isEmpty(),
                "the fixture must be remembered, not recent");

        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 200, () -> false);
        runner.setEventSink(result);
        runner.start(
                new ExploreTask(BlockMatcher.parse("#minecraft:logs").orElseThrow(), false, 0, 16, 128, 600),
                "explore");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + " " + result.summary);
        WorldFacts world = WorldScan.scan(level, companion, 16, false, false);
        h.assertValueEqual(
                world.blocksNearby().getOrDefault("minecraft:acacia_log", 0),
                1,
                "the explored log should be recorded as a recent sighting");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void exploreLootsAChestBesideTheRouteAndCanDisableIt(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var owner = GameTestSupport.mockPlayerAt(h, 12, 2, 12);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        h.setBlock(4, 2, 2, Blocks.CHEST);
        var chest = (net.minecraft.world.Container) h.getLevel().getBlockEntity(h.absolutePos(new BlockPos(4, 2, 2)));
        chest.setItem(0, new ItemStack(Items.DIAMOND, 2));
        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 200, () -> false);
        runner.setEventSink(result);
        ExploreTask task = new ExploreTask(
                        BlockMatcher.parse("minecraft:diamond_ore").orElseThrow(), false, 0, 16, 128, 600)
                .withContainerLoot(true);
        runner.start(task, "explore");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertValueEqual(chest.countItem(Items.DIAMOND), 0, "the chest beside the route is looted");
            h.assertValueEqual(companion.inventory().countItem(Items.DIAMOND), 2, "the diamond is in the bag");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 120)
    public void exploreCanDisableIncidentalContainerLooting(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var owner = GameTestSupport.mockPlayerAt(h, 12, 2, 12);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        h.setBlock(4, 2, 2, Blocks.CHEST);
        var chest = (net.minecraft.world.Container) h.getLevel().getBlockEntity(h.absolutePos(new BlockPos(4, 2, 2)));
        chest.setItem(0, new ItemStack(Items.DIAMOND, 2));
        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 200, () -> false);
        runner.setEventSink(result);
        ExploreTask task = new ExploreTask(
                        BlockMatcher.parse("minecraft:diamond_ore").orElseThrow(), false, 0, 16, 128, 80)
                .withContainerLoot(false);
        runner.start(task, "explore");
        h.startSequence()
                .thenExecute(() -> {
                    for (int i = 0; i < 60; i++) runner.tick();
                })
                .thenExecute(() -> {
                    h.assertValueEqual(chest.countItem(Items.DIAMOND), 2, "disabled looting leaves the chest alone");
                    h.assertValueEqual(companion.inventory().countItem(Items.DIAMOND), 0, "no diamond was taken");
                })
                .thenSucceed();
    }
}
