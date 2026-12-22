package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.features.inventory.minecraft.task.PickupItemsTask;
import dev.friendai.features.inventory.minecraft.task.StoreItemsTask;
import dev.friendai.features.mining.minecraft.task.MineBlocksTask;
import dev.friendai.features.placements.PlacedBlock;
import dev.friendai.features.placements.PlacedBook;
import dev.friendai.features.placements.minecraft.PlacedService;
import dev.friendai.foundation.spatial.Move;
import dev.friendai.foundation.spatial.Node;
import dev.friendai.foundation.spatial.Path;
import dev.friendai.foundation.spatial.PathStep;
import dev.friendai.foundation.spatial.PathingConfig;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.interact.ContainerAccess;
import dev.friendai.world.block.BlockMatcher;
import dev.friendai.world.block.Scaffold;
import dev.friendai.world.block.ScaffoldCleanupTask;
import dev.friendai.world.movement.MaterialPicker;
import dev.friendai.world.movement.PathExecutor;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

public class PlacedBlockTests {
    private static PlacedService placedService(CompanionEntity companion) {
        return GameTestSupport.runtime(companion.level().getServer()).placedService();
    }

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

    private static ExecutionCoordinator runner(CompanionEntity c, Result result) {
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 300, () -> false);
        runner.setEventSink(result);
        return runner;
    }

    private static final BlockPos[] LOG_CELLS = {new BlockPos(4, 2, 2), new BlockPos(3, 2, 3), new BlockPos(4, 2, 4)};

    private static PlacedBook book(GameTestHelper h, UUID owner) {
        return GameTestSupport.runtime(h.getLevel().getServer()).placedStore().book(owner);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void recordsPlacementsAndPrunesRemovedBlocks(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        c.setOwner(owner);
        for (BlockPos cell : LOG_CELLS) {
            BlockPos target = h.absolutePos(cell);
            c.hands().place(new ItemStack(Items.OAK_LOG), target.below(), Direction.UP);
            h.assertTrue(h.getLevel().getBlockState(target).is(Blocks.OAK_LOG), "log was not placed at " + cell);
        }
        PlacedBook book = book(h, owner);
        h.assertTrue(book.size() == 3, "ledger size was " + book.size() + ": " + book.all());
        List<PlacedBlock> entries = book.all();
        for (PlacedBlock entry : entries) {
            h.assertTrue(entry.blockId().equals("minecraft:oak_log"), "block was " + entry.blockId());
            h.assertTrue(
                    entry.dimension()
                            .equals(h.getLevel().dimension().identifier().toString()),
                    "dimension was " + entry.dimension());
            h.assertTrue(entry.source().equals("direct"), "source was " + entry.source());
        }

        h.setBlock(LOG_CELLS[0], Blocks.AIR);
        BlockMatcher logs = BlockMatcher.parse("minecraft:oak_log").orElseThrow();
        var found = placedService(c).find(c, logs, 16, 8);
        h.assertTrue(found.total() == 2, "after pruning the ledger reported " + found.total() + ": " + found.entries());
        h.assertTrue(book.size() == 2, "book still holds " + book.size());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void findPlacedListsOnlyOwnBlocksAndGuestsAreRefused(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        c.setOwner(owner);
        BlockPos logCell = h.absolutePos(new BlockPos(4, 2, 2));
        BlockPos chestCell = h.absolutePos(new BlockPos(3, 2, 3));
        c.hands().place(new ItemStack(Items.OAK_LOG), logCell.below(), Direction.UP);
        c.hands().place(new ItemStack(Items.CHEST), chestCell.below(), Direction.UP);
        h.assertTrue(h.getLevel().getBlockState(logCell).is(Blocks.OAK_LOG), "log missing");
        h.assertTrue(h.getLevel().getBlockState(chestCell).is(Blocks.CHEST), "chest missing");

        var tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        Caller ownerCaller = new Caller(owner, "Steve", AccessLevel.OWNER);
        var args = new com.google.gson.JsonObject();
        var listed = tools.execute(
                new dev.friendai.agent.llm.model.ToolCall("1", "find_placed", args, args.toString(), null),
                ownerCaller);
        h.assertTrue(!listed.error(), "error: " + listed.content());
        h.assertTrue(listed.content().contains("minecraft:oak_log"), listed.content());
        h.assertTrue(listed.content().contains("minecraft:chest"), listed.content());
        h.assertTrue(
                listed.content().contains(logCell.getX() + " " + logCell.getY() + " " + logCell.getZ()),
                listed.content());

        var near = new com.google.gson.JsonObject();
        near.addProperty("radius", 1);
        var none = tools.execute(
                new dev.friendai.agent.llm.model.ToolCall("2", "find_placed", near, near.toString(), null),
                ownerCaller);
        h.assertTrue(none.content().equals("no blocks you placed within 1 blocks"), none.content());

        var guest = tools.execute(
                new dev.friendai.agent.llm.model.ToolCall("3", "find_placed", args, args.toString(), null),
                new Caller(UUID.randomUUID(), "Gus", AccessLevel.GUEST));
        h.assertTrue(guest.error(), "a guest must not read the owner's placements");
        h.assertTrue(guest.content().contains("not available"), guest.content());

        String prompt = placedService(c).promptBlock(c, ownerCaller);
        h.assertTrue(prompt.contains("Blocks you placed"), prompt);
        h.assertTrue(prompt.contains("minecraft:oak_log"), prompt);
        h.assertTrue(
                placedService(c)
                        .promptBlock(c, new Caller(UUID.randomUUID(), "Gus", AccessLevel.GUEST))
                        .isEmpty(),
                "a guest prompt must not carry the ledger");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void minePlacedDoesNotTouchUnplacedSiblings(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        c.setOwner(owner);
        BlockPos placedCell = h.absolutePos(new BlockPos(4, 2, 2));
        c.hands().place(new ItemStack(Items.OAK_LOG), placedCell.below(), Direction.UP);
        h.setBlock(new BlockPos(3, 2, 4), Blocks.OAK_LOG);
        h.assertTrue(h.getLevel().getBlockState(placedCell).is(Blocks.OAK_LOG), "placed log missing");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new MineBlocksTask(BlockMatcher.parse("minecraft:oak_log").orElseThrow(), 1, 16, null, false, true),
                "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(h.getLevel().getBlockState(placedCell).isAir(), "the placed log must be mined");
            h.assertTrue(
                    h.getLevel()
                            .getBlockState(h.absolutePos(new BlockPos(3, 2, 4)))
                            .is(Blocks.OAK_LOG),
                    "the unplaced log must stay");
            h.assertTrue(
                    book(h, owner).all().isEmpty(),
                    "ledger still holds " + book(h, owner).all());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void pickupNearPlacedFailsWithoutAPlacement(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(UUID.randomUUID());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new PickupItemsTask(8, null, true), "pickup_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished: " + result.status);
            h.assertTrue(result.summary.equals("you have not placed any block nearby"), result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void storePlacedUsesTheChestItPlaced(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(UUID.randomUUID());
        BlockPos chestCell = h.absolutePos(new BlockPos(3, 2, 3));
        c.hands().place(new ItemStack(Items.CHEST), chestCell.below(), Direction.UP);
        h.assertTrue(h.getLevel().getBlockState(chestCell).is(Blocks.CHEST), "chest missing");
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 5));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new StoreItemsTask(null, 2, null, true), "store_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            Container chest = ContainerAccess.at(h.getLevel(), chestCell).orElseThrow();
            int stored = 0;
            for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                if (chest.getItem(slot).is(Items.COBBLESTONE)) {
                    stored += chest.getItem(slot).getCount();
                }
            }
            h.assertTrue(stored == 2, "stored " + stored + ": " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void recordsBothHalvesOfADoublePlantPlacedIntoReplaceableGrass(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        c.setOwner(owner);
        h.setBlock(new BlockPos(4, 1, 2), Blocks.DIRT);
        h.setBlock(new BlockPos(4, 2, 2), Blocks.SHORT_GRASS);
        BlockPos grass = h.absolutePos(new BlockPos(4, 2, 2));
        c.hands().place(new ItemStack(Items.SUNFLOWER), grass, Direction.NORTH);
        h.assertTrue(
                h.getLevel().getBlockState(grass).is(Blocks.SUNFLOWER),
                "lower half missing: " + h.getLevel().getBlockState(grass));
        h.assertTrue(
                h.getLevel().getBlockState(grass.above()).is(Blocks.SUNFLOWER),
                "upper half missing: " + h.getLevel().getBlockState(grass.above()));
        List<PlacedBlock> entries = book(h, owner).all().stream()
                .filter(entry -> entry.pos().x() == grass.getX() && entry.pos().z() == grass.getZ())
                .toList();
        h.assertTrue(entries.size() == 2, "recorded " + entries.size() + ": " + entries);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void placedContainerIsFoundBehindManyNearerPlacements(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(UUID.randomUUID());
        int recorded = 0;
        for (int x = 3; x <= 11 && recorded < 65; x++) {
            for (int z = 2; z <= 9 && recorded < 65; z++) {
                h.setBlock(new BlockPos(x, 2, z), Blocks.OAK_LOG);
                BlockPos cell = h.absolutePos(new BlockPos(x, 2, z));
                placedService(c).record(c, cell, h.getLevel().getBlockState(cell), "test");
                recorded++;
            }
        }
        h.setBlock(new BlockPos(13, 2, 13), Blocks.CHEST);
        BlockPos chest = h.absolutePos(new BlockPos(13, 2, 13));
        placedService(c).record(c, chest, h.getLevel().getBlockState(chest), "test");
        var found = placedService(c).nearestContainer(c, 64);
        h.assertTrue(found.isPresent() && found.get().equals(chest), "container behind nearer placements was " + found);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void failedPlacementLeavesNoEntry(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        c.setOwner(owner);
        BlockPos occupied = h.absolutePos(new BlockPos(4, 2, 2));
        h.setBlock(new BlockPos(4, 2, 2), Blocks.BRICKS);
        c.hands().place(new ItemStack(Items.OAK_LOG), occupied.below(), Direction.UP);
        h.assertTrue(
                book(h, owner).all().isEmpty(),
                "a failed placement was recorded: " + book(h, owner).all());
        h.succeed();
    }

    /** A task that only holds a tool name, so placements made while it runs report that source. */
    private static final class HoldTask implements Task {
        @Override
        public String type() {
            return "hold";
        }

        @Override
        public boolean hasTimeout() {
            return false;
        }

        @Override
        public boolean emitsEvents() {
            return false;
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
            return "holding a tool label";
        }

        @Override
        public String resultSummary() {
            return "";
        }
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void temporaryScaffoldPlacementAndCleanupLeaveNoPlacedEntry(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        UUID owner = UUID.randomUUID();
        c.setOwner(owner);
        BlockPos tableCell = h.absolutePos(new BlockPos(6, 2, 6));
        c.hands().place(new ItemStack(Items.CRAFTING_TABLE), tableCell.below(), Direction.UP);
        h.assertTrue(h.getLevel().getBlockState(tableCell).is(Blocks.CRAFTING_TABLE), "a normal placement must land");
        h.assertTrue(
                book(h, owner).all().stream().anyMatch(entry -> entry.blockId().equals("minecraft:crafting_table")),
                "a normal crafting-table placement must stay recorded: "
                        + book(h, owner).all());

        c.executionCoordinator().start(new HoldTask(), "follow");
        c.inventory().addItem(new ItemStack(Items.DIRT, 2));
        BlockPos cell = h.absolutePos(new BlockPos(5, 2, 2));
        BlockPos target = h.absolutePos(new BlockPos(5, 3, 2));
        Scaffold scaffold = new Scaffold(c);
        TaskContext context = new TaskContext(c, h.getLevel());
        boolean placed = scaffold.support(context, cell, target);
        h.assertTrue(placed, "scaffold support was not placed: " + scaffold.failure());
        h.assertTrue(h.getLevel().getBlockState(cell).is(Blocks.DIRT), "the scaffold block must be in the world");
        h.assertTrue(
                book(h, owner).all().stream().noneMatch(entry -> entry.blockId().equals("minecraft:dirt")),
                "a follow scaffold placement must not enter the placed ledger: "
                        + book(h, owner).all());

        // A legacy ledger entry for the same cell must also be cleared when the scaffold takes its block down.
        placedService(c).record(c, cell, h.getLevel().getBlockState(cell), "follow");
        Scaffold.State[] state = {Scaffold.State.CLIMBING};
        h.succeedWhen(() -> {
            if (state[0] == Scaffold.State.CLIMBING) {
                state[0] = scaffold.removeAll();
            }
            h.assertTrue(
                    state[0] == Scaffold.State.READY,
                    "scaffold cleanup did not finish: " + state[0] + " " + scaffold.failure());
            h.assertTrue(h.getLevel().getBlockState(cell).isAir(), "the scaffold block was left behind");
            h.assertTrue(
                    book(h, owner).all().stream()
                            .noneMatch(entry -> entry.blockId().equals("minecraft:dirt")),
                    "removing the scaffold must clear its placed entry: "
                            + book(h, owner).all());
            h.assertTrue(
                    book(h, owner).all().stream()
                            .anyMatch(entry -> entry.blockId().equals("minecraft:crafting_table")),
                    "the normal crafting-table entry must survive scaffold cleanup: "
                            + book(h, owner).all());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void routeCleanupRemovesARecordedBridgeAndLeavesAReplacedBlock(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        BlockPos plank = h.absolutePos(new BlockPos(4, 2, 5));
        BlockPos replaced = h.absolutePos(new BlockPos(4, 2, 6));
        h.getLevel().setBlock(plank, Blocks.OAK_PLANKS.defaultBlockState(), 3);
        h.getLevel().setBlock(replaced, Blocks.STONE.defaultBlockState(), 3);
        Map<BlockPos, Block> expected = new LinkedHashMap<>();
        expected.put(plank, Blocks.OAK_PLANKS);
        expected.put(replaced, Blocks.OAK_PLANKS);
        ScaffoldCleanupTask cleanup = new ScaffoldCleanupTask(expected);
        TaskContext context = new TaskContext(c, h.getLevel());
        cleanup.start(context);
        h.succeedWhen(() -> {
            TaskStatus status = cleanup.tick(context);
            h.assertTrue(
                    status == TaskStatus.SUCCESS,
                    "route cleanup did not finish: " + status + " " + cleanup.resultSummary());
            h.assertTrue(h.getLevel().getBlockState(plank).isAir(), "the plank bridge was left behind");
            h.assertTrue(h.getLevel().getBlockState(replaced).is(Blocks.STONE), "a replaced block was broken");
            h.assertValueEqual(
                    cleanup.resultSummary(), "removed 1 scaffold blocks", "only the real removal is reported");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void temporaryFollowPillarPlacementAndCleanupLeaveNoPlacedEntry(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4.5f, 2, 4.5f);
        UUID owner = UUID.randomUUID();
        c.setOwner(owner);
        c.inventory().addItem(new ItemStack(Items.DIRT, 2));
        c.executionCoordinator().start(new HoldTask(), "follow");
        BlockPos from = h.absolutePos(new BlockPos(4, 2, 4));
        BlockPos to = from.above();
        PathStep step = new PathStep(
                new Node(from.getX(), from.getY(), from.getZ()),
                new Node(to.getX(), to.getY(), to.getZ()),
                Move.PILLAR,
                List.of(),
                List.of(new Pos(from.getX(), from.getY(), from.getZ())),
                20.0,
                0);
        PathExecutor executor = new PathExecutor(
                new Path(List.of(step), step.cost(), 0, 1, false),
                new MaterialPicker(PathingConfig.DEFAULTS),
                PathingConfig.DEFAULTS);
        TaskContext context = new TaskContext(c, h.getLevel());
        PathExecutor.State[] state = {PathExecutor.State.RUNNING};
        ScaffoldCleanupTask[] cleanup = {null};
        TaskStatus[] cleanupStatus = {null};
        h.succeedWhen(() -> {
            if (state[0] == PathExecutor.State.RUNNING) {
                state[0] = executor.tick(context);
            }
            h.assertTrue(
                    state[0] == PathExecutor.State.DONE, "pillar did not finish: " + state[0] + " at " + c.position());
            h.assertTrue(h.getLevel().getBlockState(from).is(Blocks.DIRT), "the temporary pillar is missing");
            h.assertTrue(
                    book(h, owner).all().stream()
                            .noneMatch(entry -> entry.blockId().equals("minecraft:dirt")),
                    "a follow route pillar must not enter the placed ledger: "
                            + book(h, owner).all());
            if (cleanup[0] == null) {
                cleanup[0] = new ScaffoldCleanupTask(List.of(from));
                cleanup[0].start(context);
            }
            cleanupStatus[0] = cleanup[0].tick(context);
            h.assertTrue(
                    cleanupStatus[0] == TaskStatus.SUCCESS,
                    "pillar cleanup did not finish: " + cleanupStatus[0] + " " + cleanup[0].resultSummary());
            h.assertTrue(h.getLevel().getBlockState(from).isAir(), "the temporary pillar was left behind");
            h.assertTrue(
                    book(h, owner).all().isEmpty(),
                    "route cleanup must leave no placed entry: "
                            + book(h, owner).all());
        });
    }
}
