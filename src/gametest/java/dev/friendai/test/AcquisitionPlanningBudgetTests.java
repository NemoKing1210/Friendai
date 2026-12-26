package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.acquisition.minecraft.task.BatchObtainTask;
import dev.friendai.features.crafting.CraftPlanner;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.server.execution.tools.MinecraftObtainSubtaskFactory;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/**
 * The material-reserve refresh asks the same questions the planning pass just asked. These pin that a batch answers
 * them from the one scan and one set of plans it already has, so a tick costs one planning allowance instead of one
 * per question.
 */
public class AcquisitionPlanningBudgetTests {

    /** What the runner reported, so a phase can check the order actually finished. */
    private static final class Result implements TaskEventSink {
        TaskStatus status;
        String summary;

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {
            this.status = status;
            this.summary = summary;
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {}
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aReserveRefreshAnswersFromTheBatchesOwnPlan(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos table = new BlockPos(4, 2, 2);
        h.setBlock(table, Blocks.CRAFTING_TABLE);
        BlockPos chestPos = new BlockPos(5, 2, 3);
        h.setBlock(chestPos, Blocks.CHEST);
        var chest = (net.minecraft.world.Container) h.getLevel().getBlockEntity(h.absolutePos(chestPos));
        h.assertTrue(chest != null, "the chest has no block entity");
        chest.setItem(0, new ItemStack(Items.COBBLESTONE, 9));
        chest.setChanged();
        // A stone floor gives the reserve a nearby source to rank once the carried count runs short.
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                if ((x + z) % 5 == 0) h.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
            }
        }

        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(java.util.UUID.randomUUID());
        companion.inventory().setItem(0, new ItemStack(Items.WOODEN_PICKAXE));
        companion.inventory().setItem(1, new ItemStack(Items.STICK, 16));
        companion.inventory().setItem(2, new ItemStack(Items.COBBLESTONE, 3));
        h.assertTrue(GameTestSupport.observeVisible(h, companion, h.absolutePos(table)), "the table should be visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, companion, h.absolutePos(chestPos)), "the chest should be visible");

        // Iron needs cobblestone, a furnace and fuel the arena does not have, so the order keeps a live raw need.
        BatchObtainTask batch = new BatchObtainTask(
                List.of(new CraftPlanner.Target("minecraft:iron_pickaxe", 8)),
                true,
                false,
                new MinecraftObtainSubtaskFactory());
        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 9600, () -> false);
        runner.setEventSink(result);
        runner.start(batch, "obtain_items");
        TaskContext context = new TaskContext(companion, h.getLevel());
        // The planning pass plans inside the tick; a reserve refresh straight afterwards reads the same evidence.
        Map<String, Integer>[] seen = new Map[2];
        h.succeedWhen(() -> {
            if (result.status == null) {
                runner.tick();
            }
            seen[0] = batch.materialNeeds(context);
            int scans = scans(batch.debugStatus());
            h.assertTrue(scans > 0, "the order took one scan for its plans: " + batch.debugStatus());
            seen[1] = batch.materialNeeds(context);
            h.assertValueEqual(
                    scans(batch.debugStatus()), scans, "a reserve refresh over unchanged evidence rescanned the world");
            h.assertValueEqual(seen[1], seen[0], "the same evidence answers the same reserved material");
        });
    }

    /**
     * The shared view is only reused while the evidence behind it holds: once the world changes, the reserve refresh
     * has to rebuild it. Otherwise an order would reserve material against a station, drop or bag that is gone.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aReserveRefreshRebuildsItsViewWhenTheWorldChanges(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos table = new BlockPos(4, 2, 2);
        h.setBlock(table, Blocks.CRAFTING_TABLE);
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                if ((x + z) % 5 == 0) h.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
            }
        }
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(java.util.UUID.randomUUID());
        companion.inventory().setItem(0, new ItemStack(Items.WOODEN_PICKAXE));
        companion.inventory().setItem(1, new ItemStack(Items.STICK, 16));
        companion.inventory().setItem(2, new ItemStack(Items.COBBLESTONE, 3));
        h.assertTrue(GameTestSupport.observeVisible(h, companion, h.absolutePos(table)), "the table should be visible");
        BatchObtainTask batch = new BatchObtainTask(
                List.of(new CraftPlanner.Target("minecraft:iron_pickaxe", 8)),
                true,
                false,
                new MinecraftObtainSubtaskFactory());
        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 9600, () -> false);
        runner.setEventSink(result);
        runner.start(batch, "obtain_items");
        TaskContext context = new TaskContext(companion, h.getLevel());
        int[] before = new int[2];
        h.succeedWhen(() -> {
            if (result.status == null) {
                runner.tick();
            }
            batch.materialNeeds(context);
            before[0] = scans(batch.debugStatus());
            h.assertTrue(before[0] > 0, "the order took a scan for its plans: " + batch.debugStatus());
            before[1] = before[0];
            h.setBlock(table, Blocks.AIR);
            batch.materialNeeds(context);
            h.assertTrue(
                    scans(batch.debugStatus()) > before[1],
                    "a reserve refresh after the station was taken answered from the stale view: "
                            + batch.debugStatus());
        });
    }

    @GameTest(maxTicks = 200)
    public void aColdDropIndexIsBuiltInBoundedSlices(GameTestHelper h) {
        var index = dev.friendai.features.acquisition.minecraft.search.DropIndex.of(h.getLevel());
        h.assertTrue(index.sourcesOf("minecraft:cobblestone").size() > 0, "warm index knows cobblestone");
        dev.friendai.features.acquisition.minecraft.search.DropIndex.invalidateForTest(h.getLevel());
        h.assertFalse(
                dev.friendai.features.acquisition.minecraft.search.DropIndex.isReady(h.getLevel()),
                "fixture starts from an empty cache");
        h.assertFalse(
                dev.friendai.features.acquisition.minecraft.search.DropIndex.prime(h.getLevel(), 50_000L),
                "a tiny slice must not finish the whole monolithic build");
        h.assertTrue(
                dev.friendai.features.acquisition.minecraft.search.DropIndex.pendingProbes(h.getLevel()) > 0,
                "the unfinished build remains resumable");
        int[] slices = {1};
        h.succeedWhen(() -> {
            // One bounded slice per server tick, the way the pipeline primes the index; the loop must span ticks.
            if (!dev.friendai.features.acquisition.minecraft.search.DropIndex.prime(h.getLevel(), 2_000_000L)) {
                slices[0]++;
                h.assertTrue(slices[0] < 4000, "the index never finished in bounded slices");
                return;
            }
            h.assertTrue(
                    dev.friendai.features.acquisition.minecraft.search.DropIndex.isReady(h.getLevel()),
                    "repeated bounded slices finish the index");
            h.assertTrue(slices[0] > 1, "the cold build was spread across multiple server ticks, slices=" + slices[0]);
            var ready = dev.friendai.features.acquisition.minecraft.search.DropIndex.of(h.getLevel());
            h.assertTrue(ready.sourcesOf("minecraft:cobblestone").size() > 0, "the finished index covers cobblestone");
            h.assertTrue(
                    dev.friendai.features.acquisition.minecraft.search.DropIndex.prime(h.getLevel(), 50_000L),
                    "an already built index is a no-op");
        });
    }

    /** The world scans taken after {@code scanned=}; -1 when the status does not name it. */

    /** A reserve question cut by a spent tick allowance must not cache a cut station plan for the active pass. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aLimitedReserveSearchDoesNotPoisonTheActivePlanningPass(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos table = new BlockPos(4, 2, 2);
        h.setBlock(table, Blocks.CRAFTING_TABLE);
        BlockPos chestPos = new BlockPos(5, 2, 3);
        h.setBlock(chestPos, Blocks.CHEST);
        var chest = (net.minecraft.world.Container) h.getLevel().getBlockEntity(h.absolutePos(chestPos));
        chest.setItem(0, new ItemStack(Items.COBBLESTONE, 9));
        chest.setChanged();
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                if ((x + z) % 5 == 0) h.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
            }
        }
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(java.util.UUID.randomUUID());
        companion.inventory().setItem(0, new ItemStack(Items.WOODEN_PICKAXE));
        companion.inventory().setItem(1, new ItemStack(Items.STICK, 16));
        companion.inventory().setItem(2, new ItemStack(Items.COBBLESTONE, 3));
        BatchObtainTask batch = new BatchObtainTask(
                List.of(new CraftPlanner.Target("minecraft:iron_pickaxe", 8)),
                true,
                false,
                new MinecraftObtainSubtaskFactory());
        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 9600, () -> false);
        runner.setEventSink(result);
        runner.start(batch, "obtain_items");
        TaskContext context = new TaskContext(companion, h.getLevel());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        state.planningBudget().spent(1_000_000);
        batch.materialNeeds(context);
        state.planningBudget().reset();
        h.succeedWhen(() -> {
            if (result.status == null) {
                runner.tick();
            }
            if (result.status == null) return;
            h.assertFalse(
                    result.status == TaskStatus.FAILED
                            && result.summary != null
                            && result.summary.contains("is required and cannot be made here"),
                    "a cut reserve query must not make a feasible station look unavailable: " + result.summary);
            runner.stop("test cleanup");
        });
    }

    /** Concurrent active acquisitions share the tick target and defer instead of failing when it is spent. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 500)
    public void concurrentAcquisitionsShareTheTickTargetAndDeferWithoutFailing(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                if ((x + z) % 3 == 0) h.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
            }
        }
        CompanionEntity first = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        CompanionEntity second = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        first.setOwner(java.util.UUID.randomUUID());
        second.setOwner(java.util.UUID.randomUUID());
        first.inventory().setItem(0, new ItemStack(Items.WOODEN_PICKAXE));
        second.inventory().setItem(0, new ItemStack(Items.WOODEN_PICKAXE));
        BlockPos firstStone = new BlockPos(3, 2, 2);
        BlockPos secondStone = new BlockPos(5, 2, 4);
        h.setBlock(firstStone, Blocks.STONE);
        h.setBlock(secondStone, Blocks.STONE);
        h.assertTrue(GameTestSupport.observeVisible(h, first, h.absolutePos(firstStone)), "first companion sees stone");
        h.assertTrue(
                GameTestSupport.observeVisible(h, second, h.absolutePos(secondStone)), "second companion sees stone");
        Result firstResult = new Result();
        Result secondResult = new Result();
        ExecutionCoordinator firstRunner = new ExecutionCoordinator(first, () -> 1200, () -> false);
        ExecutionCoordinator secondRunner = new ExecutionCoordinator(second, () -> 1200, () -> false);
        firstRunner.setEventSink(firstResult);
        secondRunner.setEventSink(secondResult);
        firstRunner.start(
                new dev.friendai.features.acquisition.minecraft.task.ObtainTask(
                        "minecraft:cobblestone", 1, false, false, new MinecraftObtainSubtaskFactory()),
                "obtain_item");
        secondRunner.start(
                new dev.friendai.features.acquisition.minecraft.task.ObtainTask(
                        "minecraft:cobblestone", 1, false, false, new MinecraftObtainSubtaskFactory()),
                "obtain_item");
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        long tick = h.getLevel().getGameTime();
        state.planningBudget().open(tick, dev.friendai.foundation.spatial.TickWorkBudget.DEFAULT_UNITS, "test");
        state.planningBudget().spent(1_000_000);
        firstRunner.tick();
        secondRunner.tick();
        h.assertTrue(
                firstResult.status == null && secondResult.status == null,
                "a spent tick target defers, not fails: first=" + firstResult.status + " " + firstResult.summary
                        + ", second=" + secondResult.status + " " + secondResult.summary);
        h.assertTrue(firstRunner.current().isPresent(), "the deferred acquisition stays runnable");
        state.planningBudget().reset();
        h.succeedWhen(() -> {
            if (firstResult.status == null) firstRunner.tick();
            if (secondResult.status == null) secondRunner.tick();
            if (firstResult.status == null || secondResult.status == null) return;
            h.assertTrue(firstResult.status == TaskStatus.SUCCESS, "first worker finished: " + firstResult.summary);
            h.assertTrue(secondResult.status == TaskStatus.SUCCESS, "second worker finished: " + secondResult.summary);
            h.assertTrue(first.inventory().countItem(Items.COBBLESTONE) >= 1, "first worker got real cobblestone");
            h.assertTrue(second.inventory().countItem(Items.COBBLESTONE) >= 1, "second worker got real cobblestone");
            var snapshot = state.planningBudget().snapshot();
            h.assertTrue(snapshot.spentUnits() > 0, "the shared planning ledger recorded the work: " + snapshot);
            firstRunner.stop("test cleanup");
            secondRunner.stop("test cleanup");
        });
    }

    /**
     * A batch pass that hits the planner's own work cap is a terminal limited failure, not a reason to retry the
     * expensive solve every tick until the batch times out.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aDefaultCappedBatchReportsItsLimitedFailureWithoutLooping(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos stone = new BlockPos(3, 2, 2);
        h.setBlock(stone, Blocks.STONE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(java.util.UUID.randomUUID());
        companion.inventory().setItem(0, new ItemStack(Items.WOODEN_PICKAXE));
        h.assertTrue(
                GameTestSupport.observeVisible(h, companion, h.absolutePos(stone)),
                "the stone should be visible for the batch plan");
        BatchObtainTask batch = new BatchObtainTask(
                List.of(new CraftPlanner.Target("minecraft:cobblestone", 1)),
                true,
                false,
                new MinecraftObtainSubtaskFactory());
        batch.planningResultForTest(real -> new dev.friendai.features.acquisition.ObtainPlan(
                List.of(),
                Map.of("minecraft:cobblestone", 1),
                0,
                false,
                new dev.friendai.features.acquisition.ObtainPlan.Work(
                        dev.friendai.features.acquisition.ObtainPlanner.MAX_PROVIDER_EVALUATIONS,
                        dev.friendai.features.acquisition.ObtainPlanner.MAX_SIMULATION_COPIES,
                        50),
                true,
                0));
        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 1200, () -> false);
        runner.setEventSink(result);
        runner.start(batch, "obtain_items");
        int[] ticks = {0};
        h.succeedWhen(() -> {
            if (result.status == null) {
                runner.tick();
                ticks[0]++;
                h.assertTrue(
                        ticks[0] <= 5,
                        "the default-capped batch kept looping instead of failing: " + batch.debugStatus());
                return;
            }
            h.assertTrue(
                    result.status == dev.friendai.task.TaskStatus.FAILED,
                    "a default-capped plan is a terminal failure: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary != null && result.summary.contains("work limit"),
                    "the failure names the planning work limit: " + result.summary);
        });
    }

    /**
     * A pass cut by the shared allowance's floor defers to the next tick and then finishes the same order with a
     * verified pickup instead of failing on the truncated search.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aFloorCutBatchDefersAndResumesToTheVerifiedResult(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos stone = new BlockPos(3, 2, 2);
        h.setBlock(stone, Blocks.STONE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(java.util.UUID.randomUUID());
        companion.inventory().setItem(0, new ItemStack(Items.WOODEN_PICKAXE));
        h.assertTrue(
                GameTestSupport.observeVisible(h, companion, h.absolutePos(stone)),
                "the stone should be visible for the batch plan");
        BatchObtainTask batch = new BatchObtainTask(
                List.of(new CraftPlanner.Target("minecraft:cobblestone", 1)),
                true,
                false,
                new MinecraftObtainSubtaskFactory());
        java.util.concurrent.atomic.AtomicBoolean first = new java.util.concurrent.atomic.AtomicBoolean(true);
        batch.planningResultForTest(real -> first.getAndSet(false)
                ? new dev.friendai.features.acquisition.ObtainPlan(
                        List.of(),
                        Map.of("minecraft:cobblestone", 1),
                        0,
                        false,
                        new dev.friendai.features.acquisition.ObtainPlan.Work(
                                dev.friendai.features.acquisition.WorkAllowance.MINIMUM_EVALUATIONS,
                                dev.friendai.features.acquisition.WorkAllowance.MINIMUM_EVALUATIONS * 2,
                                5),
                        true,
                        0)
                : real);
        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 1200, () -> false);
        runner.setEventSink(result);
        runner.start(batch, "obtain_items");
        int[] phase = {0};
        h.succeedWhen(() -> {
            if (phase[0] == 0) {
                runner.tick();
                h.assertTrue(result.status == null, "a floor-cut pass defers instead of failing: " + result.summary);
                h.assertTrue(runner.current().isPresent(), "the deferred batch stays runnable");
                phase[0] = 1;
                return;
            }
            if (result.status == null) {
                runner.tick();
                return;
            }
            h.assertTrue(
                    result.status == dev.friendai.task.TaskStatus.SUCCESS,
                    "the resumed batch finishes: " + result.status + " " + result.summary);
            h.assertTrue(
                    companion.inventory().countItem(Items.COBBLESTONE) >= 1,
                    "the resumed batch delivered the verified pickup");
        });
    }

    private static int scans(String status) {
        int at = status.indexOf("scanned=");
        if (at < 0) return -1;
        int start = at + "scanned=".length();
        int end = start;
        while (end < status.length() && Character.isDigit(status.charAt(end))) end++;
        if (end == start) return -1;
        return Integer.parseInt(status.substring(start, end));
    }
}
