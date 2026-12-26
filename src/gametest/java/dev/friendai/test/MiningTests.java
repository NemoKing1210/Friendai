package dev.friendai.test;

import dev.friendai.debug.DebugTarget;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.exploration.minecraft.task.ExploreTask;
import dev.friendai.features.mining.MiningBounds;
import dev.friendai.features.mining.minecraft.mining.ExcavationGuard;
import dev.friendai.features.mining.minecraft.mining.MiningSession;
import dev.friendai.features.mining.minecraft.task.MineBlockAtTask;
import dev.friendai.features.mining.minecraft.task.MineBlocksTask;
import dev.friendai.foundation.spatial.BlockList;
import dev.friendai.foundation.spatial.MaterialReserve;
import dev.friendai.foundation.spatial.Move;
import dev.friendai.foundation.spatial.Node;
import dev.friendai.foundation.spatial.PathStep;
import dev.friendai.foundation.spatial.PathingConfig;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.block.BlockMatcher;
import dev.friendai.world.block.BreakAction;
import dev.friendai.world.block.Scaffold;
import dev.friendai.world.block.SupportSafety;
import dev.friendai.world.movement.MaterialPicker;
import dev.friendai.world.movement.Sight;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.phys.Vec3;

public class MiningTests {
    private static final String ARENA = "friendai-gametest:arena_32";

    private static final class Outcome implements TaskEventSink {
        TaskStatus status;
        String summary;
        String debug;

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

    /** The companion alone on the platform, with a wall beside it so a block can be placed against something. */
    private static CompanionEntity scaffoldCompanion(GameTestHelper h, ItemStack... bag) {
        GameTestSupport.platform(h, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.setBlock(new BlockPos(3, 2, 2), Blocks.STONE);
        h.setBlock(new BlockPos(3, 3, 2), Blocks.STONE);
        for (ItemStack stack : bag) {
            c.inventory().addItem(stack);
        }
        return c;
    }

    /** The spendable count is the bag's total minus the reserve, however the stacks happen to be split. */
    @GameTest(structure = ARENA, maxTicks = 20)
    public void theSpendableCountSubtractsTheReserveAcrossStacks(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 64));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 16));
        PathingConfig config = PathingConfig.DEFAULTS;
        MaterialPicker picker = new MaterialPicker(
                config,
                BlockList.parse(config.breakBlacklist(), ignored -> {}),
                BlockList.parse(config.placeBlacklist(), ignored -> {}),
                MaterialReserve.of(Map.of("minecraft:cobblestone", 8)));
        h.assertValueEqual(picker.count(c.inventory()), 72, "80 carried in two stacks, 8 reserved");
        h.succeed();
    }

    /** Material the plan still needs is not scaffold material, however much of it the bag holds. */
    @GameTest(structure = ARENA, maxTicks = 100)
    public void reservedCobblestoneIsNotSpentOnAPillar(GameTestHelper h) {
        CompanionEntity c = scaffoldCompanion(h, new ItemStack(Items.COBBLESTONE, 8));
        c.setMaterialReserve(MaterialReserve.of(Map.of("minecraft:cobblestone", 8)));
        Scaffold scaffold = new Scaffold(c);
        TaskContext context = new TaskContext(c, h.getLevel());
        Scaffold.State state = scaffold.pillarTo(context, c.blockPosition().getY() + 2);
        h.assertTrue(state == Scaffold.State.FAILED, "a reserved stack must not be placed: " + state);
        h.assertTrue(scaffold.reservedOnly(), "the failure must name the reserved material: " + scaffold.failure());
        h.assertTrue(
                scaffold.failure().equals("only 8 minecraft:cobblestone left, and the plan still needs it"),
                "failure was " + scaffold.failure());
        h.assertValueEqual(c.inventory().countItem(Items.COBBLESTONE), 8, "the reserved cobblestone stays in the bag");
        h.assertTrue(scaffold.placed().isEmpty(), "no scaffold block may be placed");
        h.succeed();
    }

    /** Material the plan does not need is spent first: the climb uses what is free. */
    @GameTest(structure = ARENA, maxTicks = 300)
    public void freeDirtIsSpentBeforeReservedCobblestone(GameTestHelper h) {
        CompanionEntity c = scaffoldCompanion(h, new ItemStack(Items.DIRT, 2), new ItemStack(Items.COBBLESTONE, 8));
        c.setMaterialReserve(MaterialReserve.of(Map.of("minecraft:cobblestone", 8)));
        Scaffold scaffold = new Scaffold(c);
        TaskContext context = new TaskContext(c, h.getLevel());
        int target = c.blockPosition().getY() + 2;
        h.succeedWhen(() -> {
            Scaffold.State state = scaffold.pillarTo(context, target);
            h.assertTrue(state != Scaffold.State.FAILED, "the climb failed: " + scaffold.failure());
            h.assertTrue(state == Scaffold.State.READY, "not up yet: " + state);
            h.assertValueEqual(c.inventory().countItem(Items.COBBLESTONE), 8, "reserved cobblestone untouched");
        });
    }

    /** Without a reserve the climb spends cobblestone as it always has. */
    @GameTest(structure = ARENA, maxTicks = 300)
    public void noReservePillarsWithCobblestone(GameTestHelper h) {
        CompanionEntity c = scaffoldCompanion(h, new ItemStack(Items.COBBLESTONE, 8));
        Scaffold scaffold = new Scaffold(c);
        TaskContext context = new TaskContext(c, h.getLevel());
        int target = c.blockPosition().getY() + 2;
        h.succeedWhen(() -> {
            Scaffold.State state = scaffold.pillarTo(context, target);
            h.assertTrue(state != Scaffold.State.FAILED, "the climb failed: " + scaffold.failure());
            h.assertTrue(state == Scaffold.State.READY, "not up yet: " + state);
            h.assertTrue(scaffold.used() >= 2, "the climb placed " + scaffold.used() + " blocks");
            h.assertTrue(c.inventory().countItem(Items.COBBLESTONE) < 8, "the climb spends cobblestone");
        });
    }

    /** A mining job's own target is what the tools are made of, so it must not be spendable on a climb. */
    @GameTest(structure = ARENA, maxTicks = 60)
    public void aMiningJobReservesTheStoneItWasSentFor(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(new Outcome());
        runner.start(new MineBlocksTask(BlockMatcher.parse("minecraft:stone").orElseThrow(), 8, 16), "mine_blocks");
        // One tick: the reserve is composed before the task runs, so it is observable even when the job then fails
        // for want of stone in the structure.
        runner.tick();
        int reserved = companion.materialReserve().reserved("minecraft:cobblestone");
        h.assertTrue(reserved >= 8, "reserved: " + companion.materialReserve());
        h.succeed();
    }

    @GameTest(structure = ARENA, maxTicks = 20)
    public void singleBlockMiningRefusesOccupiedSupport(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos support = h.absolutePos(new BlockPos(2, 1, 2));

        BreakAction.State state =
                new BreakAction(support).tick(new TaskContext(companion, h.getLevel()), block -> true);

        h.assertTrue(state == BreakAction.State.BLOCKED, "occupied support was not refused: " + state);
        h.assertTrue(h.getLevel().getBlockState(support).is(Blocks.STONE), "occupied support was destroyed");
        h.succeed();
    }

    @GameTest(structure = ARENA, maxTicks = 20)
    public void breakRefusalIsNotCountedAsMined(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(4, 2, 2));
        h.setBlock(new BlockPos(4, 2, 2), Blocks.STONE);
        BreakAction action = new BreakAction(target);
        TaskContext context = new TaskContext(companion, h.getLevel());

        BreakAction.State first = action.tick(context, block -> !block.isAir());
        companion.hands().overrideProtection(pos -> pos.equals(target));
        BreakAction.State refused = action.tick(context, block -> !block.isAir());

        h.assertTrue(first == BreakAction.State.WORKING, "break did not start: " + first);
        h.assertTrue(refused == BreakAction.State.BLOCKED, "protection refusal counted as mined: " + refused);
        h.assertTrue(h.getLevel().getBlockState(target).is(Blocks.STONE), "protected target was destroyed");
        action.stop(context);
        h.succeed();
    }

    @GameTest(structure = ARENA, maxTicks = 20)
    public void lostToolStopsOreExtraction(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(3, 2, 2));
        h.setBlock(new BlockPos(3, 2, 2), Blocks.DIAMOND_ORE);
        ExcavationGuard guard = guard(companion, h);

        h.assertFalse(
                guard.allowTarget(new TaskContext(companion, h.getLevel()), target),
                "ore extraction accepted without a tool that drops ore");
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        h.assertTrue(
                guard.allowTarget(new TaskContext(companion, h.getLevel()), target),
                "suitable ore tool was not accepted");
        h.succeed();
    }

    @GameTest(structure = ARENA, maxTicks = 20)
    public void targetRouteCanDescendIntoShallowWaterWhileExplorationStaysDry(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        h.setBlock(new BlockPos(2, 2, 2), Blocks.STONE);
        h.setBlock(new BlockPos(3, 2, 2), Blocks.WATER);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 3, 2);
        BlockPos upper = h.absolutePos(new BlockPos(2, 3, 2));
        BlockPos lower = h.absolutePos(new BlockPos(3, 2, 2));
        Node from = new Node(upper.getX(), upper.getY(), upper.getZ());
        Node to = new Node(lower.getX(), lower.getY(), lower.getZ());
        PathStep descent = new PathStep(from, to, Move.DESCEND, List.of(), List.of(), 1, 0);
        MiningBounds bounds = new MiningBounds(from, 8);
        ExcavationGuard extraction = new ExcavationGuard(bounds, Set.of(), true, true);
        ExcavationGuard exploration = new ExcavationGuard(bounds, Set.of(), true);
        TaskContext context = new TaskContext(companion, h.getLevel());

        companion.setAirSupply(300);
        h.assertTrue(extraction.allowMove(context, descent), "a reversible wet extraction step must be traversable");
        h.assertFalse(exploration.allowMove(context, descent), "unknown exploratory excavation must stay dry");
        companion.setAirSupply(80);
        h.assertFalse(extraction.allowMove(context, descent), "execution must recheck the live breath allowance");
        h.succeed();
    }

    @GameTest(structure = ARENA, maxTicks = 20)
    public void waterloggedNeighborRejectsCorridorBreak(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(4, 2, 2));
        h.setBlock(new BlockPos(4, 2, 2), Blocks.STONE);
        h.setBlock(new BlockPos(5, 2, 2), Blocks.WATER);
        PathStep step = new PathStep(
                new Node(target.getX() - 1, target.getY(), target.getZ()),
                new Node(target.getX(), target.getY(), target.getZ()),
                Move.DIG,
                List.of(new Pos(target.getX(), target.getY(), target.getZ())),
                List.of(),
                1,
                0);

        h.assertFalse(
                guard(companion, h)
                        .allowBreak(
                                new TaskContext(companion, h.getLevel()),
                                step,
                                new Pos(target.getX(), target.getY(), target.getZ())),
                "corridor break next to water was allowed");
        h.assertTrue(h.getLevel().getBlockState(target).is(Blocks.STONE), "corridor block changed");
        h.succeed();
    }

    @GameTest(structure = ARENA, maxTicks = 100)
    public void vineIsNotASightObstruction(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        h.setBlock(new BlockPos(4, 3, 2), Blocks.CRIMSON_STEM);
        h.setBlock(new BlockPos(3, 3, 2), Blocks.VINE.defaultBlockState().setValue(VineBlock.EAST, true));
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos log = h.absolutePos(new BlockPos(4, 3, 2));
        h.assertTrue(
                Sight.firstBlockOnRay(h.getLevel(), companion, log) == null,
                "a vine has no collision and must not be a sight obstruction");
        h.succeed();
    }

    @GameTest(structure = ARENA, maxTicks = 1200)
    public void oreBelowFeetUsesSideStance(GameTestHelper h) {
        GameTestSupport.platform(h, 10);
        BlockPos ore = new BlockPos(4, 1, 4);
        h.setBlock(4, 0, 4, Blocks.STONE);
        h.setBlock(ore, Blocks.DIAMOND_ORE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        h.assertTrue(
                GameTestSupport.observeVisible(h, companion, h.absolutePos(ore)),
                "diamond ore below the companion should be directly visible");
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(
                new MineBlocksTask(BlockMatcher.parse("minecraft:diamond_ore").orElseThrow(), 1, 8), "mine_blocks");

        h.succeedWhen(() -> {
            runner.tick();
            if (outcome.status != TaskStatus.SUCCESS || companion.inventory().countItem(Items.DIAMOND) < 1) {
                return;
            }
            h.assertTrue(
                    outcome.status == TaskStatus.SUCCESS,
                    "mining did not finish: " + outcome.status + " " + outcome.summary);
            h.assertTrue(h.getLevel().getBlockState(h.absolutePos(ore)).isAir(), "ore support was not extracted");
            h.assertTrue(companion.inventory().countItem(Items.DIAMOND) >= 1, "ore drop was not collected");
            h.assertFalse(
                    companion.blockPosition().equals(h.absolutePos(ore).above()),
                    "companion stayed on the ore support while mining it");
        });
    }

    /**
     * "Mine that diamond" with only a wooden pickaxe: mine_block_at broke the ore and the diamond was gone. A valuable
     * block no carried tool can harvest is now refused and left whole; with the right pickaxe it is mined as before.
     */
    @GameTest(structure = ARENA, maxTicks = 600)
    public void aPointedOreWithoutAHarvestToolIsLeftWhole(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        BlockPos ore = new BlockPos(5, 2, 3);
        h.setBlock(ore, Blocks.DIAMOND_ORE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 3);
        companion.setOwner(java.util.UUID.randomUUID());
        companion.setItemSlot(
                net.minecraft.world.entity.EquipmentSlot.MAINHAND, Items.WOODEN_PICKAXE.getDefaultInstance());
        Outcome refused = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(refused);
        runner.start(new MineBlockAtTask(h.absolutePos(ore), false, 1, true), "mine_block_at");
        boolean[] second = {false};
        Outcome mined = new Outcome();
        h.succeedWhen(() -> {
            runner.tick();
            if (!second[0]) {
                h.assertTrue(refused.status == TaskStatus.FAILED, "the wooden pickaxe job is still running");
                h.assertTrue(
                        h.getLevel().getBlockState(h.absolutePos(ore)).is(Blocks.DIAMOND_ORE),
                        "the ore was destroyed: " + refused.summary);
                h.assertTrue(refused.summary.contains("needs a better tool"), "summary was " + refused.summary);
                // With a pickaxe that harvests it, the same order mines the diamond.
                companion.inventory().addItem(new ItemStack(Items.IRON_PICKAXE));
                runner.setEventSink(mined);
                runner.start(new MineBlockAtTask(h.absolutePos(ore), false, 1, true), "mine_block_at");
                second[0] = true;
                h.fail("the second job has just started");
            }
            h.assertTrue(mined.status == TaskStatus.SUCCESS, "not mined: " + mined.status + " " + mined.summary);
            h.assertTrue(companion.inventory().countItem(Items.DIAMOND) >= 1, "no diamond carried");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 100)
    public void inventoryFullStopsBeforeOreExtraction(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        BlockPos ore = new BlockPos(5, 2, 3);
        h.setBlock(ore, Blocks.DIAMOND_ORE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 3);
        GameTestSupport.OnlinePlayer owner = GameTestSupport.onlinePlayer(h, "mining-owner", 3.5, 2, 3.5, true);
        companion.setOwner(owner.id());
        h.assertTrue(
                GameTestSupport.observeVisible(h, companion, h.absolutePos(ore)),
                "diamond ore should be directly visible");
        companion.setItemSlot(
                net.minecraft.world.entity.EquipmentSlot.MAINHAND, Items.IRON_PICKAXE.getDefaultInstance());
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            companion.inventory().setItem(i, new ItemStack(Items.COBBLESTONE, 64));
        }
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(
                new MineBlocksTask(BlockMatcher.parse("minecraft:diamond_ore").orElseThrow(), 1, 8), "mine_blocks");

        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(outcome.status == TaskStatus.FAILED, "full inventory did not stop mining");
            h.assertTrue(
                    h.getLevel().getBlockState(h.absolutePos(ore)).is(Blocks.DIAMOND_ORE),
                    "ore was destroyed before checking room for drops");
            h.assertTrue(outcome.summary.contains("inventory full"), "failure did not report full inventory");
            h.assertTrue(
                    owner.drainSystemMessages().isEmpty(),
                    "mining failures must log their cause, not post it on screen");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 300)
    public void stoneWithoutPickaxeRefusesInsteadOfMiningByHand(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        BlockPos stone = new BlockPos(4, 2, 2);
        h.setBlock(stone, Blocks.STONE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, companion, h.absolutePos(stone)),
                "the stone should be directly visible");
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlocksTask(BlockMatcher.parse("minecraft:stone").orElseThrow(), 1, 8), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(outcome.status != null, "mining should finish");
            h.assertTrue(outcome.status == TaskStatus.FAILED, "status " + outcome.status + " " + outcome.summary);
            h.assertTrue(
                    outcome.summary.contains("no suitable tool"),
                    "the refusal must name the missing tool: " + outcome.summary);
            h.assertTrue(
                    h.getLevel().getBlockState(h.absolutePos(stone)).is(Blocks.STONE),
                    "stone must not be destroyed without a pickaxe");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 2400)
    public void minesTwentyStoneBlocksFromAHill(GameTestHelper h) {
        GameTestSupport.platformAt(h, 120, 16);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 121, 6);
        companion.inventory().addItem(Items.STONE_PICKAXE.getDefaultInstance());
        for (int x = 4; x <= 11; x++) {
            for (int z = 3; z <= 9; z++) {
                for (int y = 121; y <= 124; y++) h.setBlock(x, y, z, Blocks.STONE);
            }
        }
        h.assertTrue(
                GameTestSupport.observeVisible(h, companion, h.absolutePos(new BlockPos(4, 122, 6))),
                "the initial exposed stone should be visible");
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlocksTask(BlockMatcher.parse("minecraft:stone").orElseThrow(), 20, 16), "mine_blocks");
        h.succeedWhen(() -> {
            // Sight is what the mining relies on, and the shared observation budget is spent by every companion in the
            // world, so how fast a freshly exposed stone is noticed depends on the tests beside this one. The test
            // is about mining on, not about eyesight (ResourceObservationTests has that), so it sees the stone face.
            observeStoneFace(h, companion);
            runner.tick();
            h.assertTrue(
                    outcome.status == TaskStatus.SUCCESS,
                    "hill stone mining did not finish: " + outcome.status + " " + outcome.summary + ", cobblestone="
                            + companion.inventory().countItem(Items.COBBLESTONE));
        });
    }

    /**
     * The foot of a shaft the companion dug itself is still a place it can mine from: standing in a one-wide pocket
     * in solid stone, it takes the wall beside it instead of reporting that the resource is out of reach.
     */
    @GameTest(structure = ARENA, maxTicks = 1200)
    public void minesStoneFromTheBottomOfADugShaft(GameTestHelper h) {
        GameTestSupport.platformAt(h, 120, 12);
        for (int x = 2; x <= 9; x++) {
            for (int z = 2; z <= 9; z++) {
                for (int y = 121; y <= 124; y++) h.setBlock(x, y, z, Blocks.STONE);
            }
        }
        for (int y = 121; y <= 124; y++) h.setBlock(5, y, 5, Blocks.AIR);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 5, 121, 5);
        companion.inventory().addItem(Items.STONE_PICKAXE.getDefaultInstance());
        for (BlockPos face : List.of(
                new BlockPos(4, 121, 5), new BlockPos(6, 121, 5), new BlockPos(5, 121, 4), new BlockPos(5, 121, 6))) {
            h.assertTrue(
                    GameTestSupport.observeVisible(h, companion, h.absolutePos(face)),
                    "the shaft wall at " + face + " should be visible");
        }
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlocksTask(BlockMatcher.parse("minecraft:stone").orElseThrow(), 2, 4), "mine_blocks");
        TaskTrace.of(h, runner, companion).succeedWhen(() -> {
            runner.tick();
            h.assertTrue(outcome.status != null, "mining should finish");
            h.assertTrue(
                    outcome.status == TaskStatus.SUCCESS,
                    "the shaft wall was not mined: " + outcome.status + " " + outcome.summary);
        });
    }

    /**
     * The same pocket under the dirt shelf of a buried hill: the stone the companion stands on is whole, and the walls
     * beside it are all that is left to reach.
     */
    @GameTest(structure = ARENA, maxTicks = 1200)
    public void minesStoneUnderDirtFromTheBottomOfADugPocket(GameTestHelper h) {
        GameTestSupport.platformAt(h, 120, 16);
        for (int x = 2; x <= 13; x++) {
            for (int z = 2; z <= 13; z++) {
                for (int y = 121; y <= 124; y++) h.setBlock(x, y, z, Blocks.STONE);
                for (int y = 125; y <= 126; y++) h.setBlock(x, y, z, Blocks.DIRT);
            }
        }
        for (int y = 124; y <= 126; y++) h.setBlock(7, y, 7, Blocks.AIR);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 7, 124, 7);
        companion.inventory().addItem(Items.STONE_PICKAXE.getDefaultInstance());
        for (BlockPos face : List.of(
                new BlockPos(6, 124, 7),
                new BlockPos(8, 124, 7),
                new BlockPos(7, 124, 6),
                new BlockPos(7, 124, 8),
                new BlockPos(7, 123, 7))) {
            h.assertTrue(
                    GameTestSupport.observeVisible(h, companion, h.absolutePos(face)),
                    "the pocket wall at " + face + " should be visible");
        }
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlocksTask(BlockMatcher.parse("minecraft:stone").orElseThrow(), 1, 32), "mine_blocks");
        TaskTrace.of(h, runner, companion).succeedWhen(() -> {
            runner.tick();
            h.assertTrue(outcome.status != null, "mining should finish");
            h.assertTrue(
                    outcome.status == TaskStatus.SUCCESS,
                    "the buried pocket wall was not mined: " + outcome.status + " " + outcome.summary);
        });
    }

    /**
     * A companion that starts a mine in mid-air, as one does when it drops into the hole it has just opened, lands and
     * mines anyway. From the air no stance accepts a target, so planning then is a wasted plan, and three of them in a
     * row used to turn a plain landing into "the resource cannot be reached safely".
     */
    @GameTest(structure = ARENA, maxTicks = 400)
    public void minesAfterDroppingIntoItsOwnHole(GameTestHelper h) {
        GameTestSupport.platformAt(h, 120, 12);
        h.setBlock(6, 121, 5, Blocks.STONE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 5, 126, 5);
        companion.inventory().addItem(Items.STONE_PICKAXE.getDefaultInstance());
        h.assertTrue(
                GameTestSupport.observeVisible(h, companion, h.absolutePos(new BlockPos(6, 121, 5))),
                "the stone beside the landing place should be visible");
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlocksTask(BlockMatcher.parse("minecraft:stone").orElseThrow(), 1, 8), "mine_blocks");
        TaskTrace.of(h, runner, companion).succeedWhen(() -> {
            runner.tick();
            h.assertTrue(outcome.status != null, "mining should finish");
            h.assertTrue(
                    outcome.status == TaskStatus.SUCCESS,
                    "the stone beside the landing place was not mined: " + outcome.status + " " + outcome.summary);
        });
    }

    /**
     * A companion that broke the block under itself stands on the rim of its own pit: its box rests on the neighbour
     * while the cell under its feet is empty. Every step away from there used to be refused as irreversible, so it
     * could not plan at all. It now steps onto the rim and mines the stone beside it.
     */
    @GameTest(structure = ARENA, maxTicks = 600)
    public void minesFromTheRimOfThePitItDugUnderItself(GameTestHelper h) {
        GameTestSupport.platformAt(h, 120, 12);
        h.setBlock(5, 120, 5, Blocks.AIR);
        h.setBlock(7, 121, 6, Blocks.STONE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 5, 121, 5);
        companion.inventory().addItem(Items.STONE_PICKAXE.getDefaultInstance());
        // The centre of the box over the hole, its edge on the rim: standing, with nothing under its own cell.
        BlockPos perch = h.absolutePos(new BlockPos(5, 121, 5));
        companion.setPos(perch.getX() + 0.9, perch.getY(), perch.getZ() + 0.9);
        h.assertTrue(
                GameTestSupport.observeVisible(h, companion, h.absolutePos(new BlockPos(7, 121, 6))),
                "the stone beside the rim should be visible");
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlocksTask(BlockMatcher.parse("minecraft:stone").orElseThrow(), 1, 8), "mine_blocks");
        TaskTrace.of(h, runner, companion).succeedWhen(() -> {
            runner.tick();
            h.assertTrue(outcome.status != null, "mining should finish");
            h.assertTrue(
                    outcome.status == TaskStatus.SUCCESS,
                    "the stone beside the rim was not mined from the pit the companion dug under itself: "
                            + outcome.status + " " + outcome.summary);
        });
    }

    /** Observes every stone of the hill that touches air, the cells a companion standing outside can see. */
    private static void observeStoneFace(GameTestHelper h, CompanionEntity companion) {
        for (int x = 4; x <= 11; x++) {
            for (int z = 3; z <= 9; z++) {
                for (int y = 121; y <= 124; y++) {
                    BlockPos cell = new BlockPos(x, y, z);
                    if (!h.getBlockState(cell).is(Blocks.STONE)) {
                        continue;
                    }
                    boolean exposed = false;
                    for (net.minecraft.core.Direction side : net.minecraft.core.Direction.values()) {
                        exposed |= h.getBlockState(cell.relative(side)).isAir();
                    }
                    if (exposed) {
                        GameTestSupport.observeVisible(h, companion, h.absolutePos(cell));
                    }
                }
            }
        }
    }

    @GameTest(structure = ARENA, maxTicks = 2400)
    public void reachesIronHighOnAHillFaceThroughAStaircase(GameTestHelper h) {
        GameTestSupport.platformAt(h, 120, 16);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 121, 6);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        for (int x = 4; x <= 11; x++) {
            for (int z = 3; z <= 9; z++) {
                for (int y = 121; y <= 127; y++) h.setBlock(x, y, z, Blocks.STONE);
            }
        }
        BlockPos ore = new BlockPos(4, 127, 6);
        h.setBlock(ore, Blocks.IRON_ORE);
        h.assertTrue(
                GameTestSupport.observeVisible(h, companion, h.absolutePos(ore)),
                "the iron ore high on the hill face should be directly visible");
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlocksTask(BlockMatcher.parse("minecraft:iron_ore").orElseThrow(), 1, 16), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(
                    outcome.status == TaskStatus.SUCCESS,
                    "iron was not mined: " + outcome.status + " " + outcome.summary + ", at "
                            + companion.blockPosition().toShortString());
        });
    }

    @GameTest(structure = ARENA, maxTicks = 3000)
    public void reachesIronBuriedBelowTheStandingPointThroughAStaircase(GameTestHelper h) {
        GameTestSupport.platformAt(h, 120, 16);
        for (int x = 0; x <= 11; x++) {
            for (int z = 3; z <= 9; z++) {
                for (int y = 121; y <= 130; y++) h.setBlock(x, y, z, Blocks.STONE);
            }
        }
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 131, 6);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        companion.setOwner(java.util.UUID.randomUUID());
        BlockPos ore = new BlockPos(7, 124, 6);
        h.setBlock(ore, Blocks.IRON_ORE);
        BlockPos absOre = h.absolutePos(ore);
        BlockPos at = companion.blockPosition();
        GameTestSupport.runtime(h.getLevel().getServer())
                .resourceCandidates()
                .observe(
                        companion,
                        new dev.friendai.features.knowledge.ResourceObservation(
                                "minecraft:iron_ore",
                                new dev.friendai.features.knowledge.ResourceObservation.Location(
                                        h.getLevel().dimension().identifier().toString(),
                                        new Pos(absOre.getX(), absOre.getY(), absOre.getZ())),
                                new Pos(at.getX(), at.getY(), at.getZ()),
                                h.getLevel().getServer().overworld().getGameTime()));
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlocksTask(BlockMatcher.parse("minecraft:iron_ore").orElseThrow(), 1, 16), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(
                    outcome.status == TaskStatus.SUCCESS,
                    "iron was not mined: " + outcome.status + " " + outcome.summary + ", at "
                            + companion.blockPosition().toShortString());
        });
    }

    @GameTest(structure = ARENA, maxTicks = 2400)
    public void miningDrawsTheWholePlannedPassage(GameTestHelper h) {
        GameTestSupport.platformAt(h, 130, 10);
        for (int x = 3; x <= 5; x++) {
            for (int z = 3; z <= 7; z++) {
                for (int y = 131; y <= 132; y++) h.setBlock(x, y, z, Blocks.STONE);
            }
        }
        BlockPos ore = new BlockPos(6, 131, 5);
        h.setBlock(ore, Blocks.IRON_ORE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 1, 131, 5);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        companion.setOwner(java.util.UUID.randomUUID());
        BlockPos absOre = h.absolutePos(ore);
        BlockPos at = companion.blockPosition();
        GameTestSupport.runtime(h.getLevel().getServer())
                .resourceCandidates()
                .observe(
                        companion,
                        new dev.friendai.features.knowledge.ResourceObservation(
                                "minecraft:iron_ore",
                                new dev.friendai.features.knowledge.ResourceObservation.Location(
                                        h.getLevel().dimension().identifier().toString(),
                                        new Pos(absOre.getX(), absOre.getY(), absOre.getZ())),
                                new Pos(at.getX(), at.getY(), at.getZ()),
                                h.getLevel().getServer().overworld().getGameTime()));
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlocksTask(BlockMatcher.parse("minecraft:iron_ore").orElseThrow(), 1, 10), "mine_blocks");
        boolean[] passageShown = {false};
        h.succeedWhen(() -> {
            runner.tick();
            runner.current().ifPresent(task -> {
                for (DebugTarget target : task.debugTargets()) {
                    passageShown[0] |= target.detail().equals("Path obstacle");
                }
            });
            h.assertTrue(outcome.status != null, "mining did not finish at " + companion.blockPosition());
            h.assertTrue(
                    outcome.status == TaskStatus.SUCCESS,
                    "iron was not mined: " + outcome.status + " " + outcome.summary);
            h.assertTrue(passageShown[0], "the overlay never showed the cells of the planned passage");
        });
    }

    /**
     * A target outside the session bounds is refused as unsafe support at every stance; it must not be retried
     * through the whole tick budget with hundreds of identical decisions.
     */
    @GameTest(structure = ARENA, maxTicks = 400)
    public void anUnsafeSupportTargetStopsInsteadOfLoopingUntilTimeout(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        BlockPos target = h.absolutePos(new BlockPos(4, 2, 2));
        h.getLevel().setBlock(target, Blocks.DIRT.defaultBlockState(), 3);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(java.util.UUID.randomUUID());
        BlockPos at = companion.blockPosition();
        MiningSession session =
                new MiningSession(companion, new MiningBounds(new Node(at.getX(), at.getY(), at.getZ()), 1), 4, 2000);
        session.setTargets(List.of(target), state -> state.is(Blocks.DIRT));
        TaskContext context = new TaskContext(companion, h.getLevel());
        int[] ticks = {0};
        h.succeedWhen(() -> {
            ticks[0]++;
            MiningSession.State state = session.tick(context);
            h.assertTrue(
                    ticks[0] < 250,
                    "the refused target looped instead of stopping; phase=" + session.phase() + " ticks=" + ticks[0]);
            if (state == MiningSession.State.FAILED) {
                h.assertTrue(session.failure() != null, "a stopped session must keep its typed failure");
                h.succeed();
            }
        });
    }

    /** A known ore face across a lava moat has no safe mining stance; route planning must give up promptly. */
    @GameTest(structure = ARENA, maxTicks = 240)
    public void unreachableOreAcrossLavaMoatFailsAfterBoundedNoProgressPlans(GameTestHelper h) {
        GameTestSupport.platformAt(h, 120, 32);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 121, 6);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        companion.setOwner(java.util.UUID.randomUUID());

        BlockPos ore = new BlockPos(12, 121, 6);
        h.setBlock(ore, Blocks.IRON_ORE);
        // Sink the lava below the bank so a source cannot spread onto the approach during the test.
        for (int x = 7; x <= 17; x++) {
            for (int z = 1; z <= 11; z++) {
                h.setBlock(x, 119, z, Blocks.BEDROCK);
                if (x != ore.getX() || z != ore.getZ()) {
                    h.setBlock(x, 120, z, Blocks.LAVA);
                }
            }
        }
        h.setBlock(ore.above(), Blocks.BEDROCK);
        BlockPos absoluteOre = h.absolutePos(ore);
        BlockPos at = companion.blockPosition();
        GameTestSupport.runtime(h.getLevel().getServer())
                .resourceCandidates()
                .observe(
                        companion,
                        new dev.friendai.features.knowledge.ResourceObservation(
                                "minecraft:iron_ore",
                                new dev.friendai.features.knowledge.ResourceObservation.Location(
                                        h.getLevel().dimension().identifier().toString(),
                                        new Pos(absoluteOre.getX(), absoluteOre.getY(), absoluteOre.getZ())),
                                new Pos(at.getX(), at.getY(), at.getZ()),
                                h.getLevel().getServer().overworld().getGameTime()));

        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        MineBlocksTask task =
                new MineBlocksTask(BlockMatcher.parse("minecraft:iron_ore").orElseThrow(), 1, 16);
        runner.start(task, "mine_blocks");

        boolean[] enteredLava = {false};
        TaskTrace.of(h, runner, companion).succeedWhen(() -> {
            runner.tick();
            enteredLava[0] |= companion.isInLava();
            h.assertTrue(outcome.status != null, "unreachable mining route did not terminate: " + task.debugStatus());
            h.assertTrue(
                    outcome.status == TaskStatus.FAILED,
                    "an unreachable target must fail, not succeed: " + outcome.status + " " + outcome.summary);
            h.assertTrue(
                    outcome.summary.contains("cannot be reached safely")
                            || outcome.summary.contains("passage is unsafe to excavate"),
                    "the failure should explain the unreachable or unsafe passage: " + outcome.summary);
            h.assertTrue(
                    h.getLevel().getBlockState(absoluteOre).is(Blocks.IRON_ORE), "the unreachable ore was altered");
            h.assertFalse(enteredLava[0], "the companion entered the moat while giving up");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 400)
    public void stoneBrokenByHandDropsNothing(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.setBlock(new BlockPos(4, 2, 2), Blocks.STONE);
        BlockPos target = h.absolutePos(new BlockPos(4, 2, 2));
        BreakAction action = new BreakAction(target);
        TaskContext context = new TaskContext(companion, h.getLevel());
        long before = cobbleDrops(h, target);

        h.succeedWhen(() -> {
            BreakAction.State state = action.tick(context, block -> !block.isAir());
            h.assertTrue(state == BreakAction.State.BROKEN, "still breaking: " + state);
            h.assertTrue(h.getLevel().getBlockState(target).isAir(), "stone was not removed");
            h.assertTrue(cobbleDrops(h, target) == before, "stone dropped cobblestone by hand");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 400)
    public void stoneBrokenWithPickaxeDropsCobblestone(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        h.setBlock(new BlockPos(4, 2, 2), Blocks.STONE);
        BlockPos target = h.absolutePos(new BlockPos(4, 2, 2));
        BreakAction action = new BreakAction(target);
        TaskContext context = new TaskContext(companion, h.getLevel());
        long before = cobbleDrops(h, target);

        h.succeedWhen(() -> {
            BreakAction.State state = action.tick(context, block -> !block.isAir());
            h.assertTrue(state == BreakAction.State.BROKEN, "still breaking: " + state);
            h.assertTrue(cobbleDrops(h, target) == before + 1, "no cobblestone dropped");
        });
    }

    /**
     * The catch block is either gone, or kept because the companion stands on it and the drop below would hurt it -
     * the documented "load-bearing" case the cleanup reports instead of breaking.
     */
    private static boolean removedOrLoadBearing(
            GameTestHelper h, CompanionEntity companion, BlockPos below, String summary) {
        var block = h.getLevel().getBlockState(below);
        if (block.isAir() || block.is(Blocks.LAVA)) {
            return true;
        }
        // The footprint can span multiple supports. Each one is retained only over an unsafe drop.
        return SupportSafety.occupies(companion, below)
                && !SupportSafety.safeDrop(h.getLevel(), below)
                && summary.matches("(?s).*kept [1-9][0-9]* (temporary|catch) block.*");
    }

    /** Every diamond the companion still has or the world still holds: the drop must not be lost, taken or not. */
    private static int diamonds(GameTestHelper h, CompanionEntity companion) {
        int inWorld = h
                .getLevel()
                .getEntitiesOfClass(
                        net.minecraft.world.entity.item.ItemEntity.class,
                        new net.minecraft.world.phys.AABB(h.absolutePos(new BlockPos(0, 0, 0))).inflate(32),
                        e -> e.getItem().is(Items.DIAMOND))
                .stream()
                .mapToInt(e -> e.getItem().getCount())
                .sum();
        return companion.inventory().countItem(Items.DIAMOND) + inWorld;
    }

    /** Cobblestone lying at one broken block: a wider box would count a neighbouring test's drop. */
    private static long cobbleDrops(GameTestHelper h, BlockPos around) {
        return h
                .getLevel()
                .getEntitiesOfClass(
                        net.minecraft.world.entity.item.ItemEntity.class,
                        new net.minecraft.world.phys.AABB(
                                        around.getX(),
                                        around.getY(),
                                        around.getZ(),
                                        around.getX() + 1,
                                        around.getY() + 1,
                                        around.getZ() + 1)
                                .inflate(1.5),
                        e -> e.getItem().is(Items.COBBLESTONE))
                .stream()
                .mapToLong(e -> e.getItem().getCount())
                .sum();
    }

    private static ExcavationGuard guard(CompanionEntity companion, GameTestHelper h) {
        BlockPos start = companion.blockPosition();
        return new ExcavationGuard(new MiningBounds(new Node(start.getX(), start.getY(), start.getZ()), 8), Set.of());
    }

    // ---- item 33: a valuable drop must have somewhere to land -------------------------------------------------

    @GameTest(structure = ARENA, maxTicks = 2400)
    public void valuableOreOverLavaGetsACatchBlockAndKeepsItsDrop(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        // A lava lake, two cells deep and wide enough that a drifting drop cannot land on a neighbouring block.
        // An item takes four damage per lava tick and has five health, so one cell would only hurt it.
        for (int x = 3; x <= 5; x++) {
            for (int z = 1; z <= 3; z++) {
                h.setBlock(new BlockPos(x, 1, z), Blocks.LAVA);
                h.setBlock(new BlockPos(x, 0, z), Blocks.LAVA);
            }
        }
        h.setBlock(new BlockPos(4, 2, 2), Blocks.DIAMOND_ORE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        companion.inventory().addItem(new ItemStack(Items.DIRT, 16));
        BlockPos below = h.absolutePos(new BlockPos(4, 1, 2));
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 400, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlockAtTask(h.absolutePos(new BlockPos(4, 2, 2))), "mine_block_at");

        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(outcome.status != null, "mining did not finish: " + outcome.summary);
            h.assertTrue(
                    outcome.status == TaskStatus.SUCCESS,
                    "the ore over lava was not mined: " + outcome.status + " " + outcome.summary);
            h.assertTrue(
                    companion.inventory().countItem(Items.DIAMOND) == 1,
                    "the diamond burned instead of landing on the catch block: " + outcome.summary);
            h.assertTrue(
                    removedOrLoadBearing(h, companion, below, outcome.summary),
                    "the catch block was left behind: " + h.getLevel().getBlockState(below) + " / " + outcome.summary);
            h.assertTrue(companion.inventory().countItem(Items.DIRT) < 16, "no catch block was placed at all");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 200)
    public void aBlockDirectlyAboveLavaIsNotBroken(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(new BlockPos(4, 1, 2), Blocks.LAVA);
        h.setBlock(new BlockPos(4, 2, 2), Blocks.STONE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        BlockPos target = h.absolutePos(new BlockPos(4, 2, 2));
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 200, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlockAtTask(target), "mine_block_at");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(outcome.status != null, "mining did not finish: " + outcome.summary);
            h.assertTrue(outcome.status == TaskStatus.FAILED, "lava below must refuse the break: " + outcome.summary);
            h.assertTrue(
                    h.getLevel().getBlockState(target).is(Blocks.STONE),
                    "the block above lava was broken: " + outcome.summary);
            h.assertTrue(!companion.isInLava(), "the companion ended in lava");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 1200)
    public void stoneBesideLavaIsSealedThenMined(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        encloseFluid(h, new BlockPos(5, 2, 2), Blocks.LAVA);
        h.setBlock(new BlockPos(4, 2, 2), Blocks.STONE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        companion.inventory().addItem(new ItemStack(Items.DIRT, 4));
        BlockPos target = h.absolutePos(new BlockPos(4, 2, 2));
        BlockPos fluid = h.absolutePos(new BlockPos(5, 2, 2));
        h.assertTrue(
                GameTestSupport.observeVisible(h, companion, target), "the target beside the lava should be visible");
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlocksTask(BlockMatcher.parse("minecraft:stone").orElseThrow(), 1, 8), "mine_blocks");

        h.succeedWhen(() -> {
            runner.tick();
            if (h.getLevel().getBlockState(target).isAir()) {
                h.assertTrue(
                        h.getLevel().getBlockState(fluid).is(Blocks.DIRT),
                        "the target broke before the lava was sealed: "
                                + h.getLevel().getBlockState(fluid));
            }
            h.assertTrue(outcome.status != null, "mining did not finish: " + outcome.summary);
            h.assertTrue(
                    outcome.status == TaskStatus.SUCCESS,
                    "stone beside lava was not mined after sealing: " + outcome.status + " " + outcome.summary);
            h.assertTrue(h.getLevel().getBlockState(target).isAir(), "the target stayed solid: " + outcome.summary);
            h.assertTrue(
                    h.getLevel().getBlockState(fluid).is(Blocks.DIRT),
                    "the lava was not plugged with a carried block: "
                            + h.getLevel().getBlockState(fluid));
            h.assertTrue(companion.inventory().countItem(Items.DIRT) == 3, "exactly one carried dirt seals one cell");
            h.assertTrue(!companion.isInLava(), "the companion ended in lava");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 1200)
    public void stoneBesideWaterIsSealedThenMined(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        encloseFluid(h, new BlockPos(5, 2, 2), Blocks.WATER);
        h.setBlock(new BlockPos(4, 2, 2), Blocks.STONE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        companion.inventory().addItem(new ItemStack(Items.DIRT, 4));
        BlockPos target = h.absolutePos(new BlockPos(4, 2, 2));
        BlockPos fluid = h.absolutePos(new BlockPos(5, 2, 2));
        h.assertTrue(
                GameTestSupport.observeVisible(h, companion, target), "the target beside the water should be visible");
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlocksTask(BlockMatcher.parse("minecraft:stone").orElseThrow(), 1, 8), "mine_blocks");

        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(outcome.status != null, "mining did not finish: " + outcome.summary);
            h.assertTrue(
                    outcome.status == TaskStatus.SUCCESS,
                    "stone beside water was not mined after sealing: " + outcome.status + " " + outcome.summary);
            h.assertTrue(h.getLevel().getBlockState(target).isAir(), "the target stayed solid: " + outcome.summary);
            h.assertTrue(
                    h.getLevel().getBlockState(fluid).is(Blocks.DIRT),
                    "the water was not plugged with a carried block: "
                            + h.getLevel().getBlockState(fluid));
            h.assertTrue(companion.inventory().countItem(Items.DIRT) == 3, "exactly one carried dirt seals one cell");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 1200)
    public void mineBlockAtSealsLavaBesideThePointedBlock(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        encloseFluid(h, new BlockPos(5, 2, 2), Blocks.LAVA);
        h.setBlock(new BlockPos(4, 2, 2), Blocks.STONE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        companion.inventory().addItem(new ItemStack(Items.DIRT, 4));
        BlockPos target = h.absolutePos(new BlockPos(4, 2, 2));
        BlockPos fluid = h.absolutePos(new BlockPos(5, 2, 2));
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlockAtTask(target), "mine_block_at");

        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(outcome.status != null, "mining did not finish: " + outcome.summary);
            h.assertTrue(
                    outcome.status == TaskStatus.SUCCESS,
                    "pointed stone beside lava was not mined after sealing: " + outcome.status + " " + outcome.summary);
            h.assertTrue(h.getLevel().getBlockState(target).isAir(), "the pointed target stayed solid");
            h.assertTrue(
                    h.getLevel().getBlockState(fluid).is(Blocks.DIRT),
                    "the lava beside the pointed block was not plugged: "
                            + h.getLevel().getBlockState(fluid));
        });
    }

    @GameTest(structure = ARENA, maxTicks = 800)
    public void waterloggedNeighbourIsRefusedWithoutPlacingAPlug(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(new BlockPos(4, 2, 2), Blocks.STONE);
        h.setBlock(new BlockPos(5, 2, 2), Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.WATERLOGGED, true));
        h.setBlock(new BlockPos(6, 2, 2), Blocks.STONE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        companion.inventory().addItem(new ItemStack(Items.DIRT, 4));
        BlockPos target = h.absolutePos(new BlockPos(4, 2, 2));
        BlockPos fluid = h.absolutePos(new BlockPos(5, 2, 2));
        h.assertTrue(
                GameTestSupport.observeVisible(h, companion, target), "the target beside the slab should be visible");
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlocksTask(BlockMatcher.parse("minecraft:stone").orElseThrow(), 1, 8), "mine_blocks");

        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(outcome.status != null, "mining did not finish: " + outcome.summary);
            h.assertTrue(
                    outcome.status == TaskStatus.FAILED, "a waterlogged neighbour must refuse: " + outcome.summary);
            h.assertTrue(
                    outcome.summary.contains("cannot be replaced"),
                    "the refusal should name the unreplaceable fluid cell: " + outcome.summary);
            h.assertTrue(h.getLevel().getBlockState(target).is(Blocks.STONE), "the target was broken anyway");
            h.assertTrue(
                    h.getLevel().getBlockState(fluid).is(Blocks.STONE_SLAB)
                            && h.getLevel().getBlockState(fluid).getValue(SlabBlock.WATERLOGGED),
                    "the waterlogged slab changed: " + h.getLevel().getBlockState(fluid));
            h.assertTrue(
                    companion.inventory().countItem(Items.DIRT) == 4,
                    "a refused waterlogged seal spent blocks: " + outcome.summary);
        });
    }

    @GameTest(structure = ARENA, maxTicks = 1200)
    public void tooFewBlocksForTwoFluidNeighboursPlacesNoPlug(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(new BlockPos(4, 2, 2), Blocks.STONE);
        // Two enclosed fluid pockets, one on each side of the target; the companion stands to the north with a clear
        // view.
        encloseFluid(h, new BlockPos(5, 2, 2), Blocks.WATER);
        encloseFluid(h, new BlockPos(3, 2, 2), Blocks.LAVA);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 4, 2, 0);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        companion.inventory().addItem(new ItemStack(Items.DIRT, 1));
        BlockPos target = h.absolutePos(new BlockPos(4, 2, 2));
        BlockPos fluid = h.absolutePos(new BlockPos(5, 2, 2));
        h.assertTrue(GameTestSupport.observeVisible(h, companion, target), "the target should be visible");
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlocksTask(BlockMatcher.parse("minecraft:stone").orElseThrow(), 1, 8), "mine_blocks");

        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(outcome.status != null, "mining did not finish: " + outcome.summary);
            h.assertTrue(outcome.status == TaskStatus.FAILED, "one block cannot seal two fluids: " + outcome.summary);
            h.assertTrue(h.getLevel().getBlockState(target).is(Blocks.STONE), "the target was broken");
            h.assertTrue(
                    h.getLevel().getBlockState(fluid).is(Blocks.WATER),
                    "a partial plug was placed with too few blocks: "
                            + h.getLevel().getBlockState(fluid));
            h.assertTrue(
                    companion.inventory().countItem(Items.DIRT) == 1,
                    "a partial seal spent the only carried block: " + outcome.summary);
        });
    }

    @GameTest(structure = ARENA, maxTicks = 800)
    public void stoneBesideWaterWithoutSealMaterialIsRefused(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        encloseFluid(h, new BlockPos(5, 2, 2), Blocks.WATER);
        h.setBlock(new BlockPos(4, 2, 2), Blocks.STONE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        BlockPos target = h.absolutePos(new BlockPos(4, 2, 2));
        BlockPos fluid = h.absolutePos(new BlockPos(5, 2, 2));
        h.assertTrue(
                GameTestSupport.observeVisible(h, companion, target), "the target beside the water should be visible");
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlocksTask(BlockMatcher.parse("minecraft:stone").orElseThrow(), 1, 8), "mine_blocks");

        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(outcome.status != null, "mining did not finish: " + outcome.summary);
            h.assertTrue(
                    outcome.status == TaskStatus.FAILED, "water beside the target must refuse: " + outcome.summary);
            h.assertTrue(
                    outcome.summary.toLowerCase(java.util.Locale.ROOT).contains("water"),
                    "the refusal should name water: " + outcome.summary);
            h.assertTrue(h.getLevel().getBlockState(target).is(Blocks.STONE), "the target was broken without a plug");
            h.assertTrue(h.getLevel().getBlockState(fluid).is(Blocks.WATER), "the water cell changed");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 3000)
    public void miningProgressCountsPassageBlocksBeforeTheTarget(GameTestHelper h) {
        GameTestSupport.platformAt(h, 120, 16);
        for (int x = 0; x <= 11; x++) {
            for (int z = 3; z <= 9; z++) {
                for (int y = 121; y <= 130; y++) h.setBlock(x, y, z, Blocks.STONE);
            }
        }
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 131, 6);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        companion.setOwner(java.util.UUID.randomUUID());
        BlockPos ore = new BlockPos(7, 124, 6);
        h.setBlock(ore, Blocks.IRON_ORE);
        BlockPos absOre = h.absolutePos(ore);
        BlockPos at = companion.blockPosition();
        GameTestSupport.runtime(h.getLevel().getServer())
                .resourceCandidates()
                .observe(
                        companion,
                        new dev.friendai.features.knowledge.ResourceObservation(
                                "minecraft:iron_ore",
                                new dev.friendai.features.knowledge.ResourceObservation.Location(
                                        h.getLevel().dimension().identifier().toString(),
                                        new Pos(absOre.getX(), absOre.getY(), absOre.getZ())),
                                new Pos(at.getX(), at.getY(), at.getZ()),
                                h.getLevel().getServer().overworld().getGameTime()));
        MineBlocksTask task =
                new MineBlocksTask(BlockMatcher.parse("minecraft:iron_ore").orElseThrow(), 1, 16);
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(task, "mine_blocks");
        long[] passageProgress = {0};

        h.succeedWhen(() -> {
            runner.tick();
            if (outcome.status == null && h.getLevel().getBlockState(absOre).is(Blocks.IRON_ORE)) {
                passageProgress[0] = Math.max(passageProgress[0], task.progressStamp());
            }
            h.assertTrue(outcome.status != null, "mining did not finish: " + outcome.summary);
            h.assertTrue(
                    outcome.status == TaskStatus.SUCCESS,
                    "iron was not mined: " + outcome.status + " " + outcome.summary);
            h.assertTrue(
                    passageProgress[0] > 0,
                    "digging the staircase did not advance the progress stamp before the ore broke");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 800)
    public void protectedFluidNeighbourIsRefusedWithoutSpendingBlocks(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        encloseFluid(h, new BlockPos(5, 2, 2), Blocks.WATER);
        h.setBlock(new BlockPos(4, 2, 2), Blocks.STONE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        companion.inventory().addItem(new ItemStack(Items.DIRT, 4));
        BlockPos target = h.absolutePos(new BlockPos(4, 2, 2));
        BlockPos fluid = h.absolutePos(new BlockPos(5, 2, 2));
        companion.hands().overrideProtection(fluid::equals);
        h.assertTrue(
                GameTestSupport.observeVisible(h, companion, target), "the target beside the water should be visible");
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlocksTask(BlockMatcher.parse("minecraft:stone").orElseThrow(), 1, 8), "mine_blocks");

        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(outcome.status != null, "mining did not finish: " + outcome.summary);
            h.assertTrue(outcome.status == TaskStatus.FAILED, "a protected fluid cell must refuse: " + outcome.summary);
            h.assertTrue(h.getLevel().getBlockState(target).is(Blocks.STONE), "the target was broken anyway");
            h.assertTrue(
                    companion.inventory().countItem(Items.DIRT) == 4,
                    "a refused seal spent carried blocks: " + outcome.summary);
        });
    }

    /** A fluid pocket with a single face on the west, so it cannot flow into the target until the target breaks. */
    private static void encloseFluid(GameTestHelper h, BlockPos cell, net.minecraft.world.level.block.Block fluid) {
        h.setBlock(cell, fluid);
        h.setBlock(cell.above(), Blocks.STONE);
        h.setBlock(cell.east(), Blocks.STONE);
        h.setBlock(cell.north(), Blocks.STONE);
        h.setBlock(cell.south(), Blocks.STONE);
    }

    @GameTest(structure = ARENA, maxTicks = 2400)
    public void valuableOreOverARavineIsCaughtAndTheBlockIsTakenBack(GameTestHelper h) {
        GameTestSupport.platformAt(h, 20, 8);
        // Eight cells of air under the ore, as over a ravine: far below the sweep's reach.
        for (int y = 20; y >= 13; y--) {
            h.setBlock(new BlockPos(4, y, 2), Blocks.AIR);
        }
        h.setBlock(new BlockPos(4, 21, 2), Blocks.DIAMOND_ORE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 21, 2);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        companion.inventory().addItem(new ItemStack(Items.DIRT, 8));
        BlockPos below = h.absolutePos(new BlockPos(4, 20, 2));
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 400, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlockAtTask(h.absolutePos(new BlockPos(4, 21, 2))), "mine_block_at");

        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(
                    outcome.status == TaskStatus.SUCCESS,
                    "the ore over the ravine was not mined: " + outcome.status + " " + outcome.summary);
            h.assertTrue(diamonds(h, companion) == 1, "the diamond fell into the ravine: " + outcome.summary);
            h.assertTrue(
                    removedOrLoadBearing(h, companion, below, outcome.summary),
                    "the catch block was left behind: " + h.getLevel().getBlockState(below) + " / " + outcome.summary);
            h.assertTrue(companion.inventory().countItem(Items.DIRT) < 16, "no catch block was placed at all");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 1200)
    public void cancellingAMineTakesItsCatchBlockDown(GameTestHelper h) {
        GameTestSupport.platformAt(h, 20, 8);
        for (int y = 20; y >= 13; y--) {
            h.setBlock(new BlockPos(4, y, 2), Blocks.AIR);
        }
        h.setBlock(new BlockPos(4, 21, 2), Blocks.DIAMOND_ORE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 21, 2);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        companion.inventory().addItem(new ItemStack(Items.DIRT, 8));
        BlockPos below = h.absolutePos(new BlockPos(4, 20, 2));
        BlockPos ore = h.absolutePos(new BlockPos(4, 21, 2));
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 400, () -> false);
        runner.start(new MineBlockAtTask(ore), "mine_block_at");
        boolean[] cancelled = {false};

        h.succeedWhen(() -> {
            runner.tick();
            if (!cancelled[0]) {
                h.assertTrue(h.getLevel().getBlockState(below).is(Blocks.DIRT), "waiting for the catch block");
                runner.stop("test cancel");
                cancelled[0] = true;
            }
            h.assertTrue(
                    !h.getLevel().getBlockState(below).is(Blocks.DIRT),
                    "the cancelled job left its catch block in the world");
            h.assertTrue(h.getLevel().getBlockState(ore).is(Blocks.DIAMOND_ORE), "the ore must stay in place");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 1200)
    public void valuableOreWithoutBuildingMaterialIsLeftUntouched(GameTestHelper h) {
        GameTestSupport.platformAt(h, 20, 8);
        for (int y = 20; y >= 13; y--) {
            h.setBlock(new BlockPos(4, y, 2), Blocks.AIR);
        }
        h.setBlock(new BlockPos(4, 21, 2), Blocks.DIAMOND_ORE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 21, 2);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        BlockPos ore = h.absolutePos(new BlockPos(4, 21, 2));
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 400, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlockAtTask(ore), "mine_block_at");

        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(outcome.status != null, "mining did not finish: " + outcome.summary);
            h.assertTrue(
                    outcome.status == TaskStatus.FAILED,
                    "mining an unprotected drop was not refused: " + outcome.status + " " + outcome.summary);
            h.assertTrue(
                    h.getLevel().getBlockState(ore).is(Blocks.DIAMOND_ORE),
                    "the ore was mined although the drop had nowhere to land");
            h.assertTrue(
                    outcome.summary.contains("catch block"),
                    "the refusal must say what was missing: " + outcome.summary);
        });
    }

    @GameTest(structure = ARENA, maxTicks = 1200)
    public void aCatchBlockIsNeverBuiltInAProtectedPlace(GameTestHelper h) {
        GameTestSupport.platformAt(h, 20, 8);
        // Eight cells of air under the ore, as over a ravine: far below the sweep's reach.
        for (int y = 20; y >= 13; y--) {
            h.setBlock(new BlockPos(4, y, 2), Blocks.AIR);
        }
        h.setBlock(new BlockPos(4, 21, 2), Blocks.DIAMOND_ORE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 21, 2);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        companion.inventory().addItem(new ItemStack(Items.DIRT, 8));
        BlockPos below = h.absolutePos(new BlockPos(4, 20, 2));
        BlockPos ore = h.absolutePos(new BlockPos(4, 21, 2));
        companion.hands().overrideProtection(pos -> pos.equals(below));
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 400, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlockAtTask(ore), "mine_block_at");

        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(outcome.status != null, "mining did not finish: " + outcome.summary);
            h.assertTrue(
                    outcome.status == TaskStatus.FAILED,
                    "the protected catch cell was mined around: " + outcome.status + " " + outcome.summary);
            h.assertTrue(h.getLevel().getBlockState(below).isAir(), "a block appeared in the protected cell");
            h.assertTrue(h.getLevel().getBlockState(ore).is(Blocks.DIAMOND_ORE), "the ore was mined anyway");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 1200)
    public void ordinaryStoneOverAHoleIsMinedWithoutAPlatform(GameTestHelper h) {
        GameTestSupport.platformAt(h, 20, 8);
        h.setBlock(new BlockPos(4, 20, 2), Blocks.AIR);
        h.setBlock(new BlockPos(4, 21, 2), Blocks.STONE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 21, 2);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        companion.inventory().addItem(new ItemStack(Items.DIRT, 8));
        BlockPos below = h.absolutePos(new BlockPos(4, 20, 2));
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 400, () -> false);
        runner.setEventSink(outcome);
        runner.start(new MineBlockAtTask(h.absolutePos(new BlockPos(4, 21, 2))), "mine_block_at");

        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(outcome.status != null, "mining did not finish: " + outcome.summary);
            h.assertTrue(
                    outcome.status == TaskStatus.SUCCESS,
                    "ordinary stone was slowed down: " + outcome.status + " " + outcome.summary);
            h.assertTrue(companion.inventory().countItem(Items.DIRT) == 8, "a platform was built for ordinary stone");
            h.assertTrue(h.getLevel().getBlockState(below).isAir(), "a block appeared under ordinary stone");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 2400)
    public void plannedMiningPathBuildsTheCatchPlatformToo(GameTestHelper h) {
        GameTestSupport.platformAt(h, 20, 8);
        for (int y = 20; y >= 13; y--) {
            h.setBlock(new BlockPos(4, y, 2), Blocks.AIR);
        }
        h.setBlock(new BlockPos(4, 21, 2), Blocks.DIAMOND_ORE);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 21, 2);
        companion.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        companion.inventory().addItem(new ItemStack(Items.DIRT, 8));
        BlockPos ore = h.absolutePos(new BlockPos(4, 21, 2));
        BlockPos below = h.absolutePos(new BlockPos(4, 20, 2));
        h.assertTrue(GameTestSupport.observeVisible(h, companion, ore), "the ore should be directly visible");
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 400, () -> false);
        runner.setEventSink(outcome);
        runner.start(
                new MineBlocksTask(BlockMatcher.parse("minecraft:diamond_ore").orElseThrow(), 1, 8), "mine_blocks");

        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(outcome.status != null, "mining did not finish: " + outcome.summary);
            h.assertTrue(
                    outcome.status == TaskStatus.SUCCESS,
                    "the planned path did not mine the ore: " + outcome.status + " " + outcome.summary);
            h.assertTrue(diamonds(h, companion) == 1, "the planned path lost the diamond: " + outcome.summary);
            h.assertTrue(
                    removedOrLoadBearing(h, companion, below, outcome.summary),
                    "the catch block was left behind: " + h.getLevel().getBlockState(below) + " / " + outcome.summary);
            h.assertTrue(companion.inventory().countItem(Items.DIRT) < 16, "no catch block was placed at all");
            h.assertTrue(companion.inventory().countItem(Items.DIRT) < 16, "no catch block was placed at all");
        });
    }

    /**
     * The live boundary in miniature: mud over stone, a cave pocket below, and a dug staircase that is the only way
     * back. Every descent must pass the inverse-route check, and the check must accept this one.
     */
    @GameTest(structure = ARENA, maxTicks = 2400)
    public void aMudCappedCaveKeepsAReversibleStairBackToTheSurface(GameTestHelper h) {
        ResourceWorkFixture.MudCave fixture = ResourceWorkFixture.mudCave(h);
        CompanionEntity companion = h.spawn(
                FriendaiEntities.COMPANION,
                fixture.anchor().getX(),
                fixture.anchor().getY(),
                fixture.anchor().getZ());
        companion.inventory().addItem(Items.STONE_PICKAXE.getDefaultInstance());
        BlockPos ore = h.absolutePos(fixture.stoneTarget());
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(
                new ExploreTask(
                        BlockMatcher.parse("minecraft:iron_ore").orElseThrow(),
                        true,
                        fixture.stoneTarget().getY(),
                        16,
                        128,
                        1800),
                "explore");
        int[] routeSize = {0};
        boolean[] logged = {false};
        TaskTrace.of(h, runner, companion).succeedWhen(() -> {
            runner.current()
                    .filter(ExploreTask.class::isInstance)
                    .map(ExploreTask.class::cast)
                    .ifPresent(task -> routeSize[0] =
                            Math.max(routeSize[0], task.returnRoute().size()));
            if (h.getLevel().getBlockState(ore).is(Blocks.IRON_ORE)) {
                GameTestSupport.observeVisible(h, companion, ore);
            }
            runner.tick();
            h.assertTrue(outcome.status != null, "the underground search did not finish: " + outcome.summary);
            if (!logged[0]) {
                logged[0] = true;
                dev.friendai.FriendaiMod.LOGGER.info(
                        "[mud-cave-safe] routeSize={}, status={}, debug={}",
                        routeSize[0],
                        outcome.status,
                        outcome.debug);
            }
            h.assertTrue(
                    outcome.status == TaskStatus.SUCCESS,
                    "the reversible mud-capped stair was refused: " + outcome.status + " " + outcome.summary + " | "
                            + outcome.debug);
            h.assertTrue(routeSize[0] > 1, "the search never descended the stair: " + outcome.debug);
        });
    }

    @GameTest(structure = ARENA, maxTicks = 2400)
    public void anInterruptedDescentRejoinsItsOriginalReturnRoute(GameTestHelper h) {
        ResourceWorkFixture.MudCave fixture = ResourceWorkFixture.mudCave(h);
        BlockPos start = h.absolutePos(fixture.anchor());
        Pos anchor = new Pos(start.getX(), start.getY(), start.getZ());
        BlockPos ore = h.absolutePos(fixture.stoneTarget());
        CompanionEntity companion = h.spawn(
                FriendaiEntities.COMPANION,
                fixture.anchor().getX(),
                fixture.anchor().getY(),
                fixture.anchor().getZ());
        companion.inventory().addItem(Items.STONE_PICKAXE.getDefaultInstance());
        ExploreTask explore = new ExploreTask(
                BlockMatcher.parse("minecraft:iron_ore").orElseThrow(), true, ore.getY(), 16, 128, 1800);
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(explore, "explore");

        int[] interruptedAtY = {Integer.MIN_VALUE};
        boolean[] descendedAgain = {false};
        TaskTrace.of(h, runner, companion).succeedWhen(() -> {
            List<Pos> route = explore.returnRoute();
            if (interruptedAtY[0] == Integer.MIN_VALUE && route.size() >= 3) {
                Pos latest = route.getLast();
                Pos previous = route.get(route.size() - 2);
                BlockPos feet = companion.blockPosition();
                if (latest.equals(new Pos(feet.getX(), feet.getY(), feet.getZ())) && previous.y() > latest.y()) {
                    // Simulate being knocked back onto the stair already walked while the task still owns its route.
                    companion.setPos(previous.x() + 0.5, previous.y(), previous.z() + 0.5);
                    companion.setDeltaMovement(Vec3.ZERO);
                    companion.setOnGround(true);
                    interruptedAtY[0] = latest.y();
                }
            }
            if (interruptedAtY[0] != Integer.MIN_VALUE
                    && !route.isEmpty()
                    && route.getLast().y() < interruptedAtY[0]) {
                h.assertValueEqual(route.getFirst(), anchor, "the route retains the original expedition anchor");
                descendedAgain[0] = true;
                GameTestSupport.observeVisible(h, companion, ore);
            }
            runner.tick();
            h.assertTrue(interruptedAtY[0] != Integer.MIN_VALUE, "the fixture never interrupted a descending stair");
            h.assertTrue(
                    outcome.status == TaskStatus.SUCCESS,
                    "the search did not find the ore after the interruption: " + outcome.summary + " | "
                            + outcome.debug);
            h.assertTrue(descendedAgain[0], "the companion did not resume descending along the anchored route");
            h.assertTrue(h.getLevel().getBlockState(ore).is(Blocks.IRON_ORE), "exploration must leave the ore to mine");
        });
    }

    @GameTest(structure = ARENA, maxTicks = 120)
    public void explorationAnchorsOnlyAfterTheCompanionLands(GameTestHelper h) {
        int floorY = 160;
        GameTestSupport.platformAt(h, floorY, 12);
        BlockPos start = h.absolutePos(new BlockPos(6, floorY + 1, 6));
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 6, floorY + 1, 6);
        companion.inventory().addItem(Items.STONE_PICKAXE.getDefaultInstance());
        ExploreTask explore = new ExploreTask(
                BlockMatcher.parse("minecraft:iron_ore").orElseThrow(), true, start.getY() - 3, 10, 32, 100);
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.start(explore, "explore");

        boolean[] anchorWasInAir = {false};
        boolean[] exercised = {false};
        TaskTrace.of(h, runner, companion).succeedWhen(() -> {
            if (!exercised[0]) {
                // A step off a ledge can leave the entity's previous on-ground flag set for this frame.
                companion.setPos(start.getX() + 0.5, start.getY() + 1, start.getZ() + 0.5);
                companion.setOnGround(true);
                runner.tick();
                anchorWasInAir[0] = !explore.returnRoute().isEmpty();
                companion.setPos(start.getX() + 0.5, start.getY(), start.getZ() + 0.5);
                companion.setDeltaMovement(Vec3.ZERO);
                companion.setOnGround(true);
                exercised[0] = true;
            }
            runner.tick();
            h.assertTrue(!anchorWasInAir[0], "the expedition anchored its return route to an unsupported air cell");
            h.assertTrue(!explore.returnRoute().isEmpty(), "the expedition never anchored after landing");
            h.assertValueEqual(
                    explore.returnRoute().getFirst(),
                    new Pos(start.getX(), start.getY(), start.getZ()),
                    "the expedition anchors on the floor");
        });
    }

    /**
     * The same terrain with one mud fall dropped into the corridor behind the companion. No route home is left, so the
     * next descent must be refused, named by its cause, and retried a bounded number of times before failing.
     */
    @GameTest(structure = ARENA, maxTicks = 1600)
    public void aMudFallThatBlocksTheCorridorStopsTheDescentWithItsCause(GameTestHelper h) {
        ResourceWorkFixture.MudCave fixture = ResourceWorkFixture.mudCave(h);
        CompanionEntity companion = h.spawn(
                FriendaiEntities.COMPANION,
                fixture.anchor().getX(),
                fixture.anchor().getY(),
                fixture.anchor().getZ());
        companion.inventory().addItem(Items.STONE_PICKAXE.getDefaultInstance());
        Outcome outcome = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> 300, () -> false);
        runner.setEventSink(outcome);
        runner.start(
                new ExploreTask(
                        BlockMatcher.parse("minecraft:iron_ore").orElseThrow(),
                        true,
                        fixture.stoneTarget().getY(),
                        16,
                        128,
                        1800),
                "explore");
        int[] routeSize = {0};
        boolean[] blocked = {false};
        boolean[] logged = {false};
        TaskTrace.of(h, runner, companion).succeedWhen(() -> {
            runner.current()
                    .filter(ExploreTask.class::isInstance)
                    .map(ExploreTask.class::cast)
                    .ifPresent(task -> routeSize[0] =
                            Math.max(routeSize[0], task.returnRoute().size()));
            if (!blocked[0] && routeSize[0] >= 2) {
                h.setBlock(fixture.routeCells().getFirst(), Blocks.MUD);
                blocked[0] = true;
            }
            runner.tick();
            h.assertTrue(outcome.status != null, "the blocked descent never failed: " + outcome.debug);
            if (!logged[0]) {
                logged[0] = true;
                dev.friendai.FriendaiMod.LOGGER.info(
                        "[mud-cave-control] routeSize={}, status={}, debug={}",
                        routeSize[0],
                        outcome.status,
                        outcome.debug);
            }
            h.assertTrue(
                    outcome.status == TaskStatus.FAILED,
                    "the search walked back through a blocked corridor: " + outcome.status + " " + outcome.summary);
            h.assertTrue(blocked[0], "the fixture never had a corridor to block");
            h.assertTrue(
                    outcome.debug != null && outcome.debug.contains("why=return-route-obstructed-"),
                    "the failure does not name the return cause: " + outcome.debug);
        });
    }
}
