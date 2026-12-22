package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.combat.minecraft.CombatController;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;

/** Bow combat, ammunition accounting and item restoration. */
public class CombatRangedTests {

    private static ItemStack infinityBow(GameTestHelper h) {
        ItemStack bow = new ItemStack(Items.BOW);
        bow.enchant(
                h.getLevel()
                        .registryAccess()
                        .lookupOrThrow(Registries.ENCHANTMENT)
                        .getOrThrow(Enchantments.INFINITY),
                1);
        return bow;
    }

    private static int flyingArrows(GameTestHelper h, CompanionEntity c) {
        return h
                .getLevel()
                .getEntitiesOfClass(AbstractArrow.class, c.getBoundingBox().inflate(32.0))
                .stream()
                .filter(arrow -> arrow.getOwner() == c)
                .mapToInt(arrow -> 1)
                .sum();
    }

    private static int arrowsInWorld(GameTestHelper h, CompanionEntity c) {
        return c.inventory().countItem(Items.ARROW) + flyingArrows(h, c);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 500)
    public void arrowKillIsCreditedToCompanion(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.BOW));
        c.inventory().addItem(new ItemStack(Items.ARROW, 8));
        var husk = h.spawnWithNoFreeWill(EntityTypes.HUSK, 13, 2, 2);
        husk.setNoAi(true);
        husk.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1.0);
        husk.setHealth(1.0f);
        h.runAfterDelay(
                20,
                () -> c.hurtServer(h.getLevel(), h.getLevel().damageSources().mobAttack(husk), 1.0f));
        h.succeedWhen(() -> {
            h.assertTrue(
                    husk.isDeadOrDying() || husk.isRemoved(),
                    "husk should be shot: health " + husk.getHealth() + ", state "
                            + c.combatController().state());
            h.assertTrue(c.combatController().state() == CombatController.State.IDLE, "waiting for fight end");
            h.assertTrue(
                    c.combatController().lastFightKilled(),
                    "arrow kill was not credited: " + c.combatController().lastFightOutcome());
            h.assertValueEqual(
                    c.combatController().lastFightOutcome(), CombatController.FightOutcome.KILLED, "outcome");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 500)
    public void lastArrowConsumedOnce(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.BOW));
        c.inventory().addItem(new ItemStack(Items.ARROW, 1));
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 13, 2, 2);
        zombie.setNoAi(true);
        h.runAfterDelay(
                20,
                () -> c.hurtServer(h.getLevel(), h.getLevel().damageSources().mobAttack(zombie), 1.0f));
        h.succeedWhen(() -> {
            h.assertTrue(c.inventory().countItem(Items.ARROW) == 0 || flyingArrows(h, c) > 0, "waiting for the shot");
            h.assertValueEqual(c.inventory().countItem(Items.ARROW), 0, "the last arrow was not consumed exactly once");
            h.assertValueEqual(flyingArrows(h, c), 1, "the last arrow was duplicated");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 500)
    public void infinityRequiresAnArrowAndPreservesIt(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(infinityBow(h));
        c.inventory().addItem(new ItemStack(Items.ARROW, 1));
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 13, 2, 2);
        zombie.setNoAi(true);
        h.runAfterDelay(
                20,
                () -> c.hurtServer(h.getLevel(), h.getLevel().damageSources().mobAttack(zombie), 1.0f));
        h.succeedWhen(() -> {
            h.assertTrue(flyingArrows(h, c) > 0, "waiting for the Infinity shot");
            h.assertValueEqual(
                    c.inventory().countItem(Items.ARROW),
                    1,
                    "Infinity consumed the only arrow, which vanilla does not do for a normal arrow");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void bowBreakDuringDrawFallsBackWithoutLosingArrows(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ItemStack bow = new ItemStack(Items.BOW);
        bow.setDamageValue(bow.getMaxDamage() - 1);
        c.inventory().addItem(bow);
        c.inventory().addItem(new ItemStack(Items.ARROW, 3));
        c.inventory().addItem(new ItemStack(Items.STONE_SWORD));
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 13, 2, 2);
        zombie.setNoAi(true);
        zombie.getAttribute(Attributes.MAX_HEALTH).setBaseValue(100.0);
        zombie.setHealth(100.0f);
        h.runAfterDelay(
                20,
                () -> c.hurtServer(h.getLevel(), h.getLevel().damageSources().mobAttack(zombie), 1.0f));
        h.runAfterDelay(240, () -> {
            h.assertTrue(c.inventory().countItem(Items.ARROW) <= 3, "arrows were duplicated");
            h.assertTrue(c.inventory().countItem(Items.ARROW) >= 0, "arrows went negative");
            h.assertTrue(
                    !c.getMainHandItem().is(Items.BOW),
                    "the broken bow stayed held: " + c.getMainHandItem() + ", state "
                            + c.combatController().state());
            h.assertTrue(
                    c.getMainHandItem().is(Items.STONE_SWORD)
                            || c.getMainHandItem().isEmpty(),
                    "no melee fallback: " + c.getMainHandItem());
            zombie.kill(h.getLevel());
            c.combatController().stopFight();
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void rangedStyleKitesWhileDrawing(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 8);
        c.setCombatSettings(c.combatSettings().withStyle(dev.friendai.features.combat.FightingStyle.RANGED));
        c.inventory().addItem(new ItemStack(Items.BOW));
        c.inventory().addItem(new ItemStack(Items.ARROW, 8));
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 3, 2, 8);
        zombie.setNoAi(true);
        zombie.getAttribute(Attributes.MAX_HEALTH).setBaseValue(100.0);
        zombie.setHealth(100.0f);
        c.combatController().fight(zombie);
        double startX = c.getX();
        double startZ = c.getZ();
        h.runAfterDelay(35, () -> {
            double moved = Math.hypot(c.getX() - startX, c.getZ() - startZ);
            h.assertTrue(moved > 0.5, "the ranged companion stood still while drawing: moved " + moved);
            h.assertTrue(
                    c.getMainHandItem().is(Items.BOW), "the bow was not held while kiting: " + c.getMainHandItem());
            zombie.kill(h.getLevel());
            c.combatController().stopFight();
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void fullInventoryDoesNotDuplicateWeapon(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.STONE_SWORD));
        for (int i = 1; i < c.inventory().getContainerSize(); i++) {
            c.inventory().addItem(new ItemStack(Items.DIRT, 64));
        }
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 5, 2, 2);
        zombie.setNoAi(true);
        zombie.getAttribute(Attributes.MAX_HEALTH).setBaseValue(100.0);
        zombie.setHealth(100.0f);
        c.combatController().fight(zombie);
        h.runAfterDelay(20, () -> c.combatController().stopFight());
        h.runAfterDelay(22, () -> {
            int swords = c.inventory().countItem(Items.STONE_SWORD)
                    + h
                            .getLevel()
                            .getEntitiesOfClass(
                                    net.minecraft.world.entity.item.ItemEntity.class,
                                    c.getBoundingBox().inflate(8.0))
                            .stream()
                            .filter(item -> item.getItem().is(Items.STONE_SWORD))
                            .mapToInt(item -> item.getItem().getCount())
                            .sum();
            h.assertValueEqual(swords, 1, "the weapon was duplicated or lost with a full inventory");
            h.assertTrue(
                    c.getMainHandItem().isEmpty(), "the previous empty hand was not restored: " + c.getMainHandItem());
            zombie.kill(h.getLevel());
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void bowFightRestoresTheSwordHeldBeforeIt(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, new ItemStack(Items.STONE_SWORD));
        c.inventory().addItem(new ItemStack(Items.BOW));
        c.inventory().addItem(new ItemStack(Items.ARROW, 8));
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 13, 2, 2);
        zombie.setNoAi(true);
        zombie.getAttribute(Attributes.MAX_HEALTH).setBaseValue(100.0);
        zombie.setHealth(100.0f);
        h.runAfterDelay(
                20,
                () -> c.hurtServer(h.getLevel(), h.getLevel().damageSources().mobAttack(zombie), 1.0f));
        h.succeedWhen(() -> {
            h.assertTrue(flyingArrows(h, c) > 0, "waiting for the bow to be drawn: hand " + c.getMainHandItem());
            zombie.kill(h.getLevel());
            c.combatController().stopFight();
            h.assertTrue(
                    c.getMainHandItem().is(Items.STONE_SWORD),
                    "the sword held before the bow fight was not restored: " + c.getMainHandItem());
            h.assertValueEqual(c.inventory().countItem(Items.BOW), 1, "the bow went back to the inventory");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void bowShotPrefersASpectralArrowOverAPlainOne(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ItemStack bow = new ItemStack(Items.BOW);
        c.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, bow);
        c.inventory().addItem(new ItemStack(Items.ARROW, 2));
        c.inventory().addItem(new ItemStack(Items.SPECTRAL_ARROW, 1));
        var husk = h.spawnWithNoFreeWill(EntityTypes.HUSK, 10, 2, 2);
        husk.setNoAi(true);
        AbstractArrow shot = c.hands().shootAt(husk, bow, 1.6f, 0.0f);
        h.assertTrue(shot != null, "the bow shot must fire");
        h.assertValueEqual(c.inventory().countItem(Items.SPECTRAL_ARROW), 0, "spectral arrow spent first");
        h.assertValueEqual(c.inventory().countItem(Items.ARROW), 2, "plain arrows stay for later shots");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void crossbowShotFiresAndSpendsAnArrow(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ItemStack crossbow = new ItemStack(Items.CROSSBOW);
        c.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, crossbow);
        c.inventory().addItem(new ItemStack(Items.ARROW, 2));
        var husk = h.spawnWithNoFreeWill(EntityTypes.HUSK, 10, 2, 2);
        husk.setNoAi(true);
        AbstractArrow shot = c.hands().shootAt(husk, crossbow, 1.6f, 0.0f);
        h.assertTrue(shot != null, "the crossbow shot must fire");
        h.assertValueEqual(c.inventory().countItem(Items.ARROW), 1, "one arrow is spent");
        h.assertTrue(
                !h.getLevel()
                        .getEntitiesOfClass(
                                AbstractArrow.class, c.getBoundingBox().inflate(8.0))
                        .isEmpty(),
                "a real arrow entity was spawned");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void tridentThrowSpawnsAThrownTridentAndSpendsTheTrident(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ItemStack trident = new ItemStack(Items.TRIDENT);
        c.inventory().addItem(trident);
        var husk = h.spawnWithNoFreeWill(EntityTypes.HUSK, 10, 2, 2);
        husk.setNoAi(true);
        var thrown = c.hands().throwTridentAt(husk.getEyePosition(), trident);
        h.assertTrue(thrown != null, "the trident must be thrown");
        h.assertValueEqual(c.inventory().countItem(Items.TRIDENT), 0, "the thrown trident left the bag");
        h.assertTrue(
                h
                        .getLevel()
                        .getEntitiesOfClass(
                                net.minecraft.world.entity.projectile.arrow.ThrownTrident.class,
                                c.getBoundingBox().inflate(8))
                        .stream()
                        .anyMatch(entity -> entity.getOwner() == c),
                "a real ThrownTrident owned by the companion exists");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void utilityThrowsSpawnVanillaProjectilesAndSpendTheirItems(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.SNOWBALL, 2));
        c.inventory().addItem(new ItemStack(Items.EGG, 1));
        c.inventory().addItem(new ItemStack(Items.WIND_CHARGE, 1));
        var aim = c.getEyePosition().add(5, 0, 0);
        h.assertTrue(c.hands().throwItemAt(aim, new ItemStack(Items.SNOWBALL)) != null, "snowball thrown");
        h.assertTrue(c.hands().throwItemAt(aim, new ItemStack(Items.EGG)) != null, "egg thrown");
        h.assertTrue(c.hands().throwItemAt(aim, new ItemStack(Items.WIND_CHARGE)) != null, "wind charge thrown");
        h.assertValueEqual(c.inventory().countItem(Items.SNOWBALL), 1, "one snowball spent");
        h.assertValueEqual(c.inventory().countItem(Items.EGG), 0, "egg spent");
        h.assertValueEqual(c.inventory().countItem(Items.WIND_CHARGE), 0, "wind charge spent");
        h.assertTrue(
                !h.getLevel()
                        .getEntitiesOfClass(
                                net.minecraft.world.entity.projectile.Projectile.class,
                                c.getBoundingBox().inflate(8))
                        .isEmpty(),
                "vanilla projectile entities were spawned");
        h.succeed();
    }
}
