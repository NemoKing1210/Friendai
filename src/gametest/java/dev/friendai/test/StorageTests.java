package dev.friendai.test;

import com.google.gson.JsonObject;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobState;
import dev.friendai.execution.queue.QueueSave;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.queue.RetryPolicy;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolExecutor;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.acquisition.minecraft.task.ObtainTask;
import dev.friendai.features.inventory.minecraft.task.CheckContainerTask;
import dev.friendai.features.inventory.minecraft.task.MoveItemsTask;
import dev.friendai.features.inventory.minecraft.task.SortChestsTask;
import dev.friendai.features.inventory.minecraft.task.StoreItemsTask;
import dev.friendai.features.inventory.minecraft.task.TakeItemsTask;
import dev.friendai.features.knowledge.ContainerFreshness;
import dev.friendai.features.knowledge.ResourceKnowledge;
import dev.friendai.features.knowledge.ResourceObservation;
import dev.friendai.features.memory.minecraft.tool.MemoryAccess;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.server.execution.persistence.SavedExecution;
import dev.friendai.server.execution.tools.MinecraftObtainSubtaskFactory;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.interact.ContainerAccess;
import dev.friendai.task.interact.ContainerSession;
import dev.friendai.task.interact.MakeRoomTask;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Container;
import net.minecraft.world.LockCode;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.storage.TagValueInput;

public class StorageTests {
    private static final class Result implements TaskEventSink {
        TaskStatus status;
        String summary;
        int cancelled;

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {
            this.status = status;
            this.summary = summary;
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {
            cancelled++;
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

    private static Container containerAt(GameTestHelper h, int x, int y, int z) {
        return (Container) h.getLevel().getBlockEntity(h.absolutePos(new BlockPos(x, y, z)));
    }

    private static Container mergedAt(GameTestHelper h, int x, int y, int z) {
        return ContainerAccess.at(h.getLevel(), h.absolutePos(new BlockPos(x, y, z)))
                .orElseThrow();
    }

    private static StoreItemsTask store(ItemMatcher matcher, int count, GameTestHelper h, int x, int y, int z) {
        return new StoreItemsTask(matcher, count, h.absolutePos(new BlockPos(x, y, z)));
    }

    private static ItemMatcher matcher(String id) {
        return ItemMatcher.parse(id).orElseThrow();
    }

    private static void fill(Container container, net.minecraft.world.item.Item item, int slots) {
        for (int i = 0; i < slots; i++) {
            container.setItem(i, new ItemStack(item));
        }
        container.setChanged();
    }

    /** Fills whole slots with full stacks, so the container really has no room. */
    private static void fillFull(Container container, net.minecraft.world.item.Item item, int slots) {
        for (int i = 0; i < slots; i++) {
            container.setItem(i, new ItemStack(item, 64));
        }
        container.setChanged();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void storageToolsAcceptMobileAndEnderEndpoints(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        var cart = h.spawn(net.minecraft.world.entity.EntityTypes.CHEST_MINECART, 5, 2, 5);
        var tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        JsonObject check = new JsonObject();
        check.addProperty("container_entity", cart.getUUID().toString());
        var checkResult = tools.execute(
                new dev.friendai.agent.llm.model.ToolCall("1", "check_container", check, check.toString(), null));
        h.assertFalse(checkResult.error(), "check_container accepts entity endpoint: " + checkResult.content());
        JsonObject store = new JsonObject();
        store.addProperty("ender_chest", true);
        var storeResult = tools.execute(
                new dev.friendai.agent.llm.model.ToolCall("2", "store_items", store, store.toString(), null));
        h.assertFalse(storeResult.error(), "store_items accepts ender endpoint: " + storeResult.content());
        JsonObject move = new JsonObject();
        move.addProperty("item", "minecraft:iron_ingot");
        move.addProperty("count", 1);
        move.addProperty("from_entity", cart.getUUID().toString());
        move.addProperty("to_x", 8);
        move.addProperty("to_y", 2);
        move.addProperty("to_z", 5);
        var moveResult = tools.execute(
                new dev.friendai.agent.llm.model.ToolCall("3", "move_items", move, move.toString(), null));
        h.assertFalse(moveResult.error(), "move_items accepts entity endpoint: " + moveResult.content());
        c.executionCoordinator().stop("test over");
        h.succeed();
    }

    /** An autonomous tag withdrawal stops at each matching item's own floor instead of draining one species. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void autonomousTagWithdrawalStopsAtEachItemsFloor(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(UUID.randomUUID());
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.autonomy.spendFloors = Map.of("minecraft:spruce_planks", 32);
        runtime.applyConfig(config);
        Container chest = mergedAt(h, 6, 2, 6);
        chest.setItem(0, new ItemStack(Items.SPRUCE_PLANKS, 40));
        chest.setItem(1, new ItemStack(Items.OAK_PLANKS, 10));
        chest.setChanged();
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new TakeItemsTask(matcher("#minecraft:planks"), 18, h.absolutePos(new BlockPos(6, 2, 6))),
                "take_items",
                null,
                false,
                ExecutionCoordinator.ORIGIN_AUTONOMY);
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == null) return;
            h.assertTrue(result.status == TaskStatus.SUCCESS, result.status + " " + result.summary);
            h.assertValueEqual(chest.countItem(Items.SPRUCE_PLANKS), 32, "the spruce keep floor stays in the chest");
            h.assertValueEqual(chest.countItem(Items.OAK_PLANKS), 0, "the unprotected oak species is fully withdrawn");
            h.assertValueEqual(c.inventory().countItem(Items.SPRUCE_PLANKS), 8, "only spruce above the floor moved");
            h.assertValueEqual(c.inventory().countItem(Items.OAK_PLANKS), 10, "all oak moved");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aProtectedStorageContainerIsNotOpenedOrConsumed(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Container chest = mergedAt(h, 6, 2, 6);
        chest.setItem(0, new ItemStack(Items.IRON_INGOT, 5));
        chest.setChanged();
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        c.hands().overrideProtection(target::equals);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TakeItemsTask(matcher("minecraft:iron_ingot"), 3, target), "take_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "status " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.contains("protected") || result.summary.contains("locked"),
                    "refusal must name protection: " + result.summary);
            h.assertValueEqual(chest.countItem(Items.IRON_INGOT), 5, "protected chest contents stay untouched");
            h.assertValueEqual(c.inventory().countItem(Items.IRON_INGOT), 0, "nothing is taken from a protected chest");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void takeAllRefusesAProtectedContainer(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Container chest = mergedAt(h, 6, 2, 6);
        chest.setItem(0, new ItemStack(Items.IRON_INGOT, 5));
        chest.setChanged();
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        c.hands().overrideProtection(target::equals);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TakeItemsTask(ItemMatcher.any(), 2304, target), "take_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "status " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.contains("protected") || result.summary.contains("locked"),
                    "refusal names protection: " + result.summary);
            h.assertValueEqual(chest.countItem(Items.IRON_INGOT), 5, "protected chest stays untouched");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void takeAllEmptiesAChestInOneOrder(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Container chest = mergedAt(h, 6, 2, 6);
        chest.setItem(0, new ItemStack(Items.IRON_INGOT, 5));
        chest.setItem(1, new ItemStack(Items.STRING, 3));
        chest.setItem(2, new ItemStack(Items.BONE, 2));
        chest.setChanged();
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TakeItemsTask(ItemMatcher.any(), 2304, target), "take_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + " " + result.summary);
            h.assertValueEqual(chest.countItem(Items.IRON_INGOT), 0, "iron should be taken");
            h.assertValueEqual(chest.countItem(Items.STRING), 0, "string should be taken");
            h.assertValueEqual(chest.countItem(Items.BONE), 0, "bone should be taken");
            h.assertValueEqual(c.inventory().countItem(Items.IRON_INGOT), 5, "iron in bag");
            h.assertValueEqual(c.inventory().countItem(Items.STRING), 3, "string in bag");
            h.assertValueEqual(c.inventory().countItem(Items.BONE), 2, "bone in bag");
            h.assertTrue(result.summary.contains("10 of 2304 items"), "summary reports the total: " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void takeAllReportsPerItemCountsAndStopsOnAFullBag(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Container chest = mergedAt(h, 6, 2, 6);
        chest.setItem(0, new ItemStack(Items.IRON_INGOT, 5));
        chest.setItem(1, new ItemStack(Items.STRING, 3));
        chest.setChanged();
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TakeItemsTask(ItemMatcher.any(), 2304, target), "take_items");
        int[] stage = {0};
        h.succeedWhen(() -> {
            if (stage[0] == 0) {
                runner.tick();
                if (result.status == null) {
                    h.assertTrue(false, "waiting for the first take_all order");
                }
                h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + " " + result.summary);
                h.assertTrue(
                        result.summary.contains("minecraft:iron_ingot x5")
                                && result.summary.contains("minecraft:string x3"),
                        "the summary names each moved item: " + result.summary);
                // Fill the rest of the bag with stone, leaving one slot, then loot a bigger chest.
                for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
                    if (c.inventory().getItem(slot).isEmpty()) {
                        c.inventory().setItem(slot, new ItemStack(Items.STONE, 64));
                    }
                }
                chest.setItem(0, new ItemStack(Items.GOLD_INGOT, 64));
                chest.setItem(1, new ItemStack(Items.BONE, 64));
                chest.setChanged();
                for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
                    if (c.inventory().getItem(slot).is(Items.STONE)) {
                        c.inventory().setItem(slot, ItemStack.EMPTY);
                        break;
                    }
                }
                stage[0] = 1;
                runner.start(new TakeItemsTask(ItemMatcher.any(), 2304, target), "take_items");
                return;
            }
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.contains("my inventory is full"),
                    "the full bag stops the order honestly: " + result.summary);
            h.assertTrue(
                    result.summary.contains("; left:") && result.summary.contains("minecraft:bone x64"),
                    "the summary reports the leftover stacks: " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void mobileCartAndBoatExchangeExactCountsWithAChest(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(8, 2, 5, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Container chest = mergedAt(h, 8, 2, 5);
        chest.setItem(0, new ItemStack(Items.IRON_INGOT, 12));
        chest.setChanged();
        var cart = h.spawn(net.minecraft.world.entity.EntityTypes.CHEST_MINECART, 5, 2, 5);
        var boat = h.spawn(net.minecraft.world.entity.EntityTypes.OAK_CHEST_BOAT, 4, 2, 5);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new MoveItemsTask(
                        matcher("minecraft:iron_ingot"),
                        7,
                        h.absolutePos(new BlockPos(8, 2, 5)),
                        null,
                        null,
                        cart.getUUID(),
                        false,
                        false),
                "move_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "cart move: " + result.status + " " + result.summary);
            h.assertValueEqual(5, chest.countItem(Items.IRON_INGOT), "source keeps the exact remainder");
            h.assertValueEqual(7, ((Container) cart).countItem(Items.IRON_INGOT), "cart holds the exact moved count");
            c.inventory().addItem(new ItemStack(Items.COAL, 6));
            runner.start(StoreItemsTask.forEntity(null, 6, boat.getUUID()), "store_items");
            h.runAfterDelay(1, () -> {
                h.succeedWhen(() -> {
                    runner.tick();
                    h.assertTrue(
                            result.status == TaskStatus.SUCCESS, "boat store: " + result.status + " " + result.summary);
                    h.assertValueEqual(6, ((Container) boat).countItem(Items.COAL), "boat stores the exact count");
                    h.assertTrue(c.inventory().isEmpty(), "inventory empty after storing");
                    runner.start(
                            TakeItemsTask.forEntity(matcher("minecraft:iron_ingot"), 4, cart.getUUID()), "take_items");
                    h.runAfterDelay(
                            1,
                            () -> h.succeedWhen(() -> {
                                runner.tick();
                                h.assertTrue(
                                        result.status == TaskStatus.SUCCESS,
                                        "cart take: " + result.status + " " + result.summary);
                                h.assertValueEqual(
                                        4, c.inventory().countItem(Items.IRON_INGOT), "companion took four ingots");
                                h.assertValueEqual(
                                        3, ((Container) cart).countItem(Items.IRON_INGOT), "cart keeps the remainder");
                            }));
                });
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void anOwnerEnderChestIsScopedToTheCompanionOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "ender-owner", 2, 2, 2, true);
        var otherOnline = GameTestSupport.onlinePlayer(h, "ender-other", 4, 2, 2, true);
        CompanionEntity c = CompanionManager.get(h.getLevel().getServer()).summon(ownerOnline.player());
        ownerOnline.player().getEnderChestInventory().setItem(0, new ItemStack(Items.DIAMOND, 3));
        otherOnline.player().getEnderChestInventory().setItem(0, new ItemStack(Items.DIAMOND, 5));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(TakeItemsTask.forEnderChest(matcher("minecraft:diamond"), 2), "take_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "ender take: " + result.status + " " + result.summary);
            h.assertValueEqual(2, c.inventory().countItem(Items.DIAMOND), "companion took two diamonds");
            h.assertValueEqual(
                    1,
                    ownerOnline.player().getEnderChestInventory().countItem(Items.DIAMOND),
                    "owner ender chest drained exactly");
            h.assertValueEqual(
                    5,
                    otherOnline.player().getEnderChestInventory().countItem(Items.DIAMOND),
                    "another owner ender chest untouched");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void storeEverythingInBarrel(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.BARREL);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.ANDESITE, 64));
        c.inventory().addItem(new ItemStack(Items.DIORITE, 10));
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(store(null, Integer.MAX_VALUE, h, 6, 2, 6), "store_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals("stored 64 minecraft:andesite, 10 minecraft:diorite in minecraft:barrel at "
                            + coords(target)),
                    "summary was " + result.summary);
            h.assertTrue(c.inventory().isEmpty(), "the inventory must be empty");
            Container barrel = containerAt(h, 6, 2, 6);
            h.assertTrue(
                    barrel.getItem(0).is(Items.ANDESITE) && barrel.getItem(0).getCount() == 64,
                    "slot 0 was " + barrel.getItem(0));
            h.assertTrue(
                    barrel.getItem(1).is(Items.DIORITE) && barrel.getItem(1).getCount() == 10,
                    "slot 1 was " + barrel.getItem(1));
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void storeByTagInChest(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.WOOL.orange(), 5));
        c.inventory().addItem(new ItemStack(Items.WOOL.cyan(), 3));
        c.inventory().addItem(new ItemStack(Items.GRANITE, 4));
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(store(matcher("#minecraft:wool"), Integer.MAX_VALUE, h, 6, 2, 6), "store_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals("stored 5 minecraft:orange_wool, 3 minecraft:cyan_wool in minecraft:chest at "
                            + coords(target)),
                    "summary was " + result.summary);
            h.assertTrue(c.inventory().countItem(Items.GRANITE) == 4, "granite must stay");
            Container chest = containerAt(h, 6, 2, 6);
            h.assertTrue(
                    chest.getItem(0).is(Items.WOOL.orange()) && chest.getItem(1).is(Items.WOOL.cyan()),
                    "wool must be stored");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void storeFillsDoubleChest(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockState left = Blocks.CHEST
                .defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.NORTH)
                .setValue(ChestBlock.TYPE, ChestType.LEFT);
        h.setBlock(6, 2, 6, left);
        h.setBlock(7, 2, 6, left.setValue(ChestBlock.TYPE, ChestType.RIGHT));
        Container first = containerAt(h, 6, 2, 6);
        fill(first, Items.DIRT, 27);
        Container merged = mergedAt(h, 6, 2, 6);
        h.assertTrue(merged.getContainerSize() == 54, "the chest must be merged, size " + merged.getContainerSize());
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        for (int i = 0; i < 27; i++) {
            c.inventory().addItem(new ItemStack(Items.COBBLED_DEEPSLATE, 64));
        }
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(store(null, Integer.MAX_VALUE, h, 6, 2, 6), "store_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.startsWith("stored 1728 minecraft:cobbled_deepslate"),
                    "summary was " + result.summary);
            h.assertTrue(c.inventory().isEmpty(), "the inventory must be empty");
            int dirtSlots = 0;
            int deepslateSlots = 0;
            for (int slot = 0; slot < 54; slot++) {
                ItemStack stack = merged.getItem(slot);
                if (stack.is(Items.DIRT) && stack.getCount() == 1) {
                    dirtSlots++;
                } else if (stack.is(Items.COBBLED_DEEPSLATE) && stack.getCount() == 64) {
                    deepslateSlots++;
                }
            }
            h.assertTrue(dirtSlots == 27, "dirt slots were " + dirtSlots);
            h.assertTrue(deepslateSlots == 27, "deepslate slots were " + deepslateSlots);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void storePartialWhenFull(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.BARREL);
        Container barrel = containerAt(h, 6, 2, 6);
        fill(barrel, Items.DIRT, 26);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.POLISHED_ANDESITE, 64));
        c.inventory().addItem(new ItemStack(Items.POLISHED_ANDESITE, 64));
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(store(null, Integer.MAX_VALUE, h, 6, 2, 6), "store_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals("stored 64 minecraft:polished_andesite in minecraft:barrel at "
                            + coords(target) + "; the barrel is full"),
                    "summary was " + result.summary);
            h.assertTrue(c.inventory().countItem(Items.POLISHED_ANDESITE) == 64, "one stack must stay");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void storeNothingFitsFails(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.BARREL);
        fill(containerAt(h, 6, 2, 6), Items.DIRT, 27);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.ANDESITE, 1));
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(store(null, Integer.MAX_VALUE, h, 6, 2, 6), "store_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals("the barrel at " + coords(target) + " is full"),
                    "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void storeAtFurnaceFails(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.FURNACE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.DIRT, 1));
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(store(null, Integer.MAX_VALUE, h, 6, 2, 6), "store_items");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "should fail: " + result.status);
        h.assertTrue(
                result.summary.equals("there is no chest, barrel or other storage at " + coords(target)),
                "summary was " + result.summary);
        h.succeed();
    }

    @GameTest
    public void storeNoContainerNearby(GameTestHelper h) {
        // Far below any test structure, so parallel tests cannot put a container within 16 blocks.
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, -60, 2);
        c.inventory().addItem(new ItemStack(Items.DIRT, 1));
        var nearest = ContainerAccess.nearest(h.getLevel(), c.blockPosition(), 16);
        h.assertTrue(nearest.isEmpty(), "found container at " + nearest.orElse(null));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new StoreItemsTask(null, Integer.MAX_VALUE, null), "store_items");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "should fail: " + result.status);
        h.assertTrue(result.summary.equals("no storage container within 16 blocks"), "summary was " + result.summary);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void storeKeepsComponents(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ItemStack named = new ItemStack(Items.IRON_SHOVEL);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("Digger"));
        c.inventory().addItem(named);
        c.inventory().addItem(new ItemStack(Items.IRON_SHOVEL));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(store(matcher("minecraft:iron_shovel"), Integer.MAX_VALUE, h, 6, 2, 6), "store_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            Container chest = containerAt(h, 6, 2, 6);
            ItemStack first = chest.getItem(0);
            ItemStack second = chest.getItem(1);
            h.assertTrue(first.is(Items.IRON_SHOVEL) && second.is(Items.IRON_SHOVEL), "both shovels must be stored");
            h.assertTrue(
                    first.get(DataComponents.CUSTOM_NAME) != null || second.get(DataComponents.CUSTOM_NAME) != null,
                    "the name must survive");
            h.assertTrue(first.getCount() == 1 && second.getCount() == 1, "they must stay separate stacks");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void storeLeavesMainHand(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.BARREL);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new ItemStack(Items.GOLDEN_PICKAXE));
        c.inventory().addItem(new ItemStack(Items.TERRACOTTA, 1));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(store(null, Integer.MAX_VALUE, h, 6, 2, 6), "store_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(c.getMainHandItem().is(Items.GOLDEN_PICKAXE), "the main hand must keep the pickaxe");
            h.assertTrue(c.inventory().isEmpty(), "the terracotta must be stored");
            h.assertTrue(containerAt(h, 6, 2, 6).getItem(0).is(Items.TERRACOTTA), "terracotta in the barrel");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void storeContainerRemovedWhileWalking(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(12, 2, 3, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.DIRT, 1));
        BlockPos target = h.absolutePos(new BlockPos(12, 2, 3));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(store(null, Integer.MAX_VALUE, h, 12, 2, 3), "store_items");
        int[] ticks = {0};
        h.succeedWhen(() -> {
            runner.tick();
            if (++ticks[0] == 3) {
                h.setBlock(12, 2, 3, Blocks.AIR);
            }
            h.assertTrue(ticks[0] >= 4, "waiting for the block change");
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals("there is no chest, barrel or other storage at " + coords(target)),
                    "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void storeStopClosesContainer(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(12, 2, 3, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(12, 2, 3))),
                "first chest should be directly visible");
        c.inventory().addItem(new ItemStack(Items.DIRT, 5));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(store(null, Integer.MAX_VALUE, h, 12, 2, 3), "store_items");
        runner.tick();
        runner.tick();
        runner.tick();
        runner.stop("test");
        h.assertTrue(c.inventory().countItem(Items.DIRT) == 5, "the inventory must be unchanged");
        h.assertTrue(result.cancelled == 1, "one cancel event, got " + result.cancelled);

        BlockPos secondChest = new BlockPos(5, 2, 5);
        h.setBlock(secondChest, Blocks.CHEST);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(secondChest)),
                "second chest should be directly visible");
        runner.start(store(null, Integer.MAX_VALUE, h, 5, 2, 5), "store_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    ChestBlockEntity.getOpenCount(h.getLevel(), h.absolutePos(new BlockPos(5, 2, 5))) == 0,
                    "the lid must be closed");
        });
    }

    /** A chest whose lid cannot open is not a chest the companion may empty. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void blockedLidCannotBeOpened(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        Container chest = containerAt(h, 6, 2, 6);
        chest.setItem(0, new ItemStack(Items.IRON_NUGGET, 20));
        h.setBlock(6, 3, 6, Blocks.STONE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TakeItemsTask(matcher("minecraft:iron_nugget"), 3, target), "take_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status != null, "the task never finished");
            h.assertValueEqual(result.status, TaskStatus.FAILED, "a blocked chest was opened: " + result.summary);
            h.assertTrue(
                    result.summary.contains("locked or blocked"),
                    "the refusal must name the reason, got " + result.summary);
            h.assertValueEqual(chest.getItem(0).getCount(), 20, "items left the blocked chest");
            h.assertValueEqual(c.inventory().countItem(Items.IRON_NUGGET), 0, "the companion took items anyway");
        });
    }

    /** Making room uses the same opening: one unrelated stack moves into a reachable chest and is recorded there. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void makeRoomStoresOneUnrelatedStackAndRecordsIt(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(4, 2, 2, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        var owner = GameTestSupport.mockPlayerAt(h, 6, 2, 2);
        c.setOwner(owner.getUUID());
        for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
            c.inventory().setItem(slot, new ItemStack(Items.DIRT, 64));
        }
        c.inventory().setItem(0, new ItemStack(Items.COBBLESTONE, 64));
        BlockPos chestPos = h.absolutePos(new BlockPos(4, 2, 2));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MakeRoomTask(chestPos, 2, java.util.Set.of("minecraft:cobblestone")), "make_room");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status != null, "room making never finished");
            h.assertTrue(result.status == TaskStatus.SUCCESS, result.status + ": " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.DIRT), 24 * 64, "exactly two dirt stacks moved");
            h.assertValueEqual(c.inventory().countItem(Items.COBBLESTONE), 64, "the kept item stays in the bag");
            h.assertValueEqual(containerAt(h, 4, 2, 2).countItem(Items.DIRT), 2 * 64, "the chest holds them");
            h.assertTrue(result.summary.contains("stored "), "the summary names what moved: " + result.summary);
            h.assertTrue(
                    GameTestSupport.runtime(h)
                            .storage()
                            .find(c, Set.of("minecraft:dirt"), 1, c.level().getGameTime())
                            .stream()
                            .anyMatch(candidate -> candidate.record().key().x() == chestPos.getX()
                                    && candidate.record().key().y() == chestPos.getY()
                                    && candidate.record().key().z() == chestPos.getZ()),
                    "the moved stack must be recorded so the owner can find it");
        });
    }

    /** A refused opening moves nothing and says why, so the caller can try another container. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void makeRoomLeavesALockedChestUntouched(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(4, 2, 2, Blocks.CHEST);
        BlockPos absolute = h.absolutePos(new BlockPos(4, 2, 2));
        ChestBlockEntity chestEntity = (ChestBlockEntity) h.getLevel().getBlockEntity(absolute);
        var registry = h.getLevel().registryAccess();
        net.minecraft.nbt.CompoundTag tag = chestEntity.saveWithFullMetadata(registry);
        net.minecraft.nbt.CompoundTag lockTag = new net.minecraft.nbt.CompoundTag();
        lockTag.putString("items", "minecraft:stick");
        tag.put(LockCode.TAG_LOCK, lockTag);
        chestEntity.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, registry, tag));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(GameTestSupport.mockPlayerAt(h, 6, 2, 2).getUUID());
        for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
            c.inventory().setItem(slot, new ItemStack(Items.DIRT, 64));
        }
        MakeRoomTask task = new MakeRoomTask(absolute, 1, Set.of());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task, "make_room");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status != null, "room making never finished");
            h.assertValueEqual(result.status, TaskStatus.FAILED, "a locked lock was passed: " + result.summary);
            h.assertValueEqual(task.failureKind(), ContainerSession.FailureKind.LOCKED, "the refusal kind");
            h.assertValueEqual(c.inventory().countItem(Items.DIRT), 27 * 64, "nothing left the bag");
            h.assertValueEqual(containerAt(h, 4, 2, 2).countItem(Items.DIRT), 0, "the locked chest was written");
        });
    }

    /** A locked chest refuses like it does for a player: vanilla's own menu check decides. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void lockedChestCannotBeOpened(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        Container chest = containerAt(h, 6, 2, 6);
        chest.setItem(0, new ItemStack(Items.IRON_NUGGET, 20));
        BlockPos absolute = h.absolutePos(new BlockPos(6, 2, 6));
        ChestBlockEntity chestEntity = (ChestBlockEntity) h.getLevel().getBlockEntity(absolute);
        var registry = h.getLevel().registryAccess();
        net.minecraft.nbt.CompoundTag tag = chestEntity.saveWithFullMetadata(registry);
        net.minecraft.nbt.CompoundTag lockTag = new net.minecraft.nbt.CompoundTag();
        lockTag.putString("items", "minecraft:stick");
        tag.put(LockCode.TAG_LOCK, lockTag);
        chestEntity.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, registry, tag));
        h.assertValueEqual(chest.getItem(0).getCount(), 20, "locking the chest must not touch its items");
        h.assertTrue(
                !chestEntity.canOpen(GameTestSupport.mockPlayerAt(h, 5, 2, 5)),
                "the loaded lock does not refuse the fake player");
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TakeItemsTask(matcher("minecraft:iron_nugget"), 3, absolute), "take_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status != null, "the task never finished");
            h.assertValueEqual(result.status, TaskStatus.FAILED, "a locked chest was opened: " + result.summary);
            h.assertTrue(
                    result.summary.contains("locked or blocked"),
                    "the refusal must name the reason, got " + result.summary);
            h.assertValueEqual(chest.getItem(0).getCount(), 20, "items left the locked chest");
            h.assertValueEqual(c.inventory().countItem(Items.IRON_NUGGET), 0, "the companion took items anyway");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void takeExactAmount(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        Container chest = containerAt(h, 6, 2, 6);
        chest.setItem(0, new ItemStack(Items.IRON_NUGGET, 20));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TakeItemsTask(matcher("minecraft:iron_nugget"), 12, target), "take_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals("took 12 minecraft:iron_nugget from minecraft:chest at " + coords(target)),
                    "summary was " + result.summary);
            h.assertTrue(c.inventory().countItem(Items.IRON_NUGGET) == 12, "must take 12");
            h.assertTrue(
                    chest.getItem(0).getCount() == 8,
                    "8 must stay, have " + chest.getItem(0).getCount());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void takeOnlyWhatIsThere(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        Container chest = containerAt(h, 6, 2, 6);
        chest.setItem(0, new ItemStack(Items.GOLD_NUGGET, 5));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TakeItemsTask(matcher("minecraft:gold_nugget"), 12, target), "take_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals("took only 5 of 12 minecraft:gold_nugget from minecraft:chest at "
                            + coords(target) + " (that was all it had)"),
                    "summary was " + result.summary);
            h.assertTrue(c.inventory().countItem(Items.GOLD_NUGGET) == 5, "must take 5");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void takeFindsChestWithItem(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(5, 2, 5, Blocks.CHEST);
        h.setBlock(12, 2, 6, Blocks.CHEST);
        containerAt(h, 12, 2, 6).setItem(0, new ItemStack(Items.LAPIS_LAZULI, 3));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos far = h.absolutePos(new BlockPos(12, 2, 6));
        h.assertTrue(GameTestSupport.observeVisible(h, c, far), "the chest with lapis should be directly visible");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TakeItemsTask(matcher("minecraft:lapis_lazuli"), 3, null), "take_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals("took 3 minecraft:lapis_lazuli from minecraft:chest at " + coords(far)),
                    "summary was " + result.summary);
            h.assertTrue(c.inventory().countItem(Items.LAPIS_LAZULI) == 3, "must take 3");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void takeWithFullInventory(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        containerAt(h, 6, 2, 6).setItem(0, new ItemStack(Items.AMETHYST_SHARD, 1));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        for (int i = 0; i < 27; i++) {
            c.inventory().addItem(new ItemStack(Items.STONE, 64));
        }
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TakeItemsTask(matcher("minecraft:amethyst_shard"), 1, target), "take_items");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "should fail: " + result.status + " " + result.summary);
        h.assertTrue(result.summary.equals("my inventory is full"), "summary was " + result.summary);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void takeMissingItemFails(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        containerAt(h, 6, 2, 6).setItem(0, new ItemStack(Items.DIRT, 1));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TakeItemsTask(matcher("minecraft:quartz"), 1, target), "take_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals("the chest at " + coords(target) + " has no minecraft:quartz"),
                    "summary was " + result.summary);
        });
    }

    /**
     * "Bring me an ender pearl" in a house with ten chests the companion never opened: it looks through them, finds the
     * pearl in the last one and takes it from that chest, instead of answering that it would have to hunt endermen.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400, environment = "friendai-gametest:storage_tour")
    public void anObtainLooksThroughTheChestsBeforeGoingOut(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        // A room of ten chests around the companion, three apart so no two pair into a double chest.
        BlockPos[] chests = {
            new BlockPos(3, 2, 4),
            new BlockPos(6, 2, 4),
            new BlockPos(9, 2, 4),
            new BlockPos(12, 2, 4),
            new BlockPos(3, 2, 8),
            new BlockPos(13, 2, 8),
            new BlockPos(3, 2, 12),
            new BlockPos(6, 2, 12),
            new BlockPos(9, 2, 12),
            new BlockPos(12, 2, 12)
        };
        for (int i = 0; i < chests.length; i++) {
            h.setBlock(chests[i], Blocks.CHEST);
            containerAt(h, chests[i].getX(), 2, chests[i].getZ()).setItem(0, new ItemStack(Items.COBBLESTONE, 8 + i));
        }
        Container holder = containerAt(h, chests[9].getX(), 2, chests[9].getZ());
        holder.setItem(5, new ItemStack(Items.ENDER_PEARL, 1));
        holder.setChanged();
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 8);
        c.setOwner(UUID.randomUUID());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new ObtainTask("minecraft:ender_pearl", 1, true, false, new MinecraftObtainSubtaskFactory()),
                "obtain_item");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.ENDER_PEARL), 1, "pearls carried");
            h.assertValueEqual(holder.countItem(Items.ENDER_PEARL), 0, "the pearl left the chest that held it");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void craftsEyesOfEnderFromRealBlazeRodAndPearls(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        c.setOwner(UUID.randomUUID());
        c.inventory().addItem(new ItemStack(Items.BLAZE_ROD, 1));
        c.inventory().addItem(new ItemStack(Items.ENDER_PEARL, 2));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new ObtainTask("minecraft:ender_eye", 2, true, false, new MinecraftObtainSubtaskFactory()),
                "obtain_item");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.ENDER_EYE), 2, "two eyes crafted");
            h.assertValueEqual(c.inventory().countItem(Items.BLAZE_ROD), 0, "the rod was consumed");
            h.assertValueEqual(c.inventory().countItem(Items.ENDER_PEARL), 0, "the pearls were consumed");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200, environment = "friendai-gametest:storage_tour")
    public void obtainsEyesOfEnderFromChestIngredients(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        Container chest = containerAt(h, 6, 2, 6);
        chest.setItem(0, new ItemStack(Items.BLAZE_ROD, 1));
        chest.setItem(1, new ItemStack(Items.ENDER_PEARL, 2));
        chest.setChanged();
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 6);
        c.setOwner(UUID.randomUUID());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new ObtainTask("minecraft:ender_eye", 2, true, false, new MinecraftObtainSubtaskFactory()),
                "obtain_item");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.ENDER_EYE), 2, "two eyes crafted");
            h.assertValueEqual(chest.countItem(Items.BLAZE_ROD), 0, "rod left the chest");
            h.assertValueEqual(chest.countItem(Items.ENDER_PEARL), 0, "pearls left the chest");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void dropIndexKnowsRealEyeOfEnderMobSources(GameTestHelper h) {
        var index = dev.friendai.features.acquisition.minecraft.search.DropIndex.of(h.getLevel());
        h.assertTrue(
                index.mobDrops("minecraft:enderman").contains("minecraft:ender_pearl"),
                "enderman drops should include ender pearl: " + index.mobDrops("minecraft:enderman"));
        h.assertTrue(
                index.mobDrops("minecraft:blaze").contains("minecraft:blaze_rod"),
                "blaze drops should include blaze rod: " + index.mobDrops("minecraft:blaze"));
        h.succeed();
    }

    /**
     * "Bring me eyes of ender" with an empty bag: the companion kills real endermen and a real blaze, keeps hunting
     * through unlucky kills that drop no pearl, and crafts the eyes from what it actually picked up.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 6000)
    public void obtainsEyesOfEnderByHuntingRealMobs(GameTestHelper h) {
        GameTestSupport.platformAt(h, -80, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, -79, 4);
        c.setOwner(UUID.randomUUID());
        c.inventory().addItem(new ItemStack(Items.IRON_SWORD));
        h.spawnWithNoFreeWill(EntityTypes.BLAZE, 10, -79, 4);
        h.spawnWithNoFreeWill(EntityTypes.ENDERMAN, 4, -79, 10);
        h.spawnWithNoFreeWill(EntityTypes.ENDERMAN, 10, -79, 10);
        BlockPos[] spawns = {new BlockPos(12, -79, 12), new BlockPos(3, -79, 12), new BlockPos(12, -79, 3)};
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new ObtainTask("minecraft:ender_eye", 2, false, false, new MinecraftObtainSubtaskFactory()),
                "obtain_item");
        int[] spawned = {0};
        int[] ticks = {0};
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == TaskStatus.FAILED) h.fail("obtain failed: " + result.summary);
            if (result.status == TaskStatus.SUCCESS) {
                h.assertValueEqual(c.inventory().countItem(Items.ENDER_EYE), 2, "two eyes crafted");
                h.assertValueEqual(c.inventory().countItem(Items.BLAZE_ROD), 0, "the real blaze rod was consumed");
                h.assertValueEqual(c.inventory().countItem(Items.ENDER_PEARL), 0, "the real pearls were consumed");
                return;
            }
            // Endermen drop pearls only half the time: keep a supply coming until the crafting materials are real.
            if (++ticks[0] % 30 == 0 && spawned[0] < 24 && c.inventory().countItem(Items.ENDER_PEARL) < 2) {
                BlockPos at = spawns[spawned[0]++ % spawns.length];
                h.spawnWithNoFreeWill(EntityTypes.ENDERMAN, at.getX(), at.getY(), at.getZ());
            }
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void huntingAnAbsentMobFailsHonestly(GameTestHelper h) {
        GameTestSupport.platformAt(h, -60, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, -59, 2);
        c.setOwner(UUID.randomUUID());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new ObtainTask("minecraft:ender_pearl", 1, false, false, new MinecraftObtainSubtaskFactory()),
                "obtain_item");
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == TaskStatus.RUNNING) return;
            h.assertTrue(result.status == TaskStatus.FAILED, "status " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.startsWith("can't get 1 minecraft:ender_pearl here: missing:"),
                    "summary was " + result.summary);
            h.assertTrue(result.summary.endsWith("(exploring is off)"), "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void movesItemsOnlyFromTheIndicatedChest(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        h.setBlock(10, 2, 6, Blocks.CHEST);
        h.setBlock(6, 2, 10, Blocks.CHEST);
        Container source = containerAt(h, 6, 2, 6);
        Container other = containerAt(h, 10, 2, 6);
        Container target = containerAt(h, 6, 2, 10);
        source.setItem(0, new ItemStack(Items.IRON_INGOT, 8));
        other.setItem(0, new ItemStack(Items.IRON_INGOT, 8));
        source.setChanged();
        other.setChanged();
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        c.setOwner(UUID.randomUUID());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new MoveItemsTask(
                        matcher("minecraft:iron_ingot"),
                        3,
                        h.absolutePos(new BlockPos(6, 2, 6)),
                        h.absolutePos(new BlockPos(6, 2, 10))),
                "move_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + " " + result.summary);
            h.assertValueEqual(source.countItem(Items.IRON_INGOT), 5, "indicated source lost exactly three");
            h.assertValueEqual(target.countItem(Items.IRON_INGOT), 3, "indicated target gained exactly three");
            h.assertValueEqual(other.countItem(Items.IRON_INGOT), 8, "the nearby other chest was untouched");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200, environment = "friendai-gametest:storage_tour")
    public void obtainChecksChestBeforeCrafting(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        Container chest = containerAt(h, 6, 2, 6);
        chest.setItem(0, new ItemStack(Items.OAK_PLANKS, 4));
        chest.setChanged();
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 6);
        c.setOwner(UUID.randomUUID());
        c.inventory().addItem(new ItemStack(Items.OAK_LOG));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new ObtainTask("minecraft:oak_planks", 4, true, false, new MinecraftObtainSubtaskFactory()),
                "obtain_item");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.OAK_LOG), 1, "log preserved");
            h.assertValueEqual(chest.countItem(Items.OAK_PLANKS), 0, "planks taken from chest");
            h.assertValueEqual(c.inventory().countItem(Items.OAK_PLANKS), 4, "planks carried");
        });
    }

    /**
     * For five minutes after the companion opened a chest it still sees what the owner puts in; past that window what
     * it remembers is a hint that may have changed, and something new is not seen until it looks again.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600, environment = "friendai-gametest:storage_live")
    public void aChestStaysInViewForAWhileAfterOpening(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        Container chest = containerAt(h, 6, 2, 6);
        chest.setItem(0, new ItemStack(Items.DIRT, 3));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(UUID.randomUUID());
        var tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new CheckContainerTask(h.absolutePos(new BlockPos(6, 2, 6))), "check_container");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not opened yet: " + result.status);
            // The owner drops a pearl in right after the companion looked.
            chest.setItem(5, new ItemStack(Items.ENDER_PEARL, 1));
            chest.setChanged();
            String pearl = find(tools, "minecraft:ender_pearl");
            h.assertTrue(pearl.contains("1 in a chest") && pearl.contains("verified now"), "live view: " + pearl);

            long now = h.getLevel().getServer().overworld().getGameTime();
            if (now <= ContainerFreshness.LIVE_TICKS) return; // too young a world to age a record past the window
            var book = new TaskContext(c, h.getLevel()).ownerKnowledge();
            var record = book.containerObservations().getFirst();
            book.recordContainer(new ResourceKnowledge.ContainerObservation(
                    record.location(), record.items(), 0, record.kind(), record.slotsUsed(), record.slotsTotal()));
            chest.setItem(6, new ItemStack(Items.DIAMOND, 1));
            chest.setChanged();
            String diamond = find(tools, "minecraft:diamond");
            h.assertTrue(diamond.startsWith("I have no record"), "past the window a new item is not seen: " + diamond);
            String remembered = find(tools, "minecraft:ender_pearl");
            h.assertTrue(remembered.contains("may have changed"), "the pearl is only remembered now: " + remembered);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void liveViewDoesNotReadAfterProtectionIsApplied(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        Container chest = containerAt(h, 6, 2, 6);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        c.setOwner(UUID.randomUUID());
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new CheckContainerTask(target), "check_container");
        var tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not opened yet: " + result.status);
            c.hands().overrideProtection(target::equals);
            chest.setItem(0, new ItemStack(Items.DIAMOND));
            String answer = find(tools, "minecraft:diamond");
            h.assertTrue(answer.startsWith("I have no record"), "protected contents leaked: " + answer);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void liveViewDoesNotReadAfterChestIsLocked(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        c.setOwner(UUID.randomUUID());
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new CheckContainerTask(target), "check_container");
        var tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not opened yet: " + result.status);
            ChestBlockEntity chest = (ChestBlockEntity) h.getLevel().getBlockEntity(target);
            chest.setItem(0, new ItemStack(Items.DIAMOND));
            var registry = h.getLevel().registryAccess();
            var tag = chest.saveWithFullMetadata(registry);
            var lockTag = new net.minecraft.nbt.CompoundTag();
            lockTag.putString("items", "minecraft:stick");
            tag.put(LockCode.TAG_LOCK, lockTag);
            chest.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, registry, tag));
            String answer = find(tools, "minecraft:diamond");
            h.assertTrue(answer.startsWith("I have no record"), "locked contents leaked: " + answer);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void liveViewDoesNotActivateTrappedChest(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(6, 2, 6, Blocks.TRAPPED_CHEST);
        BlockPos pos = h.absolutePos(new BlockPos(6, 2, 6));
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        companion.setOwner(UUID.randomUUID());
        Container chest = containerAt(h, 6, 2, 6);
        // Prime a prior authorized observation without a real open that would schedule its own recheck.
        ContainerAccess.recordContents(new TaskContext(companion, h.getLevel()), pos, chest);
        chest.setItem(0, new ItemStack(Items.DIAMOND));
        var tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        String answer = find(tools, "minecraft:diamond");
        h.assertTrue(answer.contains("verified now"), "the live view must re-read and say so: " + answer);
        h.assertFalse(
                h.getLevel().getBlockTicks().hasScheduledTick(pos, Blocks.TRAPPED_CHEST),
                "a read-only refresh must not open the trapped chest");
        h.succeed();
    }

    /**
     * Stock re-read by the query is verified and stock seen elsewhere is only remembered, however recent the
     * sighting; an authorized look that finds the remembered container empty updates it.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void findStoredItemSeparatesVerifiedAndRememberedStock(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.BARREL);
        BlockPos barrelPos = h.absolutePos(new BlockPos(6, 2, 6));
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Container barrel = containerAt(h, 6, 2, 6);
        barrel.setItem(0, new ItemStack(Items.IRON_INGOT, 12));
        barrel.setChanged();
        ContainerAccess.recordContents(new TaskContext(companion, h.getLevel()), barrelPos, barrel);
        // A container seen in another dimension is never re-read here, so its recent sighting is still only remembered.
        ResourceKnowledge book =
                GameTestSupport.runtime(h.getLevel().getServer()).knowledge().book(owner);
        ResourceObservation.Location away = new ResourceObservation.Location("minecraft:the_nether", new Pos(2, 64, 6));
        book.recordContainer(
                new ResourceKnowledge.ContainerObservation(away, Map.of("minecraft:iron_ingot", 8), 0, "chest", 1, 27));
        var tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        String answer = find(tools, "minecraft:iron_ingot");
        h.assertTrue(answer.startsWith("12 minecraft:iron_ingot verified and 8 remembered: "), answer);
        // Looking inside and finding it empty updates the record, so the eight are no longer promised.
        book.recordContainer(new ResourceKnowledge.ContainerObservation(away, Map.of(), 1, "chest", 0, 27));
        String updated = find(tools, "minecraft:iron_ingot");
        h.assertFalse(updated.contains("8 remembered"), updated);
        h.assertTrue(updated.startsWith("12 minecraft:iron_ingot verified: "), updated);
        h.succeed();
    }

    private static String find(dev.friendai.execution.tool.ToolExecutor tools, String item) {
        String json = "{\"item\":\"" + item + "\"}";
        return tools.execute(new dev.friendai.agent.llm.model.ToolCall(
                        "storage-test",
                        "find_stored_item",
                        com.google.gson.JsonParser.parseString(json).getAsJsonObject(),
                        json,
                        null))
                .content();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void checkListsContents(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.BARREL);
        Container barrel = containerAt(h, 6, 2, 6);
        barrel.setItem(0, new ItemStack(Items.COBBLESTONE, 64));
        barrel.setItem(3, new ItemStack(Items.IRON_INGOT, 12));
        barrel.setItem(4, new ItemStack(Items.COBBLESTONE, 20));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new CheckContainerTask(target), "check_container");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals("minecraft:barrel at " + coords(target)
                            + " holds: cobblestone×84, iron_ingot×12 (3 of 27 slots used)"),
                    "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void checkEmpty(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new CheckContainerTask(target), "check_container");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals("minecraft:chest at " + coords(target) + " is empty"),
                    "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void checkManyKinds(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        Container chest = containerAt(h, 6, 2, 6);
        net.minecraft.world.item.Item[] items = {
            Items.COBBLESTONE,
            Items.DIRT,
            Items.GRANITE,
            Items.DIORITE,
            Items.ANDESITE,
            Items.STONE,
            Items.OAK_LOG,
            Items.BIRCH_LOG,
            Items.SAND,
            Items.GRAVEL,
            Items.COAL,
            Items.IRON_INGOT,
            Items.GOLD_INGOT,
            Items.COPPER_INGOT,
            Items.DIAMOND,
            Items.EMERALD,
            Items.REDSTONE,
            Items.LAPIS_LAZULI,
            Items.QUARTZ,
            Items.CLAY_BALL,
            Items.BRICK,
            Items.FLINT
        };
        for (int i = 0; i < items.length; i++) {
            chest.setItem(i, new ItemStack(items[i], 1));
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new CheckContainerTask(target), "check_container");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.endsWith("… and 2 more kinds (22 of 27 slots used)"),
                    "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void checkStopClosesContainer(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(5, 2, 5, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(5, 2, 5));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new CheckContainerTask(target), "check_container");
        boolean[] opened = {false};
        boolean[] stopped = {false};
        h.succeedWhen(() -> {
            if (!stopped[0]) {
                runner.tick();
                if (ChestBlockEntity.getOpenCount(h.getLevel(), target) > 0) {
                    opened[0] = true;
                    runner.stop("test");
                    stopped[0] = true;
                }
            }
            h.assertTrue(opened[0] && stopped[0], "waiting for the lid to open");
            h.assertTrue(
                    ChestBlockEntity.getOpenCount(h.getLevel(), target) == 0,
                    "the lid must close on stop, openers " + ChestBlockEntity.getOpenCount(h.getLevel(), target));
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void containerSessionClosesWhenWorkThrows(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 5);
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        ContainerSession session =
                new ContainerSession(target, null, false, () -> "no container", ignored -> "container disappeared");
        TaskContext context = new TaskContext(c, h.getLevel());
        boolean threw = false;
        try {
            session.tick(context, (taskContext, position, container) -> {
                throw new IllegalStateException("work failed");
            });
        } catch (IllegalStateException expected) {
            threw = true;
        }
        h.assertTrue(threw, "the container work callback must run and throw");
        h.assertTrue(
                ChestBlockEntity.getOpenCount(h.getLevel(), target) == 0,
                "the lid must close after work throws, openers " + ChestBlockEntity.getOpenCount(h.getLevel(), target));
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void checkContainerRecordsContents(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        Container chest = containerAt(h, 6, 2, 6);
        chest.setItem(0, new ItemStack(Items.IRON_INGOT, 5));
        chest.setItem(1, new ItemStack(Items.STONE, 2));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new CheckContainerTask(h.absolutePos(new BlockPos(6, 2, 6))), "check_container");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            var stored = GameTestSupport.runtime(h)
                    .storage()
                    .find(c, Set.of("minecraft:iron_ingot"), 1, c.level().getGameTime());
            h.assertTrue(stored.size() == 1 && stored.getFirst().count() == 5, "index was " + stored);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void brokenContainerIsForgotten(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        Result check = new Result();
        Result take = new Result();
        ExecutionCoordinator checkRunner = runner(c, check);
        ExecutionCoordinator takeRunner = runner(c, take);
        checkRunner.start(new CheckContainerTask(h.absolutePos(new BlockPos(6, 2, 6))), "check_container");
        int[] phase = {0};
        h.succeedWhen(() -> {
            if (phase[0] == 0) {
                checkRunner.tick();
                h.assertTrue(check.status == TaskStatus.SUCCESS, "not finished: " + check.status + " " + check.summary);
                h.setBlock(6, 2, 6, Blocks.AIR);
                takeRunner.start(
                        new TakeItemsTask(matcher("minecraft:iron_ingot"), 1, h.absolutePos(new BlockPos(6, 2, 6))),
                        "take_items");
                phase[0] = 1;
                return;
            }
            takeRunner.tick();
            h.assertTrue(take.status == TaskStatus.FAILED, "not failed: " + take.status + " " + take.summary);
            h.assertTrue(
                    GameTestSupport.runtime(h)
                            .storage()
                            .find(
                                    c,
                                    Set.of("minecraft:iron_ingot"),
                                    1,
                                    c.level().getGameTime())
                            .isEmpty(),
                    "the record must be forgotten");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void tagQueryFindsRecordedPlanks(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        containerAt(h, 6, 2, 6).setItem(0, new ItemStack(Items.OAK_PLANKS, 8));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new CheckContainerTask(h.absolutePos(new BlockPos(6, 2, 6))), "check_container");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            var ids = GameTestSupport.runtime(h).storage().itemIds("#minecraft:planks");
            var stored = GameTestSupport.runtime(h)
                    .storage()
                    .find(c, ids, 1, c.level().getGameTime());
            h.assertTrue(stored.size() == 1 && stored.getFirst().count() == 8, "index was " + stored);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void takeWithoutCoordinatesFindsRecordedChest(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(12, 2, 3, Blocks.CHEST);
        containerAt(h, 12, 2, 3).setItem(0, new ItemStack(Items.IRON_INGOT, 10));
        h.setBlock(3, 2, 6, Blocks.CHEST);
        containerAt(h, 3, 2, 6).setItem(0, new ItemStack(Items.STONE, 10));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        Result check = new Result();
        Result take = new Result();
        ExecutionCoordinator checkRunner = runner(c, check);
        ExecutionCoordinator takeRunner = runner(c, take);
        checkRunner.start(new CheckContainerTask(h.absolutePos(new BlockPos(12, 2, 3))), "check_container");
        int[] phase = {0};
        h.succeedWhen(() -> {
            if (phase[0] == 0) {
                checkRunner.tick();
                h.assertTrue(check.status == TaskStatus.SUCCESS, "not finished: " + check.status + " " + check.summary);
                takeRunner.start(new TakeItemsTask(matcher("minecraft:iron_ingot"), 4, null), "take_items");
                phase[0] = 1;
                return;
            }
            takeRunner.tick();
            h.assertTrue(take.status == TaskStatus.SUCCESS, "not finished: " + take.status + " " + take.summary);
            h.assertTrue(c.inventory().countItem(Items.IRON_INGOT) == 4, "iron must come from the far chest");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void takeRevalidatesAStaleRecord(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(12, 2, 3, Blocks.CHEST);
        containerAt(h, 12, 2, 3).setItem(0, new ItemStack(Items.IRON_INGOT, 10));
        h.setBlock(3, 2, 6, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        Result check = new Result();
        Result take = new Result();
        ExecutionCoordinator checkRunner = runner(c, check);
        ExecutionCoordinator takeRunner = runner(c, take);
        checkRunner.start(new CheckContainerTask(h.absolutePos(new BlockPos(12, 2, 3))), "check_container");
        int[] phase = {0};
        h.succeedWhen(() -> {
            if (phase[0] == 0) {
                checkRunner.tick();
                h.assertTrue(check.status == TaskStatus.SUCCESS, "not finished: " + check.status + " " + check.summary);
                containerAt(h, 12, 2, 3).setItem(0, ItemStack.EMPTY);
                takeRunner.start(new TakeItemsTask(matcher("minecraft:iron_ingot"), 4, null), "take_items");
                phase[0] = 1;
                return;
            }
            takeRunner.tick();
            h.assertTrue(take.status == TaskStatus.FAILED, "not failed: " + take.status + " " + take.summary);
            h.assertTrue(
                    take.summary.contains(coords(h.absolutePos(new BlockPos(12, 2, 3)))),
                    "the recorded far chest must be rechecked: " + take.summary);
            h.assertTrue(
                    GameTestSupport.runtime(h)
                            .storage()
                            .find(
                                    c,
                                    Set.of("minecraft:iron_ingot"),
                                    1,
                                    c.level().getGameTime())
                            .isEmpty(),
                    "the emptied record must be refreshed");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void storeWithoutCoordinatesUsesRecordedFreeChest(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(12, 2, 3, Blocks.CHEST);
        h.setBlock(3, 2, 6, Blocks.CHEST);
        fill(containerAt(h, 3, 2, 6), Items.DIRT, 27);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        c.inventory().addItem(new ItemStack(Items.ANDESITE, 4));
        Result check = new Result();
        Result store = new Result();
        ExecutionCoordinator checkRunner = runner(c, check);
        ExecutionCoordinator storeRunner = runner(c, store);
        checkRunner.start(new CheckContainerTask(h.absolutePos(new BlockPos(12, 2, 3))), "check_container");
        int[] phase = {0};
        h.succeedWhen(() -> {
            if (phase[0] == 0) {
                checkRunner.tick();
                h.assertTrue(check.status == TaskStatus.SUCCESS, "not finished: " + check.status + " " + check.summary);
                storeRunner.start(new StoreItemsTask(null, Integer.MAX_VALUE, null), "store_items");
                phase[0] = 1;
                return;
            }
            storeRunner.tick();
            h.assertTrue(store.status == TaskStatus.SUCCESS, "not finished: " + store.status + " " + store.summary);
            h.assertTrue(
                    containerAt(h, 12, 2, 3).getItem(0).is(Items.ANDESITE),
                    "the andesite must go to the recorded empty chest, not the full near one");
            h.assertTrue(
                    containerAt(h, 3, 2, 6).getItem(0).is(Items.DIRT), "the full unrecorded chest stays untouched");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void storeWithoutCoordinatesOpensALegacyFullChestAndMovesOn(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(4, 2, 4, Blocks.CHEST);
        h.setBlock(12, 2, 12, Blocks.CHEST);
        fillFull(containerAt(h, 4, 2, 4), Items.DIRT, 27);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        c.inventory().addItem(new ItemStack(Items.ANDESITE, 4));
        // Records written before slot counts were persisted: the near chest is a hint, not a claim about room.
        recordLegacyContainer(h, c, 4, 2, 4, Map.of("minecraft:dirt", 27 * 64));
        recordLegacyContainer(h, c, 12, 2, 12, Map.of());
        Result store = new Result();
        ExecutionCoordinator runner = runner(c, store);
        runner.start(new StoreItemsTask(null, Integer.MAX_VALUE, null), "store_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(store.status == TaskStatus.SUCCESS, "not finished: " + store.status + " " + store.summary);
            h.assertValueEqual(containerAt(h, 12, 2, 12).countItem(Items.ANDESITE), 4, "the second chest took it");
            h.assertValueEqual(containerAt(h, 4, 2, 4).countItem(Items.DIRT), 27 * 64, "the full chest is untouched");
            h.assertValueEqual(
                    observationAt(h, c, 4, 2, 4).slotsTotal(),
                    27,
                    "opening the legacy record confirmed the real capacity");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aFullChestTakesTheItemThroughItsPartialStack(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        Container chest = containerAt(h, 6, 2, 6);
        fillFull(chest, Items.DIRT, 26);
        chest.setItem(26, new ItemStack(Items.DIRT, 10));
        chest.setChanged();
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        c.inventory().addItem(new ItemStack(Items.DIRT, 5));
        recordContainer(h, c, 6, 2, 6);
        Result store = new Result();
        ExecutionCoordinator runner = runner(c, store);
        runner.start(new StoreItemsTask(null, Integer.MAX_VALUE, null), "store_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(store.status == TaskStatus.SUCCESS, "not finished: " + store.status + " " + store.summary);
            h.assertValueEqual(
                    containerAt(h, 6, 2, 6).countItem(Items.DIRT), 26 * 64 + 15, "the partial stack took the five");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void componentsThatPreventMergingSendTheItemToTheNextChest(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(4, 2, 4, Blocks.CHEST);
        h.setBlock(12, 2, 12, Blocks.CHEST);
        Container keepsakes = containerAt(h, 4, 2, 4);
        fillFull(keepsakes, Items.DIRT, 26);
        ItemStack named = new ItemStack(Items.DIRT, 10);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("keepsake"));
        keepsakes.setItem(26, named);
        keepsakes.setChanged();
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        c.inventory().addItem(new ItemStack(Items.DIRT, 5));
        recordContainer(h, c, 4, 2, 4);
        recordLegacyContainer(h, c, 12, 2, 12, Map.of());
        Result store = new Result();
        ExecutionCoordinator runner = runner(c, store);
        runner.start(new StoreItemsTask(null, Integer.MAX_VALUE, null), "store_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(store.status == TaskStatus.SUCCESS, "not finished: " + store.status + " " + store.summary);
            h.assertValueEqual(
                    containerAt(h, 4, 2, 4).countItem(Items.DIRT),
                    26 * 64 + 10,
                    "the named stack must not swallow plain dirt");
            h.assertValueEqual(containerAt(h, 12, 2, 12).countItem(Items.DIRT), 5, "the next chest took the five");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void moveItemsMovesExactCount(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(3, 2, 3, Blocks.CHEST);
        containerAt(h, 3, 2, 3).setItem(0, new ItemStack(Items.IRON_INGOT, 10));
        h.setBlock(12, 2, 12, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 6, 2, 6);
        c.setOwner(java.util.UUID.randomUUID());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new MoveItemsTask(
                        matcher("minecraft:iron_ingot"),
                        7,
                        h.absolutePos(new BlockPos(3, 2, 3)),
                        h.absolutePos(new BlockPos(12, 2, 12))),
                "move_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(containerAt(h, 3, 2, 3).getItem(0).getCount() == 3, "source must keep 3");
            h.assertTrue(containerAt(h, 12, 2, 12).getItem(0).getCount() == 7, "target must hold 7");
            var runtime = GameTestSupport.runtime(h);
            h.assertTrue(
                    runtime.storage()
                                    .find(
                                            c,
                                            Set.of("minecraft:iron_ingot"),
                                            1,
                                            c.level().getGameTime())
                                    .size()
                            == 2,
                    "both records must be updated");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void aSingleChestIsNotMergedIntoAnAdjacentDoubleChest(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockState left = Blocks.CHEST
                .defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.NORTH)
                .setValue(ChestBlock.TYPE, ChestType.LEFT);
        h.setBlock(3, 2, 3, left);
        h.setBlock(4, 2, 3, left.setValue(ChestBlock.TYPE, ChestType.RIGHT));
        h.setBlock(5, 2, 3, left.setValue(ChestBlock.TYPE, ChestType.SINGLE));
        BlockPos single = h.absolutePos(new BlockPos(5, 2, 3));
        BlockPos merged = h.absolutePos(new BlockPos(4, 2, 3));
        h.assertTrue(
                ContainerAccess.canonicalChest(h.getLevel(), single).equals(single),
                "a single chest must keep its own position");
        h.assertTrue(
                ContainerAccess.canonicalChest(h.getLevel(), merged).equals(h.absolutePos(new BlockPos(3, 2, 3))),
                "a merged chest must use the lower half");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void moveItemsReturnsLeftoversToSource(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(3, 2, 3, Blocks.CHEST);
        containerAt(h, 3, 2, 3).setItem(0, new ItemStack(Items.IRON_INGOT, 10));
        h.setBlock(12, 2, 12, Blocks.CHEST);
        fill(containerAt(h, 12, 2, 12), Items.DIRT, 27);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 6, 2, 6);
        c.setOwner(java.util.UUID.randomUUID());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new MoveItemsTask(
                        matcher("minecraft:iron_ingot"),
                        7,
                        h.absolutePos(new BlockPos(3, 2, 3)),
                        h.absolutePos(new BlockPos(12, 2, 12))),
                "move_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertTrue(containerAt(h, 3, 2, 3).getItem(0).getCount() == 10, "the source must get every item back");
            h.assertTrue(
                    result.summary.contains("went back to the source"),
                    "the summary must name the returned items: " + result.summary);
            h.assertTrue(result.summary.contains("7"), "the summary must name the count: " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void aTaggedTransferMovesTheWithdrawnPlanksAndKeepsTheCompanionsOwn(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(3, 2, 3, Blocks.CHEST);
        containerAt(h, 3, 2, 3).setItem(0, new ItemStack(Items.BIRCH_PLANKS, 6));
        h.setBlock(12, 2, 12, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 6, 2, 6);
        c.setOwner(java.util.UUID.randomUUID());
        c.inventory().addItem(new ItemStack(Items.OAK_PLANKS, 4));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new MoveItemsTask(
                        matcher("#minecraft:planks"),
                        3,
                        h.absolutePos(new BlockPos(3, 2, 3)),
                        h.absolutePos(new BlockPos(12, 2, 12))),
                "move_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(containerAt(h, 12, 2, 12).countItem(Items.BIRCH_PLANKS), 3, "the withdrawn birch");
            h.assertValueEqual(containerAt(h, 12, 2, 12).countItem(Items.OAK_PLANKS), 0, "the target must hold no oak");
            h.assertValueEqual(c.inventory().countItem(Items.OAK_PLANKS), 4, "the companion's own oak stays carried");
            h.assertValueEqual(c.inventory().countItem(Items.BIRCH_PLANKS), 0, "the withdrawal must be delivered");
            h.assertValueEqual(containerAt(h, 3, 2, 3).countItem(Items.BIRCH_PLANKS), 3, "the source keeps the rest");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void aPartialDestinationFailsAndNamesWhereEveryItemWent(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(3, 2, 3, Blocks.CHEST);
        containerAt(h, 3, 2, 3).setItem(0, new ItemStack(Items.IRON_INGOT, 35));
        containerAt(h, 3, 2, 3).setItem(1, new ItemStack(Items.IRON_INGOT, 35));
        h.setBlock(12, 2, 12, Blocks.CHEST);
        fill(containerAt(h, 12, 2, 12), Items.DIRT, 26);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 6, 2, 6);
        c.setOwner(java.util.UUID.randomUUID());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new MoveItemsTask(
                        matcher("minecraft:iron_ingot"),
                        70,
                        h.absolutePos(new BlockPos(3, 2, 3)),
                        h.absolutePos(new BlockPos(12, 2, 12))),
                "move_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertValueEqual(containerAt(h, 12, 2, 12).countItem(Items.IRON_INGOT), 64, "the one free slot");
            h.assertValueEqual(containerAt(h, 3, 2, 3).countItem(Items.IRON_INGOT), 6, "the source gets the rest back");
            h.assertValueEqual(c.inventory().countItem(Items.IRON_INGOT), 0, "nothing may stay unaccounted");
            h.assertTrue(
                    result.summary.contains("only 64 of 70"),
                    "the summary must name the delivered count: " + result.summary);
            h.assertTrue(
                    result.summary.contains("6 went back to the source"),
                    "the summary must name the returned count: " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void aSourceWithFewerItemsStillSucceedsAndSaysHowManyItHad(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(3, 2, 3, Blocks.CHEST);
        containerAt(h, 3, 2, 3).setItem(0, new ItemStack(Items.IRON_INGOT, 3));
        h.setBlock(12, 2, 12, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 6, 2, 6);
        c.setOwner(java.util.UUID.randomUUID());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new MoveItemsTask(
                        matcher("minecraft:iron_ingot"),
                        5,
                        h.absolutePos(new BlockPos(3, 2, 3)),
                        h.absolutePos(new BlockPos(12, 2, 12))),
                "move_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(containerAt(h, 12, 2, 12).countItem(Items.IRON_INGOT), 3, "everything the source had");
            h.assertValueEqual(containerAt(h, 3, 2, 3).countItem(Items.IRON_INGOT), 0, "the source is emptied");
            h.assertTrue(
                    result.summary.contains("the source had only 3 of 5"),
                    "the summary must say how many it had: " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void aRestoredTransferDepositsTheWithdrawnPlanksNotTheCompanionsOwn(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(3, 2, 3, Blocks.CHEST);
        containerAt(h, 3, 2, 3).setItem(0, new ItemStack(Items.BIRCH_PLANKS, 6));
        h.setBlock(12, 2, 12, Blocks.CHEST);
        var owner = java.util.UUID.randomUUID();
        BlockPos from = h.absolutePos(new BlockPos(3, 2, 3));
        BlockPos to = h.absolutePos(new BlockPos(12, 2, 12));
        CompanionEntity original = h.spawn(FriendaiEntities.COMPANION, 6, 2, 6);
        original.setOwner(owner);
        original.inventory().addItem(new ItemStack(Items.OAK_PLANKS, 4));
        MoveItemsTask transfer = new MoveItemsTask(matcher("#minecraft:planks"), 3, from, to);
        ExecutionCoordinator runner = runner(original, new Result());
        runner.start(transfer, "move_items");
        String[] saved = new String[1];
        Result result = new Result();
        CompanionEntity[] restored = new CompanionEntity[1];
        ExecutionCoordinator[] again = new ExecutionCoordinator[1];
        h.startSequence()
                .thenWaitUntil(() -> {
                    runner.tick();
                    h.assertValueEqual(
                            original.inventory().countItem(Items.BIRCH_PLANKS),
                            3,
                            "the withdrawal must put the birch in the bag");
                })
                .thenExecute(() -> {
                    saved[0] = transfer.saveData();
                    h.assertTrue(
                            saved[0] != null && saved[0].startsWith("v2|"),
                            "the checkpoint must carry the receipts: " + saved[0]);
                    TaskContext context =
                            new TaskContext(original, (net.minecraft.server.level.ServerLevel) original.level());
                    h.assertTrue(
                            dev.friendai.features.inventory.minecraft.task.MoveItemsCheckpoints.move(
                                            new dev.friendai.task.TaskState(
                                                    "move_items", saved[0].replace("|STORE|3|", "|STORE|4|")),
                                            context)
                                    .isEmpty(),
                            "a checkpoint whose receipts do not sum to the withdrawal must be refused");
                    runner.stop("simulated restart");
                    original.discard();
                    // The reload carries what was withdrawn, so the restore deposits the birch and leaves the oak
                    // alone.
                    restored[0] = h.spawn(FriendaiEntities.COMPANION, 6, 2, 6);
                    restored[0].setOwner(owner);
                    restored[0].inventory().addItem(new ItemStack(Items.OAK_PLANKS, 4));
                    restored[0].inventory().addItem(new ItemStack(Items.BIRCH_PLANKS, 3));
                    again[0] = runner(restored[0], result);
                    again[0].start(
                            dev.friendai.features.inventory.minecraft.task.MoveItemsCheckpoints.move(
                                            new dev.friendai.task.TaskState("move_items", saved[0]),
                                            new TaskContext(restored[0], (net.minecraft.server.level.ServerLevel)
                                                    restored[0].level()))
                                    .orElseThrow(),
                            "move_items");
                })
                .thenWaitUntil(() -> {
                    again[0].tick();
                    h.assertTrue(
                            result.status == TaskStatus.SUCCESS,
                            "not finished: " + result.status + " " + result.summary);
                    h.assertValueEqual(
                            containerAt(h, 12, 2, 12).countItem(Items.BIRCH_PLANKS), 3, "the withdrawn birch");
                    h.assertValueEqual(
                            containerAt(h, 12, 2, 12).countItem(Items.OAK_PLANKS), 0, "the target must hold no oak");
                    h.assertValueEqual(
                            restored[0].inventory().countItem(Items.OAK_PLANKS), 4, "the companion's own oak stays");
                    h.assertValueEqual(
                            restored[0].inventory().countItem(Items.BIRCH_PLANKS), 0, "the withdrawal is delivered");
                    h.assertValueEqual(
                            containerAt(h, 3, 2, 3).countItem(Items.BIRCH_PLANKS), 3, "no second withdrawal");
                })
                .thenSucceed();
    }

    /**
     * Withdrawing items spends a container before the run records it, so the declaration on {@code take_items} must
     * reach the reload path: a save that kept the RUNNING row but no activation stops for the owner instead of
     * emptying the same chest again.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void aReloadedWithdrawalWithoutRecordedProgressAsksBeforeRepeating(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(5, 2, 5, Blocks.CHEST);
        containerAt(h, 5, 2, 5).setItem(0, new ItemStack(Items.IRON_INGOT, 10));
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity original = wiredCompanion(h, new BlockPos(2, 2, 2), owner.getUUID());
        original.executionCoordinator().resume();
        Caller caller = new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER);
        JsonObject args = new JsonObject();
        args.addProperty("item", "minecraft:iron_ingot");
        args.addProperty("count", 4);
        var chest = h.absolutePos(new BlockPos(5, 2, 5));
        args.addProperty("x", chest.getX());
        args.addProperty("y", chest.getY());
        args.addProperty("z", chest.getZ());
        ToolResult started = GameTestToolRegistry.create(original, () -> 16, MemoryAccess.DISABLED)
                .bind(original)
                .execute(
                        new dev.friendai.agent.llm.model.ToolCall("test", "take_items", args, args.toString(), null),
                        caller);
        h.assertTrue(!started.error(), "take_items refused: " + started.content());
        original.executionCoordinator().tick();
        var persistence = GameTestSupport.runtime(h).taskPersistence();
        String stored = persistence.encode(
                persistence.capture(original.executionCoordinator()).orElseThrow());
        var captured = persistence.decode(stored).orElseThrow();
        long jobId = captured.queue().activeJobId();
        h.assertTrue(jobId > 0, "the withdrawal must be the running job");
        original.executionCoordinator().stop("simulated restart");
        original.discard();

        CompanionEntity reloaded = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        reloaded.setOwner(owner.getUUID());
        var report = persistence.restore(
                reloaded,
                new SavedExecution(
                        SavedExecution.LEGACY_VERSION,
                        new QueueSave.Decoded(captured.queue().queue(), jobId),
                        null));
        var blocked = reloaded.executionCoordinator().queue().job(jobId).orElseThrow();
        h.assertTrue(
                blocked.state() == JobState.CANCELLED,
                "a withdrawal whose progress is unrecorded must not run again: " + blocked.state());
        h.assertTrue(
                Job.UNREADABLE_PROGRESS_RESULT.equals(blocked.result()),
                "the blocker must name the unreadable progress: " + blocked.result());
        h.assertTrue(
                report.rejected().stream().anyMatch(line -> line.contains("needs a decision")),
                "the restore must report the job waiting for a decision: " + report.rejected());
        reloaded.executionCoordinator().tick();
        h.assertValueEqual(
                containerAt(h, 5, 2, 5).getItem(0).getCount(), 10, "an idle restored queue must leave the chest alone");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void restoredMoveItemsStoresWhatWasAlreadyWithdrawnWithoutTakingAgain(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(3, 2, 3, Blocks.CHEST);
        containerAt(h, 3, 2, 3).setItem(0, new ItemStack(Items.IRON_INGOT, 10));
        h.setBlock(12, 2, 12, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 6, 2, 6);
        c.setOwner(java.util.UUID.randomUUID());
        // The withdrawal committed before the reload and the five ingots are carried, so the checkpoint says STORE.
        BlockPos from = h.absolutePos(new BlockPos(3, 2, 3));
        BlockPos to = h.absolutePos(new BlockPos(12, 2, 12));
        c.inventory().addItem(new ItemStack(Items.IRON_INGOT, 5));
        // The owner changed the source by hand before the reload: the restore still delivers what it withdrew.
        containerAt(h, 3, 2, 3).setItem(0, new ItemStack(Items.DIRT, 2));
        String saved = "v1|minecraft:iron_ingot|5|" + from.asLong() + "|" + to.asLong() + "|STORE|5|0|5";
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                dev.friendai.features.inventory.minecraft.task.MoveItemsCheckpoints.move(
                                new dev.friendai.task.TaskState("move_items", saved),
                                new TaskContext(c, (net.minecraft.server.level.ServerLevel) c.level()))
                        .orElseThrow(),
                "move_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    containerAt(h, 3, 2, 3).getItem(0).is(Items.DIRT),
                    "a manual change to the source must be left as the owner set it");
            h.assertTrue(containerAt(h, 3, 2, 3).getItem(0).getCount() == 2, "the source must not be taken twice");
            h.assertTrue(containerAt(h, 12, 2, 12).getItem(0).getCount() == 5, "the withdrawn items must be stored");
            h.assertTrue(c.inventory().countItem(Items.IRON_INGOT) == 0, "nothing may stay in the bag after storing");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void aReloadedTransferWithoutReadableProgressAsksBeforeRepeating(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(3, 2, 3, Blocks.CHEST);
        containerAt(h, 3, 2, 3).setItem(0, new ItemStack(Items.IRON_INGOT, 10));
        h.setBlock(12, 2, 12, Blocks.CHEST);
        var owner = GameTestSupport.mockPlayerAt(h, 6, 2, 6);
        CompanionEntity original = h.spawn(FriendaiEntities.COMPANION, 6, 2, 6);
        original.setOwner(owner.getUUID());
        JsonObject args = new JsonObject();
        args.addProperty("item", "minecraft:iron_ingot");
        args.addProperty("count", 5);
        var from = h.absolutePos(new BlockPos(3, 2, 3));
        var to = h.absolutePos(new BlockPos(12, 2, 12));
        args.addProperty("from_x", from.getX());
        args.addProperty("from_y", from.getY());
        args.addProperty("from_z", from.getZ());
        args.addProperty("to_x", to.getX());
        args.addProperty("to_y", to.getY());
        args.addProperty("to_z", to.getZ());
        var started = GameTestToolRegistry.create(original, () -> 16, MemoryAccess.DISABLED)
                .bind(original)
                .execute(
                        new dev.friendai.agent.llm.model.ToolCall("test", "move_items", args, args.toString(), null),
                        new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER));
        h.assertTrue(!started.error(), started.content());
        // The first tick runs the transfer; the restart then replays a save whose checkpoint cannot be read.
        original.executionCoordinator().tick();
        var state = GameTestSupport.runtime(h);
        var persistence = state.taskPersistence();
        String stored = persistence.encode(
                persistence.capture(original.executionCoordinator()).orElseThrow());
        var captured = persistence.decode(stored).orElseThrow();
        long jobId = captured.queue().activeJobId();
        h.assertTrue(jobId > 0, "the transfer must be the running job");
        int sourceBefore = containerAt(h, 3, 2, 3).getItem(0).getCount();
        var unreadable = new dev.friendai.task.TaskState("move_items", "v9|unreadable");
        original.executionCoordinator().stop("simulated restart");
        original.discard();

        CompanionEntity readFail = h.spawn(FriendaiEntities.COMPANION, 6, 2, 6);
        readFail.setOwner(owner.getUUID());
        var unreadableReport = persistence.restore(
                readFail,
                new SavedExecution(
                        SavedExecution.CURRENT_VERSION,
                        new QueueSave.Decoded(
                                persistence.decode(stored).orElseThrow().queue().queue(), jobId),
                        unreadable));
        var blocked = readFail.executionCoordinator().queue().job(jobId).orElseThrow();
        h.assertTrue(
                blocked.state() == dev.friendai.execution.queue.JobState.CANCELLED,
                "a transfer whose committed progress is unreadable must not run again");
        h.assertTrue(
                dev.friendai.execution.queue.Job.UNREADABLE_PROGRESS_RESULT.equals(blocked.result()),
                "the blocker must name the unreadable progress: " + blocked.result());
        h.assertTrue(
                unreadableReport.rejected().stream().anyMatch(line -> line.contains("needs a decision")),
                "the restore must report the job waiting for a decision: " + unreadableReport.rejected());
        h.assertTrue(
                containerAt(h, 3, 2, 3).getItem(0).getCount() == sourceBefore,
                "the restored companion must not withdraw the same items twice");
        readFail.executionCoordinator().tick();
        h.assertTrue(
                containerAt(h, 3, 2, 3).getItem(0).getCount() == sourceBefore,
                "an idle restored queue must leave the source alone");

        // A save written before these tasks had checkpoints: no progress was recorded, so nothing is replayed.
        CompanionEntity oldSave = h.spawn(FriendaiEntities.COMPANION, 8, 2, 10);
        oldSave.setOwner(owner.getUUID());
        persistence.restore(
                oldSave,
                new SavedExecution(
                        SavedExecution.LEGACY_VERSION,
                        new QueueSave.Decoded(
                                persistence.decode(stored).orElseThrow().queue().queue(), jobId),
                        null));
        var legacyJob = oldSave.executionCoordinator().queue().job(jobId).orElseThrow();
        h.assertTrue(
                legacyJob.state() == dev.friendai.execution.queue.JobState.CANCELLED,
                "a version 1 save must stop the transfer for a decision: " + legacyJob.state());
        h.assertTrue(
                dev.friendai.execution.queue.Job.UNREADABLE_PROGRESS_RESULT.equals(legacyJob.result()),
                "the version 1 save must leave the same blocker: " + legacyJob.result());
        h.assertTrue(
                containerAt(h, 3, 2, 3).getItem(0).getCount() == sourceBefore,
                "the old save must not replay the transfer either");
        h.succeed();
    }

    /**
     * A miner already broke blocks before its save: a RUNNING row with no readable checkpoint cannot be replayed from
     * the call, so it stops for the owner's decision and the restored body breaks nothing.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void aReloadedCountJobWithoutRecordedProgressAsksBeforeReplaying(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos target = h.absolutePos(new BlockPos(5, 2, 3));
        h.setBlock(new BlockPos(5, 2, 3), Blocks.ACACIA_LOG);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity original = wiredCompanion(h, new BlockPos(2, 2, 2), owner.getUUID());
        original.executionCoordinator().resume();
        Caller caller = new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER);
        JsonObject args = new JsonObject();
        args.addProperty("block", "minecraft:acacia_log");
        args.addProperty("count", 1);
        ToolResult started = GameTestToolRegistry.create(original, () -> 16, MemoryAccess.DISABLED)
                .bind(original)
                .execute(
                        new dev.friendai.agent.llm.model.ToolCall("test", "mine_blocks", args, args.toString(), null),
                        caller);
        h.assertTrue(!started.error(), "mine_blocks refused: " + started.content());

        // The job is saved as the queue knows it, then the restart arrives with a save whose progress cannot be read.
        var persistence = GameTestSupport.runtime(h).taskPersistence();
        String stored = persistence.encode(
                persistence.capture(original.executionCoordinator()).orElseThrow());
        var captured = persistence.decode(stored).orElseThrow();
        long jobId = captured.queue().activeJobId();
        h.assertTrue(jobId > 0, "the mining order must be the running job");
        original.executionCoordinator().stop("simulated restart");
        original.discard();

        CompanionEntity reloaded = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        reloaded.setOwner(owner.getUUID());
        // The save names the RUNNING row but carries no activation: the attempt broke blocks without recording
        // where, so the call cannot be replayed at all.
        var report = persistence.restore(
                reloaded,
                new SavedExecution(
                        SavedExecution.LEGACY_VERSION,
                        new QueueSave.Decoded(captured.queue().queue(), jobId),
                        null));
        var blocked = reloaded.executionCoordinator().queue().job(jobId).orElseThrow();
        h.assertTrue(
                blocked.state() == JobState.CANCELLED, "a miner whose broken blocks are unrecorded must not run again");
        h.assertTrue(
                Job.UNREADABLE_PROGRESS_RESULT.equals(blocked.result()),
                "the blocker must name the unreadable progress: " + blocked.result());
        h.assertTrue(
                report.rejected().stream().anyMatch(line -> line.contains("needs a decision")),
                "the restore must report the job waiting for a decision: " + report.rejected());
        reloaded.executionCoordinator().tick();
        h.assertTrue(
                h.getLevel().getBlockState(target).is(Blocks.ACACIA_LOG),
                "an idle restored queue must not break the log");
        h.succeed();
    }

    /**
     * A farm tended past the save format's elapsed-tick cap still saves and comes back. An indefinite task keeps
     * counting its active time; the saved document may not carry a count beyond its bound, but the body must not fail
     * to save because of it, and a death still hands the running work to the respawned body.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void anIndefiniteCheckpointedTaskSavesAndSurvivesDeathPastTheElapsedCap(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        BlockPos farm = h.absolutePos(new BlockPos(5, 2, 5));
        CompanionEntity original = wiredCompanion(h, new BlockPos(4, 2, 4), owner.getUUID());
        // The same restored budget a save would carry: an open-ended farm that has been tended for longer than the
        // format may claim. The body's save must saturate it instead of throwing.
        original.executionCoordinator()
                .restore(new dev.friendai.features.farming.minecraft.task.TendFarmTask(farm, 8, 100), 1_500_000, 0);
        var persistence = GameTestSupport.runtime(h).taskPersistence();
        var saved = persistence.capture(original.executionCoordinator()).orElseThrow();
        h.assertValueEqual(
                saved.activeElapsedTicks(),
                SavedExecution.MAX_ACTIVE_ELAPSED_TICKS,
                "a live counter past the cap is saturated, not written out of range");
        String encoded = persistence.encode(saved);
        var decoded = persistence.decode(encoded).orElseThrow();
        h.assertValueEqual(
                decoded.activeElapsedTicks(), SavedExecution.MAX_ACTIVE_ELAPSED_TICKS, "the save round-trips");
        h.assertValueEqual(decoded.firstCheckpoint().type(), "tend_farm", "the farm's checkpoint is the active work");

        // The whole body through the real entity save: the capped activation must not make the write fail.
        net.minecraft.world.level.storage.TagValueOutput output =
                net.minecraft.world.level.storage.TagValueOutput.createWithContext(
                        ProblemReporter.DISCARDING, h.getLevel().registryAccess());
        original.saveWithoutId(output);
        CompanionEntity copy = h.spawn(FriendaiEntities.COMPANION, 8, 2, 8);
        copy.load(
                TagValueInput.create(ProblemReporter.DISCARDING, h.getLevel().registryAccess(), output.buildResult()));
        h.assertTrue(
                copy.executionCoordinator().current().isPresent(),
                "the saved body's running farm comes back after a reload");

        // The death carry is the same body codec through the other entry point: a respawned body keeps the farm.
        net.minecraft.nbt.CompoundTag carry = original.captureCarry();
        CompanionEntity revived = h.spawn(FriendaiEntities.COMPANION, 8, 2, 8);
        revived.setOwner(owner.getUUID());
        revived.restoreCarry(carry);
        h.assertTrue(
                revived.executionCoordinator().current().isPresent(),
                "the death carry resumes the farm on the respawned body");
        h.assertValueEqual(
                revived.executionCoordinator().current().orElseThrow().type(),
                "tend_farm",
                "the respawned body tends the same farm");
        h.succeed();
    }

    /**
     * A world written by a newer build carries an execution document this one cannot read. Loading it must report
     * why the work is unavailable and, crucially, autosaving the entity must write that document back untouched
     * instead of replacing it with an empty queue — otherwise a downgrade erases the newer build's work.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void anUnsupportedExecutionPayloadSurvivesTheNextBodySave(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion = wiredCompanion(h, new BlockPos(4, 2, 4), owner.getUUID());
        var persistence = GameTestSupport.runtime(h).taskPersistence();
        String future = "{\"version\":"
                + (SavedExecution.CURRENT_VERSION + 1)
                + ",\"queue\":{\"version\":1},\"futureField\":\"kept\"}";
        var report = persistence.restoreEncoded(companion, List.of(future));
        h.assertTrue(
                report.rejected().stream().anyMatch(line -> line.contains("newer build")),
                "the report must say why the work is unavailable: " + report.rejected());
        h.assertTrue(
                companion.executionCoordinator().queue().jobs().isEmpty(),
                "a document this build cannot read starts no work");
        h.assertValueEqual(companion.unsupportedExecution(), List.of(future), "the raw payload is kept on the body");

        net.minecraft.world.level.storage.TagValueOutput output =
                net.minecraft.world.level.storage.TagValueOutput.createWithContext(
                        ProblemReporter.DISCARDING, h.getLevel().registryAccess());
        companion.saveWithoutId(output);
        var saved = output.buildResult();
        CompanionEntity copy = h.spawn(FriendaiEntities.COMPANION, 8, 2, 8);
        copy.load(TagValueInput.create(ProblemReporter.DISCARDING, h.getLevel().registryAccess(), saved.copy()));
        h.assertValueEqual(
                copy.unsupportedExecution(), List.of(future), "a reload keeps the newer payload in the body");

        // The payload the entity actually wrote is still the future one, not this build's empty live state.
        var second = net.minecraft.world.level.storage.TagValueOutput.createWithContext(
                ProblemReporter.DISCARDING, h.getLevel().registryAccess());
        copy.saveWithoutId(second);
        String written = second.buildResult().toString();
        h.assertTrue(written.contains("futureField"), "the newer document was written back: " + written);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void anInconsistentMoveItemsCheckpointIsRefused(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 6, 2, 6);
        c.setOwner(java.util.UUID.randomUUID());
        TaskContext context = new TaskContext(c, (net.minecraft.server.level.ServerLevel) c.level());
        BlockPos from = h.absolutePos(new BlockPos(3, 2, 3));
        BlockPos to = h.absolutePos(new BlockPos(12, 2, 12));
        String prefix = "|" + from.asLong() + "|" + to.asLong() + "|";
        h.assertTrue(
                dev.friendai.features.inventory.minecraft.task.MoveItemsCheckpoints.move(
                                new dev.friendai.task.TaskState(
                                        "move_items", "v1|minecraft:iron_ingot|5" + prefix + "STORE|5|0|2"),
                                context)
                        .isEmpty(),
                "a transfer whose counts disagree must not restore");
        h.assertTrue(
                dev.friendai.features.inventory.minecraft.task.MoveItemsCheckpoints.move(
                                new dev.friendai.task.TaskState(
                                        "move_items", "v1|minecraft:iron_ingot|5" + prefix + "TAKE|5|0|5"),
                                context)
                        .isEmpty(),
                "a phase that still has to take must not restore as committed");
        h.assertTrue(
                dev.friendai.features.inventory.minecraft.task.MoveItemsCheckpoints.move(
                                new dev.friendai.task.TaskState("move_items", "garbage"), context)
                        .isEmpty(),
                "malformed data must not restore");
        h.succeed();
    }

    /** The container positions both retry tests move between, as the tool would have queued them. */
    private static JsonObject moveArgs(BlockPos from, BlockPos to) {
        JsonObject args = new JsonObject();
        args.addProperty("item", "minecraft:iron_ingot");
        args.addProperty("count", 5);
        args.addProperty("from_x", from.getX());
        args.addProperty("from_y", from.getY());
        args.addProperty("from_z", from.getZ());
        args.addProperty("to_x", to.getX());
        args.addProperty("to_y", to.getY());
        args.addProperty("to_z", to.getZ());
        return args;
    }

    /** A companion whose owner is online, with the same session wiring a real summon gets. */
    private static CompanionEntity wiredCompanion(GameTestHelper h, BlockPos spot, UUID owner) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, spot.getX(), spot.getY(), spot.getZ());
        companion.setOwner(owner);
        CompanionManager.get(h.getLevel().getServer()).register(companion);
        GameTestSupport.runtime(h).sessions().prepareForTaskRestore(companion);
        return companion;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1600)
    public void aFailedTransferResumesItsWithdrawalInsteadOfTakingTwice(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(3, 2, 3, Blocks.CHEST);
        containerAt(h, 3, 2, 3).setItem(0, new ItemStack(Items.IRON_INGOT, 10));
        h.setBlock(12, 2, 12, Blocks.CHEST);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 6, 2, 6);
        CompanionEntity companion = wiredCompanion(h, new BlockPos(6, 2, 6), owner.getUUID());
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.resume();
        BlockPos from = h.absolutePos(new BlockPos(3, 2, 3));
        BlockPos to = h.absolutePos(new BlockPos(12, 2, 12));
        long job = coordinator.enqueue(
                new QueuedStep(
                        "move_items",
                        moveArgs(from, to),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        2,
                        List.of(),
                        owner.getUUID(),
                        false),
                context -> new MoveItemsTask(matcher("minecraft:iron_ingot"), 5, from, to));

        int[] phase = {0};
        h.succeedWhen(() -> {
            coordinator.tick();
            switch (phase[0]) {
                case 0 -> {
                    if (carried(companion) == 5) {
                        h.assertValueEqual(
                                containerAt(h, 3, 2, 3).countItem(Items.IRON_INGOT),
                                5,
                                "the source keeps only the remainder");
                        // The destination is lost after the withdrawal committed, which makes a repeat destructive.
                        h.setBlock(12, 2, 12, Blocks.AIR);
                        phase[0] = 1;
                    }
                }
                case 1 -> {
                    if (isBackedOff(coordinator, job)) {
                        h.assertValueEqual(carried(companion), 5, "the withdrawn items are still carried");
                        h.setBlock(12, 2, 12, Blocks.CHEST);
                        phase[0] = 2;
                    }
                }
                default -> {}
            }
            h.assertTrue(
                    settled(coordinator, job),
                    "waiting for the retry to settle: " + coordinator.queue().job(job));
            h.assertValueEqual(
                    containerAt(h, 3, 2, 3).countItem(Items.IRON_INGOT), 5, "the source must not be taken twice");
            h.assertValueEqual(
                    containerAt(h, 12, 2, 12).countItem(Items.IRON_INGOT), 5, "what was withdrawn must be delivered");
            h.assertValueEqual(carried(companion), 0, "nothing stays carried");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void aBackedOffTransferResumesAfterReload(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(3, 2, 3, Blocks.CHEST);
        containerAt(h, 3, 2, 3).setItem(0, new ItemStack(Items.IRON_INGOT, 10));
        h.setBlock(12, 2, 12, Blocks.CHEST);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 6, 2, 6);
        CompanionEntity original = wiredCompanion(h, new BlockPos(6, 2, 6), owner.getUUID());
        ExecutionCoordinator coordinator = original.executionCoordinator();
        coordinator.resume();
        BlockPos from = h.absolutePos(new BlockPos(3, 2, 3));
        BlockPos to = h.absolutePos(new BlockPos(12, 2, 12));
        long job = coordinator.enqueue(
                new QueuedStep(
                        "move_items",
                        moveArgs(from, to),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        2,
                        List.of(),
                        owner.getUUID(),
                        false),
                context -> new MoveItemsTask(matcher("minecraft:iron_ingot"), 5, from, to));

        var persistence = GameTestSupport.runtime(h).taskPersistence();
        ExecutionCoordinator[] reloaded = new ExecutionCoordinator[1];
        CompanionEntity[] restoredCompanion = new CompanionEntity[1];

        int[] phase = {0};
        h.succeedWhen(() -> {
            if (reloaded[0] == null) coordinator.tick();
            else reloaded[0].tick();
            switch (phase[0]) {
                case 0 -> {
                    if (carried(original) == 5) {
                        h.setBlock(12, 2, 12, Blocks.AIR);
                        phase[0] = 1;
                    }
                }
                case 1 -> {
                    if (isBackedOff(coordinator, job)) {
                        h.assertValueEqual(carried(original), 5, "the withdrawn items are still carried");
                        String stored = persistence.encode(
                                persistence.capture(coordinator).orElseThrow());
                        h.assertTrue(
                                persistence
                                        .decode(stored)
                                        .orElseThrow()
                                        .retryProgress()
                                        .containsKey(job),
                                "the save must carry the progress the retry resumes");
                        coordinator.stop("simulated restart");
                        original.discard();
                        h.setBlock(12, 2, 12, Blocks.CHEST);
                        CompanionEntity again = h.spawn(FriendaiEntities.COMPANION, 6, 2, 6);
                        again.setOwner(owner.getUUID());
                        // The saved entity carried what the failed attempt withdrew; a fresh one stands in for it.
                        again.inventory().addItem(new ItemStack(Items.IRON_INGOT, 5));
                        CompanionManager.get(h.getLevel().getServer()).register(again);
                        persistence.restore(again, persistence.decode(stored).orElseThrow());
                        restoredCompanion[0] = again;
                        reloaded[0] = again.executionCoordinator();
                        reloaded[0].resume();
                        phase[0] = 2;
                    }
                }
                default -> {}
            }
            ExecutionCoordinator current = reloaded[0] == null ? coordinator : reloaded[0];
            h.assertTrue(
                    settled(current, job),
                    "waiting for the reloaded retry to settle: "
                            + current.queue().job(job));
            h.assertValueEqual(
                    containerAt(h, 3, 2, 3).countItem(Items.IRON_INGOT), 5, "the source must not be taken twice");
            h.assertValueEqual(
                    containerAt(h, 12, 2, 12).countItem(Items.IRON_INGOT), 5, "the withdrawal must be delivered");
            h.assertValueEqual(
                    carried(restoredCompanion[0] == null ? original : restoredCompanion[0]),
                    0,
                    "nothing stays carried");
        });
    }

    private static int carried(CompanionEntity companion) {
        return companion.inventory().countItem(Items.IRON_INGOT);
    }

    /** The tool the queue knows this transfer by, registered exactly as the real tool surface does. */
    private static long enqueueTransfer(CompanionEntity companion, Caller caller, BlockPos from, BlockPos to) {
        JsonObject args = moveArgs(from, to);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 16, MemoryAccess.DISABLED)
                .bind(companion);
        ToolResult result = tools.execute(
                new dev.friendai.agent.llm.model.ToolCall("test", "move_items", args, args.toString(), null), caller);
        if (result.error()) throw new IllegalStateException("move_items refused: " + result.content());
        return companion.executionCoordinator().queue().jobs().getLast().id();
    }

    /** The id of the failed transfer that stays in the queue for its owner's decision. */
    private static long failedJob(ExecutionCoordinator coordinator) {
        return coordinator.queue().jobs().stream()
                .filter(job -> job.state() == JobState.FAILED)
                .mapToLong(Job::id)
                .findFirst()
                .orElse(0L);
    }

    /**
     * A transfer that settled FAILED after withdrawing is retried through {@code queue_edit retry}: the progress its
     * attempt saved is still there, so the retry delivers the batch it is carrying instead of taking a second one.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1600)
    public void aSettledTransferIsRetriedThroughTheQueueFromWhatItWithdrew(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(3, 2, 3, Blocks.CHEST);
        containerAt(h, 3, 2, 3).setItem(0, new ItemStack(Items.IRON_INGOT, 10));
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 6, 2, 6);
        CompanionEntity companion = wiredCompanion(h, new BlockPos(6, 2, 6), owner.getUUID());
        Caller caller = new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        enqueueTransfer(
                companion, caller, h.absolutePos(new BlockPos(3, 2, 3)), h.absolutePos(new BlockPos(12, 2, 12)));
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 16, MemoryAccess.DISABLED)
                .bind(companion);

        long[] retried = {0L};
        int[] phase = {0};
        h.succeedWhen(() -> {
            coordinator.tick();
            switch (phase[0]) {
                case 0 -> {
                    if (carried(companion) == 5) {
                        // The destination is gone after the withdrawal committed; the attempt ends FAILED.
                        h.setBlock(12, 2, 12, Blocks.AIR);
                        phase[0] = 1;
                    }
                }
                case 1 -> {
                    long failed = failedJob(coordinator);
                    if (failed > 0 && carried(companion) == 5) {
                        h.setBlock(12, 2, 12, Blocks.CHEST);
                        JsonObject args = new JsonObject();
                        args.addProperty("action", "retry");
                        args.addProperty("job", failed);
                        ToolResult retry = tools.execute(
                                new dev.friendai.agent.llm.model.ToolCall(
                                        "test", "queue_edit", args, args.toString(), null),
                                caller);
                        h.assertTrue(!retry.error(), "the queue retry was refused: " + retry.content());
                        retried[0] = failed;
                        phase[0] = 2;
                    }
                }
                default -> {}
            }
            if (phase[0] == 2) {
                h.assertValueEqual(
                        coordinator.queue().job(retried[0]).orElseThrow().state(),
                        JobState.DONE,
                        "the retried job delivers and settles");
                h.assertValueEqual(
                        containerAt(h, 3, 2, 3).countItem(Items.IRON_INGOT), 5, "the source is taken exactly once");
                h.assertValueEqual(
                        containerAt(h, 12, 2, 12).countItem(Items.IRON_INGOT), 5, "the withdrawal is delivered");
                h.assertValueEqual(carried(companion), 0, "nothing stays carried");
            }
        });
    }

    /**
     * The same failure retried from the companion menu continues the withdrawal it made: the retried activation
     * starts at STORE, so the source loses nothing more while the carried five reach the destination.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1600)
    public void aFailedTransferRetriedFromTheMenuResumesItsWithdrawal(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(3, 2, 3, Blocks.CHEST);
        containerAt(h, 3, 2, 3).setItem(0, new ItemStack(Items.IRON_INGOT, 10));
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 6, 2, 6);
        CompanionEntity companion = wiredCompanion(h, new BlockPos(6, 2, 6), owner.getUUID());
        Caller caller = new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        long job = enqueueTransfer(
                companion, caller, h.absolutePos(new BlockPos(3, 2, 3)), h.absolutePos(new BlockPos(12, 2, 12)));

        int[] phase = {0};
        h.succeedWhen(() -> {
            coordinator.tick();
            switch (phase[0]) {
                case 0 -> {
                    if (carried(companion) == 5) {
                        h.setBlock(12, 2, 12, Blocks.AIR);
                        phase[0] = 1;
                    }
                }
                case 1 -> {
                    if (carried(companion) == 5 && coordinator.queue().job(job).isEmpty()) {
                        h.setBlock(12, 2, 12, Blocks.CHEST);
                        h.assertValueEqual(
                                coordinator.retryLast(job, "FAILED").outcome(),
                                RetryPolicy.Outcome.QUEUED,
                                "the failed transfer is retried from the menu");
                        phase[0] = 2;
                    }
                }
                default -> {}
            }
            if (phase[0] == 2) {
                h.assertValueEqual(
                        containerAt(h, 3, 2, 3).countItem(Items.IRON_INGOT), 5, "the source is taken exactly once");
                h.assertValueEqual(
                        containerAt(h, 12, 2, 12).countItem(Items.IRON_INGOT), 5, "the withdrawal is delivered");
                h.assertValueEqual(carried(companion), 0, "nothing stays carried");
                h.assertTrue(
                        coordinator.queue().jobCount() == 0,
                        "the resumed transfer leaves the queue: "
                                + coordinator.queue().jobs());
            }
        });
    }

    /** The failed attempt is queued again but not yet eligible: the attempt was recorded and the job is pending. */
    private static boolean isBackedOff(ExecutionCoordinator coordinator, long job) {
        return coordinator
                .queue()
                .job(job)
                .filter(queued -> queued.state() == JobState.PENDING && queued.attempts() >= 1)
                .isPresent();
    }

    /** A direct job leaves the queue once it settles, so its absence after the retry is what marks success. */
    private static boolean settled(ExecutionCoordinator coordinator, long job) {
        return coordinator.queue().job(job).isEmpty();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void moveItemsNamesTheMissingTarget(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(3, 2, 3, Blocks.CHEST);
        containerAt(h, 3, 2, 3).setItem(0, new ItemStack(Items.IRON_INGOT, 10));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 6, 2, 6);
        c.setOwner(java.util.UUID.randomUUID());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new MoveItemsTask(
                        matcher("minecraft:iron_ingot"),
                        7,
                        h.absolutePos(new BlockPos(3, 2, 3)),
                        h.absolutePos(new BlockPos(12, 2, 12))),
                "move_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.contains("no storage container"),
                    "the refusal must name the missing target: " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void takeSplitsStockAcrossTwoChests(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(12, 2, 3, Blocks.CHEST);
        containerAt(h, 12, 2, 3).setItem(0, new ItemStack(Items.IRON_INGOT, 6));
        h.setBlock(3, 2, 6, Blocks.CHEST);
        containerAt(h, 3, 2, 6).setItem(0, new ItemStack(Items.IRON_INGOT, 7));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(UUID.randomUUID());
        recordContainer(h, c, 12, 2, 3);
        recordContainer(h, c, 3, 2, 6);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TakeItemsTask(matcher("minecraft:iron_ingot"), 13, null), "take_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.IRON_INGOT), 13, "the exact amount");
            h.assertValueEqual(containerAt(h, 12, 2, 3).countItem(Items.IRON_INGOT), 0, "far chest emptied");
            h.assertValueEqual(containerAt(h, 3, 2, 6).countItem(Items.IRON_INGOT), 0, "near chest emptied");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void takeSkipsALockedFirstChoice(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(5, 2, 5, Blocks.CHEST);
        containerAt(h, 5, 2, 5).setItem(0, new ItemStack(Items.IRON_INGOT, 4));
        h.setBlock(12, 2, 6, Blocks.CHEST);
        containerAt(h, 12, 2, 6).setItem(0, new ItemStack(Items.IRON_INGOT, 4));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(UUID.randomUUID());
        recordContainer(h, c, 5, 2, 5);
        recordContainer(h, c, 12, 2, 6);
        lockContainer(h, 5, 2, 5);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TakeItemsTask(matcher("minecraft:iron_ingot"), 4, null), "take_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.IRON_INGOT), 4, "the locked chest must not stop the take");
            h.assertValueEqual(containerAt(h, 5, 2, 5).countItem(Items.IRON_INGOT), 4, "the locked chest is untouched");
            h.assertValueEqual(containerAt(h, 12, 2, 6).countItem(Items.IRON_INGOT), 0, "the open chest supplied it");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void takeSkipsAnEmptyNearerChest(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(3, 2, 6, Blocks.CHEST);
        h.setBlock(12, 2, 3, Blocks.CHEST);
        containerAt(h, 12, 2, 3).setItem(0, new ItemStack(Items.IRON_INGOT, 4));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(UUID.randomUUID());
        recordContainer(h, c, 3, 2, 6);
        recordContainer(h, c, 12, 2, 3);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TakeItemsTask(matcher("minecraft:iron_ingot"), 6, null), "take_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(
                    c.inventory().countItem(Items.IRON_INGOT), 4, "the far chest still supplies what it has");
            h.assertValueEqual(containerAt(h, 12, 2, 3).countItem(Items.IRON_INGOT), 0, "the far chest is emptied");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void anObtainSkipsALockedRecordedChest(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(5, 2, 5, Blocks.CHEST);
        containerAt(h, 5, 2, 5).setItem(0, new ItemStack(Items.IRON_INGOT, 4));
        h.setBlock(12, 2, 6, Blocks.CHEST);
        containerAt(h, 12, 2, 6).setItem(0, new ItemStack(Items.IRON_INGOT, 4));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(UUID.randomUUID());
        recordContainer(h, c, 5, 2, 5);
        recordContainer(h, c, 12, 2, 6);
        lockContainer(h, 5, 2, 5);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new ObtainTask("minecraft:iron_ingot", 4, true, false, new MinecraftObtainSubtaskFactory()),
                "obtain_item");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.IRON_INGOT), 4, "the second chest supplies the order");
            h.assertValueEqual(containerAt(h, 5, 2, 5).countItem(Items.IRON_INGOT), 4, "the locked chest is untouched");
            h.assertValueEqual(containerAt(h, 12, 2, 6).countItem(Items.IRON_INGOT), 0, "the open chest supplied it");
        });
    }

    /** Records what a chest holds through the same hook an authorized opening uses. */
    private static void recordContainer(GameTestHelper h, CompanionEntity c, int x, int y, int z) {
        ContainerAccess.recordContents(
                new TaskContext(c, h.getLevel()), h.absolutePos(new BlockPos(x, y, z)), containerAt(h, x, y, z));
    }

    /** Writes a record the way a knowledge file from before slot counts loads: contents known, capacity not. */
    private static void recordLegacyContainer(
            GameTestHelper h, CompanionEntity c, int x, int y, int z, Map<String, Integer> items) {
        BlockPos pos = h.absolutePos(new BlockPos(x, y, z));
        new TaskContext(c, h.getLevel())
                .ownerKnowledge()
                .recordContainer(new ResourceKnowledge.ContainerObservation(
                        new ResourceObservation.Location(
                                h.getLevel().dimension().identifier().toString(),
                                new Pos(pos.getX(), pos.getY(), pos.getZ())),
                        items,
                        h.getLevel().getGameTime()));
    }

    private static ResourceKnowledge.ContainerObservation observationAt(
            GameTestHelper h, CompanionEntity c, int x, int y, int z) {
        BlockPos pos = h.absolutePos(new BlockPos(x, y, z));
        String dimension = h.getLevel().dimension().identifier().toString();
        return new TaskContext(c, h.getLevel())
                .ownerKnowledge().containerObservations().stream()
                        .filter(observation ->
                                observation.location().dimension().equals(dimension)
                                        && observation.location().pos().x() == pos.getX()
                                        && observation.location().pos().y() == pos.getY()
                                        && observation.location().pos().z() == pos.getZ())
                        .findFirst()
                        .orElseThrow();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1600)
    public void sortChestsMergesPartialStacksSkipsProtectedAndSecondPassMovesNothing(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 3);
        h.setBlock(5, 2, 3, Blocks.CHEST);
        h.setBlock(9, 2, 3, Blocks.CHEST);
        h.setBlock(6, 2, 7, Blocks.CHEST);
        Container first = mergedAt(h, 5, 2, 3);
        Container second = mergedAt(h, 9, 2, 3);
        Container protectedChest = containerAt(h, 6, 2, 7);
        first.setItem(0, new ItemStack(Items.COBBLESTONE, 10));
        first.setItem(1, new ItemStack(Items.BREAD, 4));
        first.setChanged();
        second.setItem(0, new ItemStack(Items.COBBLESTONE, 10));
        second.setItem(1, new ItemStack(Items.OAK_LOG, 8));
        second.setChanged();
        protectedChest.setItem(0, new ItemStack(Items.DIAMOND, 1));
        protectedChest.setChanged();
        BlockPos protectedPos = h.absolutePos(new BlockPos(6, 2, 7));
        c.hands().overrideProtection(protectedPos::equals);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new SortChestsTask(8), "sort_chests");
        TaskTrace trace = TaskTrace.of(h, runner, c);
        int[] phase = {0};
        trace.succeedWhen(() -> {
            runner.tick();
            if (phase[0] == 0) {
                h.assertTrue(
                        result.status == TaskStatus.SUCCESS,
                        "not finished: " + result.status + " " + result.summary + trace.digest(10));
                h.assertTrue(
                        result.summary.contains("2 containers"), "two sortable chests expected: " + result.summary);
                h.assertTrue(
                        result.summary.contains("skipped 1"),
                        "one protected chest expected skipped: " + result.summary);
                h.assertValueEqual(first.countItem(Items.COBBLESTONE), 20, "partial stacks merged in the first chest");
                h.assertValueEqual(first.countItem(Items.BREAD), 4, "bread stays in the first chest");
                h.assertValueEqual(first.countItem(Items.OAK_LOG), 0, "wood keeps the other chest to itself");
                h.assertValueEqual(second.countItem(Items.COBBLESTONE), 0, "the second chest gave up its stock");
                h.assertValueEqual(second.countItem(Items.OAK_LOG), 8, "the second chest keeps its wood");
                h.assertValueEqual(protectedChest.countItem(Items.DIAMOND), 1, "the protected chest was untouched");
                h.assertTrue(
                        result.summary.contains("skipped"), "the summary names skipped containers: " + result.summary);
                phase[0] = 1;
                result.status = null;
                result.summary = "";
                runner.start(new SortChestsTask(8), "sort_chests");
                h.assertTrue(false, "first pass done, second pass started");
            }
            h.assertTrue(
                    result.status == TaskStatus.SUCCESS,
                    "second pass not finished: " + result.status + " " + result.summary + trace.digest(10));
            h.assertTrue(
                    result.summary.contains("moved 0 items"), "the second pass must move nothing: " + result.summary);
            h.assertValueEqual(first.countItem(Items.COBBLESTONE), 20, "sorted chest unchanged after the second pass");
            h.assertValueEqual(second.countItem(Items.COBBLESTONE), 0, "second chest still empty");
            h.assertValueEqual(protectedChest.countItem(Items.DIAMOND), 1, "protected chest still untouched");
        });
    }

    /** Locks a chest the way the existing refusal fixture does, after its contents were recorded. */
    private static void lockContainer(GameTestHelper h, int x, int y, int z) {
        BlockPos absolute = h.absolutePos(new BlockPos(x, y, z));
        ChestBlockEntity chest = (ChestBlockEntity) h.getLevel().getBlockEntity(absolute);
        var registry = h.getLevel().registryAccess();
        net.minecraft.nbt.CompoundTag tag = chest.saveWithFullMetadata(registry);
        net.minecraft.nbt.CompoundTag lockTag = new net.minecraft.nbt.CompoundTag();
        lockTag.putString("items", "minecraft:stick");
        tag.put(LockCode.TAG_LOCK, lockTag);
        chest.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, registry, tag));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void sweepContainersLootsStructureAndSkipsProtected(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(5, 2, 5, Blocks.CHEST);
        h.setBlock(8, 2, 3, Blocks.CHEST);
        h.setBlock(11, 2, 6, Blocks.CHEST);
        Container first = mergedAt(h, 5, 2, 5);
        first.setItem(0, new ItemStack(Items.IRON_INGOT, 4));
        Container protectedChest = mergedAt(h, 8, 2, 3);
        protectedChest.setItem(0, new ItemStack(Items.GOLD_INGOT, 2));
        Container third = mergedAt(h, 11, 2, 6);
        third.setItem(0, new ItemStack(Items.BONE, 3));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 5);
        BlockPos protectedAbs = h.absolutePos(new BlockPos(8, 2, 3));
        c.hands().overrideProtection(protectedAbs::equals);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        BlockPos anchor = h.absolutePos(new BlockPos(8, 2, 5));
        runner.start(
                dev.friendai.features.inventory.minecraft.task.SweepContainersTask.structure(anchor, 8, true),
                "sweep_structure_containers");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + " " + result.summary);
            h.assertValueEqual(first.countItem(Items.IRON_INGOT), 0, "the reachable chest is emptied");
            h.assertValueEqual(third.countItem(Items.BONE), 0, "the far chest is emptied");
            h.assertValueEqual(protectedChest.countItem(Items.GOLD_INGOT), 2, "the protected chest is untouched");
            h.assertTrue(result.summary.contains("swept 2 of 3"), "summary names the sweep: " + result.summary);
            h.assertTrue(result.summary.contains("skipped 1: protected"), "skip reason: " + result.summary);
            h.assertTrue(result.summary.contains("moved 7 items"), "loot total: " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.IRON_INGOT), 4, "iron loot in bag");
            h.assertValueEqual(c.inventory().countItem(Items.BONE), 3, "bone loot in bag");
        });
    }
}
