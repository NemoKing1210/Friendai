package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.animals.HorseBond;
import dev.friendai.features.animals.PetBonds;
import dev.friendai.features.animals.minecraft.task.AdoptPetTask;
import dev.friendai.features.animals.minecraft.task.BreedTask;
import dev.friendai.features.animals.minecraft.task.FishCheckpoints;
import dev.friendai.features.animals.minecraft.task.FishTask;
import dev.friendai.features.animals.minecraft.task.HoneyTask;
import dev.friendai.features.animals.minecraft.task.HorseStatusTask;
import dev.friendai.features.animals.minecraft.task.LeadTask;
import dev.friendai.features.animals.minecraft.task.MilkTask;
import dev.friendai.features.animals.minecraft.task.MountedFollowTask;
import dev.friendai.features.animals.minecraft.task.PetOrderTask;
import dev.friendai.features.animals.minecraft.task.PetStatusTask;
import dev.friendai.features.animals.minecraft.task.ShearTask;
import dev.friendai.features.animals.minecraft.task.TameTask;
import dev.friendai.features.combat.minecraft.task.HuntTask;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.Task;
import dev.friendai.task.TaskStatus;
import java.util.List;
import java.util.Set;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.animal.feline.Cat;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.animal.rabbit.Rabbit;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.entity.animal.wolf.Wolf;
import net.minecraft.world.entity.decoration.LeashFenceKnotEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BeehiveBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.entity.BeehiveBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public class AnimalTests {
    private static final class Result implements TaskEventSink {
        TaskStatus status;
        String summary = "task has not finished";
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
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 600, () -> false);
        runner.setEventSink(result);
        return runner;
    }

    private static Result runOne(CompanionEntity c, Task task, String name) {
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task, name);
        for (int i = 0; i < 10 && result.status == null; i++) {
            runner.tick();
        }
        return result;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void interactReturnsFilledBucket(GameTestHelper h) {
        GameTestSupport.platformAt(h, 260, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 261, 2);
        Cow cow = h.spawn(EntityTypes.COW, 4, 261, 2);
        InteractionResult result = c.hands().interact(cow, new ItemStack(Items.BUCKET));
        h.assertTrue(result.consumesAction(), "interaction failed: " + result);
        h.assertValueEqual(c.inventory().countItem(Items.MILK_BUCKET), 1, "milk buckets");
        h.assertValueEqual(c.inventory().countItem(Items.BUCKET), 0, "empty buckets");
        Inventory fake = c.hands().player().getInventory();
        int left = 0;
        for (int i = 0; i < fake.getContainerSize(); i++) {
            left += fake.getItem(i).getCount();
        }
        h.assertValueEqual(left, 0, "items left in the fake player's inventory");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void autonomousHuntLeavesAPennedHerdAloneAndMilkInsideStillWorks(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var online = GameTestSupport.onlinePlayer(h, "pen-herd-owner", 2, 2, 2, true);
        ServerPlayer owner = online.player();
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionEntity c = runtime.companions().summon(owner);
        runtime.placeService()
                .remember(
                        c,
                        new dev.friendai.execution.tool.Caller(
                                owner.getUUID(),
                                owner.getName().getString(),
                                dev.friendai.execution.tool.AccessLevel.OWNER),
                        new dev.friendai.foundation.places.PlaceValues(
                                "herd pen",
                                dev.friendai.foundation.places.PlaceKind.PEN,
                                "",
                                h.getLevel().dimension().identifier().toString(),
                                new dev.friendai.foundation.spatial.Pos(4, 2, 4),
                                3,
                                Set.of(),
                                dev.friendai.foundation.places.PlaceSource.MANUAL,
                                owner.getUUID(),
                                ""),
                        h.getLevel().getGameTime());
        Cow first = h.spawn(EntityTypes.COW, 4, 2, 4);
        Cow second = h.spawn(EntityTypes.COW, 5, 2, 4);
        Cow wild = h.spawn(EntityTypes.COW, 12, 2, 12);

        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new HuntTask(type -> type == EntityTypes.COW, "cow", 1, 16), "hunt");
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == null) return;
            h.assertTrue(result.status == TaskStatus.SUCCESS, "wild cow hunt: " + result.status + " " + result.summary);
            h.assertTrue(!wild.isAlive(), "the wild cow outside the pen is the hunted source");
            h.assertTrue(first.isAlive() && second.isAlive(), "both penned cows stay untouched");

            c.inventory().addItem(new ItemStack(Items.BUCKET, 1));
            Result milk = runOne(c, new MilkTask(1, EntityTypes.COW), "milk");
            h.assertTrue(
                    milk.status == TaskStatus.SUCCESS,
                    "product collection inside the pen stays authorized: " + milk.status + " " + milk.summary);
            h.assertValueEqual(c.inventory().countItem(Items.MILK_BUCKET), 1, "milk was collected from the pen");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void autonomousHuntStopsWhenItsPreyEntersAPen(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var online = GameTestSupport.onlinePlayer(h, "pen-enter-owner", 2, 2, 2, true);
        ServerPlayer owner = online.player();
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionEntity c = runtime.companions().summon(owner);
        runtime.placeService()
                .remember(
                        c,
                        new dev.friendai.execution.tool.Caller(
                                owner.getUUID(),
                                owner.getName().getString(),
                                dev.friendai.execution.tool.AccessLevel.OWNER),
                        new dev.friendai.foundation.places.PlaceValues(
                                "herd pen",
                                dev.friendai.foundation.places.PlaceKind.PEN,
                                "",
                                h.getLevel().dimension().identifier().toString(),
                                new dev.friendai.foundation.spatial.Pos(4, 2, 4),
                                3,
                                Set.of(),
                                dev.friendai.foundation.places.PlaceSource.MANUAL,
                                owner.getUUID(),
                                ""),
                        h.getLevel().getGameTime());
        Cow prey = h.spawn(EntityTypes.COW, 10, 2, 2);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new HuntTask(type -> type == EntityTypes.COW, "cow", 1, 16), "hunt");
        runner.tick();
        Vec3 inside = h.absoluteVec(new Vec3(4.5, 2, 4.5));
        prey.snapTo(inside.x, inside.y, inside.z, 0, 0);
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == null) return;
            h.assertTrue(prey.isAlive(), "the prey that entered the pen must not be killed");
            h.assertTrue(result.status == TaskStatus.FAILED, "no wild source remains: " + result.status);
            h.assertTrue(result.summary.startsWith("killed 0"), "the summary claims no kill: " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void breedsCows(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.spawn(EntityTypes.COW, 5, 2, 4);
        h.spawn(EntityTypes.COW, 7, 2, 4);
        c.inventory().addItem(new ItemStack(Items.WHEAT, 2));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new BreedTask(EntityTypes.COW, 1), "breed_animals");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.startsWith("fed 1 pairs of minecraft:cow"), "summary was " + result.summary);
            Vec3 at = h.absoluteVec(new Vec3(5, 2, 4));
            boolean baby = h.getLevel().getEntitiesOfClass(Cow.class, new AABB(at, at).inflate(16)).stream()
                    .anyMatch(Cow::isBaby);
            h.assertTrue(baby, "no baby cow");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void breedLimit(GameTestHelper h) {
        GameTestSupport.platformAt(h, 100, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 101, 2);
        for (int i = 0; i < 24; i++) {
            h.spawn(EntityTypes.PIG, 4 + (i % 6), 101, 4 + (i / 6));
        }
        c.inventory().addItem(new ItemStack(Items.CARROT, 2));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new BreedTask(EntityTypes.PIG, 1), "breed_animals");
        runner.tick();
        h.assertValueEqual(result.status, TaskStatus.FAILED, "status");
        h.assertValueEqual(result.summary, "there are already 24 minecraft:pig here", "summary");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void breedNoFood(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.spawn(EntityTypes.SHEEP, 5, 2, 4);
        h.spawn(EntityTypes.SHEEP, 7, 2, 4);
        c.inventory().addItem(new ItemStack(Items.DIRT, 2));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new BreedTask(EntityTypes.SHEEP, 1), "breed_animals");
        runner.tick();
        h.assertValueEqual(result.status, TaskStatus.FAILED, "status");
        h.assertValueEqual(result.summary, "I have no food that minecraft:sheep eats", "summary");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void breedNotEnoughAdults(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.spawn(EntityTypes.RABBIT, 5, 2, 4);
        Rabbit baby = h.spawn(EntityTypes.RABBIT, 7, 2, 4);
        baby.setAge(-24000);
        c.inventory().addItem(new ItemStack(Items.DANDELION, 2));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new BreedTask(EntityTypes.RABBIT, 1), "breed_animals");
        runner.tick();
        h.assertValueEqual(result.status, TaskStatus.FAILED, "status");
        h.assertValueEqual(result.summary, "not enough adult minecraft:rabbit ready to breed nearby", "summary");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void shearsSheep(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.spawn(EntityTypes.SHEEP, 4, 2, 4);
        h.spawn(EntityTypes.SHEEP, 6, 2, 4);
        c.inventory().addItem(new ItemStack(Items.SHEARS));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new ShearTask(EntityTypes.SHEEP, 2), "shear");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.startsWith("sheared 2 minecraft:sheep"), "summary was " + result.summary);
            int wool = 0;
            ItemStack shears = ItemStack.EMPTY;
            for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
                ItemStack stack = c.inventory().getItem(slot);
                if (stack.is(Items.SHEARS)) {
                    shears = stack;
                }
                if (stack.is(net.minecraft.tags.ItemTags.WOOL)) {
                    wool += stack.getCount();
                }
            }
            h.assertTrue(wool > 0, "no wool collected");
            h.assertValueEqual(shears.getDamageValue(), 2, "shears damage");
        });
    }

    /** An order for white wool walks past the nearer black sheep to a white one. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void aWhiteShearOrderSkipsTheNearerBlackSheep(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Sheep black = h.spawn(EntityTypes.SHEEP, 4, 2, 4);
        black.setColor(net.minecraft.world.item.DyeColor.BLACK);
        h.spawn(EntityTypes.SHEEP, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.SHEARS));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new ShearTask(EntityTypes.SHEEP, 1, "white"), "shear");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(black.readyForShearing(), "the black sheep was left alone: " + result.summary);
            h.assertTrue(result.summary.contains("minecraft:white_wool"), "white wool collected: " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void aWhiteShearOrderWithOnlyBlackSheepFails(GameTestHelper h) {
        // Keep sheep from other arenas outside the shearing search volume.
        int floorY = 300;
        GameTestSupport.platformAt(h, floorY, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floorY + 1, 2);
        Sheep black = h.spawn(EntityTypes.SHEEP, 4, floorY + 1, 4);
        black.setColor(net.minecraft.world.item.DyeColor.BLACK);
        c.inventory().addItem(new ItemStack(Items.SHEARS));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new ShearTask(EntityTypes.SHEEP, 1, "white"), "shear");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "status " + result.status);
            h.assertTrue(result.summary.contains("no minecraft:sheep ready to shear"), "summary was " + result.summary);
            h.assertTrue(black.readyForShearing(), "the black sheep was not shorn");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void shearWithoutShears(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.spawn(EntityTypes.SHEEP, 4, 2, 4);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new ShearTask(EntityTypes.SHEEP, 1), "shear");
        runner.tick();
        h.assertValueEqual(result.status, TaskStatus.FAILED, "status");
        h.assertValueEqual(result.summary, "I have no minecraft:shears", "summary");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void shearTargetGoneMovesOn(GameTestHelper h) {
        GameTestSupport.platformAt(h, 180, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 181, 2);
        Sheep first = h.spawn(EntityTypes.SHEEP, 7, 181, 4);
        h.spawn(EntityTypes.SHEEP, 10, 181, 7);
        c.inventory().addItem(new ItemStack(Items.SHEARS));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new ShearTask(EntityTypes.SHEEP, 2), "shear");
        int[] ticks = {0};
        boolean[] killed = {false};
        h.succeedWhen(() -> {
            ticks[0]++;
            if (!killed[0] && ticks[0] >= 5) {
                killed[0] = true;
                first.kill(h.getLevel());
            }
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.startsWith("sheared 1 minecraft:sheep"), "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void milksCow(GameTestHelper h) {
        GameTestSupport.platformAt(h, 220, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 221, 2);
        h.spawn(EntityTypes.COW, 4, 221, 4);
        c.inventory().addItem(new ItemStack(Items.BUCKET, 2));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MilkTask(2, EntityTypes.COW), "milk");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(result.summary, "filled 2 minecraft:milk_bucket", "summary");
            h.assertValueEqual(c.inventory().countItem(Items.MILK_BUCKET), 2, "milk buckets");
            h.assertValueEqual(c.inventory().countItem(Items.BUCKET), 0, "empty buckets");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void milkWithoutBuckets(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.spawn(EntityTypes.COW, 4, 2, 4);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MilkTask(1, EntityTypes.COW), "milk");
        runner.tick();
        h.assertValueEqual(result.status, TaskStatus.FAILED, "status");
        h.assertValueEqual(result.summary, "I have no minecraft:bucket", "summary");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void tamesWolfForOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        net.minecraft.server.level.ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setOwner(owner.getUUID());
        Wolf wolf = h.spawn(EntityTypes.WOLF, 5, 2, 4);
        c.inventory().addItem(new ItemStack(Items.BONE, 64));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TameTask("wolf", 1), "tame_animal");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.startsWith("tamed 1 minecraft:wolf for "), "summary was " + result.summary);
            h.assertTrue(wolf.isTame(), "wolf not tamed");
            h.assertTrue(wolf.getOwnerReference() != null, "no owner reference");
            java.util.UUID ownerId = wolf.getOwnerReference().getUUID();
            h.assertValueEqual(ownerId, owner.getUUID(), "owner");
            h.assertTrue(!ownerId.equals(c.getUUID()), "the companion must not own the pet");
            h.assertTrue(!ownerId.equals(c.hands().player().getUUID()), "the fake player must not own the pet");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void tamesHorseAndSaddlesItForOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "horse-owner", 2, 2, 2, true);
        net.minecraft.server.level.ServerPlayer owner = ownerOnline.player();
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setOwner(owner.getUUID());
        net.minecraft.world.entity.animal.equine.Horse horse = h.spawn(EntityTypes.HORSE, 5, 2, 4);
        c.inventory().addItem(new ItemStack(Items.SADDLE, 1));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TameTask("horse", 1), "tame_animal");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.contains("minecraft:horse"), "summary was " + result.summary);
            h.assertTrue(result.summary.contains("saddled it"), "summary was " + result.summary);
            h.assertTrue(horse.isTamed(), "horse not tamed");
            h.assertTrue(horse.isSaddled(), "horse not saddled");
            h.assertTrue(horse.getOwnerReference() != null, "no owner reference");
            h.assertValueEqual(horse.getOwnerReference().getUUID(), owner.getUUID(), "owner");
            h.assertValueEqual(c.inventory().countItem(Items.SADDLE), 0, "exactly one saddle consumed");
            h.assertTrue(horse.getPassengers().isEmpty(), "the fake rider dismounts after taming");
            var bond = GameTestSupport.runtime(h.getLevel().getServer())
                    .horseBonds()
                    .bond(owner.getUUID())
                    .orElseThrow();
            h.assertValueEqual(bond.entityUuid(), horse.getUUID(), "the bonded horse");
            h.assertTrue(bond.saddled(), "the bond records the saddle");
            h.assertValueEqual(
                    bond.dimension(), h.getLevel().dimension().identifier().toString(), "the bonded dimension");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void tamesALlamaWithoutASaddle(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "llama-owner", 2, 2, 2, true);
        net.minecraft.server.level.ServerPlayer owner = ownerOnline.player();
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setOwner(owner.getUUID());
        net.minecraft.world.entity.animal.equine.Llama llama = h.spawn(EntityTypes.LLAMA, 5, 2, 4);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TameTask("llama", 1), "tame_animal");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.contains("minecraft:llama"), "summary was " + result.summary);
            h.assertTrue(llama.isTamed(), "llama not tamed");
            h.assertTrue(llama.getPassengers().isEmpty(), "the fake rider dismounts after taming");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void tameHorseSkipsOccupiedAndOthersHorses(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "horse-owner-skip", 2, 2, 2, true);
        net.minecraft.server.level.ServerPlayer owner = ownerOnline.player();
        net.minecraft.server.level.ServerPlayer other = GameTestSupport.mockPlayerAt(h, 5, 2, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setOwner(owner.getUUID());
        c.inventory().addItem(new ItemStack(Items.SADDLE, 1));
        net.minecraft.world.entity.animal.equine.Horse occupied = h.spawn(EntityTypes.HORSE, 5, 2, 4);
        var rider = h.spawn(EntityTypes.SHEEP, 5, 2, 4);
        rider.startRiding(occupied);
        net.minecraft.world.entity.animal.equine.Horse otherOwned = h.spawn(EntityTypes.HORSE, 6, 2, 5);
        otherOwned.setTamed(true);
        otherOwned.setOwner(other);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TameTask("horse", 1), "tame_animal");
        runner.tick();
        h.assertValueEqual(result.status, TaskStatus.FAILED, "status");
        h.assertValueEqual(result.summary, "no untamed horse nearby", "summary");
        h.assertFalse(occupied.isTamed(), "an occupied horse is not tamed");
        h.assertValueEqual(
                otherOwned.getOwnerReference().getUUID(), other.getUUID(), "another owner's horse is preserved");
        h.assertValueEqual(c.inventory().countItem(Items.SADDLE), 1, "the saddle is untouched");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void tameHorseWithoutSaddleRefusesBeforeTaming(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        net.minecraft.world.entity.animal.equine.Horse horse = h.spawn(EntityTypes.HORSE, 5, 2, 4);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TameTask("horse", 1), "tame_animal");
        runner.tick();
        h.assertValueEqual(result.status, TaskStatus.FAILED, "status");
        h.assertValueEqual(result.summary, "I have no minecraft:saddle to ready a horse", "summary");
        h.assertFalse(horse.isTamed(), "the horse was not tamed without a saddle");
        h.succeed();
    }

    @GameTest
    public void tameSkipsOthersPets(GameTestHelper h) {
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                h.setBlock(x, 100, z, Blocks.STONE);
                for (int y = 101; y <= 105; y++) {
                    h.setBlock(x, y, z, Blocks.AIR);
                }
            }
        }
        net.minecraft.server.level.ServerPlayer other = GameTestSupport.mockPlayerAt(h, 8, 101, 8);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 101, 2);
        Wolf wolf = h.spawn(EntityTypes.WOLF, 5, 101, 4);
        wolf.setTame(true, true);
        wolf.setOwner(other);
        h.assertTrue(wolf.isTame(), "setup: wolf must be tamed");
        h.assertTrue(
                wolf.getOwnerReference() != null
                        && wolf.getOwnerReference().getUUID().equals(other.getUUID()),
                "setup: wolf owner");
        c.inventory().addItem(new ItemStack(Items.BONE, 4));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TameTask("wolf", 1), "tame_animal");
        runner.tick();
        h.assertValueEqual(result.status, TaskStatus.FAILED, "status");
        h.assertValueEqual(result.summary, "no untamed wolf nearby", "summary");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void tameWithoutFood(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.spawn(EntityTypes.CAT, 5, 2, 4);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TameTask("cat", 1), "tame_animal");
        runner.tick();
        h.assertValueEqual(result.status, TaskStatus.FAILED, "status");
        h.assertValueEqual(result.summary, "I have no raw cod or salmon to tame a cat", "summary");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1600)
    public void leadsPigsAndTiesThem(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.executionCoordinator().setPaused(true);
        Pig first = h.spawn(EntityTypes.PIG, 4, 2, 3);
        Pig second = h.spawn(EntityTypes.PIG, 5, 2, 3);
        h.setBlock(10, 2, 2, Blocks.OAK_FENCE);
        c.inventory().addItem(new ItemStack(Items.LEAD, 2));
        c.inventory().addItem(new ItemStack(Items.BREAD, 4));
        BlockPos destination = h.absolutePos(new BlockPos(10, 2, 2));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new LeadTask(EntityTypes.PIG, 2, destination, true), "lead_animals");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.contains("and tied them to the fence at "), "summary was " + result.summary);
            for (Pig pig : List.of(first, second)) {
                Leashable leashable = (Leashable) pig;
                h.assertTrue(leashable.isLeashed(), "pig not leashed");
                h.assertTrue(
                        leashable.getLeashHolder() instanceof LeashFenceKnotEntity,
                        "holder was " + leashable.getLeashHolder());
            }
            h.assertValueEqual(((Leashable) first).getLeashHolder().blockPosition(), destination, "knot position");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1600)
    public void leadLetsGoWithoutTie(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        net.minecraft.world.entity.animal.goat.Goat goat = h.spawn(EntityTypes.GOAT, 4, 2, 4);
        c.inventory().addItem(new ItemStack(Items.LEAD));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new LeadTask(EntityTypes.GOAT, 1, h.absolutePos(new BlockPos(8, 2, 4)), false), "lead_animals");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.contains("and let them go"), "summary was " + result.summary);
            h.assertTrue(!((Leashable) goat).isLeashed(), "goat should be free");
            h.assertValueEqual(c.inventory().countItem(Items.LEAD), 1, "lead returned");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 240)
    public void leadFailsWhenTheRouteEndsBelowTheDestination(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Pig pig = h.spawn(EntityTypes.PIG, 4, 2, 2);
        c.inventory().addItem(new ItemStack(Items.LEAD));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new LeadTask(EntityTypes.PIG, 1, h.absolutePos(new BlockPos(8, 9, 2)), false), "lead_animals");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "waiting for failure: " + result.summary);
            h.assertTrue(result.summary.contains("cannot reach destination"), result.summary);
            h.assertFalse(((Leashable) pig).isLeashed(), "unreachable destination must release the pig");
            h.assertValueEqual(c.inventory().countItem(Items.LEAD), 1, "the lead was returned");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 240)
    public void leadRefusesAProtectedFence(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Pig pig = h.spawn(EntityTypes.PIG, 4, 2, 2);
        BlockPos fence = h.absolutePos(new BlockPos(8, 2, 2));
        h.setBlock(8, 2, 2, Blocks.OAK_FENCE);
        c.hands().overrideProtection(fence::equals);
        c.inventory().addItem(new ItemStack(Items.LEAD));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new LeadTask(EntityTypes.PIG, 1, fence, true), "lead_animals");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "waiting for failure: " + result.summary);
            h.assertTrue(result.summary.contains("protected by the server"), result.summary);
            h.assertTrue(h.getLevel().getBlockState(fence).is(Blocks.OAK_FENCE), "the protected fence is unchanged");
            h.assertTrue(
                    h.getLevel()
                            .getEntitiesOfClass(LeashFenceKnotEntity.class, new AABB(fence))
                            .isEmpty(),
                    "no protected knot was created");
            h.assertFalse(((Leashable) pig).isLeashed(), "failed tie must release the pig");
            h.assertValueEqual(c.inventory().countItem(Items.LEAD), 1, "the lead was returned");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void cancellingLeadRestoresOnlyTheTasksStack(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Pig pig = h.spawn(EntityTypes.PIG, 4, 2, 2);
        Pig previouslyLeashed = h.spawn(EntityTypes.PIG, 4, 2, 3);
        ((Leashable) previouslyLeashed).setLeashedTo(c, true);
        ItemStack lead = new ItemStack(Items.LEAD);
        Component name = Component.literal("Marked lead");
        lead.set(DataComponents.CUSTOM_NAME, name);
        c.inventory().addItem(lead);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new LeadTask(EntityTypes.PIG, 1, h.absolutePos(new BlockPos(12, 2, 2)), false), "lead_animals");
        h.startSequence()
                .thenWaitUntil(() -> {
                    runner.tick();
                    h.assertTrue(((Leashable) pig).getLeashHolder() == c, "waiting for the task to attach the pig");
                })
                .thenExecute(() -> {
                    runner.stopAll("test cancellation");
                    h.assertValueEqual(result.cancelled, 1, "one task was cancelled");
                    h.assertFalse(((Leashable) pig).isLeashed(), "the task's pig was released");
                    h.assertValueEqual(((Leashable) previouslyLeashed).getLeashHolder(), c, "old leash was left alone");
                    h.assertValueEqual(c.inventory().countItem(Items.LEAD), 1, "exactly one lead was returned");
                    h.assertValueEqual(
                            c.inventory().getItem(0).get(DataComponents.CUSTOM_NAME), name, "lead components");
                })
                .thenSucceed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 170)
    public void leadWaitsForItsAnimalsAndFailsWhenTheyCannotCatchUp(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Pig pig = h.spawn(EntityTypes.PIG, 4, 2, 2);
        c.inventory().addItem(new ItemStack(Items.LEAD));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new LeadTask(EntityTypes.PIG, 1, h.absolutePos(new BlockPos(12, 2, 2)), false), "lead_animals");
        h.succeedWhen(() -> {
            if (((Leashable) pig).getLeashHolder() == c) {
                pig.setPos(c.getX() + 8.0, c.getY(), c.getZ());
                pig.setDeltaMovement(Vec3.ZERO);
            }
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "waiting for failure: " + result.summary);
            h.assertTrue(result.summary.contains("could not catch up"), result.summary);
            h.assertFalse(((Leashable) pig).isLeashed(), "the lagging pig was released");
            h.assertValueEqual(c.inventory().countItem(Items.LEAD), 1, "the distant lead was returned");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void leadDoesNotTouchAnAnimalThatHasAChangedHolder(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Pig pig = h.spawn(EntityTypes.PIG, 4, 2, 2);
        Cow newHolder = h.spawn(EntityTypes.COW, 5, 2, 2);
        c.inventory().addItem(new ItemStack(Items.LEAD));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new LeadTask(EntityTypes.PIG, 1, h.absolutePos(new BlockPos(8, 2, 2)), false), "lead_animals");
        h.startSequence()
                .thenWaitUntil(() -> {
                    runner.tick();
                    h.assertTrue(((Leashable) pig).getLeashHolder() == c, "waiting for the task to attach the pig");
                })
                .thenExecute(() -> {
                    ((Leashable) pig).setLeashedTo(newHolder, true);
                    runner.tick();
                    h.assertTrue(
                            result.status == TaskStatus.FAILED,
                            "the changed holder must end the task: " + result.summary);
                    h.assertTrue(result.summary.contains("lost 1 on the way"), result.summary);
                    h.assertValueEqual(((Leashable) pig).getLeashHolder(), newHolder, "the new holder kept the leash");
                    h.assertValueEqual(c.inventory().countItem(Items.LEAD), 0, "no replacement lead was created");
                })
                .thenSucceed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void leadDoesNotReclaimAReplacementLeashOnTheSameHolder(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Pig pig = h.spawn(EntityTypes.PIG, 4, 2, 2);
        c.inventory().addItem(new ItemStack(Items.LEAD));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new LeadTask(EntityTypes.PIG, 1, h.absolutePos(new BlockPos(8, 2, 2)), false), "lead_animals");
        Leashable leash = (Leashable) pig;
        h.startSequence()
                .thenWaitUntil(() -> {
                    runner.tick();
                    h.assertTrue(leash.getLeashHolder() == c, "waiting for the task to attach the pig");
                })
                .thenExecute(() -> {
                    leash.dropLeash();
                    leash.setLeashedTo(c, true);
                    runner.tick();
                    h.assertValueEqual(result.status, TaskStatus.FAILED, "the original leash snapped");
                    h.assertValueEqual(leash.getLeashHolder(), c, "the replacement leash is untouched");
                    h.assertValueEqual(c.inventory().countItem(Items.LEAD), 0, "no replacement lead was refunded");
                })
                .thenSucceed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1600)
    public void leadLosesAnimal(GameTestHelper h) {
        GameTestSupport.platformAt(h, 180, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 181, 2);
        Pig first = h.spawn(EntityTypes.PIG, 4, 181, 3);
        h.spawn(EntityTypes.PIG, 5, 181, 3);
        h.setBlock(10, 181, 2, Blocks.OAK_FENCE);
        c.inventory().addItem(new ItemStack(Items.LEAD, 2));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new LeadTask(EntityTypes.PIG, 2, h.absolutePos(new BlockPos(10, 181, 2)), true), "lead_animals");
        int[] ticks = {0};
        boolean[] killed = {false};
        h.succeedWhen(() -> {
            ticks[0]++;
            if (!killed[0] && ticks[0] >= 10) {
                killed[0] = true;
                first.kill(h.getLevel());
            }
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.contains("; lost 1 on the way"), "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void honeyNeedsSmoke(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos hive = new BlockPos(5, 3, 5);
        h.setBlock(hive, Blocks.BEEHIVE.defaultBlockState().setValue(BeehiveBlock.HONEY_LEVEL, 5));
        BeehiveBlockEntity blockEntity = (BeehiveBlockEntity) h.getLevel().getBlockEntity(h.absolutePos(hive));
        blockEntity.addOccupant(h.spawn(EntityTypes.BEE, 5, 4, 5));
        c.inventory().addItem(new ItemStack(Items.GLASS_BOTTLE));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new HoneyTask(true, h.absolutePos(hive)), "harvest_honey");
        runner.tick();
        BlockPos at = h.absolutePos(hive);
        h.assertValueEqual(result.status, TaskStatus.FAILED, "status");
        h.assertValueEqual(
                result.summary,
                "the hive at " + at.getX() + " " + at.getY() + " " + at.getZ()
                        + " isn't smoked; place a campfire under it",
                "summary");
        h.succeed();
    }

    /**
     * The nearest hive is not always usable: an unripe one must not make the companion give up while a full, smoked
     * neighbour is available. Both hives sit on the same row, close to the companion, so the scan sees them both.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aHoneyHuntSkipsAnUnripeHiveForAUsableOne(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos unripe = new BlockPos(3, 2, 4);
        h.setBlock(unripe, Blocks.BEEHIVE.defaultBlockState().setValue(BeehiveBlock.HONEY_LEVEL, 1));
        BlockPos usable = new BlockPos(6, 2, 4);
        h.setBlock(usable, Blocks.BEEHIVE.defaultBlockState().setValue(BeehiveBlock.HONEY_LEVEL, 5));
        h.setBlock(6, 1, 4, Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, true));
        // Both hives must be real sight evidence, or the filter would not be the thing being tested.
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(unripe)), "the unripe hive is in sight");
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(usable)), "the usable hive is in sight");
        c.inventory().addItem(new ItemStack(Items.GLASS_BOTTLE));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new HoneyTask(true, null), "harvest_honey");

        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(
                    result.status != null && result.status != TaskStatus.RUNNING,
                    "waiting for the harvest to settle: " + result.summary);
            h.assertValueEqual(result.status, TaskStatus.SUCCESS, "the usable hive was harvested: " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.HONEY_BOTTLE), 1, "one honey bottle");
            h.assertValueEqual(
                    h.getBlockState(unripe).getValue(BeehiveBlock.HONEY_LEVEL), 1, "the unripe hive is left");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void honeyWithCampfire(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos hive = new BlockPos(5, 3, 5);
        h.setBlock(hive, Blocks.BEEHIVE.defaultBlockState().setValue(BeehiveBlock.HONEY_LEVEL, 5));
        BeehiveBlockEntity blockEntity = (BeehiveBlockEntity) h.getLevel().getBlockEntity(h.absolutePos(hive));
        blockEntity.addOccupant(h.spawn(EntityTypes.BEE, 5, 4, 5));
        h.setBlock(5, 1, 5, Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, true));
        c.inventory().addItem(new ItemStack(Items.GLASS_BOTTLE));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new HoneyTask(true, h.absolutePos(hive)), "harvest_honey");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.startsWith("got 1 minecraft:honey_bottle from the hive at "),
                    "summary was " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.HONEY_BOTTLE), 1, "honey bottle");
            h.assertValueEqual(h.getBlockState(hive).getValue(BeehiveBlock.HONEY_LEVEL), 0, "hive level");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void honeyNotFull(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos hive = new BlockPos(5, 3, 5);
        h.setBlock(hive, Blocks.BEEHIVE.defaultBlockState().setValue(BeehiveBlock.HONEY_LEVEL, 2));
        c.inventory().addItem(new ItemStack(Items.GLASS_BOTTLE));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new HoneyTask(true, h.absolutePos(hive)), "harvest_honey");
        runner.tick();
        BlockPos at = h.absolutePos(hive);
        h.assertValueEqual(result.status, TaskStatus.FAILED, "status");
        h.assertValueEqual(
                result.summary,
                "the hive at " + at.getX() + " " + at.getY() + " " + at.getZ() + " isn't full yet",
                "summary");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void fishesTwice(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 4; x <= 6; x++) {
            for (int z = 4; z <= 6; z++) {
                h.setBlock(x, 1, z, Blocks.WATER);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.FISHING_ROD));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new FishTask(2, () -> 20), "fish");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.startsWith("caught 2: "), "summary was " + result.summary);
            ItemStack rod = ItemStack.EMPTY;
            int total = 0;
            for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
                ItemStack stack = c.inventory().getItem(slot);
                total += stack.getCount();
                if (stack.is(Items.FISHING_ROD)) {
                    rod = stack;
                }
            }
            h.assertValueEqual(rod.getDamageValue(), 2, "rod damage");
            h.assertValueEqual(total, 3, "inventory has the rod and two catches");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void fishWithoutRod(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new FishTask(1, () -> 20), "fish");
        runner.tick();
        h.assertValueEqual(result.status, TaskStatus.FAILED, "status");
        h.assertValueEqual(result.summary, "I have no minecraft:fishing_rod", "summary");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void fishWithoutWater(GameTestHelper h) {
        GameTestSupport.platformAt(h, 140, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 141, 2);
        c.inventory().addItem(new ItemStack(Items.FISHING_ROD));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new FishTask(1, () -> 20), "fish");
        runner.tick();
        h.assertValueEqual(result.status, TaskStatus.FAILED, "status");
        h.assertValueEqual(result.summary, "no open water nearby", "summary");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void breedStopsAfterParentsCoolDown(GameTestHelper h) {
        GameTestSupport.platformAt(h, 240, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 241, 2);
        h.spawn(EntityTypes.COW, 5, 241, 4);
        h.spawn(EntityTypes.COW, 7, 241, 4);
        c.inventory().addItem(new ItemStack(Items.WHEAT, 8));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new BreedTask(EntityTypes.COW, 2), "breed_animals");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.startsWith("fed 1 pairs of minecraft:cow"), "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void fishDrainingTheWaterBeforeTheBiteYieldsNoLoot(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 4; x <= 6; x++) {
            for (int z = 4; z <= 6; z++) {
                h.setBlock(x, 1, z, Blocks.WATER);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.FISHING_ROD));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new FishTask(1, () -> 60), "fish");
        boolean[] drained = {false};
        boolean[] sawHook = {false};
        h.succeedWhen(() -> {
            runner.tick();
            if (c.hands().fishingHook() != null) {
                sawHook[0] = true;
                if (!drained[0]) {
                    drained[0] = true;
                    for (int x = 4; x <= 6; x++) {
                        for (int z = 4; z <= 6; z++) {
                            h.setBlock(x, 1, z, Blocks.AIR);
                        }
                    }
                }
            }
            h.assertTrue(sawHook[0], "the real fishing hook should be cast into the water");
            h.assertTrue(
                    result.status == TaskStatus.FAILED, "not finished yet: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.contains("water"), "summary should name the lost water: " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.FISHING_ROD), 1, "the rod is preserved");
            int damage = 0;
            for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
                ItemStack stack = c.inventory().getItem(slot);
                if (stack.is(Items.FISHING_ROD)) damage = stack.getDamageValue();
            }
            h.assertValueEqual(damage, 0, "a cancelled cast does not wear the rod");
            h.assertValueEqual(c.inventory().getContainerSize() > 0 ? nonRodCount(c) : 0, 0, "no loot was given");
            int onGround = h
                    .getLevel()
                    .getEntitiesOfClass(
                            net.minecraft.world.entity.item.ItemEntity.class, new AABB(c.blockPosition()).inflate(12))
                    .stream()
                    .filter(e -> !e.getItem().is(Items.FISHING_ROD))
                    .mapToInt(e -> e.getItem().getCount())
                    .sum();
            h.assertValueEqual(onGround, 0, "no loot dropped after the water drained");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void fishReloadAfterOneCatchKeepsTheRemainingCount(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 4; x <= 6; x++) {
            for (int z = 4; z <= 6; z++) {
                h.setBlock(x, 1, z, Blocks.WATER);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.FISHING_ROD));
        Result first = new Result();
        ExecutionCoordinator firstRunner = runner(c, first);
        FishTask task = new FishTask(2, () -> 20);
        firstRunner.start(task, "fish");
        Result second = new Result();
        ExecutionCoordinator secondRunner = runner(c, second);
        String[] saved = {null};
        FishTask[] restored = {null};
        boolean[] reloaded = {false};
        h.succeedWhen(() -> {
            if (!reloaded[0]) {
                firstRunner.tick();
                if (first.status == null
                        && nonRodCount(c) > 0
                        && task.saveData().endsWith("|1")) {
                    saved[0] = task.saveData();
                    firstRunner.stop("simulated reload");
                    restored[0] = (FishTask) FishCheckpoints.fish(
                                    new dev.friendai.task.TaskState(FishTask.TYPE, saved[0]),
                                    new dev.friendai.task.TaskContext(c, h.getLevel()))
                            .orElseThrow();
                    secondRunner.start(restored[0], "fish");
                    reloaded[0] = true;
                }
                h.assertTrue(reloaded[0], "waiting for the first verified catch before reload");
            }
            h.assertTrue(reloaded[0], "waiting for reload");
            secondRunner.tick();
            h.assertTrue(
                    second.status == TaskStatus.SUCCESS, "not finished yet: " + second.status + " " + second.summary);
            h.assertTrue(second.summary.startsWith("caught 2"), "summary was " + second.summary);
            h.assertValueEqual(nonRodCount(c), 2, "one catch before reload plus one after, never two more");
            h.assertValueEqual(restored[0].saveData(), "v1|2|2", "restored task finishes its own remaining count");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void aCheckpointDuringCollectingDoesNotCountTheUncollectedCatch(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 4; x <= 6; x++) {
            for (int z = 4; z <= 6; z++) {
                h.setBlock(x, 1, z, Blocks.WATER);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.FISHING_ROD));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        FishTask task = new FishTask(1, () -> 20);
        runner.start(task, "fish");
        boolean[] sawDrop = {false};
        h.succeedWhen(() -> {
            runner.tick();
            boolean drop = !h.getLevel()
                    .getEntitiesOfClass(
                            net.minecraft.world.entity.item.ItemEntity.class,
                            new AABB(c.blockPosition()).inflate(12),
                            e -> e.isAlive() && !e.isRemoved() && !e.getItem().is(Items.FISHING_ROD))
                    .isEmpty();
            if (!sawDrop[0] && drop && result.status == null) {
                sawDrop[0] = true;
                h.assertValueEqual(
                        task.saveData(),
                        "v1|1|0",
                        "an uncollected catch is not credited in a checkpoint taken while collecting");
            }
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(nonRodCount(c), 1, "one catch collected");
            h.assertTrue(sawDrop[0], "the catch was seen on the ground before pickup");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1600)
    public void companionAdoptsWildCatWithBait(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setOwner(owner.getUUID());
        Cat cat = h.spawn(EntityTypes.CAT, 6, 2, 4);
        c.inventory().addItem(new ItemStack(Items.COD, 64));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new AdoptPetTask(PetBonds.Kind.CAT), "tame_animal");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(cat.isTame(), "cat not tamed");
            h.assertTrue(cat.getOwner() == c, "the companion must own its pet");
            h.assertFalse(cat.isOrderedToSit(), "an adopted pet follows instead of sitting");
            PetBonds.Bond bond = GameTestSupport.runtime(h.getLevel().getServer())
                    .petBonds()
                    .bond(owner.getUUID(), PetBonds.Kind.CAT)
                    .orElseThrow();
            h.assertValueEqual(bond.entityUuid(), cat.getUUID(), "bonded entity");
            h.assertValueEqual(bond.owner(), owner.getUUID(), "bond owner");
            h.assertValueEqual(bond.state(), PetBonds.State.FOLLOW, "bond state");
            h.assertTrue(bond.companionId() != null, "the bond keeps the companion identity");
            h.assertTrue(c.inventory().countItem(Items.COD) < 64, "bait was consumed on the attempt");
            h.assertTrue(result.summary.contains("adopted a cat"), "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void companionRefusesAPlayerOwnedPet(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerPlayer other =
                GameTestSupport.onlinePlayer(h, "pet-owner", 8, 2, 8, true).player();
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setOwner(owner.getUUID());
        Cat cat = h.spawn(EntityTypes.CAT, 6, 2, 4);
        cat.tame(other);
        c.inventory().addItem(new ItemStack(Items.COD, 8));
        Result result = runOne(c, new AdoptPetTask(PetBonds.Kind.CAT), "tame_animal");
        h.assertValueEqual(result.status, TaskStatus.FAILED, "status");
        h.assertTrue(result.summary.contains("owned pets are left alone"), "summary was " + result.summary);
        h.assertValueEqual(cat.getOwnerReference().getUUID(), other.getUUID(), "the pet keeps its owner");
        h.assertTrue(cat.isTame(), "the pet is still tamed");
        h.assertValueEqual(c.inventory().countItem(Items.COD), 8, "no bait was spent");
        h.assertTrue(
                GameTestSupport.runtime(h.getLevel().getServer())
                        .petBonds()
                        .bond(owner.getUUID(), PetBonds.Kind.CAT)
                        .isEmpty(),
                "no bond was recorded for a player's pet");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void petOrdersStatusAndForgetUpdateTheBond(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setOwner(owner.getUUID());
        Cat cat = h.spawn(EntityTypes.CAT, 6, 2, 4);
        cat.setTame(true, true);
        cat.setOwner(c);
        long now = 10L;
        PetBonds.Bond initial = new PetBonds.Bond(
                PetBonds.Kind.CAT,
                cat.getUUID(),
                owner.getUUID(),
                c.companionId().orElse(null),
                h.getLevel().dimension().identifier().toString(),
                cat.getBlockX(),
                cat.getBlockY(),
                cat.getBlockZ(),
                PetBonds.State.FOLLOW,
                now);
        var service = GameTestSupport.runtime(h.getLevel().getServer()).petBonds();
        service.record(owner.getUUID(), initial, now);

        Result sit = runOne(c, new PetOrderTask(PetBonds.Kind.CAT, "sit"), "tame_animal");
        h.assertValueEqual(sit.status, TaskStatus.SUCCESS, "sit status " + sit.summary);
        h.assertTrue(cat.isOrderedToSit(), "sit stops following");
        h.assertValueEqual(
                service.bond(owner.getUUID(), PetBonds.Kind.CAT).orElseThrow().state(),
                PetBonds.State.SIT,
                "sit state");

        Result call = runOne(c, new PetOrderTask(PetBonds.Kind.CAT, "call"), "tame_animal");
        h.assertValueEqual(call.status, TaskStatus.SUCCESS, "call status " + call.summary);
        h.assertFalse(cat.isOrderedToSit(), "call frees the pet to follow");
        h.assertValueEqual(
                service.bond(owner.getUUID(), PetBonds.Kind.CAT).orElseThrow().state(),
                PetBonds.State.FOLLOW,
                "call state");

        Result home = runOne(c, new PetOrderTask(PetBonds.Kind.CAT, "home"), "tame_animal");
        h.assertValueEqual(home.status, TaskStatus.SUCCESS, "home status " + home.summary);
        PetBonds.Bond homeBond =
                service.bond(owner.getUUID(), PetBonds.Kind.CAT).orElseThrow();
        h.assertValueEqual(homeBond.state(), PetBonds.State.HOME, "home state");
        h.assertValueEqual(homeBond.x(), cat.getBlockX(), "home anchor x");

        Result status = runOne(c, new PetStatusTask(PetBonds.Kind.CAT), "tame_animal");
        h.assertValueEqual(status.status, TaskStatus.SUCCESS, "status " + status.summary);
        h.assertTrue(
                status.summary.contains(PetBonds.location(homeBond).orElseThrow()), "status was " + status.summary);
        h.assertTrue(status.summary.contains("home"), "status was " + status.summary);

        Result forget = runOne(c, new PetOrderTask(PetBonds.Kind.CAT, "forget"), "tame_animal");
        h.assertValueEqual(forget.status, TaskStatus.SUCCESS, "forget status " + forget.summary);
        h.assertTrue(service.bond(owner.getUUID(), PetBonds.Kind.CAT).isEmpty(), "bond removed");
        h.assertValueEqual(cat.getOwnerReference().getUUID(), owner.getUUID(), "forgetting hands the pet to the owner");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void petBondTickRebindsAndAppliesState(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setOwner(owner.getUUID());
        Cat cat = h.spawn(EntityTypes.CAT, 6, 2, 4);
        cat.setTame(true, true);
        long now = 10L;
        var service = GameTestSupport.runtime(h.getLevel().getServer()).petBonds();
        service.record(
                owner.getUUID(),
                new PetBonds.Bond(
                        PetBonds.Kind.CAT,
                        cat.getUUID(),
                        owner.getUUID(),
                        c.companionId().orElse(null),
                        h.getLevel().dimension().identifier().toString(),
                        cat.getBlockX(),
                        cat.getBlockY(),
                        cat.getBlockZ(),
                        PetBonds.State.SIT,
                        now),
                now);
        service.tick(c);
        h.assertTrue(cat.getOwner() == c, "a stale or absent owner link is bound to the companion");
        h.assertTrue(cat.isOrderedToSit(), "the stored sit state is applied");
        PetBonds.Bond refreshed =
                service.bond(owner.getUUID(), PetBonds.Kind.CAT).orElseThrow();
        h.assertValueEqual(refreshed.x(), cat.getBlockX(), "last seen x");
        h.assertValueEqual(refreshed.state(), PetBonds.State.SIT, "state kept");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void bondedPetFollowsTheCompanion(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        Cat cat = h.spawn(EntityTypes.CAT, 13, 2, 2);
        cat.setTame(true, true);
        cat.setOwner(c);
        cat.setOrderedToSit(false);
        cat.setInSittingPose(false);
        double start = cat.distanceTo(c);
        h.succeedWhen(() -> {
            h.assertTrue(cat.distanceTo(c) < start - 2.0, "the cat did not follow: " + cat.distanceTo(c));
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void horseStatusAndMountedFollow(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "mounted-owner", 12, 2, 2, true);
        ServerPlayer owner = ownerOnline.player();
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        var horse = h.spawn(EntityTypes.HORSE, 4, 2, 2);
        horse.setTamed(true);
        horse.setOwner(owner);
        horse.setItemSlot(EquipmentSlot.SADDLE, new ItemStack(Items.SADDLE));
        long now = 10L;
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        HorseBond.Bond bond = new HorseBond.Bond(
                horse.getUUID(),
                owner.getUUID(),
                h.getLevel().dimension().identifier().toString(),
                horse.getBlockX(),
                horse.getBlockY(),
                horse.getBlockZ(),
                true,
                now);
        runtime.horseBonds().record(owner.getUUID(), bond, now);
        Result status = runOne(c, new HorseStatusTask(), "tame_animal");
        h.assertValueEqual(status.status, TaskStatus.SUCCESS, "status " + status.summary);
        h.assertTrue(status.summary.contains(HorseBond.location(bond).orElseThrow()), "status was " + status.summary);

        double startDistance = horse.distanceTo(owner);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MountedFollowTask(), "tame_animal");
        h.succeedWhen(() -> {
            if (result.status == null) runner.tick();
            String diag = " c=" + c.position() + " veh=" + c.getVehicle() + " horse=" + horse.position()
                    + " vel=" + horse.getDeltaMovement() + " owner=" + owner.position()
                    + " water=" + horse.isInWater() + " ground=" + horse.onGround()
                    + " hurt=" + horse.hurtTime + " health=" + horse.getHealth()
                    + " zza=" + horse.zza + " xxa=" + horse.xxa + " speed=" + horse.getSpeed()
                    + " yaw=" + horse.getYRot() + " tamed=" + horse.isTamed() + " saddled=" + horse.isSaddled()
                    + " driver=" + horse.getControllingPassenger();
            h.assertTrue(
                    result.status == TaskStatus.SUCCESS,
                    "not finished: " + result.status + " " + result.summary + diag);
            h.assertTrue(result.summary.contains("rode my horse"), "summary was " + result.summary + diag);
            h.assertTrue(c.getVehicle() == null, "companion dismounts on arrival" + diag);
            h.assertTrue(horse.distanceTo(owner) < startDistance - 1.0, "the horse really moved" + diag);
            h.assertTrue(c.distanceTo(owner) <= 6.0, "companion came near the owner" + diag);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void mountedFollowDismountsWhenHurtAndWalks(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "hurt-owner", 9, 2, 2, true).player();
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        var horse = h.spawn(EntityTypes.HORSE, 4, 2, 2);
        horse.setTamed(true);
        horse.setOwner(owner);
        horse.setItemSlot(EquipmentSlot.SADDLE, new ItemStack(Items.SADDLE));
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        runtime.horseBonds()
                .record(
                        owner.getUUID(),
                        new HorseBond.Bond(
                                horse.getUUID(),
                                owner.getUUID(),
                                h.getLevel().dimension().identifier().toString(),
                                horse.getBlockX(),
                                horse.getBlockY(),
                                horse.getBlockZ(),
                                true,
                                10L),
                        10L);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MountedFollowTask(), "tame_animal");
        boolean[] hurt = {false};
        h.succeedWhen(() -> {
            if (result.status == null) {
                if (!hurt[0] && c.getVehicle() == horse) {
                    hurt[0] = true;
                    horse.hurtServer(h.getLevel(), h.getLevel().damageSources().generic(), 1.0F);
                }
                runner.tick();
            }
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.contains("hurt"), "summary was " + result.summary);
            h.assertTrue(result.summary.contains("walked to the owner"), "summary was " + result.summary);
            h.assertTrue(c.getVehicle() == null, "companion dismounted");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void mountedFollowDismountsInWaterAndWalks(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "water-owner", 10, 2, 2, true).player();
        h.setBlock(4, 2, 2, Blocks.WATER);
        h.setBlock(4, 3, 2, Blocks.WATER);
        h.setBlock(5, 2, 2, Blocks.WATER);
        h.setBlock(5, 3, 2, Blocks.WATER);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        var horse = h.spawn(EntityTypes.HORSE, 4, 2, 2);
        horse.setTamed(true);
        horse.setOwner(owner);
        horse.setItemSlot(EquipmentSlot.SADDLE, new ItemStack(Items.SADDLE));
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        runtime.horseBonds()
                .record(
                        owner.getUUID(),
                        new HorseBond.Bond(
                                horse.getUUID(),
                                owner.getUUID(),
                                h.getLevel().dimension().identifier().toString(),
                                horse.getBlockX(),
                                horse.getBlockY(),
                                horse.getBlockZ(),
                                true,
                                10L),
                        10L);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MountedFollowTask(), "tame_animal");
        h.succeedWhen(() -> {
            if (result.status == null) runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.contains("water"), "summary was " + result.summary);
            h.assertTrue(result.summary.contains("walked to the owner"), "summary was " + result.summary);
            h.assertTrue(c.getVehicle() == null, "companion dismounted");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void mountedFollowJumpsASingleBlockStep(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "jump-owner", 11, 2, 2, true).player();
        h.setBlock(6, 2, 2, Blocks.STONE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        var horse = h.spawn(EntityTypes.HORSE, 4, 2, 2);
        horse.setTamed(true);
        horse.setOwner(owner);
        horse.setItemSlot(EquipmentSlot.SADDLE, new ItemStack(Items.SADDLE));
        GameTestSupport.runtime(h.getLevel().getServer())
                .horseBonds()
                .record(
                        owner.getUUID(),
                        new HorseBond.Bond(
                                horse.getUUID(),
                                owner.getUUID(),
                                h.getLevel().dimension().identifier().toString(),
                                horse.getBlockX(),
                                horse.getBlockY(),
                                horse.getBlockZ(),
                                true,
                                10L),
                        10L);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MountedFollowTask(), "tame_animal");
        h.succeedWhen(() -> {
            if (result.status == null) runner.tick();
            String diag = " c=" + c.position() + " veh=" + c.getVehicle() + " horse=" + horse.position()
                    + " vel=" + horse.getDeltaMovement() + " owner=" + owner.position()
                    + " water=" + horse.isInWater() + " ground=" + horse.onGround()
                    + " health=" + horse.getHealth();
            h.assertTrue(
                    result.status == TaskStatus.SUCCESS,
                    "not finished: " + result.status + " " + result.summary + diag);
            h.assertTrue(result.summary.contains("rode my horse"), "summary was " + result.summary + diag);
            h.assertTrue(c.distanceTo(owner) <= 6.0, "companion crossed the step" + diag);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1600)
    public void mountedFollowFallsBackToWalkingAtATallObstacle(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "tall-owner", 11, 2, 2, true).player();
        h.setBlock(6, 2, 2, Blocks.STONE);
        h.setBlock(6, 3, 2, Blocks.STONE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        var horse = h.spawn(EntityTypes.HORSE, 4, 2, 2);
        horse.setTamed(true);
        horse.setOwner(owner);
        horse.setItemSlot(EquipmentSlot.SADDLE, new ItemStack(Items.SADDLE));
        GameTestSupport.runtime(h.getLevel().getServer())
                .horseBonds()
                .record(
                        owner.getUUID(),
                        new HorseBond.Bond(
                                horse.getUUID(),
                                owner.getUUID(),
                                h.getLevel().dimension().identifier().toString(),
                                horse.getBlockX(),
                                horse.getBlockY(),
                                horse.getBlockZ(),
                                true,
                                10L),
                        10L);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MountedFollowTask(), "tame_animal");
        h.succeedWhen(() -> {
            if (result.status == null) runner.tick();
            String diag = " c=" + c.position() + " veh=" + c.getVehicle() + " horse=" + horse.position()
                    + " vel=" + horse.getDeltaMovement() + " owner=" + owner.position()
                    + " water=" + horse.isInWater() + " ground=" + horse.onGround()
                    + " health=" + horse.getHealth();
            h.assertTrue(
                    result.status == TaskStatus.SUCCESS,
                    "not finished: " + result.status + " " + result.summary + diag);
            h.assertTrue(result.summary.contains("tall obstacle"), "summary was " + result.summary + diag);
            h.assertTrue(result.summary.contains("walked to the owner"), "summary was " + result.summary + diag);
            h.assertTrue(c.getVehicle() == null, "companion dismounted" + diag);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void mountedFollowStopDismountsTheCompanion(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "stop-owner", 12, 2, 2, true).player();
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        var horse = h.spawn(EntityTypes.HORSE, 4, 2, 2);
        horse.setTamed(true);
        horse.setOwner(owner);
        horse.setItemSlot(EquipmentSlot.SADDLE, new ItemStack(Items.SADDLE));
        GameTestSupport.runtime(h.getLevel().getServer())
                .horseBonds()
                .record(
                        owner.getUUID(),
                        new HorseBond.Bond(
                                horse.getUUID(),
                                owner.getUUID(),
                                h.getLevel().dimension().identifier().toString(),
                                horse.getBlockX(),
                                horse.getBlockY(),
                                horse.getBlockZ(),
                                true,
                                10L),
                        10L);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MountedFollowTask(), "tame_animal");
        boolean[] stopped = {false};
        h.succeedWhen(() -> {
            if (!stopped[0] && c.getVehicle() == horse) {
                stopped[0] = true;
                runner.stopAll("owner said stop");
            }
            if (result.status == null) runner.tick();
            h.assertTrue(stopped[0], "never mounted the horse");
            h.assertValueEqual(result.cancelled, 1, "the ride was cancelled");
            h.assertTrue(c.getVehicle() == null, "a stop dismounts the companion");
        });
    }

    private static int nonRodCount(CompanionEntity companion) {
        int total = 0;
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty() && !stack.is(Items.FISHING_ROD)) total += stack.getCount();
        }
        return total;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void tamedWolfGetsCarriedWolfArmor(GameTestHelper h) {
        GameTestSupport.platformAt(h, 294, 16);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "wolf-armor-owner", 2, 295, 2, true);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 295, 2);
        c.setOwner(ownerOnline.player().getUUID());
        Wolf wolf = h.spawn(EntityTypes.WOLF, 5, 295, 4);
        c.inventory().addItem(new ItemStack(Items.BONE, 64));
        c.inventory().addItem(new ItemStack(Items.WOLF_ARMOR, 1));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TameTask("wolf", 1), "tame_animal");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(wolf.getItemBySlot(EquipmentSlot.BODY).is(Items.WOLF_ARMOR), "wolf armor was not equipped");
            h.assertValueEqual(c.inventory().countItem(Items.WOLF_ARMOR), 0, "armor consumed once");
            h.assertTrue(result.summary.contains("armored it"), "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void tamedDonkeyGetsAChestAndExposesItsStorage(GameTestHelper h) {
        GameTestSupport.platformAt(h, 296, 16);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "llama-chest-owner", 2, 297, 2, true);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 297, 2);
        c.setOwner(ownerOnline.player().getUUID());
        net.minecraft.world.entity.animal.equine.Donkey llama = h.spawn(EntityTypes.DONKEY, 5, 297, 4);
        c.inventory().addItem(new ItemStack(Items.CHEST, 1));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TameTask("donkey", 1), "tame_animal");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(llama.hasChest(), "llama has no chest");
            h.assertTrue(result.summary.contains("gave it a chest"), "summary was " + result.summary);
            var found = dev.friendai.task.interact.ContainerAccess.entityAt(h.getLevel(), llama.getUUID());
            h.assertTrue(
                    found.isPresent(),
                    "no storage: cols=" + llama.getInventoryColumns() + " size=" + llama.getInventorySize() + " alive="
                            + llama.isAlive() + " same=" + (h.getLevel().getEntity(llama.getUUID()) == llama));
            var storage = found.orElseThrow();
            h.assertTrue(storage.getContainerSize() > 0, "chested llama storage is empty");
            storage.setItem(0, new ItemStack(Items.DIAMOND, 3));
            h.assertValueEqual(storage.getItem(0).getCount(), 3, "stored diamonds");
        });
    }
}
