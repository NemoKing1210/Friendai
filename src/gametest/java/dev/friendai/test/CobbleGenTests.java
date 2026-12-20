package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.construction.CobbleGenPlan;
import dev.friendai.features.construction.minecraft.task.CobbleGenCheckpoints;
import dev.friendai.features.construction.minecraft.task.CobbleGenTask;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskState;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluids;

/** Cobblestone generator order: plans, digs, walls, water/lava, real cobble collection, resume and refusals. */
public class CobbleGenTests {
    private static final ItemMatcher LAVA_BUCKET =
            ItemMatcher.parse("minecraft:lava_bucket").orElseThrow();
    private static final ItemMatcher WATER_BUCKET =
            ItemMatcher.parse("minecraft:water_bucket").orElseThrow();
    private static final ItemMatcher EMPTY_BUCKET =
            ItemMatcher.parse("minecraft:bucket").orElseThrow();
    private static final ItemMatcher COBBLESTONE =
            ItemMatcher.parse("minecraft:cobblestone").orElseThrow();
    private static final ItemMatcher ICE = ItemMatcher.parse("minecraft:ice").orElseThrow();

    private static final class Outcome implements dev.friendai.server.execution.TaskEventSink {
        TaskStatus status;
        String summary;

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {
            this.status = status;
            this.summary = summary;
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {
            status = TaskStatus.FAILED;
            summary = reason;
        }

        @Override
        public void onJobFinished(long jobId, long planId, String toolName, TaskStatus status, String summary) {
            this.status = status;
            this.summary = summary;
        }
    }

    private static void naturalGround(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                h.setBlock(x, 2, z, Blocks.DIRT);
                h.setBlock(x, 3, z, Blocks.GRASS_BLOCK);
            }
        }
    }

    private static CompanionEntity builder(GameTestHelper h, int x, int z) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, x, 4, z);
        c.inventory().addItem(new ItemStack(Items.LAVA_BUCKET));
        c.inventory().addItem(new ItemStack(Items.WATER_BUCKET));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 4));
        c.inventory().addItem(new ItemStack(Items.WOODEN_PICKAXE));
        return c;
    }

    private static BlockPos site(GameTestHelper h) {
        return h.absolutePos(new BlockPos(3, 3, 4));
    }

    private static BlockPos cell(BlockPos site, int x, int y, int z) {
        BlockPos anchor = site.above();
        return anchor.offset(x, y, z);
    }

    private static boolean wallAt(GameTestHelper h, BlockPos site) {
        BlockPos anchor = site.above();
        for (CobbleGenPlan.Cell cell : CobbleGenPlan.layout().cells()) {
            if (cell.role() != CobbleGenPlan.Role.WALL) continue;
            BlockPos at = anchor.offset(cell.x(), cell.y(), cell.z());
            if (h.getLevel().getBlockState(at).isAir()) return false;
        }
        return true;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void buildsGeneratorCollectsRealCobbleAndReturnsBothBuckets(GameTestHelper h) {
        naturalGround(h);
        CompanionEntity c = builder(h, 3, 5);
        BlockPos site = site(h);
        TaskContext context = new TaskContext(c, h.getLevel());
        CobbleGenTask task = new CobbleGenTask(site);
        task.start(context);
        Outcome out = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 180, () -> false);
        runner.setEventSink(out);
        runner.start(task, CobbleGenTask.TYPE);
        TaskTrace.of(h, runner, c).succeedWhen(() -> {
            runner.tick();
            h.assertTrue(
                    out.status != null, "still building: " + task.debugStatus() + " summary=" + task.resultSummary());
            if (out.status != TaskStatus.SUCCESS) {
                StringBuilder sb = new StringBuilder("generator failed: " + out.summary);
                for (int rx = 3; rx <= 6; rx++) {
                    for (int ry = 2; ry <= 4; ry++) {
                        BlockPos at = h.absolutePos(new BlockPos(rx, ry, 4));
                        var st = h.getLevel().getBlockState(at);
                        var fl = h.getLevel().getFluidState(at);
                        sb.append(" [")
                                .append(rx)
                                .append(',')
                                .append(ry)
                                .append("]=")
                                .append(st.getBlock())
                                .append(" fluid=")
                                .append(fl.getType())
                                .append(" src=")
                                .append(fl.isSource());
                    }
                }
                h.fail(sb.toString());
            }
            BlockPos anchor = site.above();
            BlockPos hole = anchor.offset(4, -1, 0);
            BlockPos lava = anchor.offset(0, -1, 0);
            h.assertTrue(
                    h.getLevel().getFluidState(hole).isSource()
                            && h.getLevel().getFluidState(hole).getType().isSame(Fluids.WATER),
                    "water source stays in the hole");
            h.assertTrue(
                    h.getLevel().getFluidState(lava).isSource()
                            && h.getLevel().getFluidState(lava).getType().isSame(Fluids.LAVA),
                    "lava source stays in the trench");
            h.assertTrue(wallAt(h, h.absolutePos(new BlockPos(3, 3, 4))), "all four wall blocks placed");
            h.assertValueEqual(
                    InventoryOps.count(c.inventory(), COBBLESTONE), 1, "one generated cobblestone collected");
            h.assertValueEqual(InventoryOps.count(c.inventory(), EMPTY_BUCKET), 2, "both empty buckets returned");
            h.assertValueEqual(InventoryOps.count(c.inventory(), WATER_BUCKET), 0, "water bucket spent");
            h.assertValueEqual(InventoryOps.count(c.inventory(), LAVA_BUCKET), 0, "lava bucket spent");
            h.assertFalse(c.isInWater() || c.isInLava() || c.isOnFire(), "companion on safe ground");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void buildsAndCollectsWithIceForWater(GameTestHelper h) {
        naturalGround(h);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 4, 5);
        c.inventory().addItem(new ItemStack(Items.LAVA_BUCKET));
        c.inventory().addItem(new ItemStack(Items.ICE, 2));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 4));
        c.inventory().addItem(new ItemStack(Items.STONE_PICKAXE));
        BlockPos site = site(h);
        TaskContext context = new TaskContext(c, h.getLevel());
        CobbleGenTask task = new CobbleGenTask(site);
        task.start(context);
        Outcome out = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 180, () -> false);
        runner.setEventSink(out);
        runner.start(task, CobbleGenTask.TYPE);
        TaskTrace.of(h, runner, c).succeedWhen(() -> {
            runner.tick();
            h.assertTrue(out.status != null, "still building: " + task.resultSummary());
            h.assertTrue(out.status == TaskStatus.SUCCESS, "ice generator failed: " + out.summary);
            BlockPos hole = site.above().offset(4, -1, 0);
            h.assertTrue(h.getLevel().getFluidState(hole).isSource(), "ice melted into water");
            h.assertValueEqual(InventoryOps.count(c.inventory(), EMPTY_BUCKET), 1, "lava bucket returned empty");
            h.assertValueEqual(InventoryOps.count(c.inventory(), LAVA_BUCKET), 0, "lava bucket spent");
            h.assertValueEqual(InventoryOps.count(c.inventory(), COBBLESTONE), 1, "cobble collected");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void stopAndRestartReconstructsWithoutDuplicatesOrLosses(GameTestHelper h) {
        naturalGround(h);
        CompanionEntity c = builder(h, 3, 5);
        BlockPos site = site(h);
        TaskContext context = new TaskContext(c, h.getLevel());
        CobbleGenTask task = new CobbleGenTask(site);
        task.start(context);
        CobbleGenTask[] current = {task};
        boolean[] stopped = {false};
        String[] saved = {null};
        TaskStatus[] finalStatus = {null};
        String[] finalSummary = {""};
        h.succeedWhen(() -> {
            if (!stopped[0]) {
                TaskStatus status = current[0].tick(context);
                h.assertTrue(status == TaskStatus.RUNNING, "stopped early: " + current[0].resultSummary());
                BlockPos anchor = site.above();
                BlockPos water = anchor.offset(4, -1, 0);
                boolean waterPlaced = h.getLevel().getFluidState(water).isSource();
                BlockPos lava = anchor.offset(0, -1, 0);
                boolean lavaPlaced = h.getLevel().getFluidState(lava).isSource();
                if (lavaPlaced && !waterPlaced && wallAt(h, h.absolutePos(new BlockPos(3, 3, 4)))) {
                    current[0].stop(context);
                    saved[0] = current[0].saveData();
                    h.assertTrue(saved[0] != null, "a stopped task has a checkpoint");
                    CobbleGenTask resumed = CobbleGenCheckpoints.build(
                                    new TaskState(CobbleGenTask.TYPE, saved[0]), context)
                            .map(CobbleGenTask.class::cast)
                            .orElseThrow();
                    resumed.start(context);
                    current[0] = resumed;
                    stopped[0] = true;
                }
                h.assertTrue(stopped[0], "never reached the mid-build checkpoint");
                return;
            }
            TaskStatus status = current[0].tick(context);
            if (status != TaskStatus.RUNNING) {
                finalStatus[0] = status;
                finalSummary[0] = current[0].resultSummary();
            }
            h.assertTrue(finalStatus[0] != null, "resumed task still running: " + current[0].resultSummary());
            h.assertTrue(finalStatus[0] == TaskStatus.SUCCESS, "resumed task failed: " + finalSummary[0]);
            h.assertValueEqual(InventoryOps.count(c.inventory(), EMPTY_BUCKET), 2, "both buckets returned once");
            h.assertValueEqual(InventoryOps.count(c.inventory(), WATER_BUCKET), 0, "water bucket consumed once");
            h.assertValueEqual(InventoryOps.count(c.inventory(), LAVA_BUCKET), 0, "lava bucket consumed once");
            h.assertValueEqual(InventoryOps.count(c.inventory(), COBBLESTONE), 1, "no duplicate cobblestone");
            h.assertTrue(wallAt(h, h.absolutePos(new BlockPos(3, 3, 4))), "walls stayed built once");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void refusesSlopeWaterProtectedForeignAndMissingMaterialsWithoutTouchingWorld(GameTestHelper h) {
        naturalGround(h);
        CompanionEntity c = builder(h, 3, 5);
        BlockPos site = site(h);
        TaskContext context = new TaskContext(c, h.getLevel());
        BlockPos anchor = site.above();

        // Slope: a solid block in the walking layer makes the site uneven.
        BlockPos slope = anchor.offset(1, 0, 0);
        h.getLevel().setBlockAndUpdate(slope, Blocks.STONE.defaultBlockState());
        CobbleGenTask slopeTask = new CobbleGenTask(site);
        slopeTask.start(context);
        TaskStatus slopeStatus = slopeTask.tick(context);
        h.assertTrue(
                slopeStatus == TaskStatus.FAILED,
                "a slope must be refused: " + slopeStatus + " " + slopeTask.resultSummary() + " at "
                        + h.getLevel().getBlockState(slope).getBlock());
        h.assertTrue(slopeTask.resultSummary().contains("flat"), slopeTask.resultSummary());
        h.assertTrue(h.getLevel().getBlockState(slope).is(Blocks.STONE), "slope refusal leaves the block");
        h.getLevel().setBlockAndUpdate(slope, Blocks.AIR.defaultBlockState());

        // Water at the site.
        BlockPos pool = anchor.offset(1, -1, 0);
        h.getLevel().setBlockAndUpdate(pool, Blocks.WATER.defaultBlockState());
        CobbleGenTask waterTask = new CobbleGenTask(site);
        waterTask.start(context);
        h.assertTrue(waterTask.tick(context) == TaskStatus.FAILED, "water must be refused");
        h.assertTrue(waterTask.resultSummary().contains("water"), waterTask.resultSummary());
        h.assertTrue(h.getLevel().getBlockState(pool).is(Blocks.WATER), "water refusal leaves the pool");
        h.getLevel().setBlockAndUpdate(pool, Blocks.GRASS_BLOCK.defaultBlockState());

        // Protected footprint.
        BlockPos protCell = anchor.offset(3, -1, 0);
        c.hands().overrideProtection(protCell::equals);
        CobbleGenTask protectedTask = new CobbleGenTask(site);
        protectedTask.start(context);
        h.assertTrue(protectedTask.tick(context) == TaskStatus.FAILED, "a protected cell must be refused");
        h.assertTrue(protectedTask.resultSummary().contains("protected"), protectedTask.resultSummary());
        h.assertTrue(h.getLevel().getBlockState(protCell).is(Blocks.GRASS_BLOCK), "protected cell unchanged");
        c.hands().overrideProtection(null);

        // Foreign block on the footprint.
        BlockPos foreign = anchor.offset(2, 0, 0);
        h.getLevel().setBlockAndUpdate(foreign, Blocks.OAK_PLANKS.defaultBlockState());
        CobbleGenTask foreignTask = new CobbleGenTask(site);
        foreignTask.start(context);
        h.assertTrue(foreignTask.tick(context) == TaskStatus.FAILED, "a foreign block must be refused");
        h.assertTrue(foreignTask.resultSummary().contains("foreign"), foreignTask.resultSummary());
        h.assertTrue(h.getLevel().getBlockState(foreign).is(Blocks.OAK_PLANKS), "foreign block untouched");
        h.getLevel().setBlockAndUpdate(foreign, Blocks.AIR.defaultBlockState());

        // Missing materials and tool, with the whole site still untouched.
        c.inventory().clearContent();
        CobbleGenTask noLava = new CobbleGenTask(site);
        noLava.start(context);
        h.assertTrue(noLava.tick(context) == TaskStatus.FAILED, "missing lava bucket must be refused");
        h.assertTrue(noLava.resultSummary().contains("lava bucket"), noLava.resultSummary());
        c.inventory().addItem(new ItemStack(Items.LAVA_BUCKET));
        CobbleGenTask noWater = new CobbleGenTask(site);
        noWater.start(context);
        h.assertTrue(noWater.tick(context) == TaskStatus.FAILED, "missing water/ice must be refused");
        h.assertTrue(noWater.resultSummary().contains("water"), noWater.resultSummary());
        c.inventory().addItem(new ItemStack(Items.WATER_BUCKET));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 4));
        CobbleGenTask noTool = new CobbleGenTask(site);
        noTool.start(context);
        h.assertTrue(noTool.tick(context) == TaskStatus.FAILED, "missing pickaxe must be refused");
        h.assertTrue(noTool.resultSummary().contains("pickaxe"), noTool.resultSummary());
        h.assertTrue(h.getLevel().getBlockState(site).is(Blocks.GRASS_BLOCK), "refusals leave the ground intact");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void refusesTheNether(GameTestHelper h) {
        naturalGround(h);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 4, 5);
        ServerLevel nether = h.getLevel().getServer().getLevel(Level.NETHER);
        h.assertTrue(nether != null, "the test server has a nether level");
        TaskContext context = new TaskContext(c, nether);
        CobbleGenTask task = new CobbleGenTask(h.absolutePos(new BlockPos(3, 3, 4)));
        task.start(context);
        h.assertTrue(task.tick(context) == TaskStatus.FAILED, "the Nether must be refused");
        h.assertTrue(task.resultSummary().contains("Nether"), task.resultSummary());
        h.succeed();
    }
}
