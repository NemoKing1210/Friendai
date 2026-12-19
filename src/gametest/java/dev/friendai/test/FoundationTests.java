package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.construction.foundation.FoundationMaterial;
import dev.friendai.features.construction.foundation.FoundationSpec;
import dev.friendai.features.construction.minecraft.task.FoundationTask;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/** The bounded foundation grading order: uneven natural terrain, gathering, foreign blocks and refusals. */
public class FoundationTests {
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

        @Override
        public void onNotice(String text) {}
    }

    private static ExecutionCoordinator runner(CompanionEntity companion, Result result) {
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 600, () -> false);
        runner.setEventSink(result);
        return runner;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2500)
    public void buildsAGradedPlatformOnUnevenTerrain(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.inventory().addItem(new ItemStack(Items.DIRT, 64));
        int minX = 6;
        int minZ = 6;
        for (int x = 0; x < 4; x++) {
            for (int z = 0; z < 4; z++) {
                h.setBlock(minX + x, 2, minZ + z, Blocks.DIRT);
            }
        }
        h.setBlock(minX, 2, minZ, Blocks.AIR); // a shallow hole down to the stone floor
        h.setBlock(minX + 1, 3, minZ, Blocks.SHORT_GRASS); // natural cover on the target surface
        h.setBlock(minX + 2, 4, minZ, Blocks.SHORT_GRASS); // natural cover above the target surface
        FoundationSpec spec = new FoundationSpec(toPos(h, minX, 3, minZ), 4, 4, FoundationMaterial.DIRT, 4);
        Result result = new Result();
        ExecutionCoordinator runner = runner(companion, result);
        runner.start(new FoundationTask(spec, false, BuildTaskFactories.unavailable()), "prepare_foundation");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status != null, "still running");
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + ": " + result.summary);
            for (int x = 0; x < 4; x++) {
                for (int z = 0; z < 4; z++) {
                    h.assertTrue(
                            h.getBlockState(new BlockPos(minX + x, 3, minZ + z)).is(Blocks.DIRT),
                            "top layer at " + (minX + x) + ",3," + (minZ + z));
                }
            }
            h.assertTrue(
                    h.getBlockState(new BlockPos(minX, 2, minZ)).is(Blocks.DIRT),
                    "the shallow hole under the top layer is filled");
            h.assertTrue(
                    h.getBlockState(new BlockPos(minX + 2, 4, minZ)).isAir(),
                    "natural cover above the target surface is cleared");
            h.assertTrue(result.summary.contains("prepared a 4x4 dirt foundation"), result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2500)
    public void gathersMissingMaterialBeforePlacingTheTopLayer(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        for (int x = 0; x < 2; x++) {
            for (int z = 0; z < 2; z++) {
                h.setBlock(5 + x, 2, 5 + z, Blocks.DIRT);
            }
        }
        AtomicReference<String> asked = new AtomicReference<>();
        AtomicReference<Integer> askedCount = new AtomicReference<>();
        FoundationSpec spec = new FoundationSpec(toPos(h, 5, 3, 5), 2, 2, FoundationMaterial.DIRT, 4);
        Result result = new Result();
        ExecutionCoordinator runner = runner(companion, result);
        runner.start(
                new FoundationTask(spec, true, (item, count) -> {
                    asked.set(item);
                    askedCount.set(count);
                    return gatherTask(item, count);
                }),
                "prepare_foundation");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status != null, "still running");
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + ": " + result.summary);
            h.assertTrue("minecraft:dirt".equals(asked.get()), "gather asked for dirt: " + asked.get());
            h.assertTrue(askedCount.get() != null && askedCount.get() >= 4, "gather count: " + askedCount.get());
            for (int x = 0; x < 2; x++) {
                for (int z = 0; z < 2; z++) {
                    h.assertTrue(
                            h.getBlockState(new BlockPos(5 + x, 3, 5 + z)).is(Blocks.DIRT), "top block " + x + "," + z);
                }
            }
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void refusesWaterAboveForeignBlocksAndSteepDropsWithoutTouchingThem(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        for (int x = 0; x < 2; x++) {
            for (int z = 0; z < 2; z++) {
                h.setBlock(5 + x, 2, 5 + z, Blocks.DIRT);
            }
        }
        h.setBlock(5, 4, 5, Blocks.WATER);
        FoundationSpec spec = new FoundationSpec(toPos(h, 5, 3, 5), 2, 2, FoundationMaterial.DIRT, 4);
        Result result = new Result();
        ExecutionCoordinator runner = runner(companion, result);
        runner.start(new FoundationTask(spec, false, BuildTaskFactories.unavailable()), "prepare_foundation");
        for (int i = 0; i < 5 && result.status == null; i++) runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "status " + result.status + ": " + result.summary);
        h.assertTrue(result.summary.contains("water above"), result.summary);
        h.assertTrue(h.getBlockState(new BlockPos(5, 3, 5)).isAir(), "refused site must stay untouched");
        // A foreign chest on the surface is refused and left in place too.
        h.setBlock(5, 4, 5, Blocks.AIR);
        h.setBlock(5, 3, 5, Blocks.CHEST);
        Result foreign = new Result();
        ExecutionCoordinator second = runner(companion, foreign);
        second.start(new FoundationTask(spec, false, BuildTaskFactories.unavailable()), "prepare_foundation");
        for (int i = 0; i < 5 && foreign.status == null; i++) second.tick();
        h.assertTrue(foreign.status == TaskStatus.FAILED, "foreign block status " + foreign.status);
        h.assertTrue(foreign.summary.contains("foreign"), foreign.summary);
        h.assertTrue(h.getBlockState(new BlockPos(5, 3, 5)).is(Blocks.CHEST), "the player's chest stays");
        h.setBlock(5, 3, 5, Blocks.AIR);
        // A target surface far above the ground is a steep drop refusal.
        FoundationSpec steep = new FoundationSpec(toPos(h, 5, 8, 5), 2, 2, FoundationMaterial.DIRT, 4);
        Result drop = new Result();
        ExecutionCoordinator third = runner(companion, drop);
        third.start(new FoundationTask(steep, false, BuildTaskFactories.unavailable()), "prepare_foundation");
        for (int i = 0; i < 5 && drop.status == null; i++) third.tick();
        h.assertTrue(drop.status == TaskStatus.FAILED, "steep drop status " + drop.status);
        h.assertTrue(drop.summary.contains("too deep"), drop.summary);
        h.succeed();
    }

    private static Pos toPos(GameTestHelper h, int x, int y, int z) {
        BlockPos pos = h.absolutePos(new BlockPos(x, y, z));
        return new Pos(pos.getX(), pos.getY(), pos.getZ());
    }

    private static Task gatherTask(String itemId, int count) {
        Item item = itemId.endsWith("cobblestone") ? Items.COBBLESTONE : Items.DIRT;
        return new Task() {
            private int ticks;
            private final List<String> noTargets = new ArrayList<>();

            @Override
            public String type() {
                return "gather";
            }

            @Override
            public void start(TaskContext c) {}

            @Override
            public TaskStatus tick(TaskContext c) {
                if (++ticks < 2) return TaskStatus.RUNNING;
                c.companion().inventory().addItem(new ItemStack(item, count));
                return TaskStatus.SUCCESS;
            }

            @Override
            public void stop(TaskContext c) {}

            @Override
            public String describe() {
                return "gathering foundation material";
            }

            @Override
            public String resultSummary() {
                return "gathered";
            }
        };
    }

    private static final class BuildTaskFactories {
        private static dev.friendai.features.construction.minecraft.task.BuildTask.ObtainFactory unavailable() {
            return dev.friendai.features.construction.minecraft.task.BuildTask.ObtainFactory.UNAVAILABLE;
        }
    }
}
