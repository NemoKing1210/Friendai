package dev.friendai.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolExecutor;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.mining.MiningBounds;
import dev.friendai.features.mining.minecraft.mining.ExcavationGuard;
import dev.friendai.features.mining.minecraft.task.MineBlocksTask;
import dev.friendai.features.navigation.minecraft.task.ApproachEntityTask;
import dev.friendai.features.navigation.minecraft.task.CircleTask;
import dev.friendai.features.navigation.minecraft.task.FollowTask;
import dev.friendai.features.navigation.minecraft.task.GoToTask;
import dev.friendai.features.navigation.minecraft.task.StayTask;
import dev.friendai.features.navigation.minecraft.task.TravelThroughPortalTask;
import dev.friendai.foundation.diagnostics.LogEntry;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.foundation.movement.Facing;
import dev.friendai.foundation.spatial.BreakProgress;
import dev.friendai.foundation.spatial.Cell;
import dev.friendai.foundation.spatial.CostModel;
import dev.friendai.foundation.spatial.GoalPoint;
import dev.friendai.foundation.spatial.Move;
import dev.friendai.foundation.spatial.Node;
import dev.friendai.foundation.spatial.Path;
import dev.friendai.foundation.spatial.PathStep;
import dev.friendai.foundation.spatial.PathingConfig;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.server.agent.CompanionSessions;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.block.BlockBreaker;
import dev.friendai.world.block.BlockMatcher;
import dev.friendai.world.block.Scaffold;
import dev.friendai.world.movement.Approach;
import dev.friendai.world.movement.LevelCellView;
import dev.friendai.world.movement.MaterialPicker;
import dev.friendai.world.movement.MoveHelper;
import dev.friendai.world.movement.Navigator;
import dev.friendai.world.movement.PathExecutor;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public class PathingTests {

    // Reserve the actual fixture footprint so the structure grid cannot place other tests inside it.
    private static final String ARENA = "friendai-gametest:arena_24";
    private static final String WIDE_ARENA = "friendai-gametest:pathing_wide";
    private static final String FOLLOW_ARENA = "friendai-gametest:arena_100";
    private static final String SHORT_CORRIDOR = "friendai-gametest:pathing_short_corridor";
    private static final String LONG_CORRIDOR = "friendai-gametest:pathing_long_corridor";

    /** What a finished task reported, so a test can wait for the outcome instead of a position. */
    private static final class Outcome implements TaskEventSink {
        TaskStatus status;
        String summary = "";
        /** The last few pathing decisions, so a timed-out test says why it could not walk. */
        final List<String> debug = new ArrayList<>();

        final List<String> notices = new ArrayList<>();

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {
            this.status = status;
            this.summary = summary;
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {
            this.status = TaskStatus.FAILED;
            this.summary = "cancelled: " + reason;
        }

        /** Whether the task logged that it went to gather bridge material; progress is logged, never announced. */
        boolean gathered;

        int searches;

        @Override
        public void onDebug(String text) {
            gathered |= text.startsWith("gathering ");
            if (text.startsWith("path ")) {
                searches++;
            }
            debug.add(text);
            if (debug.size() > 10) {
                debug.remove(0);
            }
        }

        @Override
        public void onNotice(String text) {
            notices.add(text);
        }

        String why() {
            return status + " " + summary + " last paths: " + debug;
        }
    }

    /** A companion whose pathing may not leave a 16x16 platform. */
    private static CompanionEntity walker(GameTestHelper h, float x, float y, float z) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, x, y, z);
        c.setPathBounds(new AABB(h.absoluteVec(new Vec3(-1, -1, -1)), h.absoluteVec(new Vec3(17, 12, 17))));
        return c;
    }

    private static void walkTo(CompanionEntity c, GameTestHelper h, Outcome out, double x, double y, double z) {
        c.executionCoordinator().setEventSink(out);
        c.executionCoordinator().start(new GoToTask(h.absoluteVec(new Vec3(x, y, z))), "go_to");
    }

    /** One orbit fixture's recorded trajectory: the relative points walked and which eighth of the ring was entered. */
    private static final class OrbitTrace {
        final boolean[] sectors = new boolean[8];
        final List<double[]> path = new ArrayList<>();
        double farthest;

        OrbitTrace(GameTestHelper h, CompanionEntity companion, Vec3 center) {
            h.onEachTick(() -> {
                if (companion.isRemoved()) return;
                double dx = companion.getX() - center.x;
                double dz = companion.getZ() - center.z;
                double distance = Math.hypot(dx, dz);
                farthest = Math.max(farthest, distance);
                path.add(new double[] {dx, dz});
                if (distance < 0.5) return;
                int sector = (int) Math.floor(((Math.atan2(dz, dx) + 2 * Math.PI) % (2 * Math.PI)) / (2 * Math.PI / 8));
                sectors[sector] = true;
            });
        }

        int coveredSectors() {
            int covered = 0;
            for (boolean sector : sectors) {
                if (sector) covered++;
            }
            return covered;
        }
    }

    private static Vec3 orbitCenter(GameTestHelper h, int floor) {
        return h.absoluteVec(new Vec3(10.5, floor + 1, 10.5));
    }

    private static CompanionEntity ringWalker(GameTestHelper h, int floor) {
        return h.spawn(FriendaiEntities.COMPANION, 14.5f, floor + 1, 10.5f);
    }

    private static void assertBlock(
            GameTestHelper h, int x, int y, int z, net.minecraft.world.level.block.Block block, String what) {
        BlockState state = h.getLevel().getBlockState(h.absolutePos(new BlockPos(x, y, z)));
        h.assertTrue(state.is(block), what + " at " + x + " " + y + " " + z + " is " + state);
    }

    private static Cell cellAt(LevelCellView view, GameTestHelper h, int x, int y, int z) {
        return cellAt(view, h.absolutePos(new BlockPos(x, y, z)));
    }

    private static Cell cellAt(LevelCellView view, BlockPos absolute) {
        return view.at(absolute.getX(), absolute.getY(), absolute.getZ());
    }

    @GameTest(structure = ARENA)
    public void cellViewClassifiesBlocks(GameTestHelper h) {
        GameTestSupport.platform(h, 10);
        h.setBlock(new BlockPos(2, 2, 2), Blocks.STONE);
        h.setBlock(new BlockPos(3, 2, 2), Blocks.OAK_PLANKS);
        h.setBlock(new BlockPos(4, 2, 2), Blocks.WATER);
        h.setBlock(new BlockPos(5, 2, 2), Blocks.MAGMA_BLOCK);
        h.setBlock(new BlockPos(6, 2, 2), Blocks.STONE_SLAB);
        h.setBlock(new BlockPos(7, 2, 2), Blocks.CARPET.pick(net.minecraft.world.item.DyeColor.WHITE));
        h.setBlock(new BlockPos(2, 2, 5), Blocks.OAK_FENCE);
        h.setBlock(new BlockPos(3, 2, 5), Blocks.SCAFFOLDING);
        h.setBlock(new BlockPos(4, 2, 5), Blocks.OAK_LOG);
        h.setBlock(new BlockPos(6, 2, 5), Blocks.RAIL);

        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 1, 2, 1);
        LevelCellView bare = new LevelCellView(c, PathingConfig.DEFAULTS, CostModel.DEFAULTS);

        h.assertTrue(cellAt(bare, h, 2, 2, 2).kind() == Cell.Kind.SOLID, "stone");
        h.assertFalse(cellAt(bare, h, 3, 2, 2).breakable(), "planks are blacklisted");
        h.assertTrue(cellAt(bare, h, 4, 2, 2).kind() == Cell.Kind.WATER, "water");
        h.assertTrue(cellAt(bare, h, 4, 2, 2).placeable(), "water can be filled");
        h.assertTrue(cellAt(bare, h, 5, 2, 2).kind() == Cell.Kind.HAZARD, "magma");
        h.assertTrue(cellAt(bare, h, 6, 2, 2).kind() == Cell.Kind.PARTIAL, "slab");
        h.assertTrue(Math.abs(cellAt(bare, h, 6, 2, 2).top() - 0.5) < 1.0e-6, "a bottom slab is half a block");
        h.assertTrue(Math.abs(cellAt(bare, h, 7, 2, 2).top() - 0.0625) < 1.0e-6, "a carpet is a sixteenth");
        h.assertTrue(Math.abs(cellAt(bare, h, 2, 2, 2).top() - 1.0) < 1.0e-6, "stone is a full block");
        h.assertTrue(cellAt(bare, h, 2, 2, 5).kind() == Cell.Kind.TALL, "fence");
        h.assertTrue(cellAt(bare, h, 3, 2, 5).kind() == Cell.Kind.CLIMBABLE, "scaffolding");

        h.assertFalse(cellAt(bare, h, 6, 2, 5).placeable(), "a rail is not replaceable");

        BlockPos logPos = h.absolutePos(new BlockPos(4, 2, 5));
        BlockState log = h.getLevel().getBlockState(logPos);
        int expected = BreakProgress.ticksToBreak(log.getDestroySpeed(h.getLevel(), logPos), 1f, true)
                + CostModel.DEFAULTS.logPenalty();
        h.assertTrue(
                cellAt(bare, logPos).breakTicks() == expected,
                "log ticks " + cellAt(bare, logPos).breakTicks() + " != " + expected);

        int bareStone = cellAt(bare, h.absolutePos(new BlockPos(2, 2, 2))).breakTicks();
        c.inventory().addItem(new ItemStack(Items.WOODEN_PICKAXE));
        LevelCellView armed = new LevelCellView(c, PathingConfig.DEFAULTS, CostModel.DEFAULTS);
        h.assertTrue(
                cellAt(armed, h.absolutePos(new BlockPos(2, 2, 2))).breakTicks() < bareStone,
                "a pickaxe breaks stone faster");
        h.succeed();
    }

    @GameTest(structure = ARENA, maxTicks = 20)
    public void hazardPredicateCoversLavaAndFire(GameTestHelper h) {
        h.assertTrue(LevelCellView.hazardous(Blocks.LAVA.defaultBlockState()), "lava");
        h.assertTrue(LevelCellView.hazardous(Blocks.FIRE.defaultBlockState()), "fire");
        h.assertTrue(LevelCellView.hazardous(Blocks.CACTUS.defaultBlockState()), "cactus");
        h.assertFalse(LevelCellView.hazardous(Blocks.STONE.defaultBlockState()), "stone");
        h.assertFalse(LevelCellView.hazardous(Blocks.WATER.defaultBlockState()), "water");
        h.succeed();
    }

    @GameTest(structure = ARENA)
    public void materialPickerPrefersDirt(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 1, 2, 1);
        c.inventory().addItem(new ItemStack(Items.DIRT, 5));
        c.inventory().addItem(new ItemStack(Items.OAK_PLANKS, 3));
        c.inventory().addItem(new ItemStack(Items.SAND, 4));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 2));

        MaterialPicker picker = new MaterialPicker(PathingConfig.DEFAULTS);
        h.assertTrue(picker.count(c.inventory()) == 7, "count " + picker.count(c.inventory()));
        h.assertTrue(picker.cheapestPrice(c.inventory()) == 1.0, "price " + picker.cheapestPrice(c.inventory()));
        Optional<ItemStack> taken = picker.takeCheapest(c.inventory());
        h.assertTrue(taken.isPresent(), "nothing taken");
        h.assertTrue(taken.get().is(Items.DIRT), "took " + taken.get());
        h.assertTrue(
                c.inventory().countItem(Items.DIRT) == 4,
                "dirt left " + c.inventory().countItem(Items.DIRT));
        h.succeed();
    }

    @GameTest(structure = ARENA)
    public void protectedWallIsNotDug(GameTestHelper h) {
        GameTestSupport.platform(h, 10);
        int wallX = h.absolutePos(new BlockPos(5, 2, 0)).getX();
        for (int z = 0; z < 8; z++) {
            for (int y = 2; y <= 3; y++) {
                h.setBlock(new BlockPos(5, y, z), Blocks.STONE);
            }
        }
        h.setBlock(new BlockPos(2, 2, 2), Blocks.STONE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 1, 2, 1);
        c.hands().overrideProtection(p -> p.getX() == wallX);

        LevelCellView view = new LevelCellView(c, PathingConfig.DEFAULTS, CostModel.DEFAULTS);
        for (int z = 0; z < 8; z++) {
            for (int y = 2; y <= 3; y++) {
                h.assertTrue(cellAt(view, h, 5, y, z).breakTicks() == -1, "wall at y=" + y + " z=" + z);
            }
        }
        h.assertTrue(cellAt(view, h, 2, 2, 2).breakTicks() > 0, "stone outside the wall stays breakable");
        h.succeed();
    }

    @GameTest(structure = ARENA, maxTicks = 800)
    public void walksThroughAClosedDoor(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int z = 0; z <= 15; z++) {
            for (int y = 2; y <= 3; y++) {
                if (z != 8) {
                    h.setBlock(new BlockPos(8, y, z), Blocks.STONE);
                }
            }
        }
        doorAt(h, 8, 2, 8, false);

        CompanionEntity c = walker(h, 2, 2, 8);
        LevelCellView shut = new LevelCellView(c, PathingConfig.DEFAULTS, CostModel.DEFAULTS);
        h.assertTrue(cellAt(shut, h, 8, 2, 8).kind() == Cell.Kind.DOOR, "a shut door is a cell the walk can open");

        doorAt(h, 8, 2, 8, true);
        LevelCellView opened = new LevelCellView(c, PathingConfig.DEFAULTS, CostModel.DEFAULTS);
        h.assertTrue(
                cellAt(opened, h, 8, 2, 8).kind() == Cell.Kind.PASSABLE,
                "an open door is a passage, not a wall the route turns back from");

        // Shut again for the walk: the route has to open it and keep the step it planned.
        doorAt(h, 8, 2, 8, false);
        Outcome out = new Outcome();
        walkTo(c, h, out, 12.5, 2, 8.5);
        h.succeedWhen(() -> {
            h.assertTrue(out.status == TaskStatus.SUCCESS, "go_to did not finish: " + out.why());
            BlockState door = h.getBlockState(new BlockPos(8, 2, 8));
            h.assertTrue(door.is(Blocks.OAK_DOOR), "the door disappeared: " + door + "; paths: " + out.debug);
            h.assertTrue(
                    !door.getValue(DoorBlock.OPEN),
                    "the door should close behind the companion: " + door + "; paths: " + out.debug);
        });
    }

    /**
     * A protected door is not opened on the way through: the guard is checked at the world action, not only when the
     * route was planned, because protection can change while the body walks.
     */
    @GameTest(structure = ARENA, maxTicks = 800)
    public void aProtectedDoorIsNotOpenedOnTheWay(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int z = 0; z <= 15; z++) {
            for (int y = 2; y <= 3; y++) {
                if (z != 8) {
                    h.setBlock(new BlockPos(8, y, z), Blocks.STONE);
                }
            }
        }
        doorAt(h, 8, 2, 8, false);
        CompanionEntity c = walker(h, 2, 2, 8);
        BlockPos lower = h.absolutePos(new BlockPos(8, 2, 8));
        BlockPos upper = h.absolutePos(new BlockPos(8, 3, 8));
        // Both halves are protected: the walk may not right-click either one open.
        c.hands().overrideProtection(pos -> pos.equals(lower) || pos.equals(upper));
        Outcome out = new Outcome();
        walkTo(c, h, out, 12.5, 2, 8.5);

        h.succeedWhen(() -> {
            h.assertTrue(out.status != null && out.status != TaskStatus.RUNNING, "waiting for the walk: " + out.why());
            h.assertTrue(
                    !h.getBlockState(new BlockPos(8, 2, 8)).getValue(DoorBlock.OPEN),
                    "a protected door must not be opened by the route: " + out.why());
            h.assertTrue(
                    !h.getBlockState(new BlockPos(8, 3, 8)).getValue(DoorBlock.OPEN),
                    "the protected upper half must not be opened either");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 100)
    public void approachDoesNotReachThroughAWall(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(new BlockPos(3, 2, 8), Blocks.STONE);
        h.setBlock(new BlockPos(3, 3, 8), Blocks.STONE);
        h.setBlock(new BlockPos(4, 2, 8), Blocks.STONE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 8);
        BlockPos target = h.absolutePos(new BlockPos(4, 2, 8));
        TaskContext context = new TaskContext(c, h.getLevel());
        h.assertTrue(
                new Approach(target).tick(context) != Approach.State.IN_REACH,
                "a block behind two stone blocks is not within reach");

        h.setBlock(new BlockPos(3, 2, 8), Blocks.AIR);
        h.setBlock(new BlockPos(3, 3, 8), Blocks.AIR);
        h.assertTrue(
                new Approach(target).tick(context) == Approach.State.IN_REACH,
                "with the wall gone the same block is in reach");
        h.succeed();
    }

    @GameTest(structure = ARENA, maxTicks = 600)
    public void goToDoesNotArriveAtTheFootOfAPillar(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int y = 2; y <= 4; y++) {
            h.setBlock(new BlockPos(8, y, 8), Blocks.STONE);
        }
        CompanionEntity c = walker(h, 2, 2, 8);
        Outcome out = new Outcome();
        walkTo(c, h, out, 8.5, 5, 8.5);
        h.succeedWhen(() -> h.assertTrue(
                out.status == TaskStatus.FAILED,
                "the top of a three-block pillar is not reached from its foot: " + out.why()));
    }

    @GameTest(structure = ARENA, maxTicks = 500)
    public void shallowWaterIsWadedNotSwum(GameTestHelper h) {
        int floor = 32;
        GameTestSupport.platformAt(h, floor, 14);
        for (int x = 5; x <= 9; x++) {
            for (int z = 1; z <= 5; z++) {
                h.setBlock(new BlockPos(x, floor + 1, z), Blocks.WATER);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 3);
        Outcome out = new Outcome();
        walkTo(c, h, out, 11.5, floor + 1, 3.5);
        boolean[] swam = {false};
        h.onEachTick(() -> swam[0] |= c.isInWater() && c.getPose() == Pose.SWIMMING);
        h.succeedWhen(() -> {
            h.assertTrue(
                    out.status == TaskStatus.SUCCESS,
                    "did not cross the shallow pond: " + out.why() + " at " + c.position());
            h.assertFalse(swam[0], "a one-block pond is waded upright, not swum");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 400)
    public void deepWaterIsSwum(GameTestHelper h) {
        int floor = 250;
        GameTestSupport.platformAt(h, floor, 14);
        for (int x = 5; x <= 9; x++) {
            for (int z = 1; z <= 5; z++) {
                h.setBlock(new BlockPos(x, floor + 1, z), Blocks.WATER);
                h.setBlock(new BlockPos(x, floor + 2, z), Blocks.WATER);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 3);
        Outcome out = new Outcome();
        walkTo(c, h, out, 11.5, floor + 1, 3.5);
        boolean[] swam = {false};
        h.onEachTick(() -> swam[0] |= c.isInWater() && c.getPose() == Pose.SWIMMING);
        h.succeedWhen(() -> {
            h.assertTrue(out.status == TaskStatus.SUCCESS, "did not cross the deep channel: " + out.why());
            h.assertTrue(swam[0], "a two-block channel is swum, not waded upright");
        });
    }

    private static void doorAt(GameTestHelper h, int x, int y, int z, boolean open) {
        // The wall runs north-south, so the doorway runs east-west and the door's own facing must match it.
        BlockState lower = Blocks.OAK_DOOR
                .defaultBlockState()
                .setValue(DoorBlock.FACING, Direction.EAST)
                .setValue(DoorBlock.HINGE, DoorHingeSide.LEFT)
                .setValue(DoorBlock.OPEN, open)
                .setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER);
        h.setBlock(new BlockPos(x, y, z), lower);
        h.setBlock(new BlockPos(x, y + 1, z), lower.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
    }

    @GameTest(structure = ARENA, maxTicks = 100)
    public void taskDebugReachesLog(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionSessions brains = GameTestSupport.runtime(server).sessions();
        CompanionEntity c = CompanionManager.get(server).summon(player);
        // The task listener is installed with the owner's brain entry, as it already is for notices.
        brains.currentPrompt(player.getUUID());
        c.executionCoordinator().debug("path test");
        List<LogEntry> log = brains.debug().logOf(player.getUUID()).after(0, 50);
        h.assertTrue(
                log.stream().anyMatch(e -> e.kind() == LogKind.TASK && e.text().contains("path test")),
                "debug line must reach the owner's log: " + log);
        h.succeed();
    }

    @GameTest(structure = ARENA, maxTicks = 800)
    public void goToBridgesPitWithDirt(GameTestHelper h) {
        GameTestSupport.platformAt(h, 1, 16);
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y = 2; y <= 5; y++) {
                    boolean pit = x >= 6 && x <= 9;
                    h.setBlock(x, y, z, pit ? Blocks.AIR : Blocks.STONE);
                }
            }
        }
        CompanionEntity c = walker(h, 2, 6, 8);
        c.inventory().addItem(new ItemStack(Items.DIRT, 16));
        Outcome out = new Outcome();
        walkTo(c, h, out, 12.5, 6, 8.5);
        h.succeedWhen(() -> {
            h.assertTrue(out.status == TaskStatus.SUCCESS, "go_to did not finish: " + out.why());
            int bridged = 0;
            for (int x = 6; x <= 9; x++) {
                for (int z = 7; z <= 9; z++) {
                    BlockState state = h.getLevel().getBlockState(h.absolutePos(new BlockPos(x, 5, z)));
                    if (state.is(Blocks.DIRT)) {
                        bridged++;
                    }
                }
            }
            // Four empty cells are one more than a leap clears, so it has to bridge at least one and leaps the rest.
            h.assertTrue(bridged >= 1, "bridged " + bridged + " cells of the pit row with dirt");
        });
    }

    /** A 6-deep pit walled in unbreakable planks with a dirt mound on the near side, the only material around. */
    private static void plankPitWithDirtMound(GameTestHelper h) {
        GameTestSupport.platformAt(h, 1, 16);
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y = 2; y <= 7; y++) {
                    boolean pit = x >= 6 && x <= 10;
                    // Planks are blacklisted, so the only way across the 4-deep pit is to build over it.
                    h.setBlock(x, y, z, pit ? Blocks.AIR : Blocks.OAK_PLANKS);
                }
            }
        }
        for (int x = 6; x <= 10; x++) {
            for (int z = 0; z < 16; z++) {
                h.setBlock(x, 1, z, Blocks.LAVA);
                // The framework caps the arena with barriers, which would be a walkable shelf over the pit.
                h.setBlock(x, 8, z, Blocks.AIR);
                h.setBlock(x, 9, z, Blocks.AIR);
            }
        }
        for (int x = 2; x <= 4; x++) {
            for (int z = 7; z <= 9; z++) {
                for (int y = 8; y <= 9; y++) {
                    h.setBlock(x, y, z, Blocks.DIRT);
                }
            }
        }
    }

    @GameTest(structure = ARENA, maxTicks = 800)
    public void goToGathersDirtThenBridges(GameTestHelper h) {
        plankPitWithDirtMound(h);
        CompanionEntity c = walker(h, 5, 8, 8);
        c.setPathBounds(new AABB(h.absoluteVec(new Vec3(0, 0, 5)), h.absoluteVec(new Vec3(16, 14, 11))));
        for (int z = 7; z <= 9; z++) {
            Vec3 viewpoint = h.absoluteVec(new Vec3(5.5, 8, z + 0.5));
            c.teleportTo(viewpoint.x, viewpoint.y, viewpoint.z);
            h.assertTrue(
                    GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(4, 9, z))),
                    "the dirt mound edge at z=" + z + " must be directly visible before it can be chosen");
        }
        Vec3 start = h.absoluteVec(new Vec3(5.5, 8, 8.5));
        c.teleportTo(start.x, start.y, start.z);
        Outcome out = new Outcome();
        walkTo(c, h, out, 14.5, 8, 8.5);
        h.succeedWhen(() -> {
            h.assertTrue(out.status == TaskStatus.SUCCESS, "go_to did not finish: " + out.why());
            int bridged = 0;
            for (int x = 6; x <= 10; x++) {
                for (int y = 2; y <= 14; y++) {
                    for (int z = 5; z <= 11; z++) {
                        BlockState state = h.getLevel().getBlockState(h.absolutePos(new BlockPos(x, y, z)));
                        if (state.is(Blocks.DIRT)) {
                            bridged++;
                        }
                    }
                }
            }
            h.assertTrue(
                    bridged >= 1,
                    "bridged " + bridged + " cells of the pit row; dirt="
                            + c.inventory().countItem(Items.DIRT) + ", notices=" + out.notices + ", companion="
                            + c.blockPosition() + "; paths: " + out.debug);
            h.assertTrue(out.gathered, "no gathering log line, last: " + out.debug);
            h.assertTrue(
                    out.notices.stream().noneMatch(text -> text.startsWith("gathering ")),
                    "gathering must not wake the brain: " + out.notices);
        });
    }

    @GameTest(structure = ARENA, maxTicks = 800, environment = "friendai-gametest:pathing_stone_under_dirt")
    public void minesStoneUnderDirt(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(new BlockPos(8, 2, 8), Blocks.POLISHED_ANDESITE);
        h.setBlock(new BlockPos(8, 3, 8), Blocks.DIRT);
        h.setBlock(new BlockPos(8, 4, 8), Blocks.DIRT);
        CompanionEntity c = walker(h, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.WOODEN_PICKAXE));
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, 2, 8))),
                "andesite should be directly visible beneath the dirt cap");
        MineBlocksTask task = new MineBlocksTask(
                BlockMatcher.parse("minecraft:polished_andesite").orElseThrow(), 1, 32);
        Outcome out = new Outcome();
        c.executionCoordinator().setEventSink(out);
        c.executionCoordinator().start(task, "mine_blocks");
        h.succeedWhen(() -> {
            h.assertTrue(out.status == TaskStatus.SUCCESS, "mine_blocks did not finish: " + out.why());
            BlockState left = h.getLevel().getBlockState(h.absolutePos(new BlockPos(8, 2, 8)));
            h.assertTrue(left.isAir(), "andesite still there: " + left);
            h.assertTrue(
                    c.inventory().countItem(Items.POLISHED_ANDESITE) >= 1,
                    "andesite collected: " + c.inventory().countItem(Items.POLISHED_ANDESITE));
        });
    }

    @GameTest(structure = ARENA, maxTicks = 1600)
    public void minesWholeLogColumn(GameTestHelper h) {
        int floor = 22;
        GameTestSupport.platformAt(h, floor, 16);
        for (int y = floor + 1; y <= floor + 8; y++) {
            h.setBlock(new BlockPos(8, y, 8), Blocks.CHERRY_LOG);
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 2);
        c.setPathBounds(
                new AABB(h.absoluteVec(new Vec3(-1, floor - 2, -1)), h.absoluteVec(new Vec3(17, floor + 11, 17))));
        for (int y = floor + 1; y <= floor + 8; y++) {
            h.assertTrue(
                    GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, y, 8))),
                    "log at y=" + y + " should be directly visible");
        }
        // Dirt to pillar up beside the column: the upper logs are out of reach from the ground.
        c.inventory().addItem(new ItemStack(Items.DIRT, 16));
        MineBlocksTask task =
                new MineBlocksTask(BlockMatcher.parse("minecraft:cherry_log").orElseThrow(), 8, 32);
        Outcome out = new Outcome();
        c.executionCoordinator().setEventSink(out);
        c.executionCoordinator().start(task, "mine_blocks");
        h.succeedWhen(() -> {
            h.assertTrue(
                    out.status == TaskStatus.SUCCESS,
                    "mine_blocks did not finish: " + out.why() + " at " + c.position() + " " + task.debugStatus());
            int left = 0;
            for (int y = floor + 1; y <= floor + 8; y++) {
                if (h.getLevel()
                        .getBlockState(h.absolutePos(new BlockPos(8, y, 8)))
                        .is(Blocks.CHERRY_LOG)) {
                    left++;
                }
            }
            h.assertTrue(left == 0, "logs left: " + left);
            // The drops of a tall column land on the ground below it, where the mining task's sweep at the last
            // broken block collects them; the mined count is what the task promises.
            h.assertTrue(
                    c.inventory().countItem(Items.CHERRY_LOG) >= 1,
                    "logs collected: " + c.inventory().countItem(Items.CHERRY_LOG));
        });
    }

    @GameTest(structure = ARENA, maxTicks = 800)
    public void gatheringLeavesProtectedBlocks(GameTestHelper h) {
        plankPitWithDirtMound(h);
        CompanionEntity c = walker(h, 1, 8, 8);
        c.setPathBounds(new AABB(h.absoluteVec(new Vec3(0, 0, 5)), h.absoluteVec(new Vec3(16, 14, 11))));
        // The mound is protected as a spawn region would be: gathering must leave it alone, so the pit stays
        // uncrossable.
        BlockPos mound = h.absolutePos(new BlockPos(2, 8, 7));
        c.hands()
                .overrideProtection(pos -> pos.getX() >= mound.getX()
                        && pos.getX() <= mound.getX() + 2
                        && pos.getZ() >= mound.getZ()
                        && pos.getZ() <= mound.getZ() + 2
                        && pos.getY() >= mound.getY()
                        && pos.getY() <= mound.getY() + 1);
        Outcome out = new Outcome();
        walkTo(c, h, out, 12.5, 8, 8.5);
        h.succeedWhen(() -> {
            h.assertTrue(out.status == TaskStatus.FAILED, "go_to should have refused: " + out.why());
            int left = 0;
            for (int x = 2; x <= 4; x++) {
                for (int z = 7; z <= 9; z++) {
                    for (int y = 8; y <= 9; y++) {
                        if (h.getLevel()
                                .getBlockState(h.absolutePos(new BlockPos(x, y, z)))
                                .is(Blocks.DIRT)) {
                            left++;
                        }
                    }
                }
            }
            h.assertTrue(left == 18, "protected dirt was broken: " + left + " of 18 left");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 1200, environment = "friendai-gametest:pathing_plank_wall")
    public void goToWalksAroundPlankWall(GameTestHelper h) {
        int floor = 160;
        GameTestSupport.platformAt(h, floor, 16);
        GameTestSupport.enclose(h, floor, 16, 3);
        for (int z = 1; z <= 12; z++) {
            for (int y = floor + 1; y <= floor + 3; y++) {
                h.setBlock(8, y, z, Blocks.OAK_PLANKS);
            }
        }
        CompanionEntity c = platformWalker(h, floor, 2, 8);
        Outcome out = new Outcome();
        walkTo(c, h, out, 13.5, floor + 1, 8.5);
        h.succeedWhen(() -> {
            h.assertTrue(
                    out.status == TaskStatus.SUCCESS,
                    "go_to did not finish: " + out.why() + " at " + c.position() + " after " + c.tickCount
                            + " entity ticks, alive=" + c.isAlive() + ", removed=" + c.getRemovalReason()
                            + ", suspended=" + c.executionCoordinator().suspended());
            for (int z = 1; z <= 12; z++) {
                for (int y = floor + 1; y <= floor + 3; y++) {
                    assertBlock(h, 8, y, z, Blocks.OAK_PLANKS, "wall");
                }
            }
        });
    }

    @GameTest(structure = ARENA, maxTicks = 1200)
    public void protectedWallIsWalkedAround(GameTestHelper h) {
        int floor = 14;
        GameTestSupport.platformAt(h, floor, 16);
        int wallX = h.absolutePos(new BlockPos(8, floor + 1, 0)).getX();
        for (int z = 1; z <= 12; z++) {
            for (int y = floor + 1; y <= floor + 3; y++) {
                h.setBlock(8, y, z, Blocks.STONE);
            }
        }
        CompanionEntity c = platformWalker(h, floor, 2, 8);
        c.hands().overrideProtection(p -> p.getX() == wallX);
        Outcome out = new Outcome();
        walkTo(c, h, out, 13.5, floor + 1, 8.5);
        h.succeedWhen(() -> {
            h.assertTrue(
                    out.status == TaskStatus.SUCCESS,
                    "go_to did not finish: " + out.why() + " at " + c.position() + " after " + c.tickCount
                            + " entity ticks");
            for (int z = 1; z <= 12; z++) {
                for (int y = floor + 1; y <= floor + 3; y++) {
                    assertBlock(h, 8, y, z, Blocks.STONE, "protected wall");
                }
            }
        });
    }

    @GameTest(structure = ARENA, maxTicks = 1200)
    public void tunnelBesideLavaRefused(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        // A stone wall at x=8 with a sealed lava seam right behind it: breaking the wall would open onto lava.
        for (int z = 0; z <= 12; z++) {
            for (int y = 2; y <= 4; y++) {
                h.setBlock(8, y, z, Blocks.STONE);
                h.setBlock(10, y, z, Blocks.STONE);
            }
            h.setBlock(9, 3, z, Blocks.STONE);
            h.setBlock(9, 2, z, z == 0 || z == 12 ? Blocks.STONE : Blocks.LAVA);
        }
        CompanionEntity c = walker(h, 2, 2, 8);
        h.onEachTick(() -> h.assertFalse(c.isOnFire(), "the companion caught fire"));
        Outcome out = new Outcome();
        walkTo(c, h, out, 13.5, 2, 8.5);
        h.succeedWhen(() -> {
            h.assertTrue(out.status == TaskStatus.SUCCESS, "go_to did not finish: " + out.why());
            for (int z = 1; z <= 11; z++) {
                assertBlock(h, 9, 2, z, Blocks.LAVA, "sealed lava");
            }
        });
    }

    @GameTest(structure = ARENA, maxTicks = 1200)
    public void goToFollowsShiftingTarget(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = walker(h, 2, 2, 2);
        MoveHelper mover = new MoveHelper(1.0, 1.5);
        TaskContext context = new TaskContext(c, h.getLevel());
        Vec3 finalTarget = h.absoluteVec(new Vec3(14.5, 2, 2.5));
        h.succeedWhen(() -> {
            int step = Math.min(4, (int) (h.getTick() / 20));
            double x = 6 + 2.0 * step;
            mover.tick(context, h.absoluteVec(new Vec3(x + 0.5, 2, 2.5)));
            double distance = c.position().distanceTo(finalTarget);
            h.assertTrue(
                    h.getTick() >= 100 && distance <= 1.75,
                    "still " + distance + " blocks away on tick " + h.getTick());
        });
    }

    @GameTest(structure = ARENA, maxTicks = 400)
    public void goToArrivesOnACarpet(GameTestHelper h) {
        int floor = 150;
        GameTestSupport.platformAt(h, floor, 12);
        for (int x = 6; x <= 8; x++) {
            h.setBlock(new BlockPos(x, floor + 1, 2), Blocks.CARPET.pick(net.minecraft.world.item.DyeColor.WHITE));
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 2);
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context);
        Vec3 target = h.absoluteVec(new Vec3(7.5, floor + 2, 2.5));
        navigator.setGoal(new GoalPoint(target.x, target.y, target.z, 0.3, 0.5));
        Navigator.State[] state = {Navigator.State.SEARCHING};
        h.onEachTick(() -> state[0] = navigator.tick(context));
        h.succeedWhen(() -> {
            h.assertTrue(state[0] == Navigator.State.ARRIVED, "not on carpet: " + state[0] + " at " + c.position());
            h.assertTrue(
                    Math.abs(c.getY() - (target.y - 0.9375)) < 0.1, "feet should rest on the carpet: " + c.position());
        });
    }

    @GameTest(structure = ARENA, maxTicks = 400)
    public void navigatorDoesNotJumpOntoATwoBlockStackFromACarpet(GameTestHelper h) {
        int floor = 180;
        GameTestSupport.platformAt(h, floor, 12);
        h.setBlock(new BlockPos(6, floor + 1, 2), Blocks.CARPET.pick(net.minecraft.world.item.DyeColor.WHITE));
        h.setBlock(new BlockPos(7, floor + 1, 2), Blocks.STONE);
        h.setBlock(new BlockPos(7, floor + 2, 2), Blocks.STONE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 5, floor + 1, 2);
        TaskContext context = new TaskContext(c, h.getLevel());
        // No placement: the two-high stack has no walking route, and a pillar is not the answer under test.
        Navigator navigator = new Navigator(context, false);
        Vec3 target = h.absoluteVec(new Vec3(7.5, floor + 3, 2.5));
        navigator.setGoal(new GoalPoint(target.x, target.y, target.z, 0.3, 0.5));
        Navigator.State[] state = {Navigator.State.SEARCHING};
        List<PathStep> impossible = new ArrayList<>();
        h.onEachTick(() -> {
            state[0] = navigator.tick(context);
            Path plan = navigator.plan();
            if (plan == null) {
                return;
            }
            for (PathStep step : plan.steps()) {
                // The carpet leaves the feet almost a block below its node, so this is a 1.94-block rise.
                if (step.move() == Move.ASCEND
                        && step.from().x() == 6
                        && step.from().z() == 2
                        && step.to().x() == 7
                        && step.to().z() == 2) {
                    impossible.add(step);
                }
            }
        });
        h.succeedWhen(() -> {
            h.assertTrue(impossible.isEmpty(), "planned a jump two blocks high: " + impossible);
            h.assertTrue(state[0] == Navigator.State.UNREACHABLE, "still " + state[0]);
        });
    }

    @GameTest(structure = ARENA, maxTicks = 500)
    public void goToClimbsAClimbableColumn(GameTestHelper h) {
        int floor = 160;
        GameTestSupport.platformAt(h, floor, 12);
        for (int y = floor + 1; y <= floor + 4; y++) {
            h.setBlock(new BlockPos(8, y, 2), Blocks.SCAFFOLDING);
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 2);
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context);
        Vec3 target = h.absoluteVec(new Vec3(8.5, floor + 5, 2.5));
        navigator.setGoal(new GoalPoint(target.x, target.y, target.z, 0.3, 0.5));
        Navigator.State[] state = {Navigator.State.SEARCHING};
        h.onEachTick(() -> state[0] = navigator.tick(context));
        h.succeedWhen(() -> {
            h.assertTrue(state[0] == Navigator.State.ARRIVED, "did not climb: " + state[0] + " at " + c.position());
            h.assertTrue(c.getY() >= target.y - 0.5, "did not reach the column top: " + c.position());
        });
    }

    @GameTest(structure = ARENA, maxTicks = 500)
    public void goToSwimsAcrossPool(GameTestHelper h) {
        int floor = 170;
        GameTestSupport.platformAt(h, floor, 14);
        for (int x = 5; x <= 9; x++) {
            for (int z = 1; z <= 5; z++) {
                h.setBlock(new BlockPos(x, floor + 1, z), Blocks.WATER);
                h.setBlock(new BlockPos(x, floor + 2, z), Blocks.WATER);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 3);
        Outcome out = new Outcome();
        walkTo(c, h, out, 11.5, floor + 1, 3.5);
        h.succeedWhen(() -> h.assertTrue(
                out.status == TaskStatus.SUCCESS, "did not swim across: " + out.why() + " at " + c.blockPosition()));
    }

    @GameTest(structure = ARENA, maxTicks = 300)
    public void goToSwimsThroughASubmergedTunnel(GameTestHelper h) {
        int floor = 172;
        GameTestSupport.platformAt(h, floor, 16);
        for (int x = 5; x <= 10; x++) {
            h.setBlock(new BlockPos(x, floor + 1, 3), Blocks.WATER);
            h.setBlock(new BlockPos(x, floor + 2, 3), Blocks.WATER);
            h.setBlock(new BlockPos(x, floor + 3, 3), Blocks.STONE);
            for (int y = floor + 1; y <= floor + 2; y++) {
                h.setBlock(new BlockPos(x, y, 2), Blocks.STONE);
                h.setBlock(new BlockPos(x, y, 4), Blocks.STONE);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 3);
        Outcome out = new Outcome();
        walkTo(c, h, out, 13.5, floor + 1, 3.5);
        h.succeedWhen(() -> h.assertTrue(
                out.status == TaskStatus.SUCCESS, "did not swim through: " + out.why() + " at " + c.position()));
    }

    @GameTest(structure = WIDE_ARENA, maxTicks = 900)
    public void followNeverTeleports(GameTestHelper h) {
        int floor = 140;
        GameTestSupport.platformAt(h, floor, 32);
        for (int z = 1; z <= 30; z++) {
            if (z == 28) {
                continue;
            }
            for (int y = floor + 1; y <= floor + 3; y++) {
                h.setBlock(new BlockPos(12, y, z), Blocks.STONE);
            }
        }
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 28.0, floor + 1, 2.5);
        owner.setOnGround(true);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 2);
        c.setOwner(owner.getUUID());
        c.executionCoordinator().start(new FollowTask(true), "follow");
        double[] last = {c.getX(), c.getY(), c.getZ()};
        double[] biggest = {0};
        h.onEachTick(() -> {
            double step = Math.sqrt(Math.pow(c.getX() - last[0], 2)
                    + Math.pow(c.getY() - last[1], 2)
                    + Math.pow(c.getZ() - last[2], 2));
            biggest[0] = Math.max(biggest[0], step);
            last[0] = c.getX();
            last[1] = c.getY();
            last[2] = c.getZ();
            h.assertTrue(biggest[0] < 1.5, "the companion jumped " + biggest[0] + " blocks in one tick");
        });
        h.succeedWhen(() -> h.assertTrue(
                c.position().distanceTo(owner.position()) <= 5.0,
                "still " + c.position().distanceTo(owner.position()) + " blocks away"));
    }

    @GameTest(structure = LONG_CORRIDOR, maxTicks = 3000, environment = "friendai-gametest:pathing_long_approach")
    public void approachCrossesThreeHundredBlocksWithoutTeleporting(GameTestHelper h) {
        int floor = 240;
        GameTestSupport.corridor(h, floor, 312, 10);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2.0, floor + 1, 4.5);
        owner.setOnGround(true);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 4);
        c.setOwner(owner.getUUID());
        ServerPlayer target = GameTestSupport.mockPlayerAt(h, 302.0, floor + 1, 4.5);
        Outcome out = new Outcome();
        c.executionCoordinator().setEventSink(out);
        c.executionCoordinator().start(new ApproachEntityTask(target, 2.0), "approach");
        double[] last = {c.getX(), c.getY(), c.getZ()};
        double[] biggest = {0};
        h.onEachTick(() -> {
            double step = Math.sqrt(Math.pow(c.getX() - last[0], 2)
                    + Math.pow(c.getY() - last[1], 2)
                    + Math.pow(c.getZ() - last[2], 2));
            biggest[0] = Math.max(biggest[0], step);
            last[0] = c.getX();
            last[1] = c.getY();
            last[2] = c.getZ();
            h.assertTrue(biggest[0] < 16.0, "the companion jumped " + biggest[0] + " blocks in one tick");
        });
        h.succeedWhen(() -> {
            var active = c.executionCoordinator().current().orElse(null);
            h.assertTrue(
                    active != null && active.type().equals("approach"),
                    "the approach task must stay active; status=" + out.status + " summary=" + out.summary);
            h.assertTrue(
                    c.position().distanceTo(target.position()) <= 3.0,
                    "still " + c.position().distanceTo(target.position()) + " blocks from the target");
        });
    }

    @GameTest(structure = LONG_CORRIDOR, maxTicks = 3000, environment = "friendai-gametest:pathing_long_crossing")
    public void goToCrossesThreeHundredBlocksWithoutTeleporting(GameTestHelper h) {
        int floor = 70;
        GameTestSupport.corridor(h, floor, 312, 24);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2.0, floor + 1, 12.5);
        owner.setOnGround(true);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 12);
        c.setOwner(owner.getUUID());
        Vec3 target = h.absoluteVec(new Vec3(302.5, floor + 1, 12.5));
        Outcome out = new Outcome();
        c.executionCoordinator().setEventSink(out);
        c.executionCoordinator().start(new GoToTask(target), "go_to");
        double[] last = {c.getX(), c.getY(), c.getZ()};
        double[] biggest = {0};
        h.onEachTick(() -> {
            double step = Math.sqrt(Math.pow(c.getX() - last[0], 2)
                    + Math.pow(c.getY() - last[1], 2)
                    + Math.pow(c.getZ() - last[2], 2));
            biggest[0] = Math.max(biggest[0], step);
            last[0] = c.getX();
            last[1] = c.getY();
            last[2] = c.getZ();
            h.assertTrue(biggest[0] < 16.0, "the companion jumped " + biggest[0] + " blocks in one tick");
        });
        h.succeedWhen(() -> {
            var active = c.executionCoordinator().current().orElse(null);
            h.assertTrue(
                    active != null && active.type().equals("go_to"),
                    "the go_to task must stay active; status=" + out.status + " summary=" + out.summary + " at "
                            + c.position() + " target " + target);
            h.assertTrue(
                    c.position().distanceTo(target) <= 2.0,
                    "still " + c.position().distanceTo(target) + " blocks from the 300-block target at " + c.position()
                            + ", " + active.debugStatus());
        });
    }

    @GameTest(structure = FOLLOW_ARENA, maxTicks = 1500)
    public void followsAMovingOwnerWithoutTeleporting(GameTestHelper h) {
        int floor = 280;
        GameTestSupport.platformAt(h, floor, 96);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 20.0, floor + 1, 40.5);
        owner.setOnGround(true);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 40);
        c.setOwner(owner.getUUID());
        c.executionCoordinator().start(new FollowTask(true), "follow");
        double[] last = {c.getX(), c.getY(), c.getZ()};
        double[] biggest = {0};
        int[] tick = {0};
        h.onEachTick(() -> {
            tick[0]++;
            if (tick[0] <= 120) {
                Vec3 at = h.absoluteVec(new Vec3(20.0 + tick[0] * 0.4, floor + 1, 40.5));
                owner.teleportTo(at.x, at.y, at.z);
            }
            double step = Math.sqrt(Math.pow(c.getX() - last[0], 2)
                    + Math.pow(c.getY() - last[1], 2)
                    + Math.pow(c.getZ() - last[2], 2));
            biggest[0] = Math.max(biggest[0], step);
            last[0] = c.getX();
            last[1] = c.getY();
            last[2] = c.getZ();
            h.assertTrue(biggest[0] < 1.5, "the companion jumped " + biggest[0] + " blocks in one tick");
        });
        TaskTrace trace = TaskTrace.of(h, c.executionCoordinator(), c);
        trace.succeedWhen(() -> {
            double distance = c.position().distanceTo(owner.position());
            h.assertTrue(
                    distance <= 5.0,
                    "still " + distance + " blocks from a moving owner (follow distance "
                            + c.body().followDistance() + ", companion " + c.position() + ", owner "
                            + owner.position() + " onGround " + owner.onGround() + ", task "
                            + c.executionCoordinator()
                                    .current()
                                    .map(active -> active.type() + " " + active.debugStatus())
                                    .orElse("idle")
                            + ")");
        });
    }

    /**
     * A follower stands beside its owner, not on the ground far below them. The column under the owner's feet holds
     * no walkable ground here, only a shaft down to a lower floor; a route that snaps to whatever it finds under the
     * owner takes the companion there and leaves the owner alone at the rim.
     */
    @GameTest(structure = WIDE_ARENA, maxTicks = 900)
    public void followStaysOnTheOwnersLevelOverAShaft(GameTestHelper h) {
        int floor = 280;
        int bottom = 272;
        GameTestSupport.platformAt(h, floor, 32);
        GameTestSupport.platformAt(h, bottom, 32);
        for (int y = bottom + 1; y <= floor; y++) {
            for (int x = 19; x <= 21; x++) {
                for (int z = 9; z <= 11; z++) {
                    h.setBlock(x, y, z, Blocks.AIR);
                }
            }
        }
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 20.0, floor + 1, 10.5);
        // The mock owner is authored in place: it must stay at the rim of the shaft, not fall in.
        owner.setNoGravity(true);
        h.onEachTick(() -> owner.setOnGround(true));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 10);
        c.setOwner(owner.getUUID());
        c.executionCoordinator().start(new FollowTask(true), "follow");
        TaskTrace trace = TaskTrace.of(h, c.executionCoordinator(), c);
        double rim = h.absoluteVec(new Vec3(0.0, floor + 1, 0.0)).y;
        int[] settled = {0};
        trace.succeedWhen(() -> {
            double distance = c.position().distanceTo(owner.position());
            String state = "companion " + c.position() + ", owner " + owner.position() + ", task "
                    + c.executionCoordinator()
                            .current()
                            .map(active -> active.type() + " " + active.debugStatus())
                            .orElse("idle");
            h.assertTrue(owner.getY() >= rim, "the mock owner fell into the shaft: " + owner.position());
            // A follower walks beside its owner, never down the hole under them: the goal it is given must stay on
            // the owner's level, so any tick spent below it is the defect this test pins.
            h.assertTrue(c.getY() >= owner.getY() - 1.5, "the companion went down the shaft (" + state + ")");
            settled[0] = distance <= 3.5 ? settled[0] + 1 : 0;
            h.assertTrue(settled[0] >= 20, "not settled within reach: " + distance + " blocks (" + state + ")");
        });
    }

    @GameTest(structure = LONG_CORRIDOR, maxTicks = 3000)
    public void followsThreeHundredBlocksWithoutTeleporting(GameTestHelper h) {
        int floor = 300;
        GameTestSupport.corridor(h, floor, 312, 10);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 302.0, floor + 1, 4.5);
        owner.setOnGround(true);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 4);
        c.setOwner(owner.getUUID());
        c.executionCoordinator().start(new FollowTask(true), "follow");
        double[] last = {c.getX(), c.getY(), c.getZ()};
        double[] biggest = {0};
        h.onEachTick(() -> {
            double step = Math.sqrt(Math.pow(c.getX() - last[0], 2)
                    + Math.pow(c.getY() - last[1], 2)
                    + Math.pow(c.getZ() - last[2], 2));
            biggest[0] = Math.max(biggest[0], step);
            last[0] = c.getX();
            last[1] = c.getY();
            last[2] = c.getZ();
            h.assertTrue(biggest[0] < 1.5, "the companion jumped " + biggest[0] + " blocks in one tick");
        });
        h.succeedWhen(() -> h.assertTrue(
                c.position().distanceTo(owner.position()) <= 5.0,
                "still " + c.position().distanceTo(owner.position()) + " blocks away after 300 blocks"));
    }

    /**
     * A long-distance follow leg holds a chunk ticket and a lease. A logout suspends the runner, so the runtime must
     * release the owner's ticket itself instead of leaving a loaded chunk behind until the lease expires; the task
     * stays current so following resumes on the next login.
     */
    @GameTest(structure = SHORT_CORRIDOR, maxTicks = 400)
    public void followReleasesItsLeaseWhenTheOwnerLogsOut(GameTestHelper h) {
        int floor = 40;
        GameTestSupport.corridor(h, floor, 76, 10);
        var owner = GameTestSupport.onlinePlayer(h, "follow-logout", 70.0, floor + 1, 4.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 4);
        c.setOwner(owner.id());
        CompanionManager.get(h.getLevel().getServer()).register(c);
        var horizon = GameTestSupport.runtime(h).chunkLoader().expeditionHorizon();
        c.executionCoordinator().start(new FollowTask(true), "follow");
        int[] phase = {0};
        int[] wait = {0};
        int[] ticks = {0};
        h.onEachTick(() -> {
            ticks[0]++;
            switch (phase[0]) {
                case 0 -> {
                    if (!horizon.holdsLease(owner.id())) {
                        h.assertTrue(
                                ticks[0] < 100,
                                "the follow leg never requested a chunk lease; active="
                                        + c.executionCoordinator()
                                                .current()
                                                .map(t -> t.type())
                                                .orElse("none")
                                        + " suspended="
                                        + c.executionCoordinator().suspended() + " companion=" + c.position()
                                        + " owner=" + owner.player().position());
                        return;
                    }
                    GameTestSupport.runtime(h).onOwnerLeft(owner.player());
                    h.getLevel().getServer().getPlayerList().remove(owner.player());
                    phase[0] = 1;
                    wait[0] = 2;
                }
                case 1 -> {
                    if (--wait[0] > 0) return;
                    h.assertTrue(
                            !horizon.holdsLease(owner.id()),
                            "a lease survived its owner's logout: " + horizon.activeLeases());
                    h.assertTrue(c.executionCoordinator().suspended(), "the runner must pause while the owner is away");
                    var active = c.executionCoordinator().current().orElse(null);
                    h.assertTrue(
                            active != null && active.type().equals("follow"),
                            "follow must stay current so it resumes on the next login");
                    h.succeed();
                }
                default -> {}
            }
        });
    }

    /** The same release on a dimension change, and a fresh leg once the owner is back in the companion's level. */
    @GameTest(structure = SHORT_CORRIDOR, maxTicks = 600)
    public void followReleasesItsLeaseWhenTheOwnerChangesDimension(GameTestHelper h) {
        var nether = h.getLevel().getServer().getLevel(Level.NETHER);
        if (nether == null) {
            // Some GameTest configurations have only the overworld.
            h.succeed();
            return;
        }
        int floor = 60;
        GameTestSupport.corridor(h, floor, 76, 10);
        nether.getChunk(0, 0);
        var owner = GameTestSupport.onlinePlayer(h, "follow-dim", 70.0, floor + 1, 4.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 4);
        c.setOwner(owner.id());
        var horizon = GameTestSupport.runtime(h).chunkLoader().expeditionHorizon();
        c.executionCoordinator().start(new FollowTask(true), "follow");
        int[] phase = {0};
        int[] wait = {0};
        int[] ticks = {0};
        double[] gap = new double[1];
        h.onEachTick(() -> {
            ticks[0]++;
            switch (phase[0]) {
                case 0 -> {
                    if (!horizon.holdsLease(owner.id())) {
                        h.assertTrue(ticks[0] < 100, "the follow leg never requested a chunk lease");
                        return;
                    }
                    gap[0] = c.position().distanceTo(owner.player().position());
                    owner.player().teleportTo(nether, 8.5, 80.0, 8.5, Set.of(), 0.0f, 0.0f, false);
                    phase[0] = 1;
                    wait[0] = 2;
                }
                case 1 -> {
                    if (--wait[0] > 0) return;
                    h.assertTrue(
                            !horizon.holdsLease(owner.id()),
                            "a lease survived its owner's dimension change: " + horizon.activeLeases());
                    h.assertTrue(c.getNavigation().isDone(), "the follower kept a movement command across dimensions");
                    Vec3 home = h.absoluteVec(new Vec3(70.0, floor + 1, 4.5));
                    owner.player().teleportTo(h.getLevel(), home.x, home.y, home.z, Set.of(), 0.0f, 0.0f, false);
                    phase[0] = 2;
                }
                default -> {
                    double now = c.position().distanceTo(owner.player().position());
                    if (now < gap[0] - 2.0) {
                        h.succeed();
                    } else {
                        h.assertTrue(ticks[0] < 400, "following did not resume after the owner returned: " + now);
                    }
                }
            }
        });
    }

    /**
     * A direct "come to me" while the owner is in another world: coordinates from the nether mean something else
     * here, so the call is refused and no task or movement starts.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void anOwnerWalkToAnotherDimensionIsRefused(GameTestHelper h) {
        var nether = h.getLevel().getServer().getLevel(Level.NETHER);
        if (nether == null) {
            h.succeed();
            return;
        }
        int floor = 260;
        GameTestSupport.platformAt(h, floor, 16);
        var owner = GameTestSupport.onlinePlayer(h, "dim-direct", 13.5, floor + 1, 13.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 2);
        c.setOwner(owner.id());
        var tools = GameTestToolRegistry.create(c, () -> 16).bind(c);
        Vec3 before = c.position();
        nether.getChunk(0, 0);
        owner.player().teleportTo(nether, 8.5, 80.0, 8.5, Set.of(), 0.0f, 0.0f, false);

        ToolResult refused = ownerTool(tools, "go_to", "{\"target\":\"owner\"}", owner.id());

        h.assertTrue(refused.error(), "a walk to an owner in another world must be refused: " + refused.content());
        h.assertTrue(refused.content().contains("cannot cross dimensions"), refused.content());
        h.assertTrue(c.executionCoordinator().current().isEmpty(), "a refused walk must not start a task");
        h.assertValueEqual(c.position(), before, "the refusal must not move the companion");
        h.succeed();
    }

    /**
     * The queued form of the same order: the owner is where the plan was accepted, but the job re-resolves the
     * owner when it activates. By then the owner has crossed over, and the companion must not walk those numbers in
     * the old world.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void aQueuedOwnerWalkActivatedInAnotherDimensionDoesNotWalk(GameTestHelper h) {
        var nether = h.getLevel().getServer().getLevel(Level.NETHER);
        if (nether == null) {
            h.succeed();
            return;
        }
        int floor = 280;
        GameTestSupport.platformAt(h, floor, 16);
        var owner = GameTestSupport.onlinePlayer(h, "dim-queued", 13.5, floor + 1, 13.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 2);
        c.setOwner(owner.id());
        var coordinator = c.executionCoordinator();
        coordinator.suspend();
        var tools = GameTestToolRegistry.create(c, () -> 16).bind(c);
        String plan = "{\"goal\":\"come to me\",\"steps\":[{\"tool\":\"go_to\","
                + "\"args\":\"{\\\"target\\\":\\\"owner\\\"}\"}]}";
        ToolResult added = ownerTool(tools, "queue_add", plan, owner.id());
        h.assertTrue(!added.error(), "queue_add failed: " + added.content());
        Vec3 before = c.position();
        nether.getChunk(0, 0);
        owner.player().teleportTo(nether, 8.5, 80.0, 8.5, Set.of(), 0.0f, 0.0f, false);
        coordinator.resume();
        int[] ticks = {0};
        boolean[] walked = {false};
        h.onEachTick(() -> {
            ticks[0]++;
            walked[0] |= coordinator
                    .current()
                    .map(task -> task.type().equals("go_to"))
                    .orElse(false);
            if (ticks[0] < 120) return;
            h.assertFalse(walked[0], "the companion walked toward the owner's old coordinates");
            h.assertTrue(
                    c.position().distanceTo(before) < 1.5,
                    "the refusal must not move the companion: " + c.position() + " from " + before);
            long planId = coordinator.queue().plans().getFirst().id();
            var job = coordinator.queue().jobsOfPlan(planId).getFirst();
            h.assertTrue(
                    job.result().contains("cannot cross dimensions"),
                    "the failed job must name the dimension mismatch: " + job.result());
            h.succeed();
        });
    }

    /**
     * A restored walk remembers the world it was planned in. Started anywhere else it fails on its first tick,
     * before a route exists or the ground is touched.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void aRestoredWalkBoundToAnotherDimensionFailsWithoutMoving(GameTestHelper h) {
        int floor = 300;
        GameTestSupport.platformAt(h, floor, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 2);
        Vec3 before = c.position();
        var walk = new GoToTask(h.absoluteVec(new Vec3(13.5, floor + 1, 13.5)), false, "minecraft:the_nether");
        c.executionCoordinator().start(walk, "go_to");
        h.succeedWhen(() -> {
            h.assertTrue(
                    walk.resultSummary().contains("minecraft:the_nether"),
                    "the failure must name the walk's world: " + walk.resultSummary());
            h.assertTrue(
                    c.executionCoordinator()
                            .current()
                            .map(current -> current != walk)
                            .orElse(true),
                    "the refused walk must not stay current");
            h.assertTrue(c.position().distanceTo(before) < 1.0, "a refused walk must not move the companion");
            h.succeed();
        });
    }

    /** A tool call from an owner through the real registry, the way the brain or a local order issues one. */
    private static ToolResult ownerTool(ToolExecutor tools, String name, String json, UUID caller) {
        JsonObject args = JsonParser.parseString(json).getAsJsonObject();
        return tools.execute(
                new ToolCall("dimension-test", name, args, json, null),
                new Caller(caller, "dimension-test", AccessLevel.OWNER));
    }

    /**
     * An owner the companion cannot resolve right now — logged out of the player list while the runner keeps ticking —
     * must still lose the leased leg at the task level, and following resumes when the same owner is back.
     */
    @GameTest(structure = SHORT_CORRIDOR, maxTicks = 600)
    public void followReleasesItsLeaseWhenTheTargetDisappears(GameTestHelper h) {
        int floor = 80;
        GameTestSupport.corridor(h, floor, 76, 10);
        var owner = GameTestSupport.onlinePlayer(h, "follow-target", 70.0, floor + 1, 4.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 4);
        c.setOwner(owner.id());
        var horizon = GameTestSupport.runtime(h).chunkLoader().expeditionHorizon();
        c.executionCoordinator().start(new FollowTask(true), "follow");
        int[] phase = {0};
        int[] wait = {0};
        int[] ticks = {0};
        double[] gap = new double[1];
        GameProfile[] profile = new GameProfile[1];
        GameTestSupport.OnlinePlayer[] again = new GameTestSupport.OnlinePlayer[1];
        h.onEachTick(() -> {
            ticks[0]++;
            switch (phase[0]) {
                case 0 -> {
                    if (!horizon.holdsLease(owner.id())) {
                        h.assertTrue(ticks[0] < 100, "the follow leg never requested a chunk lease");
                        return;
                    }
                    gap[0] = c.position().distanceTo(owner.player().position());
                    profile[0] = owner.player().getGameProfile();
                    h.getLevel().getServer().getPlayerList().remove(owner.player());
                    phase[0] = 1;
                    wait[0] = 2;
                }
                case 1 -> {
                    if (--wait[0] > 0) return;
                    h.assertTrue(
                            !horizon.holdsLease(owner.id()),
                            "a lease survived the loss of its target: " + horizon.activeLeases() + " companion="
                                    + c.position() + " task="
                                    + c.executionCoordinator()
                                            .current()
                                            .map(t -> t.type() + " " + t.debugStatus())
                                            .orElse("none"));
                    h.assertTrue(c.getNavigation().isDone(), "the follower kept a movement command with no target");
                    again[0] = GameTestSupport.onlinePlayer(h, profile[0], 70.0, floor + 1, 4.5);
                    phase[0] = 2;
                }
                default -> {
                    double now = c.position().distanceTo(again[0].player().position());
                    if (now < gap[0] - 2.0) {
                        h.succeed();
                    } else {
                        h.assertTrue(ticks[0] < 400, "following did not resume after a valid target returned: " + now);
                    }
                }
            }
        });
    }

    @GameTest(structure = ARENA, maxTicks = 600)
    public void followDoesNotPillarToAnAirborneOwner(GameTestHelper h) {
        int floor = 90;
        GameTestSupport.platformAt(h, floor, 20);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 10.5, floor + 20, 10.5);
        owner.setOnGround(false);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 2);
        c.setOwner(owner.getUUID());
        c.executionCoordinator().start(new FollowTask(true), "follow");
        double ceiling = h.absolutePos(new BlockPos(0, floor + 4, 0)).getY();
        h.onEachTick(() ->
                h.assertTrue(c.getY() < ceiling, "the companion climbed to " + c.getY() + " toward a flying owner"));
        h.succeedWhen(() -> {
            double dx = c.getX() - owner.getX();
            double dz = c.getZ() - owner.getZ();
            h.assertTrue(Math.sqrt(dx * dx + dz * dz) <= 5.0, "not standing under the owner: " + c.position());
        });
    }

    @GameTest(structure = ARENA, maxTicks = 600)
    public void blockBreakerWalksToItsViewSpot(GameTestHelper h) {
        int floor = 110;
        GameTestSupport.platformAt(h, floor, 14);
        h.setBlock(new BlockPos(8, floor + 1, 5), Blocks.DIRT);
        for (int y = floor + 1; y <= floor + 3; y++) {
            h.setBlock(new BlockPos(7, y, 5), Blocks.STONE);
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, floor + 1, 5);
        BlockBreaker breaker =
                new BlockBreaker(h.absolutePos(new BlockPos(8, floor + 1, 5)), state -> state.is(Blocks.DIRT), true);
        TaskContext context = new TaskContext(c, h.getLevel());
        double[] last = {c.getX(), c.getY(), c.getZ()};
        double[] biggest = {0};
        boolean[] done = {false};
        h.onEachTick(() -> {
            BlockBreaker.State state = breaker.tick(context);
            double step = Math.sqrt(Math.pow(c.getX() - last[0], 2)
                    + Math.pow(c.getY() - last[1], 2)
                    + Math.pow(c.getZ() - last[2], 2));
            biggest[0] = Math.max(biggest[0], step);
            last[0] = c.getX();
            last[1] = c.getY();
            last[2] = c.getZ();
            h.assertTrue(biggest[0] < 1.5, "the companion jumped " + biggest[0] + " blocks to a view spot");
            h.assertTrue(
                    state == BlockBreaker.State.WORKING
                            || state == BlockBreaker.State.BROKEN
                            || state == BlockBreaker.State.GONE,
                    "the breaker gave up: " + state);
            done[0] = state == BlockBreaker.State.BROKEN || state == BlockBreaker.State.GONE;
        });
        h.succeedWhen(() -> h.assertTrue(done[0], "the breaker has not finished"));
    }

    @GameTest(structure = ARENA, maxTicks = 400)
    public void goToSwimsUpAWaterColumn(GameTestHelper h) {
        int floor = 175;
        GameTestSupport.platformAt(h, floor, 12);
        for (int y = floor + 1; y <= floor + 5; y++) {
            for (int x = 7; x <= 9; x++) {
                for (int z = 1; z <= 3; z++) {
                    h.setBlock(x, y, z, x == 8 && z == 2 ? Blocks.WATER : Blocks.STONE);
                }
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, floor + 1, 2);
        Vec3 min = h.absoluteVec(new Vec3(8, floor, 2));
        Vec3 max = h.absoluteVec(new Vec3(9, floor + 7, 3));
        c.setPathBounds(new AABB(min, max));
        Vec3 target = h.absoluteVec(new Vec3(8.5, floor + 4, 2.5));
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context, false);
        navigator.setGoal(new GoalPoint(target.x, target.y, target.z, 0.3, 0.4));
        Navigator.State[] state = {Navigator.State.SEARCHING};
        h.onEachTick(() -> state[0] = navigator.tick(context));
        h.succeedWhen(() -> {
            h.assertTrue(state[0] == Navigator.State.ARRIVED, "did not swim up: " + state[0] + " at " + c.position());
            h.assertTrue(c.getY() >= target.y - 0.5, "did not reach the upper water cell: " + c.position());
        });
    }

    @GameTest(structure = ARENA, maxTicks = 500)
    public void swimUsesTheSwimmingPose(GameTestHelper h) {
        int floor = 205;
        GameTestSupport.platformAt(h, floor, 14);
        for (int x = 5; x <= 9; x++) {
            for (int z = 1; z <= 5; z++) {
                h.setBlock(new BlockPos(x, floor + 1, z), Blocks.WATER);
                h.setBlock(new BlockPos(x, floor + 2, z), Blocks.WATER);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 3);
        Outcome out = new Outcome();
        walkTo(c, h, out, 11.5, floor + 1, 3.5);
        boolean[] swam = {false};
        float[] swimAmount = {0.0f};
        h.onEachTick(() -> {
            if (c.isInWater() && c.getPose() == net.minecraft.world.entity.Pose.SWIMMING) {
                swam[0] = true;
            }
            swimAmount[0] = Math.max(swimAmount[0], c.getSwimAmount(1.0f));
        });
        TaskTrace.of(h, c.executionCoordinator(), c).succeedWhen(() -> {
            h.assertTrue(
                    out.status == TaskStatus.SUCCESS,
                    "did not swim across: " + out.why() + " at " + c.position() + " after " + c.tickCount
                            + " entity ticks; chunk ticking="
                            + h.getLevel().isPositionEntityTicking(c.blockPosition()));
            h.assertTrue(swam[0], "the companion never took the swimming pose in water");
            h.assertTrue(swimAmount[0] > 0.5f, "the swim animation never played: amount " + swimAmount[0]);
            h.assertTrue(c.getPose() == Pose.STANDING, "pose after the crossing was " + c.getPose());
        });
    }

    /**
     * A companion trailing a swimmer used to sink between two routes, then be thrown up by the next route's forced
     * rise and dive again, losing speed each time. Once settled it must hold the surface the whole way and at rest.
     */
    @GameTest(structure = WIDE_ARENA, maxTicks = 400)
    public void followingASwimmerHoldsTheSurface(GameTestHelper h) {
        int floor = 220;
        GameTestSupport.platformAt(h, floor, 40);
        for (int x = 0; x <= 38; x++) {
            for (int z = 0; z <= 8; z++) {
                boolean pool = x >= 4 && x <= 34;
                for (int y = floor + 1; y <= floor + 4; y++) {
                    h.setBlock(new BlockPos(x, y, z), pool ? Blocks.WATER : Blocks.STONE);
                }
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 5, 3);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 6.5, floor + 4, 3.5);
        c.setOwner(owner.getUUID());
        int[] ticks = {0};
        double[] range = {Double.MAX_VALUE, -Double.MAX_VALUE};
        boolean[] swam = {false};
        h.onEachTick(() -> {
            ticks[0]++;
            var at = h.absoluteVec(
                    new net.minecraft.world.phys.Vec3(6.5 + Math.min(ticks[0], 160) * 0.15, floor + 4, 3.5));
            owner.teleportTo(at.x, at.y, at.z);
            // The mock player is not ticked, so its water state would otherwise stay dry and the companion would
            // follow the ground under it.
            owner.baseTick();
            if (ticks[0] > 40 && c.isInWater()) {
                double y = c.getY() - h.absolutePos(BlockPos.ZERO).getY();
                range[0] = Math.min(range[0], y);
                range[1] = Math.max(range[1], y);
                swam[0] |= c.getPose() == Pose.SWIMMING;
            }
        });
        h.runAfterDelay(300, () -> {
            h.assertTrue(swam[0], "never took the swimming pose while following");
            h.assertTrue(
                    range[0] > floor + 4 - 0.15 && range[1] < floor + 4 + 0.25,
                    "left the surface while following: y from " + range[0] + " to " + range[1]);
            h.succeed();
        });
    }

    /** With no water float goal an idle companion would sink and drown: it treads water instead. */
    @GameTest(structure = ARENA, maxTicks = 300)
    public void idleInDeepWaterFloatsBackToTheSurface(GameTestHelper h) {
        int floor = 210;
        GameTestSupport.platformAt(h, floor, 10);
        for (int x = 3; x <= 7; x++) {
            for (int z = 3; z <= 7; z++) {
                for (int y = floor + 1; y <= floor + 4; y++) {
                    h.setBlock(new BlockPos(x, y, z), Blocks.WATER);
                }
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 5, floor + 1, 5);
        h.assertTrue(eyeInWater(h, c), "the test did not start the companion under water");
        h.succeedWhen(() -> h.assertFalse(eyeInWater(h, c), "still under water at " + c.position()));
    }

    /** The world's fluid at the eye, not the entity's own per-tick tracker, which is empty before the first tick. */
    private static boolean eyeInWater(GameTestHelper h, CompanionEntity companion) {
        return h.getLevel()
                .getFluidState(BlockPos.containing(companion.getEyePosition()))
                .is(FluidTags.WATER);
    }

    @GameTest(structure = ARENA)
    public void executorRejectsADestinationBlockedAfterPlanning(GameTestHelper h) {
        GameTestSupport.platformAt(h, 185, 8);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 186, 2);
        BlockPos from = h.absolutePos(new BlockPos(2, 186, 2));
        BlockPos to = from.east();
        PathStep step = new PathStep(
                new Node(from.getX(), from.getY(), from.getZ()),
                new Node(to.getX(), to.getY(), to.getZ()),
                Move.WALK,
                List.of(),
                List.of(),
                4.6,
                0);
        PathExecutor executor = new PathExecutor(
                new Path(List.of(step), step.cost(), 0, 0, false),
                new MaterialPicker(PathingConfig.DEFAULTS),
                PathingConfig.DEFAULTS);
        TaskContext context = new TaskContext(c, h.getLevel());
        executor.tick(context);
        h.setBlock(new BlockPos(3, 186, 2), Blocks.STONE);
        h.assertTrue(
                executor.tick(context) == PathExecutor.State.FAILED,
                "an occupied destination must fail before movement starts");
        var failure = executor.failure();
        h.assertTrue(failure != null, "the failed path should carry a cause");
        h.assertValueEqual(failure.reason(), "destination-foot-blocked", "the live foot block caused the failure");
        h.assertValueEqual(failure.step(), step, "the failure names the planned transition");
        h.assertValueEqual(failure.cell(), step.to().pos(), "the failure names the actual blocked cell");
        h.assertFalse(c.pathing(), "a failed step must clear pathing");
        h.succeed();
    }

    @GameTest(structure = ARENA, maxTicks = 160)
    public void diggingADescentBrakesBeforeTheUncutTread(GameTestHelper h) {
        int base = 184;
        GameTestSupport.platformAt(h, base, 8);
        h.setBlock(new BlockPos(3, base, 2), Blocks.STONE);
        h.setBlock(new BlockPos(3, base - 1, 2), Blocks.STONE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2.5f, base + 1, 2.5f);
        c.inventory().addItem(new ItemStack(Items.STONE_PICKAXE));
        BlockPos start = h.absolutePos(new BlockPos(2, base + 1, 2));
        BlockPos end = h.absolutePos(new BlockPos(3, base, 2));
        Node from = new Node(start.getX(), start.getY(), start.getZ());
        Node to = new Node(end.getX(), end.getY(), end.getZ());
        PathStep step = new PathStep(from, to, Move.DIG_DESCEND, List.of(to.pos()), List.of(), 20.0, 0);
        PathingConfig config = PathingConfig.DEFAULTS.withActions(true, false);
        PathExecutor executor = new PathExecutor(
                new Path(List.of(step), step.cost(), 1, 0, false),
                new MaterialPicker(config),
                config,
                new ExcavationGuard(new MiningBounds(from, 8), Set.of(from.support())));
        TaskContext context = new TaskContext(c, h.getLevel());
        c.setDeltaMovement((to.x() - from.x()) * 0.65, 0, (to.z() - from.z()) * 0.65);
        h.assertValueEqual(executor.tick(context), PathExecutor.State.RUNNING, "check the descent");
        h.assertTrue(
                c.getDeltaMovement().horizontalDistanceSqr() < 1.0e-6,
                "the previous walk must stop before the uncut tread");
        h.assertTrue(h.getLevel().getBlockState(end).is(Blocks.STONE), "the tread has not been cut yet");

        h.succeedWhen(() -> {
            PathExecutor.State state = executor.tick(context);
            h.assertTrue(state == PathExecutor.State.DONE, "descent " + state + " at " + c.position());
            h.assertTrue(h.getLevel().getBlockState(end).isAir(), "the tread was cut before descending");
            h.assertTrue(h.getLevel().getBlockState(start.below()).is(Blocks.STONE), "the original footing is intact");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 100)
    public void pillarCentersBeforeJumpingPastANeighboringOverhang(GameTestHelper h) {
        int base = 180;
        GameTestSupport.platformAt(h, base, 12);
        // The source cell is clear, but an off-centre body overlaps the adjacent ceiling. A jump from the
        // initial position hits that ceiling before rising a block and used to replay the same route forever.
        h.setBlock(new BlockPos(8, base + 3, 7), Blocks.BEDROCK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8.5f, base + 1, 8.16f);
        c.inventory().addItem(new ItemStack(Items.DIRT, 2));
        BlockPos from = h.absolutePos(new BlockPos(8, base + 1, 8));
        PathStep step = new PathStep(
                new Node(from.getX(), from.getY(), from.getZ()),
                new Node(from.getX(), from.getY() + 1, from.getZ()),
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
        h.onEachTick(() -> {
            if (state[0] == PathExecutor.State.RUNNING) {
                state[0] = executor.tick(context);
            }
        });
        h.succeedWhen(() -> {
            h.assertTrue(
                    state[0] == PathExecutor.State.DONE, "pillar did not rise: " + state[0] + " at " + c.position());
            h.assertTrue(c.getY() >= from.getY() + 0.99, "did not land on its support: " + c.position());
            h.assertTrue(c.inventory().countItem(Items.DIRT) == 1, "one pillar must spend exactly one block");
            assertBlock(h, 8, base + 1, 8, Blocks.DIRT, "pillar support");
        });
    }

    /** The cell below a pillar cannot be filled while another body touches it; the companion asks it aside first. */
    @GameTest(structure = ARENA, maxTicks = 300)
    public void pillarClearsATouchingCompanionBeforeJumping(GameTestHelper h) {
        int floor = 305;
        GameTestSupport.platformAt(h, floor, 12);
        CompanionEntity builder = h.spawn(FriendaiEntities.COMPANION, new Vec3(5.5, floor + 1, 5.5));
        CompanionEntity blocker = h.spawn(FriendaiEntities.COMPANION, new Vec3(6.05, floor + 1, 5.5));
        builder.inventory().addItem(new ItemStack(Items.DIRT, 2));
        blocker.executionCoordinator().start(new StayTask(600), "stay");
        BlockPos from = h.absolutePos(new BlockPos(5, floor + 1, 5));
        PathStep step = new PathStep(
                new Node(from.getX(), from.getY(), from.getZ()),
                new Node(from.getX(), from.getY() + 1, from.getZ()),
                Move.PILLAR,
                List.of(),
                List.of(new Pos(from.getX(), from.getY(), from.getZ())),
                20.0,
                0);
        PathExecutor executor = new PathExecutor(
                new Path(List.of(step), step.cost(), 0, 1, false),
                new MaterialPicker(PathingConfig.DEFAULTS),
                PathingConfig.DEFAULTS);
        TaskContext context = new TaskContext(builder, h.getLevel());
        PathExecutor.State[] state = {PathExecutor.State.RUNNING};
        int[] delay = {2};
        h.onEachTick(() -> {
            if (delay[0]-- > 0) return;
            if (state[0] == PathExecutor.State.RUNNING) {
                state[0] = executor.tick(context);
            }
        });
        h.succeedWhen(() -> {
            h.assertTrue(
                    state[0] == PathExecutor.State.DONE,
                    "pillar did not finish: " + state[0] + " at " + builder.position() + ", blocker at "
                            + blocker.position());
            assertBlock(h, 5, floor + 1, 5, Blocks.DIRT, "pillar support");
            h.assertTrue(builder.getY() >= from.getY() + 0.99, "did not land on its support: " + builder.position());
            h.assertTrue(builder.inventory().countItem(Items.DIRT) == 1, "one pillar must spend exactly one block");
            h.assertTrue(
                    !blocker.getBoundingBox().intersects(cellBox(h, 5, floor + 1, 5)),
                    "the blocker should step out of the pillar cell: " + blocker.position());
        });
    }

    /** A touching animal is pushed clear of the pillar cell instead of blocking the placement forever. */
    @GameTest(structure = ARENA, maxTicks = 300)
    public void pillarPushesATouchingAnimalBeforeJumping(GameTestHelper h) {
        int floor = 306;
        GameTestSupport.platformAt(h, floor, 12);
        CompanionEntity builder = h.spawn(FriendaiEntities.COMPANION, new Vec3(5.5, floor + 1, 5.5));
        Cow cow = h.spawn(EntityTypes.COW, new Vec3(6.05, floor + 1, 5.5));
        builder.inventory().addItem(new ItemStack(Items.DIRT, 2));
        BlockPos from = h.absolutePos(new BlockPos(5, floor + 1, 5));
        PathStep step = new PathStep(
                new Node(from.getX(), from.getY(), from.getZ()),
                new Node(from.getX(), from.getY() + 1, from.getZ()),
                Move.PILLAR,
                List.of(),
                List.of(new Pos(from.getX(), from.getY(), from.getZ())),
                20.0,
                0);
        PathExecutor executor = new PathExecutor(
                new Path(List.of(step), step.cost(), 0, 1, false),
                new MaterialPicker(PathingConfig.DEFAULTS),
                PathingConfig.DEFAULTS);
        TaskContext context = new TaskContext(builder, h.getLevel());
        float fullHealth = cow.getHealth();
        boolean[] pushed = {false};
        PathExecutor.State[] state = {PathExecutor.State.RUNNING};
        int[] delay = {2};
        h.onEachTick(() -> {
            if (delay[0]-- > 0) return;
            if (state[0] == PathExecutor.State.RUNNING) {
                state[0] = executor.tick(context);
            }
            if (cow.getDeltaMovement().horizontalDistance() > 0.25) {
                pushed[0] = true;
            }
        });
        h.succeedWhen(() -> {
            h.assertTrue(
                    state[0] == PathExecutor.State.DONE,
                    "pillar did not finish: " + state[0] + " at " + builder.position() + ", cow at " + cow.position());
            assertBlock(h, 5, floor + 1, 5, Blocks.DIRT, "pillar support");
            h.assertTrue(pushed[0], "the cow should be pushed away by a real velocity impulse");
            h.assertTrue(cow.isAlive() && cow.getHealth() == fullHealth, "the cow must only be pushed, not hurt");
            h.assertTrue(
                    !cow.getBoundingBox().intersects(cellBox(h, 5, floor + 1, 5)),
                    "the cow should be pushed out of the pillar cell: " + cow.position());
        });
    }

    /** The scaffold climb shares the same clearance, so a tree pillar is not blocked by a touching animal. */
    @GameTest(structure = ARENA, maxTicks = 300)
    public void scaffoldPillarPushesATouchingAnimal(GameTestHelper h) {
        int floor = 307;
        GameTestSupport.platformAt(h, floor, 12);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, new Vec3(5.5, floor + 1, 5.5));
        companion.inventory().setItem(0, new ItemStack(Items.DIRT, 8));
        Cow cow = h.spawn(EntityTypes.COW, new Vec3(6.05, floor + 1, 5.5));
        cow.setNoAi(true);
        Scaffold scaffold = new Scaffold(companion);
        TaskContext context = new TaskContext(companion, h.getLevel());
        int targetY = h.absolutePos(new BlockPos(5, floor + 2, 5)).getY();
        float fullHealth = cow.getHealth();
        Scaffold.State[] state = {Scaffold.State.CLIMBING};
        int[] delay = {2};
        h.onEachTick(() -> {
            if (delay[0]-- > 0) return;
            if (state[0] == Scaffold.State.CLIMBING) {
                state[0] = scaffold.pillarTo(context, targetY);
            }
        });
        h.succeedWhen(() -> {
            h.assertTrue(
                    state[0] == Scaffold.State.READY,
                    "scaffold climb failed: " + scaffold.failure() + " at " + companion.position());
            assertBlock(h, 5, floor + 1, 5, Blocks.DIRT, "scaffold pillar");
            h.assertTrue(cow.isAlive() && cow.getHealth() == fullHealth, "the cow must not be hurt");
            h.assertTrue(
                    !cow.getBoundingBox().intersects(cellBox(h, 5, floor + 1, 5)),
                    "the cow should be pushed out of the pillar cell: " + cow.position());
        });
    }

    /**
     * When a player keeps touching the pillar cell, the step gives up after its bounded wait and the next search
     * avoids that column, walking to the free neighbouring cell and climbing out there.
     */
    @GameTest(structure = ARENA, maxTicks = 600)
    public void pillarRouteAvoidsACellBlockedByAPlayer(GameTestHelper h) {
        int base = 308;
        GameTestSupport.platformAt(h, base, 12);
        // A 3x1 pit (x=4..6, z=5) under a two-block bedrock rim at x=3,7 and z=4,6.
        for (int y = base + 1; y <= base + 2; y++) {
            for (int x = 3; x <= 7; x++) {
                h.setBlock(new BlockPos(x, y, 4), Blocks.BEDROCK);
                h.setBlock(new BlockPos(x, y, 6), Blocks.BEDROCK);
            }
            for (int z = 4; z <= 6; z++) {
                h.setBlock(new BlockPos(3, y, z), Blocks.BEDROCK);
                h.setBlock(new BlockPos(7, y, z), Blocks.BEDROCK);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, new Vec3(5.5, base + 1, 5.5));
        c.inventory().addItem(new ItemStack(Items.DIRT, 8));
        GameTestSupport.mockPlayerAt(h, 6.05, base + 1, 5.5);
        Outcome out = new Outcome();
        walkTo(c, h, out, 4.5, base + 3, 4.5);
        h.succeedWhen(() -> {
            h.assertTrue(
                    out.status == TaskStatus.SUCCESS, "go_to did not finish: " + out.why() + " at " + c.position());
            h.assertTrue(out.searches >= 2, "the blocked column should force a re-plan: " + out.why());
        });
    }

    private static AABB cellBox(GameTestHelper h, int x, int y, int z) {
        BlockPos p = h.absolutePos(new BlockPos(x, y, z));
        return new AABB(p.getX(), p.getY(), p.getZ(), p.getX() + 1.0, p.getY() + 1.0, p.getZ() + 1.0);
    }

    @GameTest(structure = ARENA, maxTicks = 100)
    public void diagonalAscentRefusesACornerBlockAtHeadHeight(GameTestHelper h) {
        int base = 300;
        GameTestSupport.platformAt(h, base, 12);
        // The destination cell and both corner columns clear a standing body, but the body's head crosses those
        // corners one level higher while it climbs diagonally. A ring block there used to be a jump the body could
        // only head-bump into: the executor must give the step up instead of replaying it.
        h.setBlock(new BlockPos(3, base + 1, 3), Blocks.STONE);
        h.setBlock(new BlockPos(3, base + 3, 2), Blocks.BARRIER);
        h.setBlock(new BlockPos(2, base + 3, 3), Blocks.BARRIER);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2.5f, base + 1, 2.5f);
        BlockPos from = h.absolutePos(new BlockPos(2, base + 1, 2));
        BlockPos to = h.absolutePos(new BlockPos(3, base + 2, 3));
        PathStep step = new PathStep(
                new Node(from.getX(), from.getY(), from.getZ()),
                new Node(to.getX(), to.getY(), to.getZ()),
                Move.ASCEND,
                List.of(),
                List.of(),
                6.0,
                0);
        PathExecutor executor = new PathExecutor(
                new Path(List.of(step), step.cost(), 0, 0, false),
                new MaterialPicker(PathingConfig.DEFAULTS),
                PathingConfig.DEFAULTS);
        TaskContext context = new TaskContext(c, h.getLevel());
        double startY = c.getY();
        double[] highest = {startY};
        PathExecutor.State[] state = {PathExecutor.State.RUNNING};
        h.onEachTick(() -> {
            highest[0] = Math.max(highest[0], c.getY());
            if (state[0] == PathExecutor.State.RUNNING) {
                state[0] = executor.tick(context);
            }
        });
        h.succeedWhen(() -> {
            h.assertTrue(
                    state[0] == PathExecutor.State.FAILED,
                    "an impossible diagonal rise must fail instead of jumping: " + state[0] + " at " + c.position());
            h.assertTrue(
                    highest[0] <= startY + 0.2,
                    "the body jumped into the ring: rose to " + highest[0] + " from " + startY);
        });
    }

    @GameTest(structure = ARENA, maxTicks = 400)
    public void followClimbsOutOfAnOverhungPitWithoutReplayingTheRoute(GameTestHelper h) {
        int base = 175;
        GameTestSupport.platformAt(h, base, 16);
        for (int x = 6; x <= 14; x++) {
            for (int z = 6; z <= 10; z++) {
                for (int y = base + 1; y <= base + 3; y++) {
                    h.setBlock(x, y, z, Blocks.BEDROCK);
                }
            }
        }
        for (int y = base + 1; y <= base + 3; y++) {
            h.setBlock(8, y, 8, Blocks.AIR);
        }
        h.setBlock(8, base + 1, 7, Blocks.AIR);
        h.setBlock(8, base + 2, 7, Blocks.AIR);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 13.5, base + 4, 8.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8.5f, base + 1, 8.16f);
        c.setOwner(owner.getUUID());
        c.inventory().addItem(new ItemStack(Items.DIRT, 4));
        Outcome out = new Outcome();
        c.executionCoordinator().setEventSink(out);
        c.executionCoordinator().start(new FollowTask(true), "follow");
        int[] settled = {0};
        TaskTrace.of(h, c.executionCoordinator(), c).succeedWhen(() -> {
            double distance = c.position().distanceTo(owner.position());
            settled[0] = distance <= c.body().followDistance() + 0.5 ? settled[0] + 1 : 0;
            h.assertTrue(settled[0] >= 20, "did not stay near its owner: distance " + distance + "; " + out.why());
            h.assertTrue(c.inventory().countItem(Items.DIRT) < 4, "the pit needs a pillar to climb out");
            h.assertTrue(out.searches <= 2, "replayed the same failed escape " + out.searches + " times: " + out.why());
        });
    }

    @GameTest(structure = ARENA, maxTicks = 200)
    public void moveHelperResetStopsTheRoute(GameTestHelper h) {
        GameTestSupport.platformAt(h, 190, 14);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 191, 2);
        TaskContext context = new TaskContext(c, h.getLevel());
        MoveHelper mover = new MoveHelper(1.0, 0.3);
        Vec3 target = h.absoluteVec(new Vec3(11.5, 191, 2.5));
        h.succeedWhen(() -> {
            mover.tick(context, target);
            h.assertTrue(c.pathing(), "wait for an executing path");
            mover.reset(context);
            h.assertFalse(c.pathing(), "reset must immediately stop the navigator");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 200)
    public void stoppingGoToClearsPathingImmediately(GameTestHelper h) {
        GameTestSupport.platformAt(h, 195, 14);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 196, 2);
        c.executionCoordinator().start(new GoToTask(h.absoluteVec(new Vec3(11.5, 196, 2.5))), "go_to");
        h.succeedWhen(() -> {
            h.assertTrue(c.pathing(), "wait for an executing path");
            c.executionCoordinator().stop("test stop");
            h.assertFalse(c.pathing(), "stopping the task must immediately stop the navigator");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 200)
    public void moveHelperArrivesOnlyWithinItsPhysicalRadius(GameTestHelper h) {
        GameTestSupport.platformAt(h, 200, 8);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 201, 2);
        Vec3 target = h.absoluteVec(new Vec3(2.5, 201, 2.5));
        c.setPos(target.x - 0.45, target.y, target.z);
        TaskContext context = new TaskContext(c, h.getLevel());
        MoveHelper mover = new MoveHelper(1.0, 0.1);
        h.succeedWhen(() -> {
            MoveHelper.State state = mover.tick(context, target);
            double distance = Math.hypot(c.getX() - target.x, c.getZ() - target.z);
            if (state == MoveHelper.State.ARRIVED) {
                h.assertTrue(distance <= 0.1, "reported arrival " + distance + " blocks from the point");
            }
            h.assertTrue(state == MoveHelper.State.ARRIVED, "still centering: " + state + " distance " + distance);
        });
    }

    @GameTest(structure = ARENA, maxTicks = 1200)
    public void circleWalksAnOpenRingAndReleasesItsRoute(GameTestHelper h) {
        int floor = 210;
        GameTestSupport.platformAt(h, floor, 20);
        CompanionEntity c = ringWalker(h, floor);
        Vec3 center = orbitCenter(h, floor);
        OrbitTrace trace = new OrbitTrace(h, c, center);
        Outcome out = new Outcome();
        c.executionCoordinator().setEventSink(out);
        c.executionCoordinator().start(new CircleTask(() -> center, "point", 4.0, 1), "circle");

        TaskTrace.of(h, c.executionCoordinator(), c).succeedWhen(() -> {
            h.assertTrue(
                    out.status == TaskStatus.SUCCESS,
                    "an open ring must complete: " + out.why() + "; trace sectors=" + trace.coveredSectors());
            h.assertTrue(
                    out.summary.contains("all 8 waypoints verified"),
                    "the result must report verified coverage: " + out.summary);
            h.assertTrue(
                    trace.coveredSectors() >= 7, "the body missed most of the ring: sectors=" + trace.coveredSectors());
            h.assertTrue(trace.path.size() > 100, "the fixture must record the trajectory");
            h.assertTrue(trace.farthest <= 7.0, "the body wandered off the ring: " + trace.farthest);
            h.assertFalse(c.body().looking(), "settlement must release the look hold");
            h.assertFalse(c.pathing(), "settlement must release the navigation route");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 1200)
    public void circleCountsEveryWaypointOnASlabFloor(GameTestHelper h) {
        int floor = 205;
        GameTestSupport.platformAt(h, floor, 20);
        // A slab floor leaves the body half a block lower, so every waypoint cell contains the slab it stands on.
        // That collision shape is a surface, not an obstruction, and each point must still count as verified.
        for (int x = 0; x < 20; x++) {
            for (int z = 0; z < 20; z++) {
                h.setBlock(new BlockPos(x, floor, z), Blocks.STONE_SLAB);
            }
        }
        CompanionEntity c = ringWalker(h, floor);
        Vec3 center = orbitCenter(h, floor);
        OrbitTrace trace = new OrbitTrace(h, c, center);
        Outcome out = new Outcome();
        c.executionCoordinator().setEventSink(out);
        c.executionCoordinator().start(new CircleTask(() -> center, "point", 4.0, 1), "circle");

        TaskTrace.of(h, c.executionCoordinator(), c).succeedWhen(() -> {
            h.assertTrue(
                    out.status == TaskStatus.SUCCESS,
                    "a slab floor is a surface to stand on, not an obstruction: " + out.why());
            h.assertTrue(
                    out.summary.contains("all 8 waypoints verified"),
                    "the slab waypoint must count as reached: " + out.summary);
            h.assertTrue(
                    trace.coveredSectors() >= 7, "the body missed most of the ring: sectors=" + trace.coveredSectors());
            h.assertFalse(c.body().looking(), "settlement must release the look hold");
            h.assertFalse(c.pathing(), "settlement must release the navigation route");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 3000)
    public void circleReportsAnObstructedArcAsPartialMovement(GameTestHelper h) {
        int floor = 220;
        GameTestSupport.platformAt(h, floor, 20);
        // A solid block covers the north-east waypoint and both its wider and narrower bypass points, while the start
        // point and every other waypoint stay walkable.
        for (int x = 12; x <= 15; x++) {
            for (int z = 12; z <= 15; z++) {
                for (int y = floor + 1; y <= floor + 3; y++) {
                    h.setBlock(new BlockPos(x, y, z), Blocks.BEDROCK);
                }
            }
        }
        CompanionEntity c = ringWalker(h, floor);
        Vec3 center = orbitCenter(h, floor);
        OrbitTrace trace = new OrbitTrace(h, c, center);
        Outcome out = new Outcome();
        c.executionCoordinator().setEventSink(out);
        c.executionCoordinator().start(new CircleTask(() -> center, "point", 4.0, 1), "circle");

        TaskTrace.of(h, c.executionCoordinator(), c).succeedWhen(() -> {
            h.assertTrue(out.status == TaskStatus.FAILED, "an obstructed ring must not claim a lap: " + out.why());
            h.assertTrue(out.summary.startsWith("covered "), "the result must name its coverage: " + out.summary);
            h.assertTrue(out.summary.contains("of 8"), "the result must name the requested waypoints: " + out.summary);
            h.assertTrue(
                    out.summary.contains("stopped: one waypoint could not be reached safely"),
                    "the result must name the precise blocker: " + out.summary);
            h.assertTrue(
                    trace.coveredSectors() >= 5,
                    "the rest of the ring should still be walked for the report: sectors=" + trace.coveredSectors());
            h.assertTrue(trace.path.size() > 100, "the fixture must record the trajectory");
            h.assertTrue(trace.farthest <= 8.0, "the body wandered off the ring: " + trace.farthest);
            h.assertFalse(c.body().looking(), "settlement must release the look hold");
            h.assertFalse(c.pathing(), "settlement must release the navigation route");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 2400)
    public void circleFinishesItsLastLapAfterAMissOnAnEarlierLap(GameTestHelper h) {
        int floor = 240;
        GameTestSupport.platformAt(h, floor, 20);
        // The only blocked waypoint is the first point of lap two (south-east at angle zero), so lap one is verified
        // and the result must still be partial instead of reporting two complete laps.
        for (int x = 13; x <= 16; x++) {
            for (int z = 9; z <= 12; z++) {
                for (int y = floor + 1; y <= floor + 3; y++) {
                    h.setBlock(new BlockPos(x, y, z), Blocks.BEDROCK);
                }
            }
        }
        CompanionEntity c = ringWalker(h, floor);
        Vec3 center = orbitCenter(h, floor);
        Outcome out = new Outcome();
        c.executionCoordinator().setEventSink(out);
        c.executionCoordinator().start(new CircleTask(() -> center, "point", 4.0, 2), "circle");

        TaskTrace.of(h, c.executionCoordinator(), c).succeedWhen(() -> {
            h.assertTrue(out.status == TaskStatus.FAILED, "a miss on lap two must not claim two laps: " + out.why());
            h.assertTrue(out.summary.startsWith("covered "), "the result must name its coverage: " + out.summary);
            h.assertTrue(
                    !out.summary.contains("all 16 waypoints verified"), "a phantom lap was reported: " + out.summary);
            h.assertFalse(c.body().looking(), "settlement must release the look hold");
            h.assertFalse(c.pathing(), "settlement must release the navigation route");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 1200)
    public void circleStopsCleanlyWhenTheCentreVanishes(GameTestHelper h) {
        int floor = 230;
        GameTestSupport.platformAt(h, floor, 20);
        CompanionEntity c = ringWalker(h, floor);
        Vec3 center = orbitCenter(h, floor);
        int[] ticks = {0};
        Outcome out = new Outcome();
        c.executionCoordinator().setEventSink(out);
        c.executionCoordinator()
                .start(new CircleTask(() -> ++ticks[0] > 20 ? null : center, "point", 4.0, 1), "circle");

        TaskTrace.of(h, c.executionCoordinator(), c).succeedWhen(() -> {
            h.assertTrue(out.status == TaskStatus.FAILED, "a vanished centre must fail: " + out.why());
            h.assertTrue(out.summary.contains("the point is gone"), "the result must name the cause: " + out.summary);
            h.assertTrue(out.summary.startsWith("covered "), "the result must keep the partial form: " + out.summary);
            h.assertFalse(c.body().looking(), "settlement must release the look hold");
            h.assertFalse(c.pathing(), "settlement must release the navigation route");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 2400)
    public void circleFollowsASlowlyMovingCentreToAVerifiedLap(GameTestHelper h) {
        int floor = 235;
        GameTestSupport.platformAt(h, floor, 20);
        CompanionEntity c = ringWalker(h, floor);
        Vec3 center = orbitCenter(h, floor);
        int[] ticks = {0};
        Outcome out = new Outcome();
        c.executionCoordinator().setEventSink(out);
        c.executionCoordinator()
                .start(
                        new CircleTask(
                                () -> {
                                    double drift = Math.sin(ticks[0]++ * 0.02) * 1.2;
                                    return center.add(drift, 0.0, 0.0);
                                },
                                "point",
                                4.0,
                                1),
                        "circle");

        TaskTrace.of(h, c.executionCoordinator(), c).succeedWhen(() -> {
            h.assertTrue(out.status == TaskStatus.SUCCESS, "a slowly walking centre is still circled: " + out.why());
            h.assertTrue(
                    out.summary.contains("all 8 waypoints verified"),
                    "the moving ring must be verified point by point: " + out.summary);
            h.assertFalse(c.body().looking(), "settlement must release the look hold");
            h.assertFalse(c.pathing(), "settlement must release the navigation route");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 2400)
    public void circleDoesNotCreditAPhantomLapAroundAJumpingCentre(GameTestHelper h) {
        int floor = 250;
        GameTestSupport.platformAt(h, floor, 20);
        CompanionEntity c = ringWalker(h, floor);
        Vec3 center = orbitCenter(h, floor);
        int[] ticks = {0};
        Outcome out = new Outcome();
        c.executionCoordinator().setEventSink(out);
        c.executionCoordinator()
                .start(
                        new CircleTask(
                                () -> {
                                    int step = ticks[0]++ / 5;
                                    return center.add((step % 3) * 8.0, 0.0, 0.0);
                                },
                                "point",
                                4.0,
                                1),
                        "circle");

        TaskTrace.of(h, c.executionCoordinator(), c).succeedWhen(() -> {
            h.assertTrue(
                    out.status == TaskStatus.FAILED, "a jumping centre must not yield a verified lap: " + out.why());
            h.assertTrue(out.summary.startsWith("covered "), "the result must name its coverage: " + out.summary);
            h.assertFalse(
                    out.summary.contains("all 8 waypoints verified"), "a phantom lap was reported: " + out.summary);
            h.assertFalse(c.body().looking(), "settlement must release the look hold");
            h.assertFalse(c.pathing(), "settlement must release the navigation route");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 600)
    public void aWallPlacedMidWalkIsDugThroughAfterAReplan(GameTestHelper h) {
        int base = 304;
        GameTestSupport.platformAt(h, base, 24);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, base + 1, 12);
        Vec3 target = h.absoluteVec(new Vec3(18.5, base + 1, 12.5));
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context);
        navigator.setGoal(new GoalPoint(target.x, target.y, target.z, 0.5, 0.5));
        Navigator.State[] state = {Navigator.State.SEARCHING};
        int[] ticks = {0};
        h.onEachTick(() -> {
            state[0] = navigator.tick(context);
            if (ticks[0]++ == 25) {
                // The route was planned over open ground; the wall appears while the body is already walking it.
                for (int z = 0; z < 24; z++) {
                    h.setBlock(new BlockPos(14, base + 1, z), Blocks.DIRT);
                    h.setBlock(new BlockPos(14, base + 2, z), Blocks.DIRT);
                }
            }
        });
        h.succeedWhen(() -> {
            h.assertTrue(state[0] == Navigator.State.ARRIVED, "not arrived: " + state[0] + " at " + c.position());
            // The goal is past the wall, so arriving proves the new route went through it.
            h.assertTrue(c.position().distanceTo(target) <= 2.0, "arrived away from the target: " + c.position());
        });
    }

    @GameTest(structure = WIDE_ARENA, maxTicks = 600)
    public void twoConcurrentRoutesFinishWithinFiniteWait(GameTestHelper h) {
        int base = 310;
        GameTestSupport.platformAt(h, base, 40);
        int companions = 2;
        CompanionEntity[] bodies = new CompanionEntity[companions];
        TaskContext[] contexts = new TaskContext[companions];
        Navigator[] navigators = new Navigator[companions];
        Navigator.State[] states = new Navigator.State[companions];
        int[] arrivedAt = new int[companions];
        int[] ticks = {0};
        long[] maxTickNanos = {0L};
        long[] totalNanos = {0L};
        for (int i = 0; i < companions; i++) {
            bodies[i] = h.spawn(FriendaiEntities.COMPANION, 2, base + 1, 10 + i * 20);
            contexts[i] = new TaskContext(bodies[i], h.getLevel());
            navigators[i] = new Navigator(contexts[i]);
            Vec3 target = h.absoluteVec(new Vec3(26.5, base + 1, 10.5 + i * 20));
            navigators[i].setGoal(new GoalPoint(target.x, target.y, target.z, 0.5, 0.5));
            states[i] = Navigator.State.SEARCHING;
            arrivedAt[i] = -1;
        }
        h.onEachTick(() -> {
            long started = System.nanoTime();
            for (int i = 0; i < companions; i++) {
                if (states[i] == Navigator.State.ARRIVED || states[i] == Navigator.State.UNREACHABLE) continue;
                states[i] = navigators[i].tick(contexts[i]);
                if (states[i] == Navigator.State.ARRIVED) arrivedAt[i] = ticks[0];
            }
            long elapsed = System.nanoTime() - started;
            maxTickNanos[0] = Math.max(maxTickNanos[0], elapsed);
            totalNanos[0] += elapsed;
            ticks[0]++;
        });
        h.succeedWhen(() -> {
            StringBuilder line =
                    new StringBuilder("concurrent pathing: ").append(companions).append(" companions");
            for (int i = 0; i < companions; i++) {
                h.assertTrue(
                        arrivedAt[i] >= 0,
                        "companion " + i + " did not arrive: " + states[i] + " at " + bodies[i].position()
                                + " after " + bodies[i].tickCount + " entity ticks (removed=" + bodies[i].isRemoved()
                                + ", chunk ticking=" + h.getLevel().isPositionEntityTicking(bodies[i].blockPosition())
                                + "); " + navigators[i].lastSearch());
                line.append(", #")
                        .append(i)
                        .append(" took ")
                        .append(arrivedAt[i])
                        .append(" ticks");
            }
            line.append(", max tick ")
                    .append(String.format(java.util.Locale.ROOT, "%.2f", maxTickNanos[0] / 1_000_000.0))
                    .append(" ms, avg ")
                    .append(String.format(
                            java.util.Locale.ROOT, "%.2f", totalNanos[0] / 1_000_000.0 / Math.max(1, ticks[0])))
                    .append(" ms");
            System.out.println(line);
            h.succeed();
        });
    }

    @GameTest(structure = ARENA, maxTicks = 400)
    public void companionEnclosedInBedrockReportsUnreachableWithoutBuilding(GameTestHelper h) {
        GameTestSupport.platform(h, 14);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                h.setBlock(new BlockPos(2 + dx, 1, 2 + dz), Blocks.BEDROCK);
                h.setBlock(new BlockPos(2 + dx, 4, 2 + dz), Blocks.BEDROCK);
                if (dx != 0 || dz != 0) {
                    h.setBlock(new BlockPos(2 + dx, 2, 2 + dz), Blocks.BEDROCK);
                    h.setBlock(new BlockPos(2 + dx, 3, 2 + dz), Blocks.BEDROCK);
                }
            }
        }
        CompanionEntity c = walker(h, 2.5f, 2, 2.5f);
        c.inventory().addItem(new ItemStack(Items.DIRT, 16));
        Outcome out = new Outcome();
        walkTo(c, h, out, 10.5, 2, 10.5);

        h.succeedWhen(() -> {
            h.assertTrue(out.status == TaskStatus.FAILED, "a walled-in companion must give up: " + out.why());
            h.assertTrue(!out.summary.contains("crashed"), "giving up must not be a crash: " + out.why());
            h.assertTrue(
                    c.inventory().countItem(Items.DIRT) == 16, "it must not spend blocks on a way that is not there");
        });
    }

    /** A walled corridor along z=11: high ground, a one-block drop at x=6, a three-block drop at x=12. */
    private static void descentCorridor(GameTestHelper h, int base) {
        GameTestSupport.platformAt(h, base, 24);
        for (int z = 9; z <= 13; z++) {
            for (int x = 0; x < 24; x++) {
                int top = x <= 5 ? base + 4 : x <= 11 ? base + 3 : base;
                for (int y = base + 1; y <= top; y++) {
                    h.setBlock(new BlockPos(x, y, z), Blocks.STONE);
                }
                for (int y = top + 1; y <= top + 5; y++) {
                    h.setBlock(new BlockPos(x, y, z), Blocks.AIR);
                }
            }
        }
        for (int x = 0; x < 24; x++) {
            for (int y = base; y <= base + 9; y++) {
                h.setBlock(new BlockPos(x, y, 9), Blocks.STONE);
                h.setBlock(new BlockPos(x, y, 13), Blocks.STONE);
            }
        }
    }

    /**
     * Walks the corridor and fails if the body ever turns more than 30 degrees in one tick. The reported value is
     * the largest turn seen, so a regression says how bad it got.
     */
    private static void walkCorridorAndCheckYaw(GameTestHelper h, int base, double targetX, double targetY) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, base + 5, 11);
        c.setPathBounds(new AABB(h.absoluteVec(new Vec3(0, base, 10)), h.absoluteVec(new Vec3(24, base + 10, 13))));
        Vec3 target = h.absoluteVec(new Vec3(targetX, targetY, 11.5));
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context);
        navigator.setGoal(new GoalPoint(target.x, target.y, target.z, 0.5, 0.5));
        Navigator.State[] state = {Navigator.State.SEARCHING};
        float[] lastYaw = {c.getYRot()};
        float[] maxStep = {0};
        long[] arrivedAt = {-1};
        h.onEachTick(() -> {
            state[0] = navigator.tick(context);
            float delta = Math.abs(net.minecraft.util.Mth.wrapDegrees(c.getYRot() - lastYaw[0]));
            maxStep[0] = Math.max(maxStep[0], delta);
            lastYaw[0] = c.getYRot();
            if (state[0] == Navigator.State.ARRIVED && arrivedAt[0] < 0) {
                arrivedAt[0] = h.getTick();
            }
        });
        h.succeedWhen(() -> {
            h.assertTrue(
                    state[0] == Navigator.State.ARRIVED,
                    "not arrived: " + state[0] + " at " + c.position() + " " + navigator.lastSearch());
            // The policy caps at 30; vanilla's own rotlerp can add a fraction of a degree on top.
            h.assertTrue(maxStep[0] <= 31.0f, "turned " + maxStep[0] + " degrees in one tick");
            // A cap that stalls the walk would show up here: the 18-block corridor takes about 137 ticks.
            h.assertTrue(arrivedAt[0] <= 200, "took " + arrivedAt[0] + " ticks down the corridor");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 400)
    public void walksDownOneBlockWithoutTurningBack(GameTestHelper h) {
        int base = 210;
        descentCorridor(h, base);
        walkCorridorAndCheckYaw(h, base, 10.5, base + 4);
    }

    @GameTest(structure = ARENA, maxTicks = 600, environment = "friendai-gametest:pathing_descend_steps")
    public void walksDownThreeBlocksWithoutTurningBack(GameTestHelper h) {
        int base = 220;
        descentCorridor(h, base);
        walkCorridorAndCheckYaw(h, base, 20.5, base + 1);
    }

    /** Climbs two one-block steps in a row; momentum past the target cell must not turn the body back. */
    @GameTest(structure = WIDE_ARENA, maxTicks = 600, environment = "friendai-gametest:pathing_climb_steps")
    public void climbsStepsWithoutSteppingBack(GameTestHelper h) {
        int base = 250;
        GameTestSupport.platformAt(h, base, 40);
        for (int x = 8; x <= 30; x++) {
            for (int z = 16; z <= 24; z++) {
                h.setBlock(new BlockPos(x, base + 1, z), Blocks.STONE);
            }
        }
        for (int x = 14; x <= 30; x++) {
            for (int z = 16; z <= 24; z++) {
                h.setBlock(new BlockPos(x, base + 2, z), Blocks.STONE);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, base + 1, 20);
        Vec3 target = h.absoluteVec(new Vec3(24.5, base + 3, 20.5));
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context);
        navigator.setGoal(new GoalPoint(target.x, target.y, target.z, 0.5, 0.5));
        Navigator.State[] state = {Navigator.State.SEARCHING};
        double[] furthest = {c.getX()};
        double[] stepBack = {0};
        h.onEachTick(() -> {
            state[0] = navigator.tick(context);
            furthest[0] = Math.max(furthest[0], c.getX());
            stepBack[0] = Math.max(stepBack[0], furthest[0] - c.getX());
        });
        h.succeedWhen(() -> {
            h.assertTrue(state[0] == Navigator.State.ARRIVED, "not arrived: " + state[0] + " at " + c.position());
            h.assertTrue(stepBack[0] <= 0.3, "stepped back " + stepBack[0] + " blocks");
        });
    }

    @GameTest(structure = WIDE_ARENA, maxTicks = 600, environment = "friendai-gametest:pathing_straight_walk")
    public void walksFortyBlocksWithoutReversalOrDetour(GameTestHelper h) {
        int base = 260;
        GameTestSupport.platformAt(h, base, 56);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, base + 1, 20);
        c.setYRot(90.0f);
        c.setYHeadRot(90.0f);
        Vec3 target = h.absoluteVec(new Vec3(42.5, base + 1, 20.5));
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context);
        navigator.setGoal(new GoalPoint(target.x, target.y, target.z, 0.5, 0.5));
        Navigator.State[] state = {Navigator.State.SEARCHING};
        double[] travelled = {0};
        double[] lastX = {c.getX()};
        double[] lastZ = {c.getZ()};
        int[] reversals = {0};
        int[] lastSign = {0};
        h.onEachTick(() -> {
            state[0] = navigator.tick(context);
            double dx = c.getX() - lastX[0];
            double dz = c.getZ() - lastZ[0];
            travelled[0] += Math.hypot(dx, dz);
            int sign = Math.abs(dx) < 1.0e-4 ? 0 : dx > 0 ? 1 : -1;
            if (sign != 0) {
                if (lastSign[0] != 0 && sign != lastSign[0]) reversals[0]++;
                lastSign[0] = sign;
            }
            lastX[0] = c.getX();
            lastZ[0] = c.getZ();
        });
        h.succeedWhen(() -> {
            h.assertTrue(state[0] == Navigator.State.ARRIVED, "not arrived: " + state[0] + " at " + c.position());
            h.assertTrue(reversals[0] == 0, "reversed " + reversals[0] + " times");
            h.assertTrue(
                    travelled[0] <= 1.05 * 40.0, "walked " + travelled[0] + " blocks for a 40-block straight line");
        });
    }

    @GameTest(structure = WIDE_ARENA, maxTicks = 600, environment = "friendai-gametest:pathing_walk_budget")
    public void walksThirtyTwoBlocksInBudget(GameTestHelper h) {
        int base = 230;
        GameTestSupport.platformAt(h, base, 40);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, base + 1, 20);
        c.setPathBounds(new AABB(h.absoluteVec(new Vec3(0, base, 0)), h.absoluteVec(new Vec3(40, base + 6, 40))));
        Vec3 target = h.absoluteVec(new Vec3(34.5, base + 1, 20.5));
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context);
        navigator.setGoal(new GoalPoint(target.x, target.y, target.z, 0.5, 0.5));
        Navigator.State[] state = {Navigator.State.SEARCHING};
        long[] arrivedAt = {-1};
        h.onEachTick(() -> {
            state[0] = navigator.tick(context);
            if (state[0] == Navigator.State.ARRIVED && arrivedAt[0] < 0) {
                arrivedAt[0] = h.getTick();
            }
        });
        h.succeedWhen(() -> {
            h.assertTrue(arrivedAt[0] > 0, "not arrived: " + state[0]);
            // A regression guard on the walking pace: the route is 32 blocks and a plain walk takes about 176
            // ticks. A pathing change that halves the effective speed fails here.
            h.assertTrue(arrivedAt[0] <= 200, "took " + arrivedAt[0] + " ticks for 32 blocks");
            h.assertFalse(navigator.lastSearch().isEmpty(), "the route must have been searched, not assumed");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 800, environment = "friendai-gametest:pathing_two_turn")
    public void twoTurnWalkKeepsTheBodyOnThePath(GameTestHelper h) {
        int base = 240;
        GameTestSupport.platformAt(h, base, 24);
        // A bedrock wall forces an east -> south -> east route: digging cannot pass it and the walker carries no
        // blocks, so it must walk around the wall's end.
        for (int z = 0; z <= 14; z++) {
            for (int y = base + 1; y <= base + 4; y++) {
                h.setBlock(10, y, z, Blocks.BEDROCK);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, base + 1, 2);
        c.setYRot(0.0F);
        c.setYHeadRot(0.0F);
        Vec3 target = h.absoluteVec(new Vec3(18.5, base + 1, 2.5));
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context, false);
        navigator.setGoal(new GoalPoint(target.x, target.y, target.z, 0.5, 0.5));
        Navigator.State[] state = {Navigator.State.SEARCHING};
        double[] lastX = {c.getX()};
        double[] lastZ = {c.getZ()};
        float[] lastTravel = {Float.NaN};
        int[] stable = {0};
        float[] maxError = {0.0F};
        float[] maxHeadError = {0.0F};
        float[] maxStep = {0.0F};
        int[] samples = {0};
        h.onEachTick(() -> {
            float before = c.getYRot();
            state[0] = navigator.tick(context);
            maxStep[0] = Math.max(maxStep[0], Math.abs(net.minecraft.util.Mth.wrapDegrees(c.getYRot() - before)));
            double dx = c.getX() - lastX[0];
            double dz = c.getZ() - lastZ[0];
            lastX[0] = c.getX();
            lastZ[0] = c.getZ();
            lastZ[0] = c.getZ();
            if (Math.hypot(dx, dz) > 0.02) {
                float travel = Facing.yawToward(dx, dz);
                if (!Float.isNaN(lastTravel[0])
                        && Math.abs(net.minecraft.util.Mth.wrapDegrees(travel - lastTravel[0])) < 10.0F) {
                    stable[0]++;
                } else {
                    stable[0] = 1;
                }
                lastTravel[0] = travel;
                if (stable[0] >= 8) {
                    maxError[0] =
                            Math.max(maxError[0], Math.abs(net.minecraft.util.Mth.wrapDegrees(c.getYRot() - travel)));
                    maxHeadError[0] = Math.max(
                            maxHeadError[0], Math.abs(net.minecraft.util.Mth.wrapDegrees(c.getYHeadRot() - travel)));
                    samples[0]++;
                }
            } else {
                stable[0] = 0;
            }
        });
        h.succeedWhen(() -> {
            h.assertTrue(state[0] == Navigator.State.ARRIVED, "not arrived: " + state[0] + " at " + c.position());
            h.assertTrue(maxStep[0] <= 31.0F, "turned " + maxStep[0] + " degrees in one tick");
            h.assertTrue(samples[0] > 0, "the walk never held a steady direction");
            h.assertTrue(maxError[0] <= 45.0F, "the body trailed the path by " + maxError[0] + " degrees");
            h.assertTrue(maxHeadError[0] <= 45.0F, "the head trailed the path by " + maxHeadError[0] + " degrees");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 400)
    public void goToRunsOverAOneBlockGap(GameTestHelper h) {
        int base = 260;
        GameTestSupport.platformAt(h, base, 16);
        // A one-block trench across the whole platform, five deep: the only way across is a running jump.
        for (int z = 0; z < 16; z++) {
            for (int y = base - 4; y <= base; y++) {
                h.setBlock(new BlockPos(8, y, z), Blocks.AIR);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, base + 1, 8);
        Outcome out = new Outcome();
        walkTo(c, h, out, 12.5, base + 1, 8.5);
        h.succeedWhen(() -> {
            h.assertTrue(
                    out.status == TaskStatus.SUCCESS, "did not leap the gap: " + out.why() + " at " + c.position());
            // Sprinting is what clears the gap and what pays for it: a walking jump costs 0.05 exhaustion, a running
            // one 0.2 before the per-metre charge, so anything above 0.15 proves the run-up happened.
            h.assertTrue(
                    c.hunger().exhaustion() > 0.15f,
                    "the leap cost no sprint: " + c.hunger().exhaustion());
        });
    }

    @GameTest(structure = ARENA, maxTicks = 400, environment = "friendai-gametest:pathing_two_block_gap")
    public void goToRunsOverATwoBlockGap(GameTestHelper h) {
        int base = 284;
        GameTestSupport.platformAt(h, base, 16);
        trench(h, base, 8, 2);
        CompanionEntity c = platformWalker(h, base, 2, 8);
        Outcome out = new Outcome();
        walkTo(c, h, out, 13.5, base + 1, 8.5);
        h.succeedWhen(() -> {
            h.assertTrue(
                    out.status == TaskStatus.SUCCESS, "did not leap the gap: " + out.why() + " at " + c.position());
            h.assertTrue(
                    c.hunger().exhaustion() > 0.15f,
                    "the leap cost no sprint: " + c.hunger().exhaustion());
        });
    }

    @GameTest(structure = ARENA, maxTicks = 400)
    public void goToRunsOverAThreeBlockGap(GameTestHelper h) {
        int base = 296;
        GameTestSupport.platformAt(h, base, 16);
        trench(h, base, 8, 3);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, base + 1, 8);
        Outcome out = new Outcome();
        walkTo(c, h, out, 14.5, base + 1, 8.5);
        h.succeedWhen(() -> {
            h.assertTrue(
                    out.status == TaskStatus.SUCCESS, "did not leap the gap: " + out.why() + " at " + c.position());
            h.assertTrue(
                    c.hunger().exhaustion() > 0.15f,
                    "the leap cost no sprint: " + c.hunger().exhaustion());
        });
    }

    @GameTest(structure = ARENA, maxTicks = 400, environment = "friendai-gametest:pathing_corner_run")
    public void runningCompanionDoesNotSwingWideAtCorners(GameTestHelper h) {
        int base = 120;
        GameTestSupport.platformAt(h, base, 24);
        // A wall forces an east -> south -> east -> north-east route, with a corner at each end of the wall.
        for (int z = 0; z <= 14; z++) {
            for (int y = base + 1; y <= base + 4; y++) {
                h.setBlock(10, y, z, Blocks.BEDROCK);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, base + 1, 2);
        c.setPaceMode(dev.friendai.foundation.movement.PaceMode.RUN);
        Outcome out = new Outcome();
        walkTo(c, h, out, 18.5, base + 1, 2.5);
        double[] farthestSouth = {0.0};
        double[] backtrack = {0.0};
        double[] furthestEast = {0.0};
        h.onEachTick(() -> {
            Vec3 rel = h.relativeVec(c.position());
            farthestSouth[0] = Math.max(farthestSouth[0], rel.z);
            furthestEast[0] = Math.max(furthestEast[0], rel.x);
            // Past the wall the route only goes east: a body that slid past a node and turned back loses ground here.
            if (rel.x > 11.0) {
                backtrack[0] = Math.max(backtrack[0], furthestEast[0] - rel.x);
            }
        });
        h.succeedWhen(() -> {
            h.assertTrue(out.status == TaskStatus.SUCCESS, "did not arrive: " + out.why() + " at " + c.position());
            // The wall ends at z=14, so the route turns at z=15.5; a body carried by its speed ran out to 16.2.
            h.assertTrue(farthestSouth[0] <= 15.95, "swung " + farthestSouth[0] + " around the wall end");
            h.assertTrue(backtrack[0] <= 0.25, "slid past a node and came back " + backtrack[0] + " blocks");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 400)
    public void runningCompanionTurnsIntoAGapAndClearsIt(GameTestHelper h) {
        int base = 110;
        GameTestSupport.platformAt(h, base, 16);
        trench(h, base, 8, 2);
        // The start is off the gap's line, so the run turns before the take-off and must not leave the edge sideways.
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, base + 1, 2);
        c.setPaceMode(dev.friendai.foundation.movement.PaceMode.RUN);
        Outcome out = new Outcome();
        walkTo(c, h, out, 12.5, base + 1, 12.5);
        h.succeedWhen(() -> {
            h.assertTrue(
                    out.status == TaskStatus.SUCCESS, "did not leap the gap: " + out.why() + " at " + c.position());
            h.assertTrue(h.relativeVec(c.position()).y >= base + 0.9, "fell: " + c.position());
        });
    }

    @GameTest(structure = ARENA, maxTicks = 400, environment = "friendai-gametest:pathing_hungry_gap")
    public void hungryCompanionWalkJumpsAOneBlockGap(GameTestHelper h) {
        int base = 150;
        GameTestSupport.platformAt(h, base, 16);
        trench(h, base, 8, 1);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, base + 1, 8);
        c.hunger().load(3, 0.0f, 0.0f);
        Outcome out = new Outcome();
        walkTo(c, h, out, 12.5, base + 1, 8.5);
        h.succeedWhen(() -> h.assertTrue(
                out.status == TaskStatus.SUCCESS, "did not hop the gap: " + out.why() + " at " + c.position()));
    }

    @GameTest(structure = ARENA, maxTicks = 400)
    public void goToLeapsUpOntoAHigherLedge(GameTestHelper h) {
        int base = 160;
        GameTestSupport.platformAt(h, base, 16);
        trench(h, base, 8, 2);
        // The far side stands one block higher than the near one.
        for (int x = 10; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                h.setBlock(new BlockPos(x, base + 1, z), Blocks.STONE);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, base + 1, 8);
        Outcome out = new Outcome();
        walkTo(c, h, out, 13.5, base + 2, 8.5);
        h.succeedWhen(() -> h.assertTrue(
                out.status == TaskStatus.SUCCESS, "did not leap up: " + out.why() + " at " + c.position()));
    }

    @GameTest(structure = ARENA, maxTicks = 400)
    public void goToLeapsDownOverAWideGap(GameTestHelper h) {
        int base = 54;
        GameTestSupport.platformAt(h, base, 16);
        trench(h, base, 8, 4);
        // The near side stands three blocks higher than the far one, and the long fall stretches the leap across.
        for (int x = 0; x < 8; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y = base + 1; y <= base + 3; y++) {
                    h.setBlock(new BlockPos(x, y, z), Blocks.STONE);
                }
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, base + 4, 8);
        Outcome out = new Outcome();
        walkTo(c, h, out, 14.5, base + 1, 8.5);
        h.succeedWhen(() -> h.assertTrue(
                out.status == TaskStatus.SUCCESS, "did not leap down: " + out.why() + " at " + c.position()));
    }

    /** Cuts a trench {@code width} cells wide across the whole platform, five deep: only a leap crosses it. */
    private static void trench(GameTestHelper h, int base, int x, int width) {
        for (int z = 0; z < 16; z++) {
            for (int cell = 0; cell < width; cell++) {
                for (int y = base - 4; y <= base; y++) {
                    h.setBlock(new BlockPos(x + cell, y, z), Blocks.AIR);
                }
            }
        }
    }

    /** A companion whose pathing may not leave the platform that starts at {@code base}. */
    private static CompanionEntity platformWalker(GameTestHelper h, int base, int x, int z) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, x, base + 1, z);
        c.setPathBounds(
                new AABB(h.absoluteVec(new Vec3(-1, base - 1, -1)), h.absoluteVec(new Vec3(17, base + 12, 17))));
        return c;
    }

    /** Unbreakable planks around a one-block shaft three blocks deep: only a stair of two rises gets out. */
    private static void plankShaft(GameTestHelper h, int base) {
        for (int x = 5; x <= 11; x++) {
            for (int z = 5; z <= 11; z++) {
                for (int y = base + 1; y <= base + 3; y++) {
                    boolean shaft = x == 8 && z == 8;
                    if (!shaft) {
                        h.setBlock(new BlockPos(x, y, z), Blocks.OAK_PLANKS);
                    }
                }
            }
        }
    }

    /** How many of the debug lines reported a plan with at least this many placements. */
    private static int plannedPlaces(Outcome out) {
        int most = 0;
        for (String line : out.debug) {
            if (!line.startsWith("path ")) {
                continue;
            }
            int at = line.indexOf(", places ");
            if (at < 0) {
                continue;
            }
            int end = at + ", places ".length();
            int value = 0;
            while (end < line.length() && Character.isDigit(line.charAt(end))) {
                value = value * 10 + (line.charAt(end) - '0');
                end++;
            }
            most = Math.max(most, value);
        }
        return most;
    }

    private static int countInArena(GameTestHelper h, int base, net.minecraft.world.level.block.Block block) {
        int found = 0;
        for (int x = -1; x <= 17; x++) {
            for (int z = -1; z <= 17; z++) {
                for (int y = base; y <= base + 12; y++) {
                    if (h.getLevel()
                            .getBlockState(h.absolutePos(new BlockPos(x, y, z)))
                            .is(block)) {
                        found++;
                    }
                }
            }
        }
        return found;
    }

    @GameTest(structure = ARENA, maxTicks = 800)
    public void goToDoesNotSpendItsOnlyBlockOnAStair(GameTestHelper h) {
        int base = 100;
        GameTestSupport.platformAt(h, base, 16);
        plankShaft(h, base);
        CompanionEntity c = platformWalker(h, base, 8, 8);
        c.inventory().addItem(new ItemStack(Items.DIRT, 1));
        Outcome out = new Outcome();
        walkTo(c, h, out, 5.5, base + 4, 8.5);
        h.succeedWhen(() -> {
            h.assertTrue(out.status != null, "go_to did not finish: " + out.why());
            h.assertTrue(out.status != TaskStatus.SUCCESS, "the shaft must not be left on one block: " + out.why());
            int placed = countInArena(h, base, Blocks.DIRT);
            int held = c.inventory().countItem(Items.DIRT);
            h.assertTrue(
                    placed == 0 && held == 1,
                    "the only block was spent on a stair it cannot finish: placed " + placed + ", still held " + held
                            + ", at " + c.blockPosition() + "; " + out.why());
        });
    }

    @GameTest(structure = ARENA, maxTicks = 800)
    public void goToClimbsOutOfAShaftInOnePlan(GameTestHelper h) {
        int base = 140;
        GameTestSupport.platformAt(h, base, 16);
        plankShaft(h, base);
        CompanionEntity c = platformWalker(h, base, 8, 8);
        c.inventory().addItem(new ItemStack(Items.DIRT, 8));
        Outcome out = new Outcome();
        walkTo(c, h, out, 5.5, base + 4, 5.5);
        h.succeedWhen(() -> {
            h.assertTrue(
                    out.status == TaskStatus.SUCCESS,
                    "did not climb out: " + out.why() + " at " + c.blockPosition() + ", dirt placed "
                            + countInArena(h, base, Blocks.DIRT));
            h.assertTrue(c.getY() >= base + 3.9, "stopped below the rim at " + c.position());
            h.assertTrue(
                    plannedPlaces(out) >= 2, "the passage was not planned as one stair of two rises: " + out.why());
        });
    }

    @GameTest(structure = ARENA, maxTicks = 600)
    public void goToWalksAroundAGapWhenItCannotRun(GameTestHelper h) {
        int base = 272;
        GameTestSupport.platformAt(h, base, 16);
        // A two-block trench stops short of the platform edge, so a walkable detour exists: a companion too hungry
        // to sprint must take it instead of leaping a gap only a running jump clears.
        for (int z = 0; z <= 12; z++) {
            for (int x = 8; x <= 9; x++) {
                for (int y = base - 4; y <= base; y++) {
                    h.setBlock(new BlockPos(x, y, z), Blocks.AIR);
                }
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, base + 1, 8);
        c.hunger().load(3, 0.0f, 0.0f);
        double[] lowest = {c.getY()};
        h.onEachTick(() -> lowest[0] = Math.min(lowest[0], c.getY()));
        Outcome out = new Outcome();
        walkTo(c, h, out, 13.5, base + 1, 8.5);
        h.succeedWhen(() -> {
            h.assertTrue(
                    out.status == TaskStatus.SUCCESS,
                    "did not walk around the gap: " + out.why() + " at " + c.position());
            h.assertTrue(lowest[0] >= base + 1, "fell into the trench, down to y=" + lowest[0]);
        });
    }

    @GameTest(structure = ARENA)
    public void nearestPortalPrefersTheCloserFrame(GameTestHelper h) {
        GameTestSupport.platformAt(h, 260, 12);
        BlockPos near = h.absolutePos(new BlockPos(6, 261, 2));
        h.setBlock(new BlockPos(6, 261, 2), Blocks.NETHER_PORTAL);
        h.setBlock(new BlockPos(9, 261, 2), Blocks.NETHER_PORTAL);

        BlockPos found = TravelThroughPortalTask.nearestPortal(h.getLevel(), h.absolutePos(new BlockPos(2, 261, 2)));

        h.assertTrue(found != null && found.equals(near), "the nearer of two portals must win, got " + found);
        h.succeed();
    }

    /** Walks a straight line at an angle the eight-connected grid cannot draw and records how it went. */
    private static final class SlantRun {
        final double startX;
        final double startZ;
        final double targetX;
        final double targetZ;
        double travelled;
        double lastX;
        double lastZ;
        int stationary;
        float lastTravel = Float.NaN;
        float maxTurn;
        int sharpTurns;

        SlantRun(GameTestHelper h, CompanionEntity c, Vec3 target) {
            startX = c.getX();
            startZ = c.getZ();
            targetX = target.x;
            targetZ = target.z;
            lastX = startX;
            lastZ = startZ;
            h.onEachTick(() -> {
                if (c.isRemoved()) return;
                double dx = c.getX() - lastX;
                double dz = c.getZ() - lastZ;
                double step = Math.hypot(dx, dz);
                travelled += step;
                if (lastX != startX || lastZ != startZ) {
                    if (step <= 0.01) stationary++;
                }
                if (step > 0.02) {
                    float travel = Facing.yawToward(dx, dz);
                    if (!Float.isNaN(lastTravel)) {
                        float turn = Math.abs(net.minecraft.util.Mth.wrapDegrees(travel - lastTravel));
                        if (turn > 12.0f) sharpTurns++;
                        maxTurn = Math.max(maxTurn, turn);
                    }
                    lastTravel = travel;
                }
                lastX = c.getX();
                lastZ = c.getZ();
            });
        }

        double straightLine() {
            return Math.hypot(targetX - startX, targetZ - startZ);
        }
    }

    @GameTest(structure = WIDE_ARENA, maxTicks = 900, environment = "friendai-gametest:pathing_smooth_slant")
    public void anOffCentreWalkAtAShallAngleStaysOnTheDirectLine(GameTestHelper h) {
        int base = 310;
        GameTestSupport.platformAt(h, base, 48);
        // Unequal displacement and an off-centre start: the line is about 19 degrees off east.
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2.18f, base + 1, 2.37f);
        c.setPathBounds(
                new AABB(h.absoluteVec(new Vec3(-1, base - 1, -1)), h.absoluteVec(new Vec3(50, base + 12, 50))));
        Vec3 target = h.absoluteVec(new Vec3(40.5, base + 1, 16.5));
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context);
        navigator.setGoal(new GoalPoint(target.x, target.y, target.z, 0.5, 0.5));
        Navigator.State[] state = {Navigator.State.SEARCHING};
        SlantRun run = new SlantRun(h, c, target);
        h.onEachTick(() -> state[0] = navigator.tick(context));
        h.succeedWhen(() -> {
            h.assertTrue(
                    state[0] == Navigator.State.ARRIVED, "not arrived: " + state[0] + " " + navigator.lastSearch());
            h.assertTrue(
                    run.travelled <= 1.05 * run.straightLine(),
                    "walked " + run.travelled + " blocks for a " + run.straightLine() + "-block line");
            h.assertTrue(run.stationary <= 8, "stopped " + run.stationary + " ticks after setting off");
            h.assertTrue(run.sharpTurns <= 2, "changed heading sharply " + run.sharpTurns + " times");
        });
    }

    @GameTest(structure = WIDE_ARENA, maxTicks = 900, environment = "friendai-gametest:pathing_slant_wall")
    public void aWallAcrossTheSlantLineIsWalkedAroundWithoutClippingIt(GameTestHelper h) {
        int base = 265;
        GameTestSupport.platformAt(h, base, 48);
        // A two-block wall standing across the direct line: the straight shortcut is refused and the body must go
        // around it without its box ever entering the wall's cells.
        for (int x = 19; x <= 21; x++) {
            for (int z = 9; z <= 11; z++) {
                for (int y = base + 1; y <= base + 2; y++) {
                    h.setBlock(new BlockPos(x, y, z), Blocks.BEDROCK);
                }
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2.5f, base + 1, 2.5f);
        c.setPathBounds(
                new AABB(h.absoluteVec(new Vec3(-1, base - 1, -1)), h.absoluteVec(new Vec3(50, base + 12, 50))));
        Vec3 target = h.absoluteVec(new Vec3(36.5, base + 1, 18.5));
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context);
        navigator.setGoal(new GoalPoint(target.x, target.y, target.z, 0.5, 0.5));
        Navigator.State[] state = {Navigator.State.SEARCHING};
        int[] clipped = {0};
        h.onEachTick(() -> {
            state[0] = navigator.tick(context);
            if (overlapsWall(c, base)) clipped[0]++;
        });
        h.succeedWhen(() -> {
            h.assertTrue(
                    state[0] == Navigator.State.ARRIVED, "not arrived: " + state[0] + " " + navigator.lastSearch());
            h.assertTrue(clipped[0] == 0, "the body entered the wall " + clipped[0] + " ticks");
        });
    }

    /** Whether the 0.3-block body box overlaps one of the wall cells at (19..21, 9..11) between base+1 and base+2. */
    private static boolean overlapsWall(CompanionEntity c, int base) {
        if (c.getY() > base + 2.0 || c.getY() + 1.8 < base + 1.0) {
            return false;
        }
        double x = c.getX();
        double z = c.getZ();
        return x + 0.3 > 19.0 && x - 0.3 < 22.0 && z + 0.3 > 9.0 && z - 0.3 < 12.0;
    }

    @GameTest(structure = WIDE_ARENA, maxTicks = 900, environment = "friendai-gametest:pathing_l_shape")
    public void aNarrowLBendIsWalkedThroughWithoutStalling(GameTestHelper h) {
        int base = 275;
        GameTestSupport.platformAt(h, base, 40);
        // A four-wide corridor along z=18..21 turns at x=32,33 into a corridor along x=32..35: a tight L.
        for (int x = 0; x < 40; x++) {
            for (int z = 0; z < 40; z++) {
                boolean corridor = (z >= 18 && z <= 21) || (x >= 32 && x <= 35);
                if (!corridor) {
                    for (int level = base + 1; level <= base + 4; level++) {
                        h.setBlock(x, level, z, Blocks.STONE);
                    }
                }
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, base + 1, 19);
        c.setPathBounds(
                new AABB(h.absoluteVec(new Vec3(-1, base - 1, -1)), h.absoluteVec(new Vec3(42, base + 12, 42))));
        Vec3 target = h.absoluteVec(new Vec3(33.5, base + 1, 36.5));
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context);
        navigator.setGoal(new GoalPoint(target.x, target.y, target.z, 0.5, 0.5));
        Navigator.State[] state = {Navigator.State.SEARCHING};
        long[] ticks = {0};
        h.onEachTick(() -> {
            state[0] = navigator.tick(context);
            ticks[0]++;
        });
        h.succeedWhen(() -> {
            h.assertTrue(
                    state[0] == Navigator.State.ARRIVED, "not arrived: " + state[0] + " " + navigator.lastSearch());
            h.assertTrue(ticks[0] < 800, "took " + ticks[0] + " ticks through the L");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 400, environment = "friendai-gametest:pathing_low_corridor")
    public void aLowCorridorIsWalkedWithoutHeadBumps(GameTestHelper h) {
        int base = 280;
        GameTestSupport.platformAt(h, base, 16);
        // A ceiling one block above the head: the body's 1.8-block height fits, a jump into it would not.
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                h.setBlock(new BlockPos(x, base + 3, z), Blocks.STONE);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, base + 1, 8);
        c.setPathBounds(
                new AABB(h.absoluteVec(new Vec3(-1, base - 1, -1)), h.absoluteVec(new Vec3(17, base + 12, 17))));
        Vec3 target = h.absoluteVec(new Vec3(14.5, base + 1, 8.5));
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context);
        navigator.setGoal(new GoalPoint(target.x, target.y, target.z, 0.5, 0.5));
        Navigator.State[] state = {Navigator.State.SEARCHING};
        double standing = h.absoluteVec(new Vec3(0, base + 1, 0)).y;
        int[] bumped = {0};
        h.onEachTick(() -> {
            state[0] = navigator.tick(context);
            if (c.getY() > standing + 0.2) bumped[0]++;
        });
        h.succeedWhen(() -> {
            h.assertTrue(
                    state[0] == Navigator.State.ARRIVED, "not arrived: " + state[0] + " " + navigator.lastSearch());
            h.assertTrue(bumped[0] == 0, "left the ground under the ceiling " + bumped[0] + " ticks");
        });
    }

    @GameTest(structure = WIDE_ARENA, maxTicks = 900, environment = "friendai-gametest:pathing_ledge_turn")
    public void aLowerLandingFollowedByATurnArrivesOnItsSupport(GameTestHelper h) {
        int base = 285;
        GameTestSupport.platformAt(h, base, 40);
        // A one-block step down at x=16, then an immediate turn: the body must land on the lower floor and turn there.
        for (int x = 16; x < 40; x++) {
            for (int z = 0; z < 40; z++) {
                h.setBlock(new BlockPos(x, base, z), Blocks.AIR);
                h.setBlock(new BlockPos(x, base - 1, z), Blocks.STONE);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, base + 1, 20);
        c.setPathBounds(
                new AABB(h.absoluteVec(new Vec3(-1, base - 2, -1)), h.absoluteVec(new Vec3(42, base + 12, 42))));
        Vec3 target = h.absoluteVec(new Vec3(20.5, base, 30.5));
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context);
        navigator.setGoal(new GoalPoint(target.x, target.y, target.z, 0.5, 0.5));
        Navigator.State[] state = {Navigator.State.SEARCHING};
        h.onEachTick(() -> state[0] = navigator.tick(context));
        h.succeedWhen(() -> {
            h.assertTrue(
                    state[0] == Navigator.State.ARRIVED, "not arrived: " + state[0] + " " + navigator.lastSearch());
            double lower = h.absoluteVec(new Vec3(0, base, 0)).y;
            h.assertTrue(Math.abs(c.getY() - lower) < 0.2, "did not stay on the lower floor: " + c.position());
        });
    }

    @GameTest(structure = ARENA, maxTicks = 200, environment = "friendai-gametest:pathing_late_block")
    public void aLandingRemovedJustBeforeTheTakeOffIsRefused(GameTestHelper h) {
        int base = 300;
        GameTestSupport.platformAt(h, base, 16);
        trench(h, base, 8, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7.2f, base + 1, 8.5f);
        BlockPos from = h.absolutePos(new BlockPos(7, base + 1, 8));
        BlockPos to = h.absolutePos(new BlockPos(10, base + 1, 8));
        PathStep step = new PathStep(
                new Node(from.getX(), from.getY(), from.getZ()),
                new Node(to.getX(), to.getY(), to.getZ()),
                Move.JUMP_GAP,
                List.of(),
                List.of(),
                12.0,
                0);
        PathExecutor executor = new PathExecutor(
                new Path(List.of(step), step.cost(), 0, 0, false),
                new MaterialPicker(PathingConfig.DEFAULTS),
                PathingConfig.DEFAULTS);
        TaskContext context = new TaskContext(c, h.getLevel());
        executor.tick(context);
        // The landing cell vanishes after planning and just before the leap would commit.
        h.setBlock(new BlockPos(10, base, 8), Blocks.AIR);
        PathExecutor.State result = executor.tick(context);
        h.assertTrue(
                result == PathExecutor.State.FAILED, "a vanished landing must be refused before take-off: " + result);
        h.assertTrue(
                Math.abs(c.getY() - from.getY()) < 0.2,
                "the body left the ground for a missing landing: " + c.position() + " result " + result);
        h.succeed();
    }
}
