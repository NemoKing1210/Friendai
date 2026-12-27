package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.interaction.minecraft.task.ApproachTask;
import dev.friendai.features.interaction.minecraft.task.StripLogTask;
import dev.friendai.features.navigation.minecraft.task.ApproachEntityTask;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.interact.PlaceSpot;
import dev.friendai.world.movement.Approach;
import java.util.Optional;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.phys.Vec3;

public class InteractTests {
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void stationSpotSearchSkipsFailedCells(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        Optional<PlaceSpot.Spot> first = PlaceSpot.nearForStation(h.getLevel(), c, 4);
        h.assertTrue(first.isPresent(), "a free station spot exists on the platform");
        Optional<PlaceSpot.Spot> second = PlaceSpot.nearForStation(
                h.getLevel(), c, 4, pos -> pos.equals(first.get().pos()));
        h.assertTrue(second.isPresent(), "another free spot exists after excluding the failed one");
        h.assertFalse(
                second.get().pos().equals(first.get().pos()), "the failed cell must be excluded from the next choice");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void stationSpotSearchFindsTheGroundBelowATree(GameTestHelper h) {
        GameTestSupport.platformAt(h, 60, 16);
        h.setBlock(new BlockPos(6, 65, 6), Blocks.OAK_LEAVES);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 6, 66, 6);

        var spot = PlaceSpot.nearForStation(h.getLevel(), c, 4);
        h.assertTrue(spot.isPresent(), "the station has a supported spot below the canopy");
        h.assertValueEqual(
                spot.orElseThrow().pos().getY(),
                h.absolutePos(new BlockPos(6, 61, 6)).getY(),
                "the station belongs on the ground");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void stripLogRollbackLeavesAProtectedLogInPlace(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        c.inventory().addItem(new ItemStack(Items.OAK_LOG));
        c.inventory().addItem(new ItemStack(Items.IRON_AXE));
        BlockPos cell = h.absolutePos(new BlockPos(4, 2, 5));
        StripLogTask task = new StripLogTask(cell);
        TaskContext context = new TaskContext(c, h.getLevel());
        task.start(context);
        boolean[] stopped = {false};
        h.succeedWhen(() -> {
            if (!stopped[0]) {
                TaskStatus status = task.tick(context);
                h.assertTrue(
                        status == TaskStatus.RUNNING, "strip task ended early: " + status + " " + task.resultSummary());
                h.assertTrue(
                        h.getLevel().getBlockState(cell).is(Blocks.OAK_LOG),
                        "waiting for the log to be placed at " + cell);
                stopped[0] = true;
                c.hands().overrideProtection(cell::equals);
                task.stop(context);
                h.assertTrue(
                        h.getLevel().getBlockState(cell).is(Blocks.OAK_LOG),
                        "rollback must leave a protected placed log in the world");
                h.assertValueEqual(
                        c.inventory().countItem(Items.OAK_LOG), 0, "the protected log is not added to the bag again");
            }
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void stripLogRollbackDropsTheLogWhenTheBagIsFull(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        c.inventory().addItem(new ItemStack(Items.OAK_LOG));
        c.inventory().addItem(new ItemStack(Items.IRON_AXE));
        BlockPos cell = h.absolutePos(new BlockPos(4, 2, 5));
        StripLogTask task = new StripLogTask(cell);
        TaskContext context = new TaskContext(c, h.getLevel());
        task.start(context);
        boolean[] stopped = {false};
        h.succeedWhen(() -> {
            if (!stopped[0]) {
                TaskStatus status = task.tick(context);
                h.assertTrue(
                        status == TaskStatus.RUNNING, "strip task ended early: " + status + " " + task.resultSummary());
                h.assertTrue(
                        h.getLevel().getBlockState(cell).is(Blocks.OAK_LOG),
                        "waiting for the log to be placed at " + cell);
                stopped[0] = true;
                for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
                    c.inventory().setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
                }
                task.stop(context);
                h.assertTrue(h.getLevel().getBlockState(cell).isAir(), "rollback must remove the placed log");
                int dropped = h
                        .getLevel()
                        .getEntitiesOfClass(
                                net.minecraft.world.entity.item.ItemEntity.class,
                                new net.minecraft.world.phys.AABB(c.blockPosition()).inflate(3.0),
                                e -> e.isAlive() && e.getItem().is(Items.OAK_LOG))
                        .stream()
                        .mapToInt(e -> e.getItem().getCount())
                        .sum();
                h.assertValueEqual(dropped, 1, "a full bag must drop the returned log at its feet");
            }
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void interactionApproachUsesSharedEntityMovement(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Cow target = h.spawn(EntityTypes.COW, 9, 2, 2);
        target.setNoAi(true);
        assertApproachesEntity(h, c, target, new ApproachTask(target, 2.0), 2.0);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void navigationApproachToolUsesSharedEntityMovement(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Cow target = h.spawn(EntityTypes.COW, 9, 2, 2);
        target.setNoAi(true);
        assertApproachesEntity(h, c, target, new ApproachEntityTask(target, 2.0), 2.0);
    }

    /**
     * The route's goal band is wider than the reach, so an arrival can still leave the target outside it, and the
     * navigator latches that arrival. The approach then reported movement that never happened instead of walking the
     * last step. A target in a corner of its cell, with the companion starting on the diagonal, reproduces it.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void approachClosesTheLastStepToAnEntityInACellCorner(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        Cow target = h.spawn(EntityTypes.COW, 4, 2, 4);
        target.setNoAi(true);
        target.setPos(h.absoluteVec(new Vec3(4.05, 2.0, 4.05)));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 5, 2, 5);
        c.setPos(h.absoluteVec(new Vec3(5.5, 2.0, 5.5)));
        assertApproachesEntity(h, c, target, new ApproachTask(target, 2.0), 2.0);
    }

    private static void assertApproachesEntity(
            GameTestHelper h, CompanionEntity companion, Cow target, dev.friendai.task.Task task, double reach) {
        TaskContext context = new TaskContext(companion, h.getLevel());
        task.start(context);
        h.succeedWhen(() -> {
            TaskStatus status = task.tick(context);
            h.assertTrue(status == TaskStatus.SUCCESS, "approach status was " + status + ": " + task.resultSummary());
            h.assertTrue(companion.distanceTo(target) <= reach, "distance was " + companion.distanceTo(target));
            h.assertTrue(task.resultSummary().startsWith("standing "), "summary was " + task.resultSummary());
            task.stop(context);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void companionPilotsABoatAcrossWaterAndDismountsSafely(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 2; x <= 8; x++) {
            for (int z = 3; z <= 5; z++) {
                h.setBlock(x, 2, z, Blocks.WATER);
                h.setBlock(x, 3, z, Blocks.WATER);
            }
        }
        for (int x = 2; x <= 8; x++) {
            h.setBlock(x, 2, 2, Blocks.STONE);
            h.setBlock(x, 3, 2, Blocks.STONE);
            h.setBlock(x, 2, 6, Blocks.STONE);
            h.setBlock(x, 3, 6, Blocks.STONE);
        }
        for (int x = 9; x <= 12; x++) {
            for (int z = 3; z <= 5; z++) {
                h.setBlock(x, 2, z, Blocks.STONE);
                h.setBlock(x, 3, z, Blocks.STONE);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 1, 2, 4);
        c.setPos(h.absoluteVec(new Vec3(1.5, 2.0, 3.5)));
        var boat = h.spawn(EntityTypes.OAK_BOAT, 2, 4, 4);
        boat.setPos(h.absoluteVec(new Vec3(2.5, 4.0, 3.5)));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.navigation.minecraft.task.RideVehicleTask(
                h.absoluteVec(new Vec3(8.5, 4.0, 4.5)),
                dev.friendai.features.navigation.minecraft.task.RideVehicleTask.Kind.BOAT);
        task.start(context);
        TaskStatus[] finalStatus = {null};
        boolean[] finalDismounted = {false};
        int[] finalX = {0};
        boolean[] finalWater = {true};
        String[] finalSummary = {""};
        h.succeedWhen(() -> {
            if (finalStatus[0] == null) {
                TaskStatus status = task.tick(context);
                if (status != TaskStatus.RUNNING) {
                    finalStatus[0] = status;
                    finalDismounted[0] = c.getVehicle() == null;
                    finalX[0] = h.relativePos(c.blockPosition()).getX();
                    finalWater[0] = c.isInWater();
                    finalSummary[0] = task.resultSummary();
                }
            }
            h.assertTrue(finalStatus[0] != null, "boat still boating: " + task.resultSummary());
            h.assertTrue(finalStatus[0] == TaskStatus.SUCCESS, "status " + finalStatus[0] + ": " + finalSummary[0]);
            h.assertTrue(finalDismounted[0], "companion did not dismount");
            h.assertTrue(
                    c.position().distanceTo(h.absoluteVec(new Vec3(8.5, 4.0, 4.5))) <= 4.0,
                    "companion reached the shore, distance="
                            + c.position().distanceTo(h.absoluteVec(new Vec3(8.5, 4.0, 4.5))));
            h.assertTrue(!finalWater[0], "companion landed on ground");
            h.assertTrue(finalSummary[0].contains("arrived by"), finalSummary[0]);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void anOccupiedBoatRefusesToBoard(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 1, 2, 4);
        c.setPos(h.absoluteVec(new Vec3(1.5, 2.0, 4.5)));
        var boat = h.spawn(EntityTypes.OAK_BOAT, 2, 2, 4);
        boat.setPos(h.absoluteVec(new Vec3(2.5, 2.0, 4.5)));
        Cow rider = h.spawn(EntityTypes.COW, 2, 3, 4);
        h.assertTrue(rider.startRiding(boat), "precondition: the boat seat is occupied");
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.navigation.minecraft.task.RideVehicleTask(
                h.absoluteVec(new Vec3(6.5, 2.0, 4.5)),
                dev.friendai.features.navigation.minecraft.task.RideVehicleTask.Kind.BOAT);
        task.start(context);
        TaskStatus status = task.tick(context);
        h.assertTrue(status == TaskStatus.FAILED, "status " + status);
        h.assertTrue(task.resultSummary().contains("occupied"), task.resultSummary());
        h.assertTrue(c.getVehicle() == null, "companion stayed out of the occupied boat");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void interruptingABoatJourneyReleasesControl(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 1; x <= 9; x++) {
            for (int z = 2; z <= 6; z++) {
                h.setBlock(x, 2, z, Blocks.STONE);
                h.setBlock(x, 3, z, Blocks.STONE);
            }
        }
        for (int x = 2; x <= 8; x++) {
            for (int z = 3; z <= 5; z++) {
                h.setBlock(x, 2, z, Blocks.WATER);
                h.setBlock(x, 3, z, Blocks.WATER);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 1, 2, 4);
        c.setPos(h.absoluteVec(new Vec3(1.5, 2.0, 4.5)));
        var boat = h.spawn(EntityTypes.OAK_BOAT, 2, 4, 4);
        boat.setPos(h.absoluteVec(new Vec3(2.5, 4.0, 4.5)));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.navigation.minecraft.task.RideVehicleTask(
                h.absoluteVec(new Vec3(8.5, 4.0, 4.5)),
                dev.friendai.features.navigation.minecraft.task.RideVehicleTask.Kind.BOAT);
        task.start(context);
        for (int i = 0; i < 20; i++) task.tick(context);
        h.assertTrue(c.getVehicle() == boat, "precondition: companion is aboard");
        double moving = boat.getDeltaMovement().horizontalDistance();
        h.assertTrue(
                moving > 0.02,
                "precondition: the boat was moving, speed=" + moving + " summary=" + task.resultSummary());
        task.stop(context);
        boolean[] rested = {false};
        int[] waited = {0};
        h.succeedWhen(() -> {
            double speed = boat.getDeltaMovement().horizontalDistance();
            if (speed < 0.02) rested[0] = true;
            h.assertTrue(rested[0], "the released boat never coasted to rest, speed=" + speed);
            h.assertFalse(boat.getPaddleState(0) || boat.getPaddleState(1), "paddles stopped on interruption");
            h.assertTrue(!c.isInLava() && !c.isOnFire(), "the stopped companion is not in lava or fire");
            if (!rested[0]) {
                h.assertTrue(++waited[0] < 200, "waited too long for the boat to coast to rest");
            }
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void companionRidesAMinecartToARealStop(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int z = 2; z <= 9; z++) h.setBlock(new BlockPos(4, 2, z), Blocks.RAIL);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setPos(h.absoluteVec(new Vec3(3.5, 2.0, 2.5)));
        var cart = h.spawn(EntityTypes.MINECART, 4, 2, 2);
        cart.setPos(h.absoluteVec(new Vec3(4.5, 2.0, 2.5)));
        TaskContext context = new TaskContext(c, h.getLevel());
        Vec3 stop = h.absoluteVec(new Vec3(4.5, 2.0, 8.5));
        var task = new dev.friendai.features.navigation.minecraft.task.RideVehicleTask(
                stop, dev.friendai.features.navigation.minecraft.task.RideVehicleTask.Kind.MINECART);
        task.start(context);
        TaskStatus[] done = {null};
        boolean[] offCart = {false};
        double[] stopDistance = {99};
        String[] summary = {""};
        h.succeedWhen(() -> {
            if (done[0] == null) {
                TaskStatus status = task.tick(context);
                if (status != TaskStatus.RUNNING) {
                    done[0] = status;
                    offCart[0] = c.getVehicle() == null;
                    stopDistance[0] = Math.hypot(c.getX() - stop.x, c.getZ() - stop.z);
                    summary[0] = task.resultSummary();
                }
            }
            h.assertTrue(done[0] != null, "minecart still rolling: " + task.resultSummary());
            h.assertTrue(done[0] == TaskStatus.SUCCESS, "status " + done[0] + ": " + summary[0]);
            h.assertTrue(offCart[0], "companion did not leave the minecart");
            h.assertTrue(stopDistance[0] <= 6.0, "companion reached the stop, distance=" + stopDistance[0]);
            h.assertTrue(summary[0].contains("arrived by minecart"), summary[0]);
        });
    }

    private static void endPortalFrame(GameTestHelper h, int x, int y, int z, boolean eye, Direction facing) {
        h.setBlock(
                new BlockPos(x, y, z),
                Blocks.END_PORTAL_FRAME
                        .defaultBlockState()
                        .setValue(net.minecraft.world.level.block.EndPortalFrameBlock.HAS_EYE, eye)
                        .setValue(net.minecraft.world.level.block.EndPortalFrameBlock.FACING, facing));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void fillsMissingEndPortalEyesAndOpensTheRealPortal(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        int cx = 8;
        int cy = 2;
        int cz = 8;
        for (int d = -1; d <= 1; d++) {
            endPortalFrame(h, cx + d, cy, cz - 2, d == 0, Direction.SOUTH);
            endPortalFrame(h, cx + d, cy, cz + 2, false, Direction.NORTH);
            endPortalFrame(h, cx - 2, cy, cz + d, d == 0, Direction.EAST);
            endPortalFrame(h, cx + 2, cy, cz + d, false, Direction.WEST);
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, cx, cy, 4);
        c.inventory().addItem(new ItemStack(Items.ENDER_EYE, 10));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.ActivateEndPortalTask(
                h.absolutePos(new BlockPos(cx, cy, cz)));
        task.start(context);
        h.succeedWhen(() -> {
            TaskStatus status = task.tick(context);
            h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
            h.assertTrue(task.resultSummary().contains("activated the End portal"), task.resultSummary());
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(
                            c.inventory(),
                            dev.friendai.task.inventory.ItemMatcher.parse("minecraft:ender_eye")
                                    .orElseThrow()),
                    0,
                    "exactly the missing ten eyes were consumed");
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    h.assertTrue(
                            h.getBlockState(new BlockPos(cx + dx, cy, cz + dz)).is(Blocks.END_PORTAL),
                            "portal block missing at " + dx + " " + dz);
                }
            }
            var result = task.workResult().orElseThrow();
            h.assertValueEqual(result.committedEvents().size(), 1, "one typed activation event");
            var event = result.committedEvents().getFirst();
            h.assertTrue(
                    event.kind() == dev.friendai.execution.queue.CommittedEvent.Kind.PORTAL_ACTIVATED,
                    "portal activation event kind");
            h.assertTrue(event.dimension().equals("minecraft:overworld"), "event dimension " + event.dimension());
            BlockPos center = h.absolutePos(new BlockPos(cx, cy, cz));
            h.assertValueEqual(event.x(), center.getX(), "event x");
            h.assertValueEqual(event.y(), center.getY(), "event y");
            h.assertValueEqual(event.z(), center.getZ(), "event z");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void resumesEndPortalActivationWithoutDoubleSpending(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        int cx = 8;
        int cy = 2;
        int cz = 8;
        for (int d = -1; d <= 1; d++) {
            endPortalFrame(h, cx + d, cy, cz - 2, false, Direction.SOUTH);
            endPortalFrame(h, cx + d, cy, cz + 2, false, Direction.NORTH);
            endPortalFrame(h, cx - 2, cy, cz + d, false, Direction.EAST);
            endPortalFrame(h, cx + 2, cy, cz + d, false, Direction.WEST);
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, cx, cy, 4);
        var eyes = dev.friendai.task.inventory.ItemMatcher.parse("minecraft:ender_eye")
                .orElseThrow();
        c.inventory().addItem(new ItemStack(Items.ENDER_EYE, 12));
        TaskContext context = new TaskContext(c, h.getLevel());
        var first = new dev.friendai.features.interaction.minecraft.task.ActivateEndPortalTask(
                h.absolutePos(new BlockPos(cx, cy, cz)));
        first.start(context);
        boolean[] placed = {false};
        h.succeedWhen(() -> {
            if (!placed[0]) {
                first.tick(context);
                if (dev.friendai.task.inventory.InventoryOps.count(c.inventory(), eyes) < 12) {
                    first.stop(context);
                    placed[0] = true;
                    h.assertTrue(
                            dev.friendai.task.inventory.InventoryOps.count(c.inventory(), eyes) >= 11,
                            "only the eye already placed was spent");
                    var resumed = new dev.friendai.features.interaction.minecraft.task.ActivateEndPortalTask(
                            h.absolutePos(new BlockPos(cx, cy, cz)));
                    resumed.start(context);
                    for (int i = 0; i < 200 && resumed.tick(context) == TaskStatus.RUNNING; i++) {}
                    h.assertTrue(resumed.resultSummary().contains("activated the End portal"), resumed.resultSummary());
                    h.assertValueEqual(
                            dev.friendai.task.inventory.InventoryOps.count(c.inventory(), eyes),
                            0,
                            "all twelve spent once");
                    h.assertTrue(
                            h.getBlockState(new BlockPos(cx, cy, cz)).is(Blocks.END_PORTAL),
                            "the resumed activation opened the real portal");
                }
            }
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aProtectedEndPortalFrameIsRefusedWithoutSpendingEyes(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        int cx = 8;
        int cy = 2;
        int cz = 8;
        for (int d = -1; d <= 1; d++) {
            endPortalFrame(h, cx + d, cy, cz - 2, false, Direction.SOUTH);
            endPortalFrame(h, cx + d, cy, cz + 2, false, Direction.NORTH);
            endPortalFrame(h, cx - 2, cy, cz + d, false, Direction.EAST);
            endPortalFrame(h, cx + 2, cy, cz + d, false, Direction.WEST);
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, cx, cy, cz - 1);
        c.inventory().addItem(new ItemStack(Items.ENDER_EYE, 12));
        BlockPos first = h.absolutePos(new BlockPos(cx - 1, cy, cz - 2));
        c.hands().overrideProtection(first::equals);
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.ActivateEndPortalTask(
                h.absolutePos(new BlockPos(cx, cy, cz)));
        task.start(context);
        TaskStatus status = TaskStatus.RUNNING;
        for (int i = 0; i < 80 && status == TaskStatus.RUNNING; i++) status = task.tick(context);
        h.assertTrue(status == TaskStatus.FAILED, "status " + status);
        h.assertTrue(task.resultSummary().contains("protected"), task.resultSummary());
        h.assertValueEqual(
                dev.friendai.task.inventory.InventoryOps.count(
                        c.inventory(),
                        dev.friendai.task.inventory.ItemMatcher.parse("minecraft:ender_eye")
                                .orElseThrow()),
                12,
                "a protected frame consumes no eyes");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aChangedEndPortalFrameFailsSafely(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        int cx = 8;
        int cy = 2;
        int cz = 8;
        for (int d = -1; d <= 1; d++) {
            endPortalFrame(h, cx + d, cy, cz - 2, false, Direction.SOUTH);
            endPortalFrame(h, cx + d, cy, cz + 2, false, Direction.NORTH);
            endPortalFrame(h, cx - 2, cy, cz + d, false, Direction.EAST);
            endPortalFrame(h, cx + 2, cy, cz + d, false, Direction.WEST);
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, cx, cy, cz - 1);
        c.inventory().addItem(new ItemStack(Items.ENDER_EYE, 12));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.ActivateEndPortalTask(
                h.absolutePos(new BlockPos(cx, cy, cz)));
        task.start(context);
        h.setBlock(new BlockPos(cx - 1, cy, cz - 2), Blocks.AIR);
        TaskStatus status = task.tick(context);
        h.assertTrue(status == TaskStatus.FAILED, "status " + status);
        h.assertTrue(task.resultSummary().contains("changed"), task.resultSummary());
        h.assertValueEqual(
                dev.friendai.task.inventory.InventoryOps.count(
                        c.inventory(),
                        dev.friendai.task.inventory.ItemMatcher.parse("minecraft:ender_eye")
                                .orElseThrow()),
                12,
                "a changed frame consumes no eyes");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void anIncompleteEndPortalRingConsumesNoEyes(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        int cx = 8;
        int cy = 2;
        int cz = 8;
        for (int d = -1; d <= 1; d++) {
            endPortalFrame(h, cx + d, cy, cz - 2, false, Direction.SOUTH);
            if (d < 1) endPortalFrame(h, cx + d, cy, cz + 2, false, Direction.NORTH);
            endPortalFrame(h, cx - 2, cy, cz + d, false, Direction.EAST);
            endPortalFrame(h, cx + 2, cy, cz + d, false, Direction.WEST);
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, cx, cy, 4);
        c.inventory().addItem(new ItemStack(Items.ENDER_EYE, 12));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.ActivateEndPortalTask(
                h.absolutePos(new BlockPos(cx, cy, cz)));
        task.start(context);
        TaskStatus status = task.tick(context);
        h.assertTrue(status == TaskStatus.FAILED, "status " + status);
        h.assertTrue(task.resultSummary().contains("incomplete"), task.resultSummary());
        h.assertValueEqual(
                dev.friendai.task.inventory.InventoryOps.count(
                        c.inventory(),
                        dev.friendai.task.inventory.ItemMatcher.parse("minecraft:ender_eye")
                                .orElseThrow()),
                12,
                "an incomplete ring consumes nothing");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void equipsElytraBoostsWithOneRocketAndLandsSafely(GameTestHelper h) {
        int floor = 40;
        GameTestSupport.platformAt(h, floor, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, floor + 6, 4);
        c.setPos(h.absoluteVec(new Vec3(4.5, floor + 6, 4.5)));
        c.inventory().addItem(new ItemStack(Items.ELYTRA));
        c.inventory().addItem(new ItemStack(Items.FIREWORK_ROCKET));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.navigation.minecraft.task.GlideToTask(
                h.absoluteVec(new Vec3(10.5, floor + 1, 4.5)));
        task.start(context);
        h.succeedWhen(() -> {
            TaskStatus status = task.tick(context);
            h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
            h.assertTrue(
                    c.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST)
                            .is(Items.ELYTRA),
                    "the durable elytra stays worn");
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(
                            c.inventory(),
                            dev.friendai.task.inventory.ItemMatcher.parse("minecraft:firework_rocket")
                                    .orElseThrow()),
                    0,
                    "exactly one carried rocket was spent");
            h.assertTrue(c.onGround(), "landed safely on the ground");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void glideRefusesWithoutRocketOrUnloadedDestination(GameTestHelper h) {
        int floor = 30;
        GameTestSupport.platformAt(h, floor, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, floor + 1, 4);
        c.inventory().addItem(new ItemStack(Items.ELYTRA));
        TaskContext context = new TaskContext(c, h.getLevel());
        var noRocket = new dev.friendai.features.navigation.minecraft.task.GlideToTask(
                h.absoluteVec(new Vec3(10.5, floor + 1, 4.5)));
        noRocket.start(context);
        h.assertTrue(noRocket.tick(context) == TaskStatus.FAILED, "no rocket must refuse");
        h.assertTrue(noRocket.resultSummary().contains("firework rocket"), noRocket.resultSummary());
        h.assertTrue(c.getVehicle() == null && !c.isFallFlying(), "refused launch stayed grounded");
        c.inventory().addItem(new ItemStack(Items.FIREWORK_ROCKET));
        var unloaded = new dev.friendai.features.navigation.minecraft.task.GlideToTask(
                h.absoluteVec(new Vec3(10_000.5, floor + 1, 10_000.5)));
        unloaded.start(context);
        h.assertTrue(unloaded.tick(context) == TaskStatus.FAILED, "unloaded destination must refuse");
        h.assertTrue(unloaded.resultSummary().contains("not loaded"), unloaded.resultSummary());
        h.assertValueEqual(
                dev.friendai.task.inventory.InventoryOps.count(
                        c.inventory(),
                        dev.friendai.task.inventory.ItemMatcher.parse("minecraft:firework_rocket")
                                .orElseThrow()),
                1,
                "a refused launch spends no rocket");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void opensAnActiveVaultWithATrialKey(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos vault = new BlockPos(8, 2, 8);
        h.setBlock(vault, Blocks.VAULT);
        GameTestSupport.onlinePlayer(h, "vault-owner", 6, 2, 8, true);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 5);
        c.inventory().addItem(new ItemStack(Items.TRIAL_KEY, 2));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.OpenVaultTask(h.absolutePos(vault));
        task.start(context);
        h.succeedWhen(() -> {
            TaskStatus status = task.tick(context);
            h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
            h.assertTrue(task.resultSummary().contains("opened the vault"), task.resultSummary());
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(
                            c.inventory(),
                            dev.friendai.task.inventory.ItemMatcher.parse("minecraft:trial_key")
                                    .orElseThrow()),
                    1,
                    "exactly one trial key was spent");
            var state = h.getBlockState(vault);
            h.assertTrue(state.is(Blocks.VAULT), "vault remains a vault");
            h.assertTrue(
                    state.getValue(net.minecraft.world.level.block.VaultBlock.STATE)
                            != net.minecraft.world.level.block.entity.vault.VaultState.ACTIVE,
                    "vault left the active state after opening");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aVaultRefusesACompanionWithoutTheMatchingKey(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos vault = new BlockPos(8, 2, 8);
        h.setBlock(vault, Blocks.VAULT);
        GameTestSupport.onlinePlayer(h, "vault-key-owner", 6, 2, 8, true);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 5);
        c.inventory().addItem(new ItemStack(Items.STICK, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.OpenVaultTask(h.absolutePos(vault));
        task.start(context);
        h.succeedWhen(() -> {
            TaskStatus status = task.tick(context);
            if (status == TaskStatus.RUNNING) return;
            h.assertTrue(status == TaskStatus.FAILED, "status " + status);
            h.assertTrue(task.resultSummary().contains("trial key"), task.resultSummary());
            h.assertTrue(
                    dev.friendai.task.inventory.InventoryOps.count(
                                    c.inventory(),
                                    dev.friendai.task.inventory.ItemMatcher.parse("minecraft:stick")
                                            .orElseThrow())
                            == 1,
                    "nothing was consumed when no matching key was carried");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void anOpenedVaultEjectsItsRealReward(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos vault = new BlockPos(8, 2, 8);
        h.setBlock(vault, Blocks.VAULT);
        GameTestSupport.onlinePlayer(h, "vault-reward-owner", 6, 2, 8, true);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 5);
        c.inventory().addItem(new ItemStack(Items.TRIAL_KEY, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.OpenVaultTask(h.absolutePos(vault));
        task.start(context);
        boolean[] opened = {false};
        h.succeedWhen(() -> {
            if (!opened[0]) {
                if (task.tick(context) == TaskStatus.RUNNING) return;
                h.assertTrue(task.resultSummary().contains("opened the vault"), task.resultSummary());
                opened[0] = true;
            }
            BlockPos at = h.absolutePos(vault);
            var reward = h.getLevel()
                    .getEntitiesOfClass(
                            net.minecraft.world.entity.item.ItemEntity.class,
                            new net.minecraft.world.phys.AABB(at).inflate(4.0));
            h.assertTrue(!reward.isEmpty(), "the opened vault should eject real reward items");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void opensAnOminousVaultWithAnOminousTrialKey(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos vault = new BlockPos(8, 2, 8);
        h.setBlock(
                vault,
                Blocks.VAULT.defaultBlockState().setValue(net.minecraft.world.level.block.VaultBlock.OMINOUS, true));
        var entity = h.getLevel().getBlockEntity(h.absolutePos(vault));
        h.assertTrue(
                entity instanceof net.minecraft.world.level.block.entity.vault.VaultBlockEntity,
                "vault block entity exists");
        ((net.minecraft.world.level.block.entity.vault.VaultBlockEntity) entity)
                .setConfig(new net.minecraft.world.level.block.entity.vault.VaultConfig(
                        net.minecraft.world.level.block.entity.vault.VaultConfig.DEFAULT.lootTable(),
                        4.0,
                        4.5,
                        new ItemStack(Items.OMINOUS_TRIAL_KEY),
                        java.util.Optional.empty()));
        GameTestSupport.onlinePlayer(h, "ominous-vault-owner", 6, 2, 8, true);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 5);
        c.inventory().addItem(new ItemStack(Items.OMINOUS_TRIAL_KEY, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.OpenVaultTask(h.absolutePos(vault));
        task.start(context);
        h.succeedWhen(() -> {
            TaskStatus status = task.tick(context);
            h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
            h.assertTrue(task.resultSummary().contains("ominous trial key"), task.resultSummary());
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(
                            c.inventory(),
                            dev.friendai.task.inventory.ItemMatcher.parse("minecraft:ominous_trial_key")
                                    .orElseThrow()),
                    0,
                    "the ominous key was spent");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aVaultAlreadyInUseRefusesASecondKey(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos vault = new BlockPos(8, 2, 8);
        h.setBlock(
                vault,
                Blocks.VAULT
                        .defaultBlockState()
                        .setValue(
                                net.minecraft.world.level.block.VaultBlock.STATE,
                                net.minecraft.world.level.block.entity.vault.VaultState.UNLOCKING));
        GameTestSupport.onlinePlayer(h, "vault-use-owner", 6, 2, 8, true);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 5);
        c.inventory().addItem(new ItemStack(Items.TRIAL_KEY, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.OpenVaultTask(h.absolutePos(vault));
        task.start(context);
        TaskStatus status = task.tick(context);
        h.assertTrue(status == TaskStatus.FAILED, "status " + status);
        h.assertTrue(task.resultSummary().contains("already in use"), task.resultSummary());
        h.assertValueEqual(
                dev.friendai.task.inventory.InventoryOps.count(
                        c.inventory(),
                        dev.friendai.task.inventory.ItemMatcher.parse("minecraft:trial_key")
                                .orElseThrow()),
                1,
                "an in-use vault consumes no key");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aProtectedVaultIsRefusedWithoutSpendingAKey(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos vault = new BlockPos(8, 2, 8);
        h.setBlock(vault, Blocks.VAULT);
        GameTestSupport.onlinePlayer(h, "vault-protect-owner", 6, 2, 8, true);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 5);
        c.inventory().addItem(new ItemStack(Items.TRIAL_KEY, 1));
        BlockPos target = h.absolutePos(vault);
        c.hands().overrideProtection(target::equals);
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.OpenVaultTask(target);
        task.start(context);
        h.succeedWhen(() -> {
            TaskStatus status = task.tick(context);
            if (status == TaskStatus.RUNNING) return;
            h.assertTrue(status == TaskStatus.FAILED, "status " + status);
            h.assertTrue(task.resultSummary().contains("protected"), task.resultSummary());
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(
                            c.inventory(),
                            dev.friendai.task.inventory.ItemMatcher.parse("minecraft:trial_key")
                                    .orElseThrow()),
                    1,
                    "a protected vault consumes no key");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void configuresABeaconThroughItsRealMenu(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos beacon = new BlockPos(8, 2, 8);
        for (int x = 7; x <= 9; x++) {
            for (int z = 7; z <= 9; z++) h.setBlock(new BlockPos(x, 1, z), Blocks.IRON_BLOCK);
        }
        h.setBlock(beacon, Blocks.BEACON);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 5);
        c.inventory().addItem(new ItemStack(Items.IRON_INGOT, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.ConfigureBeaconTask(
                h.absolutePos(beacon), "speed");
        h.runAfterDelay(60, () -> {
            task.start(context);
            h.succeedWhen(() -> {
                TaskStatus status = task.tick(context);
                h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
                h.assertTrue(task.resultSummary().contains("speed"), task.resultSummary());
                h.assertTrue(
                        dev.friendai.task.inventory.InventoryOps.count(
                                        c.inventory(),
                                        dev.friendai.task.inventory.ItemMatcher.parse("minecraft:iron_ingot")
                                                .orElseThrow())
                                == 0,
                        "one payment ingot was spent");
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void configuresBothBeaconEffectsOnAFourLevelPyramid(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos beacon = new BlockPos(8, 5, 8);
        for (int x = 7; x <= 9; x++) {
            for (int z = 7; z <= 9; z++) h.setBlock(new BlockPos(x, 4, z), Blocks.IRON_BLOCK);
        }
        for (int x = 6; x <= 10; x++) {
            for (int z = 6; z <= 10; z++) h.setBlock(new BlockPos(x, 3, z), Blocks.IRON_BLOCK);
        }
        for (int x = 5; x <= 11; x++) {
            for (int z = 5; z <= 11; z++) h.setBlock(new BlockPos(x, 2, z), Blocks.IRON_BLOCK);
        }
        for (int x = 4; x <= 12; x++) {
            for (int z = 4; z <= 12; z++) h.setBlock(new BlockPos(x, 1, z), Blocks.IRON_BLOCK);
        }
        h.setBlock(beacon, Blocks.BEACON);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 5, 7);
        c.inventory().addItem(new ItemStack(Items.IRON_INGOT, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.ConfigureBeaconTask(
                h.absolutePos(beacon), "speed", "regeneration");
        h.runAfterDelay(120, () -> {
            task.start(context);
            h.succeedWhen(() -> {
                TaskStatus status = task.tick(context);
                h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
                h.assertTrue(task.resultSummary().contains("speed"), task.resultSummary());
                h.assertTrue(task.resultSummary().contains("regeneration"), task.resultSummary());
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void aSecondaryBeaconEffectNeedsAFourLevelPyramid(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos beacon = new BlockPos(8, 2, 8);
        for (int x = 7; x <= 9; x++) {
            for (int z = 7; z <= 9; z++) h.setBlock(new BlockPos(x, 1, z), Blocks.IRON_BLOCK);
        }
        h.setBlock(beacon, Blocks.BEACON);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 5);
        c.inventory().addItem(new ItemStack(Items.IRON_INGOT, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.ConfigureBeaconTask(
                h.absolutePos(beacon), "speed", "haste");
        h.runAfterDelay(60, () -> {
            task.start(context);
            h.succeedWhen(() -> {
                TaskStatus status = task.tick(context);
                h.assertTrue(status == TaskStatus.FAILED, "status " + status + ": " + task.resultSummary());
                h.assertTrue(task.resultSummary().contains("four-level pyramid"), task.resultSummary());
                h.assertValueEqual(
                        dev.friendai.task.inventory.InventoryOps.count(
                                c.inventory(),
                                dev.friendai.task.inventory.ItemMatcher.parse("minecraft:iron_ingot")
                                        .orElseThrow()),
                        1,
                        "a refused secondary selection spends no payment");
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void beaconConfigurationRefusesUnknownEffectOrMissingPayment(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos beacon = new BlockPos(8, 2, 8);
        for (int x = 7; x <= 9; x++) {
            for (int z = 7; z <= 9; z++) h.setBlock(new BlockPos(x, 1, z), Blocks.IRON_BLOCK);
        }
        h.setBlock(beacon, Blocks.BEACON);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 5);
        TaskContext context = new TaskContext(c, h.getLevel());
        var unknown = new dev.friendai.features.interaction.minecraft.task.ConfigureBeaconTask(
                h.absolutePos(beacon), "teleport");
        unknown.start(context);
        h.assertTrue(unknown.tick(context) == TaskStatus.FAILED, "unknown effect must fail");
        h.assertTrue(unknown.resultSummary().contains("unknown beacon effect"), unknown.resultSummary());
        var unpaid = new dev.friendai.features.interaction.minecraft.task.ConfigureBeaconTask(
                h.absolutePos(beacon), "speed");
        unpaid.start(context);
        h.runAfterDelay(60, () -> {
            TaskStatus status = TaskStatus.RUNNING;
            for (int i = 0; i < 80 && status == TaskStatus.RUNNING; i++) status = unpaid.tick(context);
            h.assertTrue(status == TaskStatus.FAILED, "status " + status);
            h.assertTrue(unpaid.resultSummary().contains("payment"), unpaid.resultSummary());
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void defeatsAWitherAndCollectsItsNetherStar(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        c.inventory().addItem(new ItemStack(Items.DIAMOND_SWORD));
        var wither = h.spawn(net.minecraft.world.entity.EntityTypes.WITHER, 10, 2, 10);
        wither.setInvulnerableTicks(0);
        wither.setInvulnerableTime(0);
        wither.setHealth(5.0f);
        wither.setNoAi(true);
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.combat.minecraft.task.DefeatWitherTask();
        task.start(context);
        h.succeedWhen(() -> {
            TaskStatus status = task.tick(context);
            h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
            h.assertValueEqual(c.inventory().countItem(Items.NETHER_STAR), 1, "one Nether Star collected");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void aCarriedNetherStarIsNotTheWithersKill(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        c.inventory().addItem(new ItemStack(Items.DIAMOND_SWORD));
        c.inventory().addItem(new ItemStack(Items.NETHER_STAR));
        var wither = h.spawn(net.minecraft.world.entity.EntityTypes.WITHER, 8, 2, 8);
        wither.setInvulnerableTicks(0);
        wither.setInvulnerableTime(0);
        wither.setHealth(5.0f);
        wither.setNoAi(true);
        var owner = GameTestSupport.mockPlayerAt(h, 12, 2, 2);
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.combat.minecraft.task.DefeatWitherTask();
        task.start(context);
        boolean[] killed = {false};
        h.succeedWhen(() -> {
            if (!killed[0]) {
                h.assertValueEqual(task.tick(context), TaskStatus.RUNNING, "the task waits for the Wither");
                h.assertTrue(wither.isAlive(), "the Wither must still be alive before the other blow");
                wither.hurtServer(h.getLevel(), h.getLevel().damageSources().playerAttack(owner), 1000.0F);
                h.assertFalse(wither.isAlive(), "the other fighter's blow killed the Wither");
                killed[0] = true;
            }
            TaskStatus status = task.tick(context);
            h.assertTrue(status == TaskStatus.FAILED, "status " + status + ": " + task.resultSummary());
            h.assertTrue(task.resultSummary().contains("another fighter"), task.resultSummary());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void stoppingAWitherExpeditionEndsTheFight(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 8);
        c.inventory().addItem(new ItemStack(Items.DIAMOND_SWORD));
        var wither = h.spawn(net.minecraft.world.entity.EntityTypes.WITHER, 10, 2, 10);
        wither.setInvulnerableTicks(0);
        wither.setInvulnerableTime(0);
        wither.setHealth(5.0f);
        wither.setNoAi(true);
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.combat.minecraft.task.DefeatWitherTask();
        task.start(context);
        boolean[] stopped = {false};
        h.succeedWhen(() -> {
            if (!stopped[0]) {
                task.tick(context);
                if (c.combatController().target().isEmpty()) {
                    h.assertTrue(false, "waiting for the fight to begin");
                }
                task.stop(context);
                stopped[0] = true;
            }
            h.assertTrue(
                    c.combatController().state() == dev.friendai.features.combat.minecraft.CombatController.State.IDLE,
                    "stopping the expedition must end the fight: "
                            + c.combatController().state());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void witherExpeditionRefusesWhenNoWitherIsNearby(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.combat.minecraft.task.DefeatWitherTask();
        task.start(context);
        h.assertTrue(task.tick(context) == TaskStatus.FAILED, "a missing Wither must refuse");
        h.assertTrue(task.resultSummary().contains("Wither nearby"), task.resultSummary());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void beaconConfigurationRefusesAnUnbuiltPyramid(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos beacon = new BlockPos(8, 2, 8);
        h.setBlock(beacon, Blocks.BEACON);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 5);
        c.inventory().addItem(new ItemStack(Items.IRON_INGOT, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.ConfigureBeaconTask(
                h.absolutePos(beacon), "speed");
        task.start(context);
        h.succeedWhen(() -> {
            TaskStatus status = task.tick(context);
            if (status == TaskStatus.RUNNING) return;
            h.assertTrue(status == TaskStatus.FAILED, "status " + status);
            h.assertTrue(task.resultSummary().contains("pyramid"), task.resultSummary());
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(
                            c.inventory(),
                            dev.friendai.task.inventory.ItemMatcher.parse("minecraft:iron_ingot")
                                    .orElseThrow()),
                    1,
                    "an unbuilt pyramid spends no payment");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void completesARealTrialSpawnerAndCollectsItsKey(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.getLevel().getServer().setDifficulty(net.minecraft.world.Difficulty.NORMAL, false);
        BlockPos spawnerPos = new BlockPos(8, 2, 8);
        h.setBlock(spawnerPos, Blocks.TRIAL_SPAWNER);
        var spawner = h.getLevel().getBlockEntity(h.absolutePos(spawnerPos));
        h.assertTrue(
                spawner instanceof net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity, "trial spawner");
        ((net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity) spawner)
                .setEntityId(net.minecraft.world.entity.EntityTypes.ZOMBIE, net.minecraft.util.RandomSource.create());
        var trialOwner = GameTestSupport.onlinePlayer(h, "trial-owner", 6, 2, 8, true);
        trialOwner.player().setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 6, 2, 5);
        c.inventory().addItem(new ItemStack(Items.DIAMOND_SWORD));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.combat.minecraft.task.CompleteTrialChamberTask(h.absolutePos(spawnerPos));
        task.start(context);
        h.succeedWhen(() -> {
            TaskStatus status = task.tick(context);
            h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
            h.assertTrue(
                    dev.friendai.task.inventory.InventoryOps.count(
                                    c.inventory(),
                                    dev.friendai.task.inventory.ItemMatcher.parse("minecraft:trial_key")
                                            .orElseThrow())
                            >= 1,
                    "trial key collected");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aTrialChamberTaskRefusesWithoutASpawner(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.combat.minecraft.task.CompleteTrialChamberTask(
                h.absolutePos(new BlockPos(8, 2, 8)));
        task.start(context);
        h.assertTrue(task.tick(context) == TaskStatus.FAILED, "a missing spawner must refuse");
        h.assertTrue(task.resultSummary().contains("trial spawner"), task.resultSummary());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aCarriedTrialKeyDoesNotCompleteAFreshSpawner(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos spawnerPos = new BlockPos(8, 2, 8);
        h.setBlock(spawnerPos, Blocks.TRIAL_SPAWNER);
        var spawner = h.getLevel().getBlockEntity(h.absolutePos(spawnerPos));
        h.assertTrue(
                spawner instanceof net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity, "trial spawner");
        ((net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity) spawner)
                .setEntityId(net.minecraft.world.entity.EntityTypes.ZOMBIE, net.minecraft.util.RandomSource.create());
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 6, 2, 5);
        c.inventory().addItem(new ItemStack(Items.TRIAL_KEY));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.combat.minecraft.task.CompleteTrialChamberTask(h.absolutePos(spawnerPos));
        task.start(context);
        int[] ticks = {0};
        h.succeedWhen(() -> {
            h.assertValueEqual(
                    task.tick(context),
                    TaskStatus.RUNNING,
                    "a carried key must not complete a fresh spawner: " + task.resultSummary());
            h.assertValueEqual(c.inventory().countItem(Items.TRIAL_KEY), 1, "the carried key was not spent");
            ticks[0]++;
            h.assertTrue(ticks[0] >= 40, "waiting until the task has had time to finish");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void stoppingATrialChamberTaskEndsTheFight(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.getLevel().getServer().setDifficulty(net.minecraft.world.Difficulty.NORMAL, false);
        BlockPos spawnerPos = new BlockPos(8, 2, 8);
        h.setBlock(spawnerPos, Blocks.TRIAL_SPAWNER);
        var spawner = h.getLevel().getBlockEntity(h.absolutePos(spawnerPos));
        h.assertTrue(
                spawner instanceof net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity, "trial spawner");
        ((net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity) spawner)
                .setEntityId(net.minecraft.world.entity.EntityTypes.ZOMBIE, net.minecraft.util.RandomSource.create());
        var owner = GameTestSupport.onlinePlayer(h, "trial-stop-owner", 6, 2, 8, true);
        owner.player().setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 6, 2, 5);
        c.inventory().addItem(new ItemStack(Items.DIAMOND_SWORD));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.combat.minecraft.task.CompleteTrialChamberTask(h.absolutePos(spawnerPos));
        task.start(context);
        boolean[] stopped = {false};
        h.succeedWhen(() -> {
            if (!stopped[0]) {
                task.tick(context);
                if (c.combatController().target().isEmpty()) {
                    h.assertTrue(false, "waiting for a trial mob to fight");
                }
                task.stop(context);
                stopped[0] = true;
            }
            h.assertTrue(
                    c.combatController().state() == dev.friendai.features.combat.minecraft.CombatController.State.IDLE,
                    "stopping the trial chamber must end the fight: "
                            + c.combatController().state());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aRewardedVaultRejectsTheSameCompanionASecondTime(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos vault = new BlockPos(8, 2, 8);
        h.setBlock(vault, Blocks.VAULT);
        GameTestSupport.onlinePlayer(h, "vault-repeat-owner", 6, 2, 8, true);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 5);
        c.inventory().addItem(new ItemStack(Items.TRIAL_KEY, 2));
        TaskContext context = new TaskContext(c, h.getLevel());
        var first = new dev.friendai.features.interaction.minecraft.task.OpenVaultTask(h.absolutePos(vault));
        first.start(context);
        boolean[] opened = {false};
        h.succeedWhen(() -> {
            if (!opened[0]) {
                if (first.tick(context) == TaskStatus.RUNNING) return;
                h.assertTrue(first.resultSummary().contains("opened the vault"), first.resultSummary());
                opened[0] = true;
            }
            var state = h.getBlockState(vault);
            var phase = state.getValue(net.minecraft.world.level.block.VaultBlock.STATE);
            if (phase != net.minecraft.world.level.block.entity.vault.VaultState.ACTIVE) return;
            var second = new dev.friendai.features.interaction.minecraft.task.OpenVaultTask(h.absolutePos(vault));
            second.start(context);
            TaskStatus status = TaskStatus.RUNNING;
            for (int i = 0; i < 30 && status == TaskStatus.RUNNING; i++) status = second.tick(context);
            h.assertTrue(status == TaskStatus.FAILED, "status " + status);
            h.assertTrue(second.resultSummary().contains("rejected"), second.resultSummary());
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(
                            c.inventory(),
                            dev.friendai.task.inventory.ItemMatcher.parse("minecraft:trial_key")
                                    .orElseThrow()),
                    1,
                    "the rejected second key is not consumed");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aChangedVaultFailsBeforeUsingTheKey(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos vault = new BlockPos(8, 2, 8);
        h.setBlock(vault, Blocks.VAULT);
        GameTestSupport.onlinePlayer(h, "vault-change-owner", 6, 2, 8, true);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 5);
        c.inventory().addItem(new ItemStack(Items.TRIAL_KEY, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.OpenVaultTask(h.absolutePos(vault));
        task.start(context);
        h.setBlock(vault, Blocks.AIR);
        h.assertTrue(task.tick(context) == TaskStatus.FAILED, "changed vault must fail");
        h.assertTrue(task.resultSummary().contains("no vault"), task.resultSummary());
        h.assertValueEqual(
                dev.friendai.task.inventory.InventoryOps.count(
                        c.inventory(),
                        dev.friendai.task.inventory.ItemMatcher.parse("minecraft:trial_key")
                                .orElseThrow()),
                1,
                "a changed vault consumes no key");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void villageDefenseRefusesWithoutAnActiveRaid(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        TaskContext context = new TaskContext(c, h.getLevel());
        var task =
                new dev.friendai.features.combat.minecraft.task.DefendVillageTask(h.absolutePos(new BlockPos(8, 2, 8)));
        task.start(context);
        h.succeedWhen(() -> {
            TaskStatus status = task.tick(context);
            if (status == TaskStatus.RUNNING) return;
            h.assertTrue(status == TaskStatus.FAILED, "status " + status);
            h.assertTrue(task.resultSummary().contains("no active raid"), task.resultSummary());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aProtectedBeaconIsRefusedWithoutSpendingPayment(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos beacon = new BlockPos(8, 2, 8);
        h.setBlock(beacon, Blocks.BEACON);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 5);
        c.inventory().addItem(new ItemStack(Items.IRON_INGOT, 1));
        BlockPos target = h.absolutePos(beacon);
        c.hands().overrideProtection(target::equals);
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.ConfigureBeaconTask(target, "speed");
        task.start(context);
        h.succeedWhen(() -> {
            TaskStatus status = task.tick(context);
            if (status == TaskStatus.RUNNING) return;
            h.assertTrue(status == TaskStatus.FAILED, "status " + status);
            h.assertTrue(task.resultSummary().contains("protected"), task.resultSummary());
            h.assertValueEqual(
                    dev.friendai.task.inventory.InventoryOps.count(
                            c.inventory(),
                            dev.friendai.task.inventory.ItemMatcher.parse("minecraft:iron_ingot")
                                    .orElseThrow()),
                    1,
                    "a protected beacon spends no payment");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void approachReachesBlock(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(10, 2, 2));
        Approach approach = new Approach(target);
        TaskContext context = new TaskContext(c, h.getLevel());
        h.succeedWhen(() -> {
            Approach.State state = approach.tick(context);
            h.assertTrue(state == Approach.State.IN_REACH, "state was " + state);
            double distance = c.getEyePosition().distanceTo(Vec3.atCenterOf(target));
            h.assertTrue(distance <= Approach.REACH, "eye distance was " + distance);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void approachReportsUnreachable(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos targetRel = new BlockPos(10, 2, 10);
        for (int dx = -5; dx <= 5; dx++) {
            for (int dy = -5; dy <= 5; dy++) {
                for (int dz = -5; dz <= 5; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) {
                        continue;
                    }
                    h.setBlock(targetRel.offset(dx, dy, dz), Blocks.BEDROCK);
                }
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(targetRel);
        Approach approach = new Approach(target);
        TaskContext context = new TaskContext(c, h.getLevel());
        h.succeedWhen(() -> {
            Approach.State state = approach.tick(context);
            h.assertTrue(state == Approach.State.UNREACHABLE, "state was " + state);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void handsReturnLeftoverAndStayEmpty(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        BlockPos against = h.absolutePos(new BlockPos(5, 1, 5));
        InteractionResult result = c.hands().place(new ItemStack(Items.MOSSY_COBBLESTONE, 3), against, Direction.UP);
        h.assertTrue(result.consumesAction(), "placement result was " + result);
        h.assertTrue(h.getBlockState(new BlockPos(5, 2, 5)).is(Blocks.MOSSY_COBBLESTONE), "block must be placed");
        h.assertTrue(
                c.inventory().countItem(Items.MOSSY_COBBLESTONE) == 2,
                "leftover was " + c.inventory().countItem(Items.MOSSY_COBBLESTONE));
        h.assertTrue(c.hands().player().getInventory().isEmpty(), "the fake player inventory must be empty");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void handsPlaceOnOccupiedReturnsEverything(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(5, 2, 5, Blocks.STONE_BRICKS);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        BlockPos against = h.absolutePos(new BlockPos(5, 1, 5));
        InteractionResult result = c.hands().place(new ItemStack(Items.CRACKED_STONE_BRICKS), against, Direction.UP);
        h.assertTrue(!result.consumesAction(), "placement result was " + result);
        h.assertTrue(
                c.inventory().countItem(Items.CRACKED_STONE_BRICKS) == 1,
                "item must come back, have " + c.inventory().countItem(Items.CRACKED_STONE_BRICKS));
        h.assertTrue(c.hands().player().getInventory().isEmpty(), "the fake player inventory must be empty");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void fillsAnEmptyCauldronWithAWaterBucket(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos cauldron = h.absolutePos(new BlockPos(8, 2, 8));
        h.setBlock(new BlockPos(8, 2, 8), Blocks.CAULDRON);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 5);
        c.inventory().addItem(new ItemStack(Items.WATER_BUCKET, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task =
                new dev.friendai.features.interaction.minecraft.task.CauldronTask(cauldron, "minecraft:water_bucket");
        h.runAfterDelay(40, () -> {
            task.start(context);
            h.succeedWhen(() -> {
                TaskStatus status = task.tick(context);
                h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
                h.assertTrue(h.getBlockState(new BlockPos(8, 2, 8)).is(Blocks.WATER_CAULDRON), "cauldron holds water");
                h.assertValueEqual(c.inventory().countItem(Items.WATER_BUCKET), 0, "the water was poured out");
                h.assertValueEqual(c.inventory().countItem(Items.BUCKET), 1, "the empty bucket came back");
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void aGlassBottleFillsFromAWaterCauldron(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos cauldron = h.absolutePos(new BlockPos(8, 2, 8));
        h.setBlock(new BlockPos(8, 2, 8), Blocks.WATER_CAULDRON);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 5);
        c.inventory().addItem(new ItemStack(Items.GLASS_BOTTLE, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task =
                new dev.friendai.features.interaction.minecraft.task.CauldronTask(cauldron, "minecraft:glass_bottle");
        h.runAfterDelay(40, () -> {
            task.start(context);
            h.succeedWhen(() -> {
                TaskStatus status = task.tick(context);
                h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
                h.assertValueEqual(c.inventory().countItem(Items.GLASS_BOTTLE), 0, "the bottle was filled");
                h.assertValueEqual(c.inventory().countItem(Items.POTION), 1, "a water bottle came back");
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void aMissingCauldronItemFailsCleanly(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos cauldron = h.absolutePos(new BlockPos(8, 2, 8));
        h.setBlock(new BlockPos(8, 2, 8), Blocks.WATER_CAULDRON);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 5);
        TaskContext context = new TaskContext(c, h.getLevel());
        var task =
                new dev.friendai.features.interaction.minecraft.task.CauldronTask(cauldron, "minecraft:glass_bottle");
        h.runAfterDelay(40, () -> {
            task.start(context);
            h.succeedWhen(() -> {
                TaskStatus status = task.tick(context);
                h.assertTrue(status == TaskStatus.FAILED, "status " + status);
                h.assertTrue(task.resultSummary().contains("don't have"), task.resultSummary());
                h.assertTrue(h.getBlockState(new BlockPos(8, 2, 8)).is(Blocks.WATER_CAULDRON), "cauldron untouched");
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void readsCarriedNavigationItemsIntoBoundedFacts(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 5, 2, 5);
        c.inventory().addItem(new ItemStack(Items.COMPASS, 1));
        c.inventory().addItem(new ItemStack(Items.CLOCK, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        var compass = new dev.friendai.features.navigation.minecraft.task.ReadNavigationItemTask("compass");
        compass.start(context);
        h.assertTrue(compass.tick(context) == TaskStatus.SUCCESS, compass.resultSummary());
        h.assertTrue(compass.resultSummary().contains("world spawn"), compass.resultSummary());
        var clock = new dev.friendai.features.navigation.minecraft.task.ReadNavigationItemTask("clock");
        clock.start(context);
        h.assertTrue(clock.tick(context) == TaskStatus.SUCCESS, clock.resultSummary());
        h.assertTrue(clock.resultSummary().contains("clock shows"), clock.resultSummary());
        var missing = new dev.friendai.features.navigation.minecraft.task.ReadNavigationItemTask("spyglass");
        missing.start(context);
        h.assertTrue(missing.tick(context) == TaskStatus.FAILED, "missing spyglass fails cleanly");
        h.assertTrue(missing.resultSummary().contains("don't have"), missing.resultSummary());
        ItemStack map = net.minecraft.world.item.MapItem.create(h.getLevel(), 10, 20, (byte) 1, false, false);
        c.inventory().addItem(map);
        var mapTask = new dev.friendai.features.navigation.minecraft.task.ReadNavigationItemTask("filled_map");
        mapTask.start(context);
        h.assertTrue(mapTask.tick(context) == TaskStatus.SUCCESS, mapTask.resultSummary());
        h.assertTrue(mapTask.resultSummary().contains("centered at "), mapTask.resultSummary());
        h.assertTrue(mapTask.resultSummary().contains("scale 1:2"), mapTask.resultSummary());
        h.assertTrue(mapTask.resultSummary().contains("this dimension"), mapTask.resultSummary());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void chargesARespawnAnchorWithGlowstone(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos anchor = h.absolutePos(new BlockPos(8, 2, 8));
        h.setBlock(new BlockPos(8, 2, 8), Blocks.RESPAWN_ANCHOR);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 5);
        c.inventory().addItem(new ItemStack(Items.GLOWSTONE, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.survival.minecraft.task.ChargeRespawnAnchorTask(anchor);
        h.runAfterDelay(40, () -> {
            task.start(context);
            h.succeedWhen(() -> {
                TaskStatus status = task.tick(context);
                h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
                h.assertValueEqual(
                        h.getBlockState(new BlockPos(8, 2, 8)).getValue(RespawnAnchorBlock.CHARGE),
                        1,
                        "one glowstone charges the anchor once");
                h.assertValueEqual(c.inventory().countItem(Items.GLOWSTONE), 0, "the glowstone was spent");
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void placesAnEndCrystalOnObsidian(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos support = h.absolutePos(new BlockPos(8, 2, 8));
        h.setBlock(new BlockPos(8, 2, 8), Blocks.OBSIDIAN);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 5);
        c.inventory().addItem(new ItemStack(Items.END_CRYSTAL, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.PlaceEndCrystalTask(support);
        h.runAfterDelay(40, () -> {
            task.start(context);
            h.succeedWhen(() -> {
                TaskStatus status = task.tick(context);
                h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
                h.assertValueEqual(c.inventory().countItem(Items.END_CRYSTAL), 0, "the crystal was placed");
                h.assertTrue(
                        !h.getLevel()
                                .getEntitiesOfClass(
                                        net.minecraft.world.entity.boss.enderdragon.EndCrystal.class,
                                        new net.minecraft.world.phys.AABB(
                                                support.getX(),
                                                support.getY() + 1,
                                                support.getZ(),
                                                support.getX() + 1,
                                                support.getY() + 3,
                                                support.getZ() + 1))
                                .isEmpty(),
                        "a real End crystal entity stands on the support");
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aLitBeaconGrantsItsEffectsToTheCompanionInRange(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos beacon = new BlockPos(8, 2, 8);
        for (int x = 7; x <= 9; x++) {
            for (int z = 7; z <= 9; z++) h.setBlock(new BlockPos(x, 1, z), Blocks.IRON_BLOCK);
        }
        h.setBlock(beacon, Blocks.BEACON);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 5);
        c.inventory().addItem(new ItemStack(Items.IRON_INGOT, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.ConfigureBeaconTask(
                h.absolutePos(beacon), "speed");
        h.runAfterDelay(60, () -> {
            task.start(context);
            h.succeedWhen(() -> {
                TaskStatus status = task.tick(context);
                if (status == TaskStatus.RUNNING) {
                    h.assertTrue(false, "waiting for beacon configuration");
                }
                h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
                c.areaEffectMirror().tick();
                c.areaEffectMirror().tick();
                c.areaEffectMirror().tick();
                h.assertTrue(
                        c.hasEffect(net.minecraft.world.effect.MobEffects.SPEED),
                        "a companion in range receives the beacon's speed");
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void curesAZombieVillagerWithWeaknessAndAGoldenApple(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 3);
        net.minecraft.world.entity.monster.zombie.ZombieVillager villager =
                h.spawn(EntityTypes.ZOMBIE_VILLAGER, 6, 2, 5);
        c.inventory()
                .addItem(net.minecraft.world.item.alchemy.PotionContents.createItemStack(
                        Items.SPLASH_POTION, net.minecraft.world.item.alchemy.Potions.WEAKNESS));
        c.inventory().addItem(new ItemStack(Items.GOLDEN_APPLE, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.trading.minecraft.task.CureVillagerTask();
        task.start(context);
        h.succeedWhen(() -> {
            TaskStatus status = task.tick(context);
            h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
            h.assertTrue(villager.isConverting(), "the zombie villager started converting");
            h.assertValueEqual(c.inventory().countItem(Items.GOLDEN_APPLE), 0, "the golden apple was consumed");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void brushingRefusesAProtectedTargetAndAMissingBrush(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos suspicious = h.absolutePos(new BlockPos(8, 2, 8));
        h.setBlock(new BlockPos(8, 2, 8), Blocks.SUSPICIOUS_SAND);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 5);
        c.hands().overrideProtection(suspicious::equals);
        TaskContext context = new TaskContext(c, h.getLevel());
        var protectedTask = new dev.friendai.features.interaction.minecraft.task.BrushBlockTask(suspicious);
        protectedTask.start(context);
        h.assertTrue(protectedTask.tick(context) == TaskStatus.FAILED, protectedTask.resultSummary());
        h.assertTrue(protectedTask.resultSummary().contains("protected"), protectedTask.resultSummary());
        h.assertTrue(
                h.getBlockState(new BlockPos(8, 2, 8)).is(Blocks.SUSPICIOUS_SAND),
                "a protected suspicious block is untouched");
        c.hands().overrideProtection(pos -> false);
        var missing = new dev.friendai.features.interaction.minecraft.task.BrushBlockTask(suspicious);
        missing.start(context);
        h.runAfterDelay(
                40,
                () -> h.succeedWhen(() -> {
                    TaskStatus status = missing.tick(context);
                    if (status == TaskStatus.RUNNING) {
                        h.assertTrue(false, "waiting for approach");
                    }
                    h.assertTrue(status == TaskStatus.FAILED, "status " + status);
                    h.assertTrue(missing.resultSummary().contains("don't have"), missing.resultSummary());
                }));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void brushesASuspiciousSandBlock(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos suspicious = h.absolutePos(new BlockPos(8, 2, 8));
        h.setBlock(new BlockPos(8, 2, 8), Blocks.SUSPICIOUS_SAND);
        var blockEntity = h.getLevel().getBlockEntity(suspicious);
        if (blockEntity instanceof net.minecraft.world.level.block.entity.BrushableBlockEntity brushable) {
            brushable.setLootTable(
                    net.minecraft.resources.ResourceKey.create(
                            net.minecraft.core.registries.Registries.LOOT_TABLE,
                            net.minecraft.resources.Identifier.fromNamespaceAndPath(
                                    "friendai-gametest", "test_archaeology")),
                    0L);
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 5);
        c.inventory().addItem(new ItemStack(Items.BRUSH, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.BrushBlockTask(suspicious);
        h.runAfterDelay(40, () -> {
            task.start(context);
            h.succeedWhen(() -> {
                TaskStatus status = task.tick(context);
                h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
                h.assertTrue(
                        h.getBlockState(new BlockPos(8, 2, 8)).is(Blocks.SAND),
                        "brushed suspicious sand turns into ordinary sand");
                h.assertValueEqual(c.inventory().countItem(Items.EMERALD), 1, "the uncovered emerald was collected");
                boolean worn = c.inventory().countItem(Items.BRUSH) == 0;
                for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
                    ItemStack brush = c.inventory().getItem(slot);
                    worn |= brush.is(Items.BRUSH) && brush.getDamageValue() > 0;
                }
                h.assertTrue(worn, "the brush wore by one point");
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void emptiesADecoratedPot(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos pot = h.absolutePos(new BlockPos(8, 2, 8));
        h.setBlock(new BlockPos(8, 2, 8), Blocks.DECORATED_POT);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 5);
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.EmptyDecoratedPotTask(pot);
        h.runAfterDelay(40, () -> {
            h.assertTrue(
                    h.getBlockState(new BlockPos(8, 2, 8)).is(Blocks.DECORATED_POT),
                    "setup pot: " + h.getBlockState(new BlockPos(8, 2, 8)));
            task.start(context);
            h.succeedWhen(() -> {
                TaskStatus status = task.tick(context);
                h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
                h.assertTrue(
                        h.getBlockState(new BlockPos(8, 2, 8)).isAir(), "the decorated pot was broken and emptied");
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void wearsACarriedTurtleHelmetForADive(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.TURTLE_HELMET, 1));
        dev.friendai.world.equipment.Equipment.equipDivingHelmet(c);
        h.assertTrue(
                c.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD).is(Items.TURTLE_HELMET),
                "the turtle helmet is worn");
        h.assertValueEqual(c.inventory().countItem(Items.TURTLE_HELMET), 0, "the helmet left the bag");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void activeConduitGivesConduitPowerInWaterWithinRange(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 6; x <= 10; x++) {
            for (int y = 2; y <= 6; y++) {
                for (int z = 6; z <= 10; z++) {
                    boolean shell = Math.max(Math.abs(x - 8), Math.max(Math.abs(y - 4), Math.abs(z - 8))) == 2;
                    h.setBlock(new BlockPos(x, y, z), shell ? Blocks.PRISMARINE : Blocks.WATER);
                }
            }
        }
        h.setBlock(
                new BlockPos(8, 4, 8),
                Blocks.CONDUIT
                        .defaultBlockState()
                        .setValue(net.minecraft.world.level.block.ConduitBlock.WATERLOGGED, true));
        h.setBlock(new BlockPos(4, 2, 8), Blocks.WATER);
        h.setBlock(new BlockPos(4, 3, 8), Blocks.WATER);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 8);
        h.succeedWhen(() -> {
            var conduit = h.getLevel().getBlockEntity(h.absolutePos(new BlockPos(8, 4, 8)));
            h.assertTrue(
                    conduit instanceof net.minecraft.world.level.block.entity.ConduitBlockEntity entity
                            && entity.isActive(),
                    "the framed conduit is active");
            h.assertTrue(
                    c.hasEffect(net.minecraft.world.effect.MobEffects.CONDUIT_POWER),
                    "the companion in water receives conduit power");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1600)
    public void minesASubmergedStoneBlockWithoutSealingBlocks(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 4; x <= 6; x++) {
            for (int z = 4; z <= 6; z++) {
                for (int y = 2; y <= 4; y++) h.setBlock(new BlockPos(x, y, z), Blocks.WATER);
            }
        }
        h.setBlock(new BlockPos(5, 2, 5), Blocks.STONE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 5, 4, 5);
        c.inventory().addItem(new ItemStack(Items.DIAMOND_PICKAXE, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        BlockPos target = h.absolutePos(new BlockPos(5, 2, 5));
        var task = new dev.friendai.features.mining.minecraft.task.MineBlockAtTask(target, false, 1, true);
        task.start(context);
        h.succeedWhen(() -> {
            task.tick(context);
            h.assertFalse(h.getBlockState(new BlockPos(5, 2, 5)).is(Blocks.STONE), "the submerged stone was mined");
            h.assertValueEqual(
                    c.inventory().countItem(Items.COBBLESTONE), 1, "the cobblestone drop was collected underwater");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void fillsAGlassBottleFromAWaterSource(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(new BlockPos(8, 2, 8), Blocks.WATER);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 5);
        c.inventory().addItem(new ItemStack(Items.GLASS_BOTTLE, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.interaction.minecraft.task.FillBottleTask(
                h.absolutePos(new BlockPos(8, 2, 8)));
        h.runAfterDelay(40, () -> {
            task.start(context);
            h.succeedWhen(() -> {
                TaskStatus status = task.tick(context);
                h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
                h.assertValueEqual(c.inventory().countItem(Items.GLASS_BOTTLE), 0, "bottle used");
                h.assertValueEqual(c.inventory().countItem(Items.POTION), 1, "water bottle gained");
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void disablesAMonsterSpawnerWithAPickaxe(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos spawner = h.absolutePos(new BlockPos(8, 2, 8));
        h.setBlock(new BlockPos(8, 2, 8), Blocks.SPAWNER);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 5);
        c.inventory().addItem(new ItemStack(Items.DIAMOND_PICKAXE, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.combat.minecraft.task.HandleSpawnerTask(
                dev.friendai.features.combat.minecraft.task.HandleSpawnerTask.Mode.DISABLE, spawner);
        h.runAfterDelay(40, () -> {
            task.start(context);
            h.succeedWhen(() -> {
                TaskStatus status = task.tick(context);
                if (status == TaskStatus.RUNNING) {
                    h.assertTrue(false, "waiting for the spawner to be disabled");
                }
                h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
                h.assertFalse(h.getBlockState(new BlockPos(8, 2, 8)).is(Blocks.SPAWNER), "the spawner is gone");
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aProtectedSpawnerIsRefused(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos spawner = h.absolutePos(new BlockPos(8, 2, 8));
        h.setBlock(new BlockPos(8, 2, 8), Blocks.SPAWNER);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 5);
        c.inventory().addItem(new ItemStack(Items.DIAMOND_PICKAXE, 1));
        c.hands().overrideProtection(spawner::equals);
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.combat.minecraft.task.HandleSpawnerTask(
                dev.friendai.features.combat.minecraft.task.HandleSpawnerTask.Mode.DISABLE, spawner);
        task.start(context);
        h.assertTrue(task.tick(context) == TaskStatus.FAILED, task.resultSummary());
        h.assertTrue(task.resultSummary().contains("protected"), task.resultSummary());
        h.assertTrue(h.getBlockState(new BlockPos(8, 2, 8)).is(Blocks.SPAWNER), "the spawner is untouched");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void lightsAroundASpawnerAndSaysLightDoesNotDisableIt(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 4; x <= 10; x++) {
            for (int z = 4; z <= 10; z++) {
                h.setBlock(new BlockPos(x, 5, z), Blocks.STONE);
            }
        }
        BlockPos spawner = h.absolutePos(new BlockPos(7, 2, 7));
        h.setBlock(new BlockPos(7, 2, 7), Blocks.SPAWNER);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 5, 2, 5);
        c.inventory().addItem(new ItemStack(Items.TORCH, 12));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.combat.minecraft.task.HandleSpawnerTask(
                dev.friendai.features.combat.minecraft.task.HandleSpawnerTask.Mode.LIGHT, spawner);
        h.runAfterDelay(80, () -> {
            task.start(context);
            h.succeedWhen(() -> {
                TaskStatus status = task.tick(context);
                if (status == TaskStatus.RUNNING) {
                    h.assertTrue(false, "waiting for torches around the spawner");
                }
                h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
                h.assertTrue(
                        task.resultSummary().contains("does not disable"),
                        "the report says light does not disable the spawner: " + task.resultSummary());
                h.assertTrue(
                        h.getBlockState(new BlockPos(7, 2, 7)).is(Blocks.SPAWNER), "the spawner itself is still there");
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void steersASaddledPigAlongARoute(GameTestHelper h) {
        int floor = 274;
        GameTestSupport.platformAt(h, floor, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 8);
        var pig = h.spawn(EntityTypes.PIG, 4, floor + 1, 8);
        pig.setItemSlot(net.minecraft.world.entity.EquipmentSlot.SADDLE, new ItemStack(Items.SADDLE));
        Vec3 destination = h.absoluteVec(new Vec3(12.5, floor + 1, 8.5));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.animals.minecraft.task.RideMountTask(destination, EntityTypes.PIG);
        task.start(context);
        h.succeedWhen(() -> {
            TaskStatus status = task.tick(context);
            h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
            h.assertTrue(c.getVehicle() == null, "dismounted after arriving");
            h.assertTrue(pig.getX() > destination.x - 4.0, "pig moved along the route, x=" + pig.getX());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void glidesAMultiWaypointRouteWithBoundedBoosts(GameTestHelper h) {
        int floor = 272;
        GameTestSupport.platformAt(h, floor, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 10, 8);
        c.setPos(h.absoluteVec(new Vec3(2.5, floor + 10, 8.5)));
        c.inventory().addItem(new ItemStack(Items.ELYTRA));
        c.inventory().addItem(new ItemStack(Items.FIREWORK_ROCKET, 4));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.navigation.minecraft.task.GlideToTask(
                java.util.List.of(
                        h.absoluteVec(new Vec3(6.5, floor + 8, 8.5)), h.absoluteVec(new Vec3(12.5, floor + 1, 8.5))),
                3);
        task.start(context);
        h.succeedWhen(() -> {
            TaskStatus status = task.tick(context);
            h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
            int left = c.inventory().countItem(Items.FIREWORK_ROCKET);
            h.assertTrue(left < 4 && left >= 1, "between one and three rockets spent: left=" + left);
            h.assertTrue(c.onGround(), "landed at the route end");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void buildsAndOperatesALeverDrivenPiston(GameTestHelper h) {
        int floor = 264;
        GameTestSupport.platformAt(h, floor, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, floor + 1, 8);
        c.inventory().addItem(new ItemStack(Items.PISTON));
        c.inventory().addItem(new ItemStack(Items.LEVER));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE));
        BlockPos anchor = h.absolutePos(new BlockPos(8, floor + 1, 8));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.construction.minecraft.task.RedstoneMechanismTask(
                dev.friendai.features.construction.RedstoneMechanism.Kind.PISTON, anchor, Direction.EAST);
        task.start(context);
        h.succeedWhen(() -> {
            TaskStatus status = task.tick(context);
            h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
            var state = h.getLevel().getBlockState(anchor);
            h.assertTrue(
                    state.is(Blocks.PISTON)
                            && state.getValue(net.minecraft.world.level.block.piston.PistonBaseBlock.EXTENDED),
                    "piston should be extended: " + state);
            h.assertTrue(
                    h.getLevel()
                            .getBlockState(anchor.relative(Direction.EAST, 2))
                            .is(Blocks.COBBLESTONE),
                    "the pushed block moved two cells east");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void buildsAndFiresALeverDrivenDispenser(GameTestHelper h) {
        int floor = 262;
        GameTestSupport.platformAt(h, floor, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, floor + 1, 8);
        c.inventory().addItem(new ItemStack(Items.DISPENSER));
        c.inventory().addItem(new ItemStack(Items.LEVER));
        c.inventory().addItem(new ItemStack(Items.ARROW));
        BlockPos anchor = h.absolutePos(new BlockPos(8, floor + 1, 8));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.construction.minecraft.task.RedstoneMechanismTask(
                dev.friendai.features.construction.RedstoneMechanism.Kind.DISPENSER, anchor, Direction.EAST);
        task.start(context);
        h.succeedWhen(() -> {
            TaskStatus status = task.tick(context);
            h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
            h.assertTrue(h.getLevel().getBlockState(anchor).is(Blocks.DISPENSER), "dispenser placed");
            var dispenser = dev.friendai.task.interact.ContainerAccess.at(h.getLevel(), anchor)
                    .orElseThrow();
            h.assertValueEqual(dispenser.isEmpty(), true, "the dispenser fired its arrow");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void buildsAHopperThatMovesAnItemIntoTheChestBelow(GameTestHelper h) {
        int floor = 260;
        GameTestSupport.platformAt(h, floor, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 5, floor + 1, 8);
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE));
        c.inventory().addItem(new ItemStack(Items.CHEST));
        c.inventory().addItem(new ItemStack(Items.HOPPER));
        BlockPos anchor = h.absolutePos(new BlockPos(8, floor + 2, 8));
        TaskContext context = new TaskContext(c, h.getLevel());
        var task = new dev.friendai.features.construction.minecraft.task.RedstoneMechanismTask(
                dev.friendai.features.construction.RedstoneMechanism.Kind.HOPPER, anchor, Direction.EAST);
        task.start(context);
        h.succeedWhen(() -> {
            TaskStatus status = task.tick(context);
            h.assertTrue(status == TaskStatus.SUCCESS, "status " + status + ": " + task.resultSummary());
            h.assertTrue(h.getLevel().getBlockState(anchor).is(Blocks.HOPPER), "hopper placed");
            h.assertTrue(h.getLevel().getBlockState(anchor.below()).is(Blocks.CHEST), "chest placed below");
            var chest = dev.friendai.task.interact.ContainerAccess.at(h.getLevel(), anchor.below())
                    .orElseThrow();
            h.assertTrue(!chest.isEmpty(), "the chest received the item");
        });
    }
}
