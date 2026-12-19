package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.combat.RetreatPreference;
import dev.friendai.features.combat.minecraft.CombatController;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.skeleton.Skeleton;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;

/** Melee spacing, weapon choice and action-time permission rechecks. */
public class CombatTacticsTests {

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void axeOnlyCombatUsesAxe(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.IRON_AXE));
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 5, 2, 2);
        zombie.setNoAi(true);
        zombie.getAttribute(Attributes.MAX_HEALTH).setBaseValue(100.0);
        zombie.setHealth(100.0f);
        h.runAfterDelay(
                10,
                () -> c.hurtServer(h.getLevel(), h.getLevel().damageSources().mobAttack(zombie), 1.0f));
        h.succeedWhen(() -> {
            h.assertTrue(
                    c.combatController().state() == CombatController.State.FIGHTING,
                    "the reflexive fight did not start: " + c.combatController().state());
            h.assertTrue(
                    c.getMainHandItem().is(Items.IRON_AXE),
                    "the axe was not selected: " + c.getMainHandItem() + ", inventory "
                            + c.inventory().countItem(Items.IRON_AXE));
            zombie.kill(h.getLevel());
            c.combatController().stopFight();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void weaponSwapKeepsOneCopyOnStop(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.IRON_SWORD));
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 5, 2, 2);
        zombie.setNoAi(true);
        zombie.getAttribute(Attributes.MAX_HEALTH).setBaseValue(100.0);
        zombie.setHealth(100.0f);
        c.combatController().fight(zombie);
        h.runAfterDelay(10, () -> {
            h.assertTrue(
                    c.getMainHandItem().is(Items.IRON_SWORD), "the sword was not equipped: " + c.getMainHandItem());
            c.combatController().stopFight();
        });
        h.runAfterDelay(12, () -> {
            int swords = c.inventory().countItem(Items.IRON_SWORD)
                    + (c.getItemBySlot(EquipmentSlot.MAINHAND).is(Items.IRON_SWORD) ? 1 : 0);
            h.assertValueEqual(swords, 1, "the equipped sword was duplicated or lost");
            h.assertTrue(c.getMainHandItem().isEmpty(), "the empty main hand was not restored");
            zombie.kill(h.getLevel());
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void targetBecomingIneligibleBeforeMeleeHitIsNotHit(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        owner.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        ServerPlayer target = GameTestSupport.mockPlayerAt(h, 5, 2, 2);
        target.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setOwner(owner.getUUID());
        c.inventory().addItem(new ItemStack(Items.STONE_SWORD));
        c.combatController().fight(target);
        float before = target.getHealth();
        h.runAfterDelay(20, () -> target.setGameMode(net.minecraft.world.level.GameType.CREATIVE));
        h.runAfterDelay(120, () -> {
            h.assertValueEqual(before, target.getHealth(), "an ineligible target was still hit");
            target.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            target.kill(h.getLevel());
            c.combatController().stopFight();
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void pursuitStopsAtConfiguredLimit(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setCombatSettings(c.combatSettings().withPursuitLimit(8));
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 12, 2, 2);
        zombie.setNoAi(true);
        h.runAfterDelay(10, () -> c.combatController().fight(zombie));
        h.runAfterDelay(40, () -> {
            h.assertTrue(
                    c.combatController().state() == CombatController.State.IDLE,
                    "the companion pursued past the 8-block limit: "
                            + c.combatController().state());
            h.assertTrue(
                    c.combatController().target().isEmpty(),
                    "target after disengage: " + c.combatController().target());
            zombie.kill(h.getLevel());
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void strafesBetweenSwingsAndKeepsFighting(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        c.inventory().addItem(new ItemStack(Items.IRON_SWORD));
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 5, 2, 4);
        zombie.setNoAi(true);
        zombie.getAttribute(Attributes.MAX_HEALTH).setBaseValue(100.0);
        zombie.setHealth(100.0f);
        c.combatController().fight(zombie);
        double startX = c.getX();
        double startZ = c.getZ();
        h.runAfterDelay(60, () -> {
            double moved = Math.hypot(c.getX() - startX, c.getZ() - startZ);
            h.assertTrue(moved > 0.2, "the companion stood still between swings, moved " + moved);
            h.assertTrue(zombie.getHealth() < 100.0f, "the companion did not damage the target");
            h.assertTrue(c.isAlive(), "the companion did not survive the exchange");
            zombie.kill(h.getLevel());
            c.combatController().stopFight();
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void backsOutWhenOutnumberedInReach(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 7);
        c.inventory().addItem(new ItemStack(Items.IRON_SWORD));
        Zombie first = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 8, 2, 7);
        Zombie second = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 7, 2, 8);
        Zombie third = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 6, 2, 7);
        for (Zombie zombie : new Zombie[] {first, second, third}) {
            zombie.setNoAi(true);
            zombie.getAttribute(Attributes.MAX_HEALTH).setBaseValue(100.0);
            zombie.setHealth(100.0f);
        }
        c.combatController().fight(first);
        double startX = c.getX();
        double startZ = c.getZ();
        h.runAfterDelay(10, () -> {
            double moved = Math.hypot(c.getX() - startX, c.getZ() - startZ);
            h.assertTrue(moved > 0.5, "the outnumbered companion did not back out, moved " + moved);
            for (Zombie zombie : new Zombie[] {first, second, third}) {
                zombie.kill(h.getLevel());
            }
            c.combatController().stopFight();
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void smiteWeaponChosenAgainstUndead(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        c.inventory().addItem(new ItemStack(Items.DIAMOND_SWORD));
        ItemStack smite = new ItemStack(Items.IRON_SWORD);
        smite.enchant(
                h.getLevel()
                        .registryAccess()
                        .lookupOrThrow(Registries.ENCHANTMENT)
                        .getOrThrow(Enchantments.SMITE),
                5);
        c.inventory().addItem(smite);
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 8, 2, 4);
        zombie.setNoAi(true);
        zombie.getAttribute(Attributes.MAX_HEALTH).setBaseValue(100.0);
        zombie.setHealth(100.0f);
        c.combatController().fight(zombie);
        h.runAfterDelay(5, () -> {
            h.assertTrue(
                    c.getMainHandItem().is(Items.IRON_SWORD),
                    "the Smite sword was not chosen against the undead: " + c.getMainHandItem());
            h.assertValueEqual(c.inventory().countItem(Items.DIAMOND_SWORD), 1, "the diamond sword was lost");
            zombie.kill(h.getLevel());
            c.combatController().stopFight();
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void axeWeaponChosenAgainstShieldedTarget(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        c.inventory().addItem(new ItemStack(Items.IRON_SWORD));
        c.inventory().addItem(new ItemStack(Items.IRON_AXE));
        Skeleton skeleton = h.spawn(EntityTypes.SKELETON, 8, 2, 4);
        skeleton.setNoAi(true);
        skeleton.getAttribute(Attributes.MAX_HEALTH).setBaseValue(100.0);
        skeleton.setHealth(100.0f);
        skeleton.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
        c.combatController().fight(skeleton);
        h.runAfterDelay(5, () -> {
            h.assertTrue(
                    c.getMainHandItem().is(Items.IRON_AXE),
                    "the axe was not chosen against a shielded target: " + c.getMainHandItem());
            skeleton.kill(h.getLevel());
            c.combatController().stopFight();
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void conservativeRetreatActuallyRetreats(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        c.setCombatSettings(c.combatSettings().withRetreatPreference(RetreatPreference.CONSERVATIVE));
        c.setHealth(c.getMaxHealth() * 0.45F);
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 8, 2, 4);
        zombie.setNoAi(true);
        zombie.getAttribute(Attributes.MAX_HEALTH).setBaseValue(100.0);
        zombie.setHealth(100.0f);
        c.combatController().fight(zombie);
        h.runAfterDelay(5, () -> {
            h.assertValueEqual(
                    CombatController.State.RETREATING,
                    c.combatController().state(),
                    "conservative retreat did not start at 45% health");
            zombie.kill(h.getLevel());
            h.succeed();
        });
    }
}
