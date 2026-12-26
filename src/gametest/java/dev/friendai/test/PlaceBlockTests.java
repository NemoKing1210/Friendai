package dev.friendai.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.construction.minecraft.task.PlaceBlockTask;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.TaskStatus;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

public class PlaceBlockTests {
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
        ExecutionCoordinator r = new ExecutionCoordinator(c, () -> 300, () -> false);
        r.setEventSink(result);
        return r;
    }

    private static PlaceBlockTask place(Item item, BlockPos target) {
        return new PlaceBlockTask((BlockItem) item, target);
    }

    private static String coords(BlockPos p) {
        return p.getX() + " " + p.getY() + " " + p.getZ();
    }

    /** Builds a fixed two-storey house with an open front door, an interior staircase and a second building beside. */
    private static BlockPos buildTwoStoreyHouse(GameTestHelper h, ServerPlayer owner) {
        // Footprint 4..10; ground feet at y=2 with 3 clear cells, upper floor at y=5 and upper room at y=6..7.
        for (int x = 4; x <= 10; x++) {
            for (int z = 4; z <= 10; z++) {
                boolean edge = x == 4 || x == 10 || z == 4 || z == 10;
                if (edge) {
                    for (int y = 2; y <= 4; y++) h.setBlock(x, y, z, Blocks.STONE_BRICKS);
                    for (int y = 6; y <= 7; y++) h.setBlock(x, y, z, Blocks.STONE_BRICKS);
                } else {
                    for (int y = 2; y <= 4; y++) h.setBlock(x, y, z, Blocks.AIR);
                    for (int y = 6; y <= 7; y++) h.setBlock(x, y, z, Blocks.AIR);
                }
                h.setBlock(x, 5, z, Blocks.STONE_BRICKS);
                h.setBlock(x, 8, z, Blocks.STONE_BRICKS);
            }
        }
        // An open front doorway keeps the interior sealed for the scan while walking through is legal.
        h.setBlock(
                7,
                2,
                4,
                Blocks.OAK_DOOR
                        .defaultBlockState()
                        .setValue(DoorBlock.FACING, Direction.NORTH)
                        .setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER)
                        .setValue(DoorBlock.OPEN, true));
        h.setBlock(
                7,
                3,
                4,
                Blocks.OAK_DOOR
                        .defaultBlockState()
                        .setValue(DoorBlock.FACING, Direction.NORTH)
                        .setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER)
                        .setValue(DoorBlock.OPEN, true));
        // Four ascending steps with headroom through the floor openings lead to the upper room.
        h.setBlock(8, 2, 5, Blocks.OAK_STAIRS);
        h.setBlock(8, 3, 6, Blocks.OAK_STAIRS);
        h.setBlock(8, 4, 7, Blocks.OAK_STAIRS);
        h.setBlock(8, 5, 5, Blocks.AIR);
        h.setBlock(8, 5, 6, Blocks.AIR);
        h.setBlock(8, 5, 7, Blocks.AIR);
        h.setBlock(8, 5, 8, Blocks.OAK_STAIRS);
        // A second, unrelated building stands beside the house.
        for (int x = 12; x <= 14; x++) {
            for (int z = 5; z <= 7; z++) {
                boolean edge = x == 12 || x == 14 || z == 5 || z == 7;
                if (edge) {
                    for (int y = 2; y <= 4; y++) h.setBlock(x, y, z, Blocks.STONE_BRICKS);
                } else {
                    for (int y = 2; y <= 4; y++) h.setBlock(x, y, z, Blocks.AIR);
                }
                h.setBlock(x, 5, z, Blocks.STONE_BRICKS);
            }
        }
        BlockPos anchor = h.absolutePos(new BlockPos(6, 2, 6));
        CompanionEntity registrar = h.spawn(FriendaiEntities.COMPANION, 4, 2, 3);
        registrar.setOwner(owner.getUUID());
        GameTestSupport.runtime(h)
                .placeService()
                .book(registrar)
                .remember(
                        new dev.friendai.foundation.places.PlaceValues(
                                "hut",
                                dev.friendai.foundation.places.PlaceKind.HOUSE,
                                "",
                                h.getLevel().dimension().identifier().toString(),
                                new dev.friendai.foundation.spatial.Pos(anchor.getX(), anchor.getY(), anchor.getZ()),
                                4,
                                java.util.Set.of(),
                                dev.friendai.foundation.places.PlaceSource.MANUAL,
                                owner.getUUID(),
                                ""),
                        h.getLevel().getGameTime());
        return anchor;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void buildingScanFindsFloorsStairsDoorsAndRejectsOpenOrUnloadedSpaces(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "scan-owner", 3, 2, 3, true).player();
        BlockPos anchor = buildTwoStoreyHouse(h, owner);
        var scan = dev.friendai.features.interaction.minecraft.BuildingInteriorScanner.scan(h.getLevel(), anchor);
        h.assertTrue(scan.known(), "the enclosed two-storey house is recognized: " + scan.reason());
        h.assertValueEqual(
                scan.floors().size(), 2, "ground floor and upstairs are separate floors: " + scan.promptLine());
        h.assertTrue(scan.groundFloor().isPresent(), "a ground floor is resolved");
        h.assertTrue(scan.upstairs().isPresent(), "the reachable upstairs floor is resolved");
        h.assertTrue(scan.upstairs().orElseThrow().connectedToGround(), "the stairs connect both floors");
        h.assertTrue(scan.promptLine().contains("ground floor"), scan.promptLine());
        h.assertTrue(!scan.doorways().isEmpty(), "the open door is recorded as a doorway");
        h.assertTrue(!scan.stairs().isEmpty(), "the staircase cells are recorded");

        // A covered exterior spot has a roof but no enclosing walls and must not count as interior.
        for (int x = 11; x <= 13; x++) {
            for (int z = 9; z <= 11; z++) h.setBlock(x, 5, z, Blocks.STONE_BRICKS);
        }
        var porch = dev.friendai.features.interaction.minecraft.BuildingInteriorScanner.scan(
                h.getLevel(), h.absolutePos(new BlockPos(12, 2, 10)));
        h.assertTrue(!porch.known(), "a roofed open exterior spot is not an interior");

        // Breaking a walkable doorway in the wall opens the boundary; the scan reports uncertainty instead of guessing.
        h.setBlock(4, 2, 7, Blocks.AIR);
        h.setBlock(4, 3, 7, Blocks.AIR);
        var broken = dev.friendai.features.interaction.minecraft.BuildingInteriorScanner.scan(h.getLevel(), anchor);
        h.assertTrue(
                !broken.known(),
                "an incomplete boundary is unknown: " + broken.certainty() + " " + broken.reason() + " "
                        + broken.promptLine());
        var unloaded = dev.friendai.features.interaction.minecraft.BuildingInteriorScanner.scan(
                h.getLevel(), new BlockPos(900_000, 64, 900_000));
        h.assertTrue(
                !unloaded.known() && unloaded.reason().contains("not loaded"),
                "an unloaded chunk is reported as unknown: " + unloaded.reason());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1800)
    public void furnishesUpstairsRoomThroughOwnerOrderAndRefusesUnsafeTargets(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "furnish-owner", 3, 2, 3, true).player();
        BlockPos anchor = buildTwoStoreyHouse(h, owner);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 7, 2, 3);
        companion.setOwner(owner.getUUID());
        companion.inventory().addItem(new ItemStack(Items.BED.white(), 1));
        companion.inventory().addItem(new ItemStack(Items.CHEST, 2));
        companion.inventory().addItem(new ItemStack(Items.CRAFTING_TABLE, 1));
        var runtime = GameTestSupport.runtime(h);
        var outcome = new java.util.concurrent.atomic.AtomicReference<TaskStatus>();
        var summary = new java.util.concurrent.atomic.AtomicReference<String>("");
        var args = new JsonObject();
        args.addProperty("furniture", "bed,chest,chest,crafting_table");
        args.addProperty("room", "upstairs");
        var call = new dev.friendai.agent.llm.model.ToolCall("furnish-1", "furnish_room", args, args.toString(), null);
        var result = runtime.sessions()
                .runOwnerOrder(companion, call, owner.getName().getString());
        h.assertFalse(result.error(), result.content());
        companion.executionCoordinator().setEventSink(new TaskEventSink() {
            @Override
            public void onFinished(int id, String toolName, TaskStatus status, String summaryText) {
                outcome.set(status);
                summary.set(summaryText);
            }

            @Override
            public void onCancelled(int id, String toolName, String reason) {}
        });
        h.succeedWhen(() -> {
            companion.executionCoordinator().tick();
            h.assertTrue(
                    outcome.get() != null,
                    "waiting for the furnishing order to finish; current="
                            + companion.executionCoordinator().currentToolName() + " task="
                            + (companion.currentTask() == null
                                    ? "none"
                                    : companion.currentTask().describe())
                            + " pos=" + companion.blockPosition() + " result=" + result.content());
            if (outcome.get() == null) return;
            h.assertTrue(outcome.get() == TaskStatus.SUCCESS, "furnishing failed: " + summary.get());
            h.assertTrue(summary.get().contains("floor 1"), "summary names the furnished floor: " + summary.get());
            h.assertTrue(summary.get().contains("hut"), "summary names the house: " + summary.get());
            BlockPos standing = companion.blockPosition();
            h.assertTrue(
                    standing.getY() == h.absolutePos(new BlockPos(0, 6, 0)).getY(),
                    "the companion stands on the target floor, not outside or downstairs: " + standing);
            int beds = 0, chests = 0, tables = 0;
            int minX = anchor.getX() - 2, maxX = anchor.getX() + 4;
            int minZ = anchor.getZ() - 2, maxZ = anchor.getZ() + 4;
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    for (int y = anchor.getY(); y <= anchor.getY() + 5; y++) {
                        var state = h.getLevel().getBlockState(new BlockPos(x, y, z));
                        boolean onUpper = y == anchor.getY() + 4;
                        if (state.getBlock() instanceof BedBlock) {
                            h.assertTrue(onUpper, "the bed is upstairs at " + new BlockPos(x, y, z));
                            beds++;
                        } else if (state.is(Blocks.CHEST)) {
                            h.assertTrue(onUpper, "the chest is upstairs at " + new BlockPos(x, y, z));
                            chests++;
                            h.assertTrue(
                                    h.getLevel()
                                            .getBlockState(new BlockPos(x, y + 1, z))
                                            .isAir(),
                                    "the chest top stays open");
                        } else if (state.is(Blocks.CRAFTING_TABLE)) {
                            h.assertTrue(onUpper, "the crafting table is upstairs at " + new BlockPos(x, y, z));
                            tables++;
                        }
                    }
                }
            }
            h.assertValueEqual(beds, 2, "one bed pair upstairs");
            h.assertValueEqual(chests, 2, "two chests upstairs");
            h.assertValueEqual(tables, 1, "one crafting table upstairs");
            h.assertTrue(
                    h.getLevel()
                            .getBlockState(h.absolutePos(new BlockPos(7, 2, 4)))
                            .is(Blocks.OAK_DOOR),
                    "the front doorway is preserved");
            h.assertTrue(
                    h.getLevel()
                            .getBlockState(h.absolutePos(new BlockPos(8, 3, 6)))
                            .is(Blocks.OAK_STAIRS),
                    "the stairway is preserved");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void furnishingRefusesAmbiguousProtectedAndBlockedTargetsWithNoPlacements(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "furnish-refuse", 1, 2, 3, true).player();
        BlockPos anchor = buildTwoStoreyHouse(h, owner);
        var runtime = GameTestSupport.runtime(h);
        var outcome = new java.util.concurrent.atomic.AtomicReference<TaskStatus>();
        var summary = new java.util.concurrent.atomic.AtomicReference<String>("");
        var active = new java.util.concurrent.atomic.AtomicReference<CompanionEntity>();
        int[] phase = {0};
        Runnable start = new Runnable() {
            @Override
            public void run() {
                outcome.set(null);
                summary.set("");
                if (phase[0] == 0) {
                    CompanionEntity companion = freshFurnisher(h, owner, 7, 2, 1);
                    active.set(companion);
                    runtime.placeService()
                            .book(companion)
                            .remember(
                                    new dev.friendai.foundation.places.PlaceValues(
                                            "hut-two",
                                            dev.friendai.foundation.places.PlaceKind.HOUSE,
                                            "",
                                            h.getLevel()
                                                    .dimension()
                                                    .identifier()
                                                    .toString(),
                                            new dev.friendai.foundation.spatial.Pos(
                                                    anchor.getX() + 2, anchor.getY(), anchor.getZ()),
                                            4,
                                            java.util.Set.of(),
                                            dev.friendai.foundation.places.PlaceSource.MANUAL,
                                            owner.getUUID(),
                                            ""),
                                    h.getLevel().getGameTime());
                    beginFurnish(
                            runtime,
                            companion,
                            owner,
                            "{\"furniture\":\"bed,chest,crafting_table\",\"room\":\"upstairs\"}",
                            outcome,
                            summary);
                } else if (phase[0] == 1) {
                    CompanionEntity companion = freshFurnisher(h, owner, 7, 2, 1);
                    active.set(companion);
                    companion
                            .hands()
                            .overrideProtection(pos -> pos.getY() == anchor.getY() + 4
                                    && pos.getX() >= anchor.getX() - 2
                                    && pos.getX() <= anchor.getX() + 4
                                    && pos.getZ() >= anchor.getZ() - 2
                                    && pos.getZ() <= anchor.getZ() + 4);
                    beginFurnish(
                            runtime,
                            companion,
                            owner,
                            "{\"furniture\":\"bed,chest,crafting_table\",\"room\":\"upstairs\",\"place\":\"hut\"}",
                            outcome,
                            summary);
                } else {
                    CompanionEntity companion = freshFurnisher(h, owner, 7, 2, 1);
                    active.set(companion);
                    beginFurnish(
                            runtime,
                            companion,
                            owner,
                            "{\"furniture\":\"bed,chest,crafting_table\",\"room\":\"upstairs\",\"place\":\"hut\"}",
                            outcome,
                            summary);
                }
            }
        };
        start.run();
        h.succeedWhen(() -> {
            if (active.get() != null) active.get().executionCoordinator().tick();
            h.assertTrue(outcome.get() != null, "waiting for phase " + phase[0] + ": " + summary.get());
            if (phase[0] == 0) {
                h.assertTrue(
                        summary.get().contains("several houses"), "ambiguous houses ask which one: " + summary.get());
                h.assertTrue(countFurniture(h, anchor) == 0, "an ambiguous order places nothing");
                phase[0] = 1;
                start.run();
                return;
            }
            if (phase[0] == 1) {
                h.assertTrue(summary.get().contains("protected"), "a protected room is refused: " + summary.get());
                h.assertTrue(countFurniture(h, anchor) == 0, "a protected order places nothing");
                active.get().hands().overrideProtection(null);
                h.setBlock(8, 2, 5, Blocks.STONE_BRICKS);
                h.setBlock(8, 3, 6, Blocks.STONE_BRICKS);
                h.setBlock(8, 4, 7, Blocks.STONE_BRICKS);
                h.setBlock(8, 5, 8, Blocks.STONE_BRICKS);
                phase[0] = 2;
                start.run();
                return;
            }
            h.assertTrue(
                    summary.get().contains("blocked") || summary.get().contains("no reachable"),
                    "blocked stairs are refused: " + summary.get());
            h.assertTrue(countFurniture(h, anchor) == 0, "a blocked stairway places nothing");
        });
    }

    private static void beginFurnish(
            dev.friendai.server.runtime.ServerRuntime runtime,
            CompanionEntity companion,
            ServerPlayer owner,
            String json,
            java.util.concurrent.atomic.AtomicReference<TaskStatus> outcome,
            java.util.concurrent.atomic.AtomicReference<String> summary) {
        var args = JsonParser.parseString(json).getAsJsonObject();
        var call = new dev.friendai.agent.llm.model.ToolCall("furnish", "furnish_room", args, json, null);
        var result = runtime.sessions()
                .runOwnerOrder(companion, call, owner.getName().getString());
        companion.executionCoordinator().setEventSink(new TaskEventSink() {
            @Override
            public void onFinished(int id, String toolName, TaskStatus status, String summaryText) {
                if (!"furnish_room".equals(toolName)) return;
                outcome.set(status);
                summary.set(summaryText);
            }

            @Override
            public void onCancelled(int id, String toolName, String reason) {
                if (!"furnish_room".equals(toolName)) return;
                outcome.set(TaskStatus.FAILED);
                summary.set("CANCELLED: " + reason);
            }
        });
        if (result.error()) {
            outcome.set(TaskStatus.FAILED);
            summary.set("ERROR: " + result.content());
        }
    }

    private static CompanionEntity freshFurnisher(GameTestHelper h, ServerPlayer owner, int x, int y, int z) {
        CompanionEntity fresh = h.spawn(FriendaiEntities.COMPANION, x, y, z);
        fresh.setOwner(owner.getUUID());
        fresh.inventory().addItem(new ItemStack(Items.BED.white(), 1));
        fresh.inventory().addItem(new ItemStack(Items.CHEST, 1));
        fresh.inventory().addItem(new ItemStack(Items.CRAFTING_TABLE, 1));
        return fresh;
    }

    private static int countFurniture(GameTestHelper h, BlockPos anchor) {
        int count = 0;
        for (int x = anchor.getX() - 2; x <= anchor.getX() + 4; x++) {
            for (int z = anchor.getZ() - 2; z <= anchor.getZ() + 4; z++) {
                for (int y = anchor.getY(); y <= anchor.getY() + 4; y++) {
                    var state = h.getLevel().getBlockState(new BlockPos(x, y, z));
                    if (state.getBlock() instanceof BedBlock
                            || state.is(Blocks.CHEST)
                            || state.is(Blocks.CRAFTING_TABLE)) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void ownerPlacedCellIsCreditedWithoutDuplicateSpend(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.OAK_PLANKS, 4));
        BlockPos origin = h.absolutePos(new BlockPos(5, 2, 5));
        var blueprint = new dev.friendai.features.construction.blueprint.Blueprint(
                "pair",
                2,
                1,
                1,
                List.of(
                        new dev.friendai.features.construction.blueprint.BlockSpec(0, 0, 0, "minecraft:oak_planks"),
                        new dev.friendai.features.construction.blueprint.BlockSpec(1, 0, 0, "minecraft:oak_planks")));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new dev.friendai.features.construction.minecraft.task.BuildTask(
                        blueprint, origin, net.minecraft.world.level.block.Rotation.NONE, true, false),
                "build_structure");
        // The owner helps in parallel: the first planned cell is now correct before the companion reaches it.
        h.getLevel().setBlock(origin, Blocks.OAK_PLANKS.defaultBlockState(), 3);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(h.getBlockState(new BlockPos(5, 2, 5)).is(Blocks.OAK_PLANKS), "owner cell stays");
            h.assertTrue(h.getBlockState(new BlockPos(6, 2, 5)).is(Blocks.OAK_PLANKS), "remaining cell built");
            h.assertTrue(c.inventory().countItem(Items.OAK_PLANKS) >= 3, "the owner cell was not paid for again");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void placeAtCoordinates(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.SMOOTH_STONE));
        BlockPos target = h.absolutePos(new BlockPos(8, 2, 3));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        PlaceBlockTask task = place(Items.SMOOTH_STONE, target);
        runner.start(task, "place_block");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals("placed minecraft:smooth_stone at " + coords(target)),
                    "summary was " + result.summary);
            h.assertTrue(h.getBlockState(new BlockPos(8, 2, 3)).is(Blocks.SMOOTH_STONE), "block must be placed");
            h.assertTrue(c.inventory().countItem(Items.SMOOTH_STONE) == 0, "the item must be used");
            h.assertTrue(task.placedAt().equals(target), "placedAt was " + task.placedAt());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void placeFurnaceFacesCompanion(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.FURNACE));
        BlockPos target = h.absolutePos(new BlockPos(8, 2, 3));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(place(Items.FURNACE, target), "place_block");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    h.getBlockState(new BlockPos(8, 2, 3)).getValue(AbstractFurnaceBlock.FACING) == Direction.WEST,
                    "facing was " + h.getBlockState(new BlockPos(8, 2, 3)).getValue(AbstractFurnaceBlock.FACING));
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void placeNearbyAvoidsOwnerAndSelf(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        var owner = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        c.setOwner(owner.getUUID());
        c.inventory().addItem(new ItemStack(Items.CRAFTING_TABLE));
        BlockPos start = c.blockPosition();
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        PlaceBlockTask task = place(Items.CRAFTING_TABLE, null);
        runner.start(task, "place_block");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            BlockPos placed = task.placedAt();
            h.assertTrue(
                    h.getLevel().getBlockState(placed).is(Blocks.CRAFTING_TABLE), "table must be placed at " + placed);
            h.assertTrue(Math.sqrt(start.distSqr(placed)) <= 4.0, "placed too far away: " + placed);
            h.assertTrue(!placed.equals(c.blockPosition()), "must not place inside itself");
            h.assertTrue(
                    !placed.equals(owner.blockPosition())
                            && !placed.equals(owner.blockPosition().above()),
                    "must not place in the owner's cell");
            h.assertTrue(!h.getLevel().getBlockState(placed.below()).isAir(), "needs a floor below");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void placeOccupiedFails(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(8, 2, 3, Blocks.BRICKS);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.MUD_BRICKS));
        BlockPos target = h.absolutePos(new BlockPos(8, 2, 3));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(place(Items.MUD_BRICKS, target), "place_block");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "should fail: " + result.status);
        h.assertTrue(
                result.summary.equals(coords(target) + " is occupied by minecraft:bricks"),
                "summary was " + result.summary);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void placeNothingToPlaceAgainst(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.END_STONE));
        BlockPos target = h.absolutePos(new BlockPos(8, 5, 3));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(place(Items.END_STONE, target), "place_block");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "should fail: " + result.status);
        h.assertTrue(
                result.summary.equals("nothing to place against at " + coords(target)),
                "summary was " + result.summary);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void placeInUnloadedTerrainIsReported(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.END_STONE));
        int before = h.getLevel().getChunkSource().getLoadedChunksCount();
        BlockPos target = h.absolutePos(new BlockPos(2, 2, 2)).offset(2000, 0, 0);
        h.assertFalse(h.getLevel().hasChunkAt(target), "the target chunk should start unloaded");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        PlaceBlockTask task = place(Items.END_STONE, target);
        runner.start(task, "place_block");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "should fail: " + result.status);
        h.assertTrue(result.summary.endsWith("is in a chunk that is not loaded"), "summary was " + result.summary);
        h.assertTrue(
                h.getLevel().getChunkSource().getLoadedChunksCount() == before, "the failed look must not load chunks");
        h.assertTrue(c.inventory().countItem(Items.END_STONE) == 1, "the item must stay in the bag");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void placeWithoutItemFails(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(8, 2, 3));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(place(Items.END_STONE, target), "place_block");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "should fail: " + result.status);
        h.assertTrue(result.summary.equals("I don't have minecraft:end_stone"), "summary was " + result.summary);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void placeUsesMainHand(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.PURPUR_BLOCK));
        BlockPos target = h.absolutePos(new BlockPos(8, 2, 3));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(place(Items.PURPUR_BLOCK, target), "place_block");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(h.getBlockState(new BlockPos(8, 2, 3)).is(Blocks.PURPUR_BLOCK), "block must be placed");
            h.assertTrue(c.getMainHandItem().isEmpty(), "the main hand must be empty");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void placeRefusedReturnsItem(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.SUGAR_CANE));
        BlockPos target = h.absolutePos(new BlockPos(8, 2, 3));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(place(Items.SUGAR_CANE, target), "place_block");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals("couldn't place minecraft:sugar_cane at " + coords(target)),
                    "summary was " + result.summary);
            h.assertTrue(
                    c.inventory().countItem(Items.SUGAR_CANE) == 1,
                    "item must come back, have " + c.inventory().countItem(Items.SUGAR_CANE));
            h.assertTrue(c.hands().player().getInventory().isEmpty(), "the fake player inventory must be empty");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void placeSpotFilledWhileWalking(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.RED_NETHER_BRICKS));
        BlockPos target = h.absolutePos(new BlockPos(12, 2, 3));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(place(Items.RED_NETHER_BRICKS, target), "place_block");
        int[] ticks = {0};
        h.succeedWhen(() -> {
            runner.tick();
            if (++ticks[0] == 3) {
                h.setBlock(12, 2, 3, Blocks.NETHER_BRICKS);
            }
            h.assertTrue(ticks[0] >= 4, "waiting for the block change");
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals(coords(target) + " is occupied by minecraft:nether_bricks"),
                    "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void placeWallTorchUsesWallVariant(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(8, 3, 3, Blocks.STONE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.TORCH));
        BlockPos target = h.absolutePos(new BlockPos(8, 3, 4));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(place(Items.TORCH, target), "place_block");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals("placed minecraft:torch at " + coords(target)),
                    "summary was " + result.summary);
            h.assertTrue(
                    h.getBlockState(new BlockPos(8, 3, 4)).is(Blocks.WALL_TORCH),
                    "wall torch expected, got " + h.getBlockState(new BlockPos(8, 3, 4)));
            h.assertTrue(c.inventory().countItem(Items.TORCH) == 0, "the torch must be consumed");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void placeProtectedFails(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.QUARTZ_BLOCK));
        BlockPos target = h.absolutePos(new BlockPos(8, 2, 3));
        c.hands().overrideProtection(p -> p.equals(target));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(place(Items.QUARTZ_BLOCK, target), "place_block");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.contains("is protected by the server"),
                    "summary must name the server: " + result.summary);
            h.assertTrue(c.inventory().countItem(Items.QUARTZ_BLOCK) == 1, "item must come back");
        });
    }
}
