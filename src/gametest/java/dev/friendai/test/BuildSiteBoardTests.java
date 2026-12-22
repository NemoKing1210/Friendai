package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.construction.blueprint.BlockSpec;
import dev.friendai.features.construction.blueprint.Blueprint;
import dev.friendai.features.construction.minecraft.build.BlueprintStore;
import dev.friendai.features.construction.minecraft.build.BuildSiteBoard;
import dev.friendai.features.construction.minecraft.build.BuildSiteChest;
import dev.friendai.features.construction.minecraft.task.BuildTask;
import dev.friendai.server.construction.BuildSiteBoardService;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.TaskStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** The build site board, its pause/resume/cancel controls and the owner-only site material chest. */
public class BuildSiteBoardTests {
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

    private static Blueprint platform(int width, int depth) {
        List<BlockSpec> cells = new ArrayList<>();
        for (int x = 0; x < width; x++) {
            for (int z = 0; z < depth; z++) {
                cells.add(new BlockSpec(x, 0, z, "minecraft:cobblestone"));
            }
        }
        return new Blueprint("site", width, 1, depth, cells);
    }

    private static BuildSiteBoard deploy(
            GameTestHelper h,
            ServerPlayer owner,
            CompanionEntity companion,
            BuildTask task,
            Blueprint blueprint,
            BlockPos origin) {
        BlueprintStore.forLevel(h.getLevel())
                .saveInProgress(new BlueprintStore.InProgress(
                        blueprint,
                        origin,
                        Rotation.NONE,
                        true,
                        false,
                        List.of(),
                        task.buildId(),
                        Set.of(),
                        List.of(),
                        owner.getUUID().toString(),
                        h.getLevel().dimension().identifier().toString(),
                        companion.companionId().map(Object::toString).orElse("")));
        return BuildSiteBoardService.open(h.getLevel(), owner, task.buildId()).orElseThrow();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2500)
    public void siteChestFeedsTheBuildAndLeavesLeftoversAsANormalChest(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 4, 2, 2);
        ServerPlayer stranger = GameTestSupport.mockPlayerAt(h, 12, 2, 12);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        Blueprint blueprint = platform(2, 2);
        BlockPos origin = h.absolutePos(new BlockPos(5, 2, 5));
        BuildTask task = new BuildTask(blueprint, origin, Rotation.NONE, true, false);
        BuildSiteBoard board = deploy(h, owner, companion, task, blueprint, origin);

        ChestBlockEntity chest = (ChestBlockEntity) h.getLevel().getBlockEntity(board.chestPos());
        chest.setItem(0, new ItemStack(Items.COBBLESTONE, 10));
        chest.setItem(1, new ItemStack(Items.STICK, 3));
        h.assertTrue(
                BuildSiteBoardService.canOpenChest(h.getLevel(), owner, board.chestPos()),
                "owner opens the site chest");
        h.assertFalse(
                BuildSiteBoardService.canOpenChest(h.getLevel(), stranger, board.chestPos()),
                "a stranger cannot open the site chest");
        BuildSiteBoardService.tick(GameTestSupport.runtime(h.getLevel().getServer()));
        h.assertTrue(chest.getItem(1).isEmpty(), "unneeded sticks were filtered out");
        h.assertValueEqual(
                BuildSiteChest.count(chest, Items.COBBLESTONE), 10, "needed cobblestone stays available to the build");
        h.assertTrue(count(owner, Items.STICK) == 3, "the filtered stack returned to the owner's inventory");

        Result result = new Result();
        ExecutionCoordinator runner = runner(companion, result);
        runner.start(task, "build_structure");
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == null) return;
            h.assertTrue(result.status == TaskStatus.SUCCESS, "build " + result.status + ": " + result.summary);
            for (int x = 0; x < 2; x++) {
                for (int z = 0; z < 2; z++) {
                    h.assertTrue(
                            h.getBlockState(new BlockPos(5 + x, 2, 5 + z)).is(Blocks.COBBLESTONE),
                            "supplied cobblestone placed at " + x + "," + z);
                }
            }
            h.assertValueEqual(
                    BuildSiteChest.count(chest, Items.COBBLESTONE),
                    6,
                    "six surplus blocks stay in the chest as a reachable leftover");
            h.assertTrue(
                    h.getBlockState(board.chestPos()).is(Blocks.CHEST),
                    "the site chest becomes a normal chest instead of disappearing");
            h.assertTrue(
                    BuildSiteBoardService.view(h.getLevel(), owner, task.buildId())
                            .isEmpty(),
                    "a finished build retires its board view");
            h.assertFalse(
                    h.getLevel().getBlockState(board.boardPos()).is(Blocks.OAK_SIGN),
                    "a finished build removes its board sign");
        });
    }

    /** The site board and chest count the foundation fill the build still has to place, not only blueprint cells. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void siteBoardCountsFoundationMaterials(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(new BlockPos(5, 0, 5), Blocks.STONE);
        h.setBlock(new BlockPos(5, 1, 5), Blocks.AIR);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 14, 2, 1);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        companion.inventory().addItem(new ItemStack(Items.COBBLESTONE, 64));
        Blueprint blueprint = platform(2, 2);
        BlockPos origin = h.absolutePos(new BlockPos(5, 2, 5));
        BuildTask task = new BuildTask(blueprint, origin, Rotation.NONE, true, false);
        BuildSiteBoard board = deploy(h, owner, companion, task, blueprint, origin);
        BuildSiteChest.Row cobble = board.rows().stream()
                .filter(row -> row.itemId().equals("minecraft:cobblestone"))
                .findFirst()
                .orElse(null);
        h.assertTrue(cobble != null, "the board lists its cobblestone demand: " + board.rows());
        h.assertValueEqual(
                cobble.needed(), 5, "four blueprint cells plus one foundation cell of cobblestone: " + cobble);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1000)
    public void ownerCanPauseResumeAndCancelThroughTheBoard(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 4, 2, 2);
        ServerPlayer stranger = GameTestSupport.mockPlayerAt(h, 12, 2, 12);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        companion.inventory().addItem(new ItemStack(Items.COBBLESTONE, 64));
        Blueprint blueprint = platform(4, 4);
        BlockPos origin = h.absolutePos(new BlockPos(5, 2, 5));
        BuildTask task = new BuildTask(blueprint, origin, Rotation.NONE, true, false);
        BuildSiteBoard board = deploy(h, owner, companion, task, blueprint, origin);
        h.assertFalse(board.boardPos().equals(board.chestPos()), "board and chest are separate blocks");
        h.assertTrue(
                h.getLevel().getBlockState(board.chestPos()).is(Blocks.CHEST),
                "deploy placed the site chest: " + h.getLevel().getBlockState(board.chestPos()) + " at "
                        + board.chestPos());
        Result result = new Result();
        ExecutionCoordinator runner = runner(companion, result);
        runner.start(task, "build_structure");
        runner.tick();

        h.assertFalse(
                BuildSiteBoardService.setPaused(h.getLevel(), stranger, task.buildId(), true),
                "a stranger cannot pause the board");
        h.assertTrue(BuildSiteBoardService.setPaused(h.getLevel(), owner, task.buildId(), true), "the owner pauses");
        h.assertTrue(companion.executionCoordinator().manualPause(), "the companion is paused");
        h.assertValueEqual(
                BuildSiteBoardService.view(h.getLevel(), owner, task.buildId())
                        .orElseThrow()
                        .status(),
                BuildSiteBoard.Status.PAUSED,
                "board status");
        h.assertTrue(BuildSiteBoardService.setPaused(h.getLevel(), owner, task.buildId(), false), "the owner resumes");
        h.assertFalse(companion.executionCoordinator().manualPause(), "the companion resumes");
        h.assertValueEqual(
                BuildSiteBoardService.view(h.getLevel(), owner, task.buildId())
                        .orElseThrow()
                        .status(),
                BuildSiteBoard.Status.RUNNING,
                "board status after resume");

        h.assertValueEqual(
                BuildSiteBoardService.requestCancel(
                        h.getLevel(), stranger, task.buildId(), h.getLevel().getGameTime()),
                BuildSiteBoardService.CancelResult.REFUSED,
                "a stranger cannot cancel");
        long tick = h.getLevel().getGameTime();
        h.assertValueEqual(
                BuildSiteBoardService.requestCancel(h.getLevel(), owner, task.buildId(), tick),
                BuildSiteBoardService.CancelResult.ARMED,
                "the first click only arms the cancel");
        h.assertValueEqual(
                BuildSiteBoardService.requestCancel(h.getLevel(), owner, task.buildId(), tick + 2),
                BuildSiteBoardService.CancelResult.CANCELLED,
                "the second click inside the window cancels");
        h.assertTrue(
                h.getLevel().getBlockState(board.chestPos()).is(Blocks.CHEST),
                "the cancelled site chest stays as a normal chest");
        h.assertTrue(
                BuildSiteBoardService.view(h.getLevel(), owner, task.buildId()).isEmpty(),
                "the cancelled board is gone");
        h.succeedWhen(() -> {
            h.assertTrue(
                    BlueprintStore.forLevel(h.getLevel())
                            .loadInProgress(task.buildId())
                            .isEmpty(),
                    "the cancelled build record is removed");
        });
    }

    /** Cancelling a build from its board leaves an unrelated queued plan running instead of clearing the whole queue. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1000)
    public void boardCancelLeavesUnrelatedQueuedWorkAlone(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "board-cancel-scoped-owner", 14, 2, 1, true)
                .player();
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        companion.inventory().addItem(new ItemStack(Items.COBBLESTONE, 64));
        Blueprint blueprint = platform(2, 2);
        BlockPos origin = h.absolutePos(new BlockPos(5, 2, 5));
        BuildTask task = new BuildTask(blueprint, origin, Rotation.NONE, true, false);
        deploy(h, owner, companion, task, blueprint, origin);
        // Use the companion's own coordinator: the board's cancel acts on it, so a separate test runner would make
        // the assertion vacuous.
        ExecutionCoordinator runner = companion.executionCoordinator();
        runner.start(task, "build_structure");
        runner.tick();
        // An unrelated queued plan that the board cancel must not touch.
        long unrelated = runner.queue()
                .addPlan(
                        "gather later",
                        List.of(new dev.friendai.execution.queue.QueuedStep(
                                "wait",
                                new com.google.gson.JsonObject(),
                                null,
                                List.of(),
                                dev.friendai.execution.queue.GuardAction.WAIT,
                                dev.friendai.execution.queue.FailurePolicy.ASK,
                                1,
                                List.of())),
                        dev.friendai.execution.queue.PlanOptions.DEFAULT)
                .planId();

        long tick = h.getLevel().getGameTime();
        h.assertValueEqual(
                BuildSiteBoardService.requestCancel(h.getLevel(), owner, task.buildId(), tick),
                BuildSiteBoardService.CancelResult.ARMED,
                "the first board cancel click arms");
        h.assertValueEqual(
                BuildSiteBoardService.requestCancel(h.getLevel(), owner, task.buildId(), tick + 2),
                BuildSiteBoardService.CancelResult.CANCELLED,
                "the second board cancel click cancels");

        h.assertTrue(
                runner.queue().plan(unrelated).isPresent(),
                "an unrelated queued plan survives a build-board cancel: "
                        + runner.queue().plans());
        // The build's board and record are gone, so only the build was cancelled.
        h.assertTrue(
                BuildSiteBoardService.view(h.getLevel(), owner, task.buildId()).isEmpty(),
                "the cancelled board is gone");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1000)
    public void boardCancelAlsoCancelsAPendingBuildJobForTheSameSite(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "board-cancel-pending-owner", 14, 2, 1, true)
                .player();
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        companion.inventory().addItem(new ItemStack(Items.COBBLESTONE, 64));
        Blueprint blueprint = platform(2, 2);
        BlockPos origin = h.absolutePos(new BlockPos(5, 2, 5));
        BuildTask task = new BuildTask(blueprint, origin, Rotation.NONE, true, false);
        deploy(h, owner, companion, task, blueprint, origin);
        ExecutionCoordinator runner = companion.executionCoordinator();
        runner.start(task, "build_structure");
        runner.tick();
        com.google.gson.JsonObject buildArgs = new com.google.gson.JsonObject();
        buildArgs.addProperty("x", origin.getX());
        buildArgs.addProperty("y", origin.getY());
        buildArgs.addProperty("z", origin.getZ());
        long pending = runner.queue()
                .addPlan(
                        "same site build later",
                        List.of(new dev.friendai.execution.queue.QueuedStep(
                                "build_structure",
                                buildArgs,
                                null,
                                List.of(),
                                dev.friendai.execution.queue.GuardAction.WAIT,
                                dev.friendai.execution.queue.FailurePolicy.ASK,
                                1,
                                List.of())),
                        dev.friendai.execution.queue.PlanOptions.DEFAULT)
                .planId();
        long unrelated = runner.queue()
                .addPlan(
                        "gather later",
                        List.of(new dev.friendai.execution.queue.QueuedStep(
                                "wait",
                                new com.google.gson.JsonObject(),
                                null,
                                List.of(),
                                dev.friendai.execution.queue.GuardAction.WAIT,
                                dev.friendai.execution.queue.FailurePolicy.ASK,
                                1,
                                List.of())),
                        dev.friendai.execution.queue.PlanOptions.DEFAULT)
                .planId();
        long tick = h.getLevel().getGameTime();
        h.assertValueEqual(
                BuildSiteBoardService.requestCancel(h.getLevel(), owner, task.buildId(), tick),
                BuildSiteBoardService.CancelResult.ARMED,
                "the first board cancel click arms");
        h.assertValueEqual(
                BuildSiteBoardService.requestCancel(h.getLevel(), owner, task.buildId(), tick + 2),
                BuildSiteBoardService.CancelResult.CANCELLED,
                "the second board cancel click cancels");
        h.assertTrue(runner.queue().plan(pending).isEmpty(), "the pending build job for the cancelled site is gone");
        h.assertTrue(
                runner.queue().plan(unrelated).isPresent(), "an unrelated queued plan survives a build-board cancel");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1000)
    public void boardCancelMatchesPendingBuildByIdEvenWithoutCoordinates(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "board-cancel-id-owner", 14, 2, 1, true)
                .player();
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        companion.inventory().addItem(new ItemStack(Items.COBBLESTONE, 64));
        Blueprint blueprint = platform(2, 2);
        BlockPos origin = h.absolutePos(new BlockPos(5, 2, 5));
        BuildTask task = new BuildTask(blueprint, origin, Rotation.NONE, true, false);
        deploy(h, owner, companion, task, blueprint, origin);
        ExecutionCoordinator runner = companion.executionCoordinator();
        runner.start(task, "build_structure");
        runner.tick();
        // A queued build with no coordinates at all is identified only by its stable build id.
        com.google.gson.JsonObject byId = new com.google.gson.JsonObject();
        byId.addProperty("_build_id", task.buildId());
        long matching = runner.queue()
                .addPlan(
                        "same build later",
                        List.of(new dev.friendai.execution.queue.QueuedStep(
                                "build_structure",
                                byId,
                                null,
                                List.of(),
                                dev.friendai.execution.queue.GuardAction.WAIT,
                                dev.friendai.execution.queue.FailurePolicy.ASK,
                                1,
                                List.of())),
                        dev.friendai.execution.queue.PlanOptions.DEFAULT)
                .planId();
        // Another build with the same coordinates in another dimension has a different id and must survive.
        com.google.gson.JsonObject otherDimension = new com.google.gson.JsonObject();
        otherDimension.addProperty("_build_id", "0123456789abcdef0123456789abcdef");
        otherDimension.addProperty("x", origin.getX());
        otherDimension.addProperty("y", origin.getY());
        otherDimension.addProperty("z", origin.getZ());
        long other = runner.queue()
                .addPlan(
                        "other dimension build",
                        List.of(new dev.friendai.execution.queue.QueuedStep(
                                "build_structure",
                                otherDimension,
                                null,
                                List.of(),
                                dev.friendai.execution.queue.GuardAction.WAIT,
                                dev.friendai.execution.queue.FailurePolicy.ASK,
                                1,
                                List.of())),
                        dev.friendai.execution.queue.PlanOptions.DEFAULT)
                .planId();
        long tick = h.getLevel().getGameTime();
        h.assertValueEqual(
                BuildSiteBoardService.requestCancel(h.getLevel(), owner, task.buildId(), tick),
                BuildSiteBoardService.CancelResult.ARMED,
                "the first board cancel click arms");
        h.assertValueEqual(
                BuildSiteBoardService.requestCancel(h.getLevel(), owner, task.buildId(), tick + 2),
                BuildSiteBoardService.CancelResult.CANCELLED,
                "the second board cancel click cancels");
        h.assertTrue(
                runner.queue().plan(matching).isEmpty(),
                "a pending no-coordinate build with the board's build id is cancelled");
        h.assertTrue(
                runner.queue().plan(other).isPresent(),
                "a pending build with a different id and the same origin is left alone");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1000)
    public void buildStartDeploysBoardAndInteractOwnsControls(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "board-build-owner", 14, 2, 1, true)
                .player();
        ServerPlayer stranger = GameTestSupport.onlinePlayer(h, "board-build-stranger", 14, 2, 14, true)
                .player();
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        companion.inventory().addItem(new ItemStack(Items.COBBLESTONE, 64));
        Blueprint blueprint = platform(2, 2);
        BlockPos origin = h.absolutePos(new BlockPos(5, 2, 5));
        BuildTask task = new BuildTask(blueprint, origin, Rotation.NONE, true, false);
        Result result = new Result();
        ExecutionCoordinator runner = runner(companion, result);
        runner.start(task, "build_structure");
        BuildSiteBoard board = null;
        for (int tick = 0; tick < 200 && board == null; tick++) {
            runner.tick();
            board = BuildSiteBoardService.view(h.getLevel(), owner, task.buildId())
                    .orElse(null);
            if (result.status != null) break;
        }
        h.assertTrue(
                board != null,
                "a running build must deploy its site board from the checkpoint path: " + result.status + " / "
                        + result.summary);
        h.assertValueEqual(
                BuildSiteBoardService.view(h.getLevel(), stranger, task.buildId())
                        .isEmpty(),
                true,
                "a stranger cannot view the owner's site board");
        BlockHitResult boardHit = hit(board.boardPos());
        BlockHitResult chestHit = hit(board.chestPos());

        h.assertValueEqual(
                BuildSiteBoardService.interact(stranger, h.getLevel(), InteractionHand.MAIN_HAND, boardHit),
                InteractionResult.FAIL,
                "a stranger's board click is refused");
        h.assertValueEqual(
                BuildSiteBoardService.interact(owner, h.getLevel(), InteractionHand.MAIN_HAND, boardHit),
                InteractionResult.SUCCESS,
                "the owner pauses through the board");
        h.assertValueEqual(
                BuildSiteBoardService.view(h.getLevel(), owner, task.buildId())
                        .orElseThrow()
                        .status(),
                BuildSiteBoard.Status.PAUSED,
                "board status after a normal click");
        BuildSiteBoardService.interact(owner, h.getLevel(), InteractionHand.MAIN_HAND, boardHit);
        h.assertValueEqual(
                BuildSiteBoardService.view(h.getLevel(), owner, task.buildId())
                        .orElseThrow()
                        .status(),
                BuildSiteBoard.Status.RUNNING,
                "board status after the second click");

        ChestBlockEntity chest = (ChestBlockEntity) h.getLevel().getBlockEntity(board.chestPos());
        chest.setItem(0, new ItemStack(Items.COBBLESTONE, 4));
        chest.setItem(1, new ItemStack(Items.STICK, 2));
        h.assertValueEqual(
                BuildSiteBoardService.interact(stranger, h.getLevel(), InteractionHand.MAIN_HAND, chestHit),
                InteractionResult.FAIL,
                "a stranger's chest click is refused");
        h.assertValueEqual(
                BuildSiteBoardService.interact(owner, h.getLevel(), InteractionHand.MAIN_HAND, chestHit),
                InteractionResult.PASS,
                "the owner opens the site chest through the vanilla hook");
        h.assertTrue(chest.getItem(1).isEmpty(), "unneeded sticks are filtered out on the owner's click");
        h.assertValueEqual(
                BuildSiteChest.count(chest, Items.COBBLESTONE), 4, "needed cobblestone stays in the site chest");
        h.assertTrue(count(owner, Items.STICK) == 2, "the filtered stack returns to the owner");

        owner.setShiftKeyDown(true);
        BuildSiteBoardService.interact(owner, h.getLevel(), InteractionHand.MAIN_HAND, boardHit);
        h.assertValueEqual(
                BuildSiteBoardService.view(h.getLevel(), owner, task.buildId())
                        .orElseThrow()
                        .status(),
                BuildSiteBoard.Status.CANCEL_ARMED,
                "the first sneak click arms cancel");
        BuildSiteBoardService.interact(owner, h.getLevel(), InteractionHand.MAIN_HAND, boardHit);
        h.assertTrue(
                BuildSiteBoardService.view(h.getLevel(), owner, task.buildId()).isEmpty(),
                "the second sneak click cancels and retires the board");
        h.assertTrue(
                h.getLevel().getBlockState(board.chestPos()).is(Blocks.CHEST),
                "the cancelled site chest stays as a normal chest with its leftovers");
        h.assertTrue(
                BlueprintStore.forLevel(h.getLevel())
                        .loadInProgress(task.buildId())
                        .isEmpty(),
                "the cancelled build record is removed");
        h.succeed();
    }

    private static BlockHitResult hit(BlockPos pos) {
        return new BlockHitResult(Vec3.atCenterOf(pos), net.minecraft.core.Direction.UP, pos, false);
    }

    private static int count(ServerPlayer player, net.minecraft.world.item.Item item) {
        int total = 0;
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (!stack.isEmpty() && stack.getItem() == item) total += stack.getCount();
        }
        return total;
    }
}
