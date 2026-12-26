package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.navigation.minecraft.task.GoToTask;
import dev.friendai.features.navigation.minecraft.task.NavigationCheckpoints;
import dev.friendai.features.navigation.minecraft.task.RideVehicleTask;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskState;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Player-like boat handling: launch, river crossing around an island, dock, retrieve, checkpoint, stop, passenger. */
public class BoatTests {
    private static final ItemMatcher OAK_BOAT =
            ItemMatcher.parse("minecraft:oak_boat").orElseThrow();

    private static final class Outcome implements TaskEventSink {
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

    private static void waterArena(GameTestHelper h, boolean withIsland) {
        GameTestSupport.platform(h, 16);
        for (int x = 0; x <= 12; x++) {
            for (int z = 0; z <= 11; z++) {
                h.setBlock(x, 2, z, Blocks.STONE);
                h.setBlock(x, 3, z, Blocks.STONE);
            }
        }
        for (int x = 2; x <= 10; x++) {
            for (int z = 2; z <= 9; z++) {
                h.setBlock(x, 2, z, Blocks.WATER);
                h.setBlock(x, 3, z, Blocks.WATER);
            }
        }
        if (withIsland) {
            for (int x = 5; x <= 6; x++) {
                for (int z = 5; z <= 6; z++) {
                    h.setBlock(x, 2, z, Blocks.STONE);
                    h.setBlock(x, 3, z, Blocks.STONE);
                }
            }
        }
    }

    /** A wide river with a far bank extending well beyond the river for an ordinary go_to destination. */
    private static void goToRiverArena(GameTestHelper h, boolean landing) {
        GameTestSupport.platform(h, 16);
        for (int x = 0; x <= 15; x++) {
            for (int z = 0; z <= 11; z++) {
                h.setBlock(x, 2, z, Blocks.AIR);
                h.setBlock(x, 3, z, Blocks.AIR);
                h.setBlock(x, 4, z, Blocks.AIR);
                h.setBlock(x, 5, z, Blocks.AIR);
            }
        }
        for (int x = 0; x <= 15; x++) {
            for (int z = 0; z <= 11; z++) {
                if (x <= 1 || (landing && x >= 11) || (!landing && x >= 14)) {
                    h.setBlock(x, 2, z, Blocks.STONE);
                    h.setBlock(x, 3, z, Blocks.STONE);
                }
            }
        }
        int waterRight = landing ? 10 : 12;
        for (int x = 2; x <= waterRight; x++) {
            for (int z = 2; z <= 9; z++) {
                h.setBlock(x, 2, z, Blocks.WATER);
                h.setBlock(x, 3, z, Blocks.WATER);
            }
        }
    }

    private static CompanionEntity boatOwner(GameTestHelper h, int x, int z) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, x, 4, z);
        c.setPos(h.absoluteVec(new Vec3(x + 0.5, 4.0, z + 0.5)));
        c.inventory().addItem(new ItemStack(Items.OAK_BOAT));
        return c;
    }

    private static RideVehicleTask task(GameTestHelper h, Vec3 destination, RideVehicleTask.Role role) {
        return new RideVehicleTask(h.absoluteVec(destination), RideVehicleTask.Kind.BOAT, role);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void launchesRowsAroundIslandDocksAndRetrievesTheBoat(GameTestHelper h) {
        waterArena(h, true);
        CompanionEntity c = boatOwner(h, 1, 5);
        Vec3 destination = new Vec3(10.5, 4.0, 6.5);
        RideVehicleTask task = task(h, destination, RideVehicleTask.Role.HELM);
        Outcome out = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 180, () -> false);
        runner.setEventSink(out);
        runner.start(task, "ride_to");
        TaskTrace.of(h, runner, c).succeedWhen(() -> {
            runner.tick();
            h.assertTrue(out.status != null, "still boating: " + task.resultSummary());
            h.assertTrue(out.status == TaskStatus.SUCCESS, "boat trip failed: " + out.summary);
            h.assertTrue(out.summary.contains("arrived by"), out.summary);
            h.assertTrue(out.summary.contains("retrieved"), out.summary);
            h.assertValueEqual(InventoryOps.count(c.inventory(), OAK_BOAT), 1, "boat item came back once");
            h.assertTrue(!c.isInWater() && !c.isInLava() && !c.isOnFire(), "companion stepped onto the east bank");
            h.assertTrue(
                    c.position().distanceTo(h.absoluteVec(destination)) <= 4.0,
                    "companion landed on the bank at the dock, at " + h.relativePos(c.blockPosition()));
            h.assertTrue(
                    h.getLevel().getBlockState(c.blockPosition().below()).isSolid(), "companion stands on solid bank");
            AbstractBoat leftover = h
                    .getLevel()
                    .getEntitiesOfClass(
                            AbstractBoat.class,
                            new AABB(h.absoluteVec(destination), h.absoluteVec(destination)).inflate(4.0),
                            boat -> boat.isAlive() && !boat.isRemoved())
                    .stream()
                    .findFirst()
                    .orElse(null);
            h.assertTrue(leftover == null, "the retrieved boat was broken and picked up");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void retrievesOnlyTheBrokenBoatsDropAndLeavesAnUnrelatedOne(GameTestHelper h) {
        waterArena(h, true);
        CompanionEntity c = boatOwner(h, 1, 5);
        // A boat item that was already lying on the landing bank: it is not the drop of the broken boat.
        var unrelated = h.spawnItem(Items.OAK_BOAT, 12.5f, 4.0f, 7.5f);
        Vec3 destination = new Vec3(10.5, 4.0, 6.5);
        RideVehicleTask task = task(h, destination, RideVehicleTask.Role.HELM);
        Outcome out = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 180, () -> false);
        runner.setEventSink(out);
        runner.start(task, "ride_to");
        TaskTrace.of(h, runner, c).succeedWhen(() -> {
            runner.tick();
            h.assertTrue(out.status != null, "still boating: " + task.resultSummary());
            h.assertTrue(out.status == TaskStatus.SUCCESS, "boat trip failed: " + out.summary);
            h.assertTrue(out.summary.contains("retrieved"), out.summary);
            h.assertValueEqual(InventoryOps.count(c.inventory(), OAK_BOAT), 1, "the broken boat came back once");
            h.assertTrue(unrelated.isAlive() && !unrelated.isRemoved(), "an unrelated boat item was picked up");
            h.assertValueEqual(unrelated.getItem().getCount(), 1, "the unrelated drop stays on the ground");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void resumesBoatJourneyFromCheckpoint(GameTestHelper h) {
        waterArena(h, true);
        CompanionEntity c = boatOwner(h, 1, 5);
        Vec3 destination = new Vec3(10.5, 4.0, 6.5);
        TaskContext context = new TaskContext(c, h.getLevel());
        RideVehicleTask first = task(h, destination, RideVehicleTask.Role.HELM);
        first.start(context);
        RideVehicleTask[] active = {first};
        Vec3 start = c.position();
        boolean[] reloaded = {false};
        TaskStatus[] finalStatus = {null};
        String[] finalSummary = {""};
        h.succeedWhen(() -> {
            if (!reloaded[0]) {
                TaskStatus status = active[0].tick(context);
                h.assertTrue(
                        status == TaskStatus.RUNNING, "boat ended before checkpoint: " + active[0].resultSummary());
                if (c.getVehicle() instanceof AbstractBoat && c.position().distanceTo(start) > 1.5) {
                    String saved = active[0].saveData();
                    h.assertTrue(saved != null, "a moving boat has a checkpoint");
                    RideVehicleTask restored =
                            (RideVehicleTask) NavigationCheckpoints.rideTo(new TaskState("ride_to", saved), context)
                                    .orElseThrow();
                    restored.start(context);
                    active[0] = restored;
                    reloaded[0] = true;
                }
                h.assertTrue(reloaded[0], "the boat never started moving with a checkpoint");
                return;
            }
            TaskStatus status = active[0].tick(context);
            if (status != TaskStatus.RUNNING) {
                finalStatus[0] = status;
                finalSummary[0] = active[0].resultSummary();
            }
            h.assertTrue(finalStatus[0] != null, "restored boat still running: " + active[0].resultSummary());
            h.assertTrue(finalStatus[0] == TaskStatus.SUCCESS, "restored boat failed: " + finalSummary[0]);
            h.assertValueEqual(InventoryOps.count(c.inventory(), OAK_BOAT), 1, "boat retrieved once after resume");
            h.assertTrue(c.getVehicle() == null, "companion disembarked after resumed dock");
            h.assertTrue(!c.isInWater() && !c.isInLava(), "companion landed safely");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void stopReleasesControlAndBoatCoastsToRest(GameTestHelper h) {
        waterArena(h, false);
        CompanionEntity c = boatOwner(h, 1, 4);
        TaskContext context = new TaskContext(c, h.getLevel());
        RideVehicleTask task = task(h, new Vec3(10.5, 4.0, 4.5), RideVehicleTask.Role.HELM);
        task.start(context);
        int[] stage = {0};
        int[] waited = {0};
        AbstractBoat[] boatRef = {null};
        double[] speedAtStop = {0.0};
        h.succeedWhen(() -> {
            if (stage[0] == 0) {
                TaskStatus status = task.tick(context);
                h.assertTrue(status == TaskStatus.RUNNING, "boat ended before stopping: " + task.resultSummary());
                if (c.getVehicle() instanceof AbstractBoat boat
                        && boat.getDeltaMovement().horizontalDistanceSqr() > 0.01) {
                    boatRef[0] = boat;
                    speedAtStop[0] = boat.getDeltaMovement().horizontalDistance();
                    task.stop(context);
                    stage[0] = 1;
                }
            }
            h.assertTrue(stage[0] >= 1, "boat never reached rowing speed");
            if (stage[0] == 1) {
                h.assertTrue(boatRef[0] != null && boatRef[0].isAlive(), "the coasting boat stays in the world");
                double speed = boatRef[0].getDeltaMovement().horizontalDistance();
                if (speed < 0.02) {
                    h.assertTrue(speedAtStop[0] > 0.1, "it was actually moving before stop");
                    h.assertTrue(!c.isInLava() && !c.isOnFire(), "stopping keeps the companion safe");
                    h.assertTrue(
                            c.getVehicle() == null || c.getVehicle() == boatRef[0],
                            "stopping leaves the companion either on a safe bank or in the boat");
                    if (c.getVehicle() == null) h.assertTrue(!c.isInWater(), "a disembarked companion is on land");
                    stage[0] = 2;
                }
                h.assertTrue(++waited[0] < 120, "the boat never coasted to rest, speed=" + speed);
            }
            h.assertTrue(stage[0] == 2, "still coasting");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void passengerTakesFreeSeatInOwnerBoatAndLeavesOnStop(GameTestHelper h) {
        waterArena(h, false);
        var online = GameTestSupport.onlinePlayer(h, "boat-owner", 1.5, 4.0, 4.5, true);
        var boat = h.spawn(EntityTypes.OAK_BOAT, 2, 4, 4);
        boat.setPos(h.absoluteVec(new Vec3(2.5, 4.0, 4.5)));
        h.assertTrue(online.player().startRiding(boat), "precondition: the owner is at the helm");
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 1, 4, 4);
        c.setPos(h.absoluteVec(new Vec3(1.5, 4.0, 4.5)));
        c.setOwner(online.id());
        TaskContext context = new TaskContext(c, h.getLevel());
        RideVehicleTask task = task(h, new Vec3(10.5, 4.0, 4.5), RideVehicleTask.Role.PASSENGER);
        task.start(context);
        int[] stage = {0};
        TaskStatus[] finalStatus = {null};
        String[] finalSummary = {""};
        h.succeedWhen(() -> {
            if (stage[0] == 0) {
                TaskStatus status = task.tick(context);
                h.assertTrue(status == TaskStatus.RUNNING, "passenger ended before boarding: " + task.resultSummary());
                if (c.getVehicle() == boat) {
                    h.assertValueEqual(boat.getPassengers().size(), 2, "the owner and the companion share the boat");
                    h.assertTrue(boat.getPassengers().contains(online.player()), "the owner stays in the boat");
                    h.assertTrue(boat.getFirstPassenger() == online.player(), "the owner remains at the helm");
                    online.player().stopRiding();
                    stage[0] = 1;
                }
                h.assertTrue(stage[0] == 1, "companion never took the free seat");
                return;
            }
            TaskStatus status = task.tick(context);
            if (status != TaskStatus.RUNNING) {
                finalStatus[0] = status;
                finalSummary[0] = task.resultSummary();
            }
            h.assertTrue(finalStatus[0] != null, "passenger task still running: " + task.resultSummary());
            h.assertTrue(finalStatus[0] == TaskStatus.SUCCESS, "passenger task failed: " + finalSummary[0]);
            h.assertTrue(finalSummary[0].contains("stopped"), finalSummary[0]);
            h.assertTrue(c.getVehicle() == null, "companion stepped out when the owner stopped");
            h.assertTrue(!c.isInWater() && !c.isInLava(), "companion landed on the bank");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void passengerRefusesABoatWithNoFreeSeat(GameTestHelper h) {
        waterArena(h, false);
        var online = GameTestSupport.onlinePlayer(h, "full-boat-owner", 1.5, 4.0, 4.5, true);
        var boat = h.spawn(EntityTypes.OAK_BOAT, 2, 4, 4);
        boat.setPos(h.absoluteVec(new Vec3(2.5, 4.0, 4.5)));
        h.assertTrue(online.player().startRiding(boat), "precondition: owner is at the helm");
        Cow cow = h.spawn(EntityTypes.COW, 2, 5, 4);
        h.assertTrue(cow.startRiding(boat), "precondition: the second seat is occupied");
        h.assertValueEqual(boat.getPassengers().size(), 2, "boat is full");
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 1, 4, 4);
        c.setOwner(online.id());
        TaskContext context = new TaskContext(c, h.getLevel());
        RideVehicleTask task = task(h, new Vec3(10.5, 4.0, 4.5), RideVehicleTask.Role.PASSENGER);
        task.start(context);
        h.assertTrue(task.tick(context) == TaskStatus.FAILED, "a full boat must refuse a passenger");
        h.assertTrue(task.resultSummary().contains("no free seat"), task.resultSummary());
        h.assertTrue(c.getVehicle() == null, "the companion did not board a full boat");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void landlockedGoalIsRefusedBeforeTheBoatIsSpent(GameTestHelper h) {
        waterArena(h, false);
        CompanionEntity c = boatOwner(h, 1, 5);
        TaskContext context = new TaskContext(c, h.getLevel());
        RideVehicleTask task = task(h, new Vec3(0.5, 4.0, 0.5), RideVehicleTask.Role.HELM);
        task.start(context);
        h.assertTrue(task.tick(context) == TaskStatus.FAILED, "a landlocked goal must be refused");
        h.assertTrue(task.resultSummary().contains("no water route"), task.resultSummary());
        h.assertTrue(task.resultSummary().contains("goal_not_water"), task.resultSummary());
        h.assertValueEqual(InventoryOps.count(c.inventory(), OAK_BOAT), 1, "the carried boat was not consumed");
        h.succeed();
    }

    /**
     * One ordinary go_to across a wide river walks to the shore, launches the carried owned boat, rows, docks
     * physically, retrieves it and continues on foot beyond the far bank. A nearby unowned empty boat is untouched.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2_000)
    public void goToCrossesAWideRiverWithItsOwnedBoatAndContinuesOnFoot(GameTestHelper h) {
        goToRiverArena(h, true);
        CompanionEntity c = boatOwner(h, 1, 5);
        var unrelated = h.spawn(EntityTypes.OAK_BOAT, 3, 4, 2);
        unrelated.setPos(h.absoluteVec(new Vec3(3.5, 4.0, 2.5)));
        Vec3 destination = new Vec3(14.5, 4.0, 6.5);
        GoToTask task = new GoToTask(h.absoluteVec(destination));
        Outcome out = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 180, () -> false);
        runner.setEventSink(out);
        runner.start(task, "go_to");
        AbstractBoat[] ownBoat = {null};
        boolean[] boatOverWater = {false};
        boolean[] dockedOnFarBank = {false};
        TaskTrace.of(h, runner, c).succeedWhen(() -> {
            runner.tick();
            if (c.getVehicle() instanceof AbstractBoat boat) {
                if (boat != unrelated) ownBoat[0] = boat;
                BlockPos at = boat.blockPosition();
                if (h.getLevel().getFluidState(at).is(FluidTags.WATER)
                        || h.getLevel().getFluidState(at.below()).is(FluidTags.WATER)) {
                    boatOverWater[0] = true;
                }
            } else if (ownBoat[0] != null && ownBoat[0].isAlive()) {
                dockedOnFarBank[0] = true;
            }
            h.assertTrue(out.status != null, "still travelling: " + task.resultSummary());
            h.assertTrue(out.status == TaskStatus.SUCCESS, "go_to failed: " + out.summary);
            h.assertTrue(
                    ownBoat[0] != null && ownBoat[0] != unrelated,
                    "the automatic leg launched its own carried boat, never the nearby unowned one");
            h.assertTrue(boatOverWater[0], "the owned boat physically crossed the river water");
            h.assertTrue(dockedOnFarBank[0], "the companion physically dismounted at the far bank");
            h.assertTrue(
                    c.position().distanceTo(h.absoluteVec(destination)) <= 2.0,
                    "the companion travelled beyond the far bank to the land destination, at "
                            + h.relativePos(c.blockPosition()));
            h.assertTrue(
                    !c.isInWater() && !c.isInLava() && !c.isOnFire(),
                    "the companion finished on land beyond the far bank");
            h.assertValueEqual(InventoryOps.count(c.inventory(), OAK_BOAT), 1, "the owned boat came back once");
            h.assertTrue(unrelated.isAlive() && !unrelated.isRemoved(), "the unowned nearby boat is untouched");
            h.assertTrue(
                    h.getLevel()
                            .getEntitiesOfClass(
                                    AbstractBoat.class,
                                    new AABB(h.absoluteVec(destination), h.absoluteVec(destination)).inflate(8.0),
                                    boat -> boat.isAlive() && !boat.isRemoved() && boat != unrelated)
                            .isEmpty(),
                    "the owned boat was broken and picked up, leaving no duplicate hull");
        });
    }

    /** A river with no viable landing fails honestly at the shore without spending or duplicating the boat. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void goToRefusesARiverWithoutAViableLanding(GameTestHelper h) {
        goToRiverArena(h, false);
        CompanionEntity c = boatOwner(h, 1, 5);
        Vec3 destination = new Vec3(14.5, 4.0, 6.5);
        GoToTask task = new GoToTask(h.absoluteVec(destination));
        Outcome out = new Outcome();
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 180, () -> false);
        runner.setEventSink(out);
        runner.start(task, "go_to");
        TaskTrace.of(h, runner, c).succeedWhen(() -> {
            runner.tick();
            h.assertTrue(out.status != null, "still travelling: " + task.resultSummary());
            h.assertTrue(out.status == TaskStatus.FAILED, "no viable landing must fail, got " + out.status);
            h.assertTrue(out.summary.contains("safe landing"), out.summary);
            h.assertTrue(
                    c.position().distanceTo(h.absoluteVec(new Vec3(1.5, 4.0, 5.5))) <= 3.0,
                    "the companion stays at the shore instead of claiming arrival, at "
                            + h.relativePos(c.blockPosition()));
            h.assertValueEqual(InventoryOps.count(c.inventory(), OAK_BOAT), 1, "the carried boat is not spent");
            h.assertTrue(
                    h.getLevel()
                            .getEntitiesOfClass(
                                    AbstractBoat.class,
                                    new AABB(h.absoluteVec(destination), h.absoluteVec(destination)).inflate(8.0),
                                    boat -> boat.isAlive() && !boat.isRemoved())
                            .isEmpty(),
                    "no boat was dropped for an unsafe landing");
        });
    }

    /** Cancelling an in-progress automatic water leg releases control and leaves exactly one recoverable boat. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1_200)
    public void cancellingAnAutomaticBoatLegReleasesControlAndLeavesOneBoat(GameTestHelper h) {
        goToRiverArena(h, true);
        CompanionEntity c = boatOwner(h, 1, 5);
        Vec3 destination = new Vec3(14.5, 4.0, 6.5);
        GoToTask task = new GoToTask(h.absoluteVec(destination));
        TaskContext context = new TaskContext(c, h.getLevel());
        task.start(context);
        AbstractBoat[] boatRef = {null};
        boolean[] cancelled = {false};
        int[] waited = {0};
        h.succeedWhen(() -> {
            if (!cancelled[0]) {
                TaskStatus status = task.tick(context);
                h.assertTrue(status == TaskStatus.RUNNING, "ended before cancellation: " + task.resultSummary());
                if (c.getVehicle() instanceof AbstractBoat boat
                        && boat.getDeltaMovement().horizontalDistanceSqr() > 0.01) {
                    boatRef[0] = boat;
                    task.stop(context);
                    cancelled[0] = true;
                }
                return;
            }
            h.assertTrue(
                    boatRef[0] != null && boatRef[0].isAlive() && !boatRef[0].isRemoved(),
                    "the launched boat stays in the world as one recoverable boat");
            int owned = InventoryOps.count(c.inventory(), OAK_BOAT)
                    + h.getLevel()
                            .getEntitiesOfClass(
                                    AbstractBoat.class,
                                    c.getBoundingBox().inflate(48.0),
                                    boat -> boat.isAlive() && !boat.isRemoved())
                            .size();
            h.assertValueEqual(owned, 1, "cancellation leaves exactly one boat, never a duplicate");
            h.assertTrue(!task.resultSummary().contains("reached"), "cancellation never claims arrival");
            double speed = boatRef[0].getDeltaMovement().horizontalDistance();
            if (++waited[0] < 160 && speed > 0.01) {
                return;
            }
            h.assertTrue(speed <= 0.02, "the stopped boat coasts to rest without an active control override: " + speed);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void interactiveCruiseSteersCoastsPausesAndDocks(GameTestHelper h) {
        waterArena(h, false);
        var online = GameTestSupport.onlinePlayer(h, "cruise-owner", 1, 4, 5, true);
        CompanionEntity c = boatOwner(h, 1, 5);
        c.setOwner(online.id());
        TaskContext context = new TaskContext(c, h.getLevel());
        RideVehicleTask task = RideVehicleTask.cruise(RideVehicleTask.Kind.BOAT, 0);
        task.start(context);
        int[] stage = {0};
        int[] waited = {0};
        float[] yawBefore = {0};
        double[] leftYaw = {0};
        AbstractBoat[] boatRef = {null};
        TaskStatus[] finalStatus = {null};
        String[] finalSummary = {""};
        h.succeedWhen(() -> {
            if (stage[0] == 0) {
                TaskStatus status = task.tick(context);
                h.assertTrue(status == TaskStatus.RUNNING, "cruise ended before boarding: " + task.resultSummary());
                if (c.getVehicle() instanceof AbstractBoat boat) {
                    boatRef[0] = boat;
                    if (online.player().getVehicle() != boat) {
                        online.player().startRiding(boat);
                    }
                    if (online.player().getVehicle() == boat) stage[0] = 1;
                }
                h.assertTrue(stage[0] >= 1, "owner and companion boarded the boat");
                return;
            }
            if (stage[0] == 1) {
                TaskStatus status = task.tick(context);
                h.assertTrue(status == TaskStatus.RUNNING, "cruise ended before steering: " + task.resultSummary());
                if (boatRef[0].getDeltaMovement().horizontalDistance() > 0.05) {
                    yawBefore[0] = boatRef[0].getYRot();
                    h.assertTrue(task.turnCruise(true, 15), "left command applies to the active cruise");
                    stage[0] = 2;
                    waited[0] = 0;
                }
                return;
            }
            if (stage[0] == 2) {
                task.tick(context);
                if (++waited[0] >= 15) {
                    double turned =
                            Math.toDegrees(net.minecraft.util.Mth.wrapDegrees(boatRef[0].getYRot() - yawBefore[0]));
                    leftYaw[0] = turned;
                    h.assertTrue(turned < -0.5, "the boat turns left with real input, turned " + turned);
                    h.assertTrue(task.followCruiseCoast(2), "coast offset applies");
                    stage[0] = 3;
                    waited[0] = 0;
                }
                return;
            }
            if (stage[0] == 3) {
                task.tick(context);
                if (++waited[0] >= 20) {
                    h.assertTrue(task.pauseCruise(), "pause applies");
                    h.assertTrue(task.cruisePaused(), "cruise is paused");
                    double before = boatRef[0].getDeltaMovement().horizontalDistance();
                    stage[0] = 4;
                }
                return;
            }
            if (stage[0] == 4) {
                task.tick(context);
                if (++waited[0] >= 15) {
                    h.assertTrue(task.resumeCruise(), "resume applies");
                    h.assertTrue(!task.cruisePaused(), "cruise resumes");
                    h.assertTrue(task.dockCruise(), "dock applies");
                    online.player().stopRiding();
                    stage[0] = 5;
                }
                return;
            }
            TaskStatus status = task.tick(context);
            if (status != TaskStatus.RUNNING) {
                finalStatus[0] = status;
                finalSummary[0] = task.resultSummary();
            }
            h.assertTrue(finalStatus[0] != null, "waiting for the cruise to dock: " + task.resultSummary());
            h.assertTrue(finalStatus[0] == TaskStatus.SUCCESS, "cruise docking failed: " + finalSummary[0]);
            h.assertTrue(finalSummary[0].contains("docked"), finalSummary[0]);
            h.assertValueEqual(InventoryOps.count(c.inventory(), OAK_BOAT), 1, "owned boat came back once");
            h.assertTrue(!c.isInWater() && !c.isInLava(), "companion landed safely after docking");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void cruiseRefusesLandlockedWaterAndOccupiedBoat(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity dry = boatOwner(h, 2, 2);
        var owner = GameTestSupport.onlinePlayer(h, "cruise-dry-owner", 2, 2, 2, true);
        dry.setOwner(owner.id());
        TaskContext dryContext = new TaskContext(dry, h.getLevel());
        RideVehicleTask dryCruise = RideVehicleTask.cruise(RideVehicleTask.Kind.BOAT, 0);
        dryCruise.start(dryContext);
        TaskStatus dryStatus = dryCruise.tick(dryContext);
        h.assertTrue(dryStatus == TaskStatus.FAILED, "a landlocked cruise is refused: " + dryCruise.resultSummary());
        h.assertTrue(dryCruise.resultSummary().contains("water"), dryCruise.resultSummary());

        waterArena(h, false);
        var second = GameTestSupport.onlinePlayer(h, "cruise-occupied-owner", 1, 4, 4, true);
        CompanionEntity c = boatOwner(h, 1, 5);
        c.setOwner(second.id());
        var occupied = h.spawn(EntityTypes.OAK_BOAT, 2, 4, 5);
        occupied.setPos(h.absoluteVec(new Vec3(2.5, 4.0, 5.5)));
        Cow cow = h.spawn(EntityTypes.COW, 2, 5, 5);
        h.assertTrue(cow.startRiding(occupied), "precondition: the nearby boat is occupied");
        TaskContext context = new TaskContext(c, h.getLevel());
        RideVehicleTask cruise = RideVehicleTask.cruise(RideVehicleTask.Kind.BOAT, 0);
        cruise.start(context);
        TaskStatus status = cruise.tick(context);
        h.assertTrue(status == TaskStatus.FAILED, "an occupied nearby boat is refused: " + cruise.resultSummary());
        h.assertTrue(cruise.resultSummary().contains("occupied"), cruise.resultSummary());
        h.assertTrue(c.getVehicle() == null, "the companion did not board the occupied boat");
        h.succeed();
    }
}
