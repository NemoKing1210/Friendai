package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionLifeData;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.entity.LookAtOwnerGoal;
import dev.friendai.features.navigation.minecraft.task.JumpTask;
import dev.friendai.features.navigation.minecraft.task.StayTask;
import dev.friendai.features.social.Mood;
import dev.friendai.foundation.movement.BodyFacing;
import dev.friendai.foundation.movement.Facing;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;

public class CompanionEntityTests {
    private static long companionsOf(ServerLevel level, ServerPlayer owner) {
        return level
                .getEntities(
                        EntityTypeTest.forClass(CompanionEntity.class),
                        e -> owner.getUUID().equals(e.ownerUuid()))
                .stream()
                .filter(e -> !e.isRemoved())
                .count();
    }

    /** The mock player logs in at the world origin; move it into the (loaded) test area. */
    @SuppressWarnings("removal")
    static ServerPlayer mockPlayerHere(GameTestHelper h) {
        ServerPlayer player = h.makeMockServerPlayerInLevel();
        var pos = h.absoluteVec(new net.minecraft.world.phys.Vec3(2, 2, 2));
        player.teleportTo(pos.x, pos.y, pos.z);
        return player;
    }

    @GameTest
    public void summonCreatesOneCompanionPerOwner(GameTestHelper h) {
        ServerPlayer player = mockPlayerHere(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        manager.summon(player);
        manager.summon(player);
        h.runAfterDelay(2, () -> {
            h.assertTrue(companionsOf(h.getLevel(), player) == 1, "expected exactly one companion");
            h.succeed();
        });
    }

    @GameTest
    public void theOwnerIdIsSyncedSoTheOutlineCanFindItsCompanion(GameTestHelper h) {
        ServerPlayer player = mockPlayerHere(h);
        CompanionEntity owned = h.spawn(FriendaiEntities.COMPANION, 1, 2, 1);
        owned.setOwner(player.getUUID());
        CompanionEntity orphan = h.spawn(FriendaiEntities.COMPANION, 3, 2, 3);
        h.assertValueEqual(
                owned.syncedOwner(),
                player.getUUID().toString(),
                "the owner id must reach the client, or the outline cannot tell whose companion this is");
        h.assertValueEqual(orphan.syncedOwner(), "", "a body with no owner syncs nothing");
        h.succeed();
    }

    @GameTest
    public void theOutlineSwitchBelongsToTheWorldAndDefaultsOff(GameTestHelper h) {
        ServerPlayer player = mockPlayerHere(h);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(player);
        h.assertFalse(companion.syncedOutline(), "a new companion is never outlined");
        companion.setOutline(true);
        h.assertTrue(companion.syncedOutline(), "the switch must reach the owner's client");
        CompanionLifeData life =
                GameTestSupport.runtime(h.getLevel().getServer()).companionLife();
        h.assertTrue(life.outline(player.getUUID()), "the switch is stored with this world's companion");
        CompoundTag saved = (CompoundTag) CompanionLifeData.TYPE
                .codec()
                .encodeStart(NbtOps.INSTANCE, life)
                .getOrThrow();
        CompanionLifeData loaded =
                CompanionLifeData.TYPE.codec().parse(NbtOps.INSTANCE, saved).getOrThrow();
        h.assertTrue(loaded.outline(player.getUUID()), "the switch must survive a world reload");
        h.succeed();
    }

    @GameTest
    public void companionSavesOwnerAndInventory(GameTestHelper h) {
        ServerPlayer player = mockPlayerHere(h);
        CompanionEntity a = h.spawn(FriendaiEntities.COMPANION, 1, 2, 1);
        a.setOwner(player.getUUID());
        a.inventory().addItem(new ItemStack(Items.OAK_LOG, 5));

        TagValueOutput out = TagValueOutput.createWithContext(
                ProblemReporter.DISCARDING, h.getLevel().registryAccess());
        a.saveWithoutId(out);
        CompoundTag tag = out.buildResult();

        CompanionEntity b = h.spawn(FriendaiEntities.COMPANION, 3, 2, 3);
        b.load(TagValueInput.create(ProblemReporter.DISCARDING, h.getLevel().registryAccess(), tag));

        h.assertTrue(player.getUUID().equals(b.ownerUuid()), "owner not restored");
        h.assertTrue(b.inventory().countItem(Items.OAK_LOG) == 5, "inventory not restored");
        h.succeed();
    }

    @GameTest
    public void carriedArmorIsWornWithoutAnOrder(GameTestHelper h) {
        ServerPlayer player = mockPlayerHere(h);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(player);
        companion.inventory().addItem(new ItemStack(Items.IRON_CHESTPLATE));

        h.succeedWhen(() -> h.assertTrue(
                companion.getItemBySlot(EquipmentSlot.CHEST).is(Items.IRON_CHESTPLATE),
                "a crafted or received armor piece should be worn automatically, got "
                        + companion.getItemBySlot(EquipmentSlot.CHEST)));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void jumpTaskLeavesTheGroundAndLands(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        double ground = companion.getY();
        boolean[] airborne = {false};
        companion.executionCoordinator().start(new JumpTask(), "jump");
        h.succeedWhen(() -> {
            if (companion.getY() > ground + 0.3) {
                airborne[0] = true;
            }
            h.assertTrue(airborne[0], "the companion should leave the ground, y=" + companion.getY());
            h.assertTrue(companion.onGround(), "the companion should land again, y=" + companion.getY());
        });
    }

    @GameTest
    public void workingCompanionDoesNotTurnToTheOwner(GameTestHelper h) {
        ServerPlayer player = mockPlayerHere(h);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(player.getUUID());

        LookAtOwnerGoal goal = new LookAtOwnerGoal(companion);
        companion.executionCoordinator().start(new StayTask(), "stay");
        for (int tick = 0; tick < 200; tick++) {
            h.assertFalse(goal.canUse(), "a companion with a task must keep its eyes on the job, not the owner");
        }
        h.succeed();
    }

    @GameTest
    public void idleCompanionGlancesAtItsOwner(GameTestHelper h) {
        ServerPlayer player = mockPlayerHere(h);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(player.getUUID());

        LookAtOwnerGoal goal = new LookAtOwnerGoal(companion);
        boolean glances = false;
        for (int tick = 0; tick < 500 && !glances; tick++) {
            glances = goal.canUse();
        }
        h.assertTrue(glances, "an idle companion standing next to its owner should look at them now and then");
        h.succeed();
    }

    @GameTest(maxTicks = 300)
    public void idleGesturesMakeSmallOccasionalGestures(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.body().setIdleLook(false);
        float[] baseYaw = {companion.getYRot()};
        boolean[] enabled = {false};
        boolean[] activeSeen = {false};
        boolean[] ended = {false};
        boolean[] secondGesture = {false};
        float[] maxPitch = {0.0f};
        float[] maxYawOffset = {0.0f};
        int[] ticksAfterEnd = {0};

        h.runAfterDelay(20, () -> {
            h.assertFalse(
                    companion.facing().source() == BodyFacing.Source.ACTION, "idle gestures must stay off by default");
            baseYaw[0] = companion.getYRot();
            companion.body().setIdleGestures(true);
            enabled[0] = true;
        });

        h.succeedWhen(() -> {
            h.assertTrue(enabled[0], "waiting for the idle-gestures-off check");
            boolean active = companion.facing().source() == BodyFacing.Source.ACTION;
            if (!ended[0]) {
                if (active) {
                    activeSeen[0] = true;
                    maxPitch[0] = Math.max(maxPitch[0], Math.abs(companion.getXRot()));
                    maxYawOffset[0] = Math.max(maxYawOffset[0], Facing.difference(companion.getYRot(), baseYaw[0]));
                    h.assertTrue(maxPitch[0] <= 30.0f, "the nod must stay small: " + maxPitch[0]);
                    h.assertTrue(maxYawOffset[0] <= 40.0f, "the head shake must stay small: " + maxYawOffset[0]);
                } else if (activeSeen[0]) {
                    ended[0] = true;
                    h.assertTrue(
                            maxPitch[0] > 1.0f || maxYawOffset[0] > 1.0f,
                            "the idle gesture must actually move the body facing");
                }
                h.assertTrue(ended[0], "the idle gesture should start and finish on its own");
            }
            if (active) {
                secondGesture[0] = true;
            }
            ticksAfterEnd[0]++;
            h.assertFalse(secondGesture[0], "a second idle gesture started inside the cooldown");
            h.assertTrue(
                    ticksAfterEnd[0] >= 100,
                    "waiting through the idle gesture cooldown (" + ticksAfterEnd[0] + " ticks)");
        });
    }

    @GameTest(maxTicks = 120)
    public void idleFollowingKeepsTheFaceCalm(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(UUID.randomUUID());
        h.runAfterDelay(30, () -> {
            h.assertTrue(
                    companion.executionCoordinator().currentIsDefaultActivity(),
                    "the quiet follow should be the active default: "
                            + companion.executionCoordinator().currentToolName());
            h.assertValueEqual(companion.syncedMood(), Mood.CALM, "following is not focused work");
            h.succeed();
        });
    }

    @GameTest
    public void collectNearbyItemsMovesStacks(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        var pos = companion.position();
        ItemEntity item = new ItemEntity(h.getLevel(), pos.x + 1, pos.y, pos.z, new ItemStack(Items.COBBLESTONE, 3));
        h.getLevel().addFreshEntity(item);
        int moved = companion.collectNearbyItems(2.0);
        h.assertTrue(moved == 3, "moved " + moved + " items, expected 3");
        h.assertTrue(item.isRemoved(), "item entity should be removed");
        h.assertTrue(companion.inventory().countItem(Items.COBBLESTONE) == 3, "cobblestone not in inventory");
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void filteredCollectionWaitsForThePickupDelay(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        var pos = companion.position();
        ItemEntity item = new ItemEntity(h.getLevel(), pos.x + 1, pos.y, pos.z, new ItemStack(Items.COBBLESTONE, 2));
        item.setDefaultPickUpDelay();
        h.getLevel().addFreshEntity(item);
        int[] ticks = {0};
        h.succeedWhen(() -> {
            ticks[0]++;
            companion.collectNearbyItems(2.0, e -> !e.hasPickUpDelay());
            if (ticks[0] < 8) {
                h.assertValueEqual(companion.inventory().countItem(Items.COBBLESTONE), 0, "collected too early");
            }
            if (ticks[0] >= 15) {
                h.assertValueEqual(
                        companion.inventory().countItem(Items.COBBLESTONE), 2, "not collected after the delay");
            }
        });
    }

    @GameTest
    public void dismissRemovesCompanion(GameTestHelper h) {
        ServerPlayer player = mockPlayerHere(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        manager.summon(player);
        h.assertTrue(manager.dismiss(player), "dismiss should report success");
        h.assertTrue(manager.find(player.getUUID()).isEmpty(), "companion should be gone");
        h.assertTrue(!manager.dismiss(player), "second dismiss should report no companion");
        h.succeed();
    }

    @SuppressWarnings("unused")
    private static void unused(EntityType<?> t, Entity e) {}

    @GameTest
    public void combatSettingsRoundTrip(GameTestHelper h) {
        CompanionEntity a = h.spawn(FriendaiEntities.COMPANION, 1, 2, 1);
        dev.friendai.features.combat.CombatSettings settings = new dev.friendai.features.combat.CombatSettings(
                dev.friendai.features.combat.ProtectionPolicy.SELF_ONLY,
                dev.friendai.features.combat.FightingStyle.RANGED,
                true,
                40,
                dev.friendai.features.combat.RetreatPreference.CONSERVATIVE);
        a.setCombatSettings(settings);
        TagValueOutput out = TagValueOutput.createWithContext(
                ProblemReporter.DISCARDING, h.getLevel().registryAccess());
        a.saveWithoutId(out);

        CompanionEntity b = h.spawn(FriendaiEntities.COMPANION, 3, 2, 3);
        b.load(TagValueInput.create(ProblemReporter.DISCARDING, h.getLevel().registryAccess(), out.buildResult()));
        h.assertValueEqual(b.combatSettings(), settings, "combat settings did not round-trip");
        h.succeed();
    }

    @GameTest
    public void malformedCombatSettingsUseSafeDefaults(GameTestHelper h) {
        TagValueOutput out = TagValueOutput.createWithContext(
                ProblemReporter.DISCARDING, h.getLevel().registryAccess());
        out.putString(
                "CombatSettings", "protection=guard;style=balanced;splashPotions=false;pursuit=99;retreat=standard");
        CompanionEntity loaded = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        loaded.load(
                TagValueInput.create(ProblemReporter.DISCARDING, h.getLevel().registryAccess(), out.buildResult()));
        h.assertValueEqual(
                loaded.combatSettings(),
                dev.friendai.features.combat.CombatSettings.defaults(),
                "malformed settings must fall back to the whole safe default");
        h.assertValueEqual(
                loaded.combatSettings().protection(),
                dev.friendai.features.combat.ProtectionPolicy.BODYGUARD,
                "malformed data must not silently grant guard behaviour");
        h.succeed();
    }

    @GameTest
    public void settingsRemainIndependentPerOwner(GameTestHelper h) {
        CompanionEntity a = h.spawn(FriendaiEntities.COMPANION, 1, 2, 1);
        CompanionEntity b = h.spawn(FriendaiEntities.COMPANION, 3, 2, 3);
        a.setCombatSettings(a.combatSettings()
                .withProtection(dev.friendai.features.combat.ProtectionPolicy.SELF_ONLY)
                .withPursuitLimit(12));
        b.setCombatSettings(b.combatSettings()
                .withProtection(dev.friendai.features.combat.ProtectionPolicy.GUARD)
                .withPursuitLimit(48));
        h.assertValueEqual(
                a.combatSettings().protection(),
                dev.friendai.features.combat.ProtectionPolicy.SELF_ONLY,
                "first owner settings changed");
        h.assertValueEqual(
                b.combatSettings().protection(),
                dev.friendai.features.combat.ProtectionPolicy.GUARD,
                "second owner settings changed");
        h.assertValueEqual(a.combatSettings().pursuitLimitBlocks(), 12, "first pursuit changed");
        h.assertValueEqual(b.combatSettings().pursuitLimitBlocks(), 48, "second pursuit changed");
        h.succeed();
    }
}
