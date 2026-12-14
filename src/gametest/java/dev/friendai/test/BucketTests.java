package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.interaction.minecraft.task.BucketTask;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.TaskStatus;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

/** Bucket work: a source into an empty bucket, water into a prepared field cell, and the bounded refusals. */
public class BucketTests {
    private static final class Result implements TaskEventSink {
        TaskStatus status;
        String summary;
        boolean cancelled;

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {
            this.status = status;
            this.summary = summary;
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {
            cancelled = true;
        }
    }

    private static ExecutionCoordinator runner(CompanionEntity c, Result result) {
        ExecutionCoordinator r = new ExecutionCoordinator(c, () -> 300, () -> false);
        r.setEventSink(result);
        return r;
    }

    private static String coords(BlockPos p) {
        return p.getX() + " " + p.getY() + " " + p.getZ();
    }

    private static boolean waterSource(GameTestHelper h, BlockPos relative) {
        FluidState fluid = h.getLevel().getFluidState(h.absolutePos(relative));
        return fluid.getType().isSame(Fluids.WATER) && fluid.isSource();
    }

    private static void farmlandRing(GameTestHelper h, BlockPos cell) {
        for (Direction side : new Direction[] {Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST}) {
            h.setBlock(cell.relative(side), Blocks.FARMLAND);
        }
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void fillsAnEmptyBucketFromASource(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos source = new BlockPos(8, 2, 3);
        h.setBlock(source, Blocks.WATER);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 6, 2, 3);
        c.inventory().addItem(new ItemStack(Items.BUCKET));
        BlockPos target = h.absolutePos(source);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new BucketTask(target, BucketTask.Action.FILL), "use_bucket");
        TaskTrace.of(h, runner, c).succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals("filled 1 minecraft:water_bucket from the source at " + coords(target)),
                    "summary was " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.WATER_BUCKET), 1, "one filled bucket");
            h.assertValueEqual(c.inventory().countItem(Items.BUCKET), 0, "no empty bucket stays");
            h.assertFalse(waterSource(h, source), "the collected source must be gone");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void poursIntoAPreparedFieldCellAndRerunsIdempotently(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos cell = new BlockPos(8, 2, 3);
        farmlandRing(h, cell);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 3, 3);
        c.inventory().addItem(new ItemStack(Items.WATER_BUCKET));
        BlockPos target = h.absolutePos(cell);
        Result result = new Result();
        Result again = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new BucketTask(target, BucketTask.Action.EMPTY), "use_bucket");
        h.startSequence()
                .thenWaitUntil(() -> {
                    runner.tick();
                    h.assertTrue(
                            result.status == TaskStatus.SUCCESS,
                            "not finished: " + result.status + " " + result.summary);
                })
                .thenExecute(() -> {
                    h.assertTrue(
                            result.summary.equals("poured 1 minecraft:water_bucket into " + coords(target)),
                            "summary was " + result.summary);
                    h.assertTrue(waterSource(h, cell), "the field cell must hold a source");
                    h.assertValueEqual(c.inventory().countItem(Items.WATER_BUCKET), 0, "the bucket was spent");
                    h.assertValueEqual(c.inventory().countItem(Items.BUCKET), 1, "the empty bucket came back");
                    h.assertTrue(
                            h.getBlockState(cell.relative(Direction.WEST)).is(Blocks.FARMLAND),
                            "the field stays farmland");
                    runner.setEventSink(again);
                    runner.start(new BucketTask(target, BucketTask.Action.EMPTY), "use_bucket");
                })
                .thenWaitUntil(() -> {
                    runner.tick();
                    h.assertTrue(again.status == TaskStatus.SUCCESS, "the rerun must succeed: " + again.summary);
                })
                .thenExecute(() -> {
                    h.assertTrue(again.summary.endsWith("already holds water"), "summary was " + again.summary);
                    h.assertValueEqual(c.inventory().countItem(Items.BUCKET), 1, "the rerun spends no bucket");
                })
                .thenSucceed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void refusesProtectedGoneAndWrongSources(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos source = new BlockPos(8, 2, 3);
        h.setBlock(source, Blocks.WATER);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 6, 2, 3);
        c.inventory().addItem(new ItemStack(Items.BUCKET));
        BlockPos target = h.absolutePos(source);
        Result protectedResult = new Result();
        ExecutionCoordinator runner = runner(c, protectedResult);
        c.hands().overrideProtection(pos -> pos.equals(target));
        runner.start(new BucketTask(target, BucketTask.Action.FILL), "use_bucket");
        runner.tick();
        h.assertTrue(
                protectedResult.status == TaskStatus.FAILED && protectedResult.summary.contains("protected"),
                "a protected source must fail: " + protectedResult.summary);
        h.assertTrue(waterSource(h, source), "the protected source stays");
        h.assertValueEqual(c.inventory().countItem(Items.BUCKET), 1, "a protected fill spends nothing");

        c.hands().overrideProtection(null);
        BlockPos gone = new BlockPos(10, 2, 3);
        Result goneResult = new Result();
        runner.setEventSink(goneResult);
        runner.start(new BucketTask(h.absolutePos(gone), BucketTask.Action.FILL), "use_bucket");
        runner.tick();
        h.assertTrue(
                goneResult.status == TaskStatus.FAILED && goneResult.summary.contains("no water source"),
                "a vanished source must fail: " + goneResult.summary);
        h.assertValueEqual(c.inventory().countItem(Items.BUCKET), 1, "a vanished source spends nothing");

        BlockPos lava = new BlockPos(10, 2, 6);
        h.setBlock(lava, Blocks.LAVA);
        Result lavaResult = new Result();
        runner.setEventSink(lavaResult);
        runner.start(new BucketTask(h.absolutePos(lava), BucketTask.Action.FILL), "use_bucket");
        runner.tick();
        h.assertTrue(
                lavaResult.status == TaskStatus.FAILED && lavaResult.summary.contains("no water source"),
                "lava is not a water source: " + lavaResult.summary);
        h.assertValueEqual(c.inventory().countItem(Items.BUCKET), 1, "a wrong fluid spends nothing");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void refusesUnsafeIrrigationAndMissingBuckets(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos cell = new BlockPos(8, 2, 3);
        farmlandRing(h, cell);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 3, 3);
        BlockPos target = h.absolutePos(cell);
        Result noWater = new Result();
        ExecutionCoordinator runner = runner(c, noWater);
        runner.start(new BucketTask(target, BucketTask.Action.EMPTY), "use_bucket");
        runner.tick();
        h.assertTrue(
                noWater.status == TaskStatus.FAILED && noWater.summary.contains("don't have a water bucket"),
                "a missing bucket must fail: " + noWater.summary);

        BlockPos open = new BlockPos(11, 2, 8);
        c.inventory().addItem(new ItemStack(Items.WATER_BUCKET));
        Result flood = new Result();
        runner.setEventSink(flood);
        runner.start(new BucketTask(h.absolutePos(open), BucketTask.Action.EMPTY), "use_bucket");
        runner.tick();
        h.assertTrue(
                flood.status == TaskStatus.FAILED && flood.summary.contains("would flow"),
                "an open cell must refuse to flood: " + flood.summary);
        h.assertValueEqual(c.inventory().countItem(Items.WATER_BUCKET), 1, "a refused pour spends nothing");
        h.assertTrue(h.getLevel().getFluidState(h.absolutePos(open)).isEmpty(), "no water was placed");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void refusesAnUnreachableSource(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos high = new BlockPos(12, 8, 10);
        for (Direction side : Direction.values()) {
            h.setBlock(high.relative(side), Blocks.BEDROCK);
        }
        h.setBlock(high, Blocks.WATER);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 6, 2, 3);
        c.inventory().addItem(new ItemStack(Items.BUCKET));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new BucketTask(h.absolutePos(high), BucketTask.Action.FILL), "use_bucket");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(
                    result.status == TaskStatus.FAILED,
                    "an unreachable source must fail: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.contains("can't reach"), "summary was " + result.summary);
            h.assertTrue(waterSource(h, high), "the unreachable source stays");
            h.assertValueEqual(c.inventory().countItem(Items.BUCKET), 1, "an unreachable fill spends nothing");
        });
    }
}
