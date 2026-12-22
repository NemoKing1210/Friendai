package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.combat.minecraft.CombatController;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownSplashPotion;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.phys.EntityHitResult;

/** Splash potion effects through the real projectile, and the controller's consumption rules. */
public class CombatPotionTests {

    private static void splash(
            GameTestHelper h,
            CompanionEntity c,
            Zombie target,
            net.minecraft.core.Holder<net.minecraft.world.item.alchemy.Potion> potion) {
        ItemStack stack = PotionContents.createItemStack(Items.SPLASH_POTION, potion);
        ThrownSplashPotion thrown = new ThrownSplashPotion(h.getLevel(), c, stack);
        thrown.setPos(target.getX(), target.getY(), target.getZ());
        thrown.onHitAsPotion(h.getLevel(), stack, new EntityHitResult(target));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void splashProjectileAppliesExpectedEffects(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Zombie zombie = undeadAt(h, 5, 2, 2, 50.0f);
        h.runAfterDelay(2, () -> {
            float before = zombie.getHealth();
            splash(h, c, zombie, Potions.HARMING);
            h.assertTrue(
                    zombie.getHealth() > before,
                    "harming must heal an undead target; health " + before + " -> " + zombie.getHealth());
            h.succeed();
        });
    }

    /**
     * Vanilla semantics for the undead: a harming splash heals it and a healing splash hurts it. The splashes land one
     * tick after both zombies are spawned, because a splash asks the level for the entities around the impact and an
     * entity spawned and queried in the same tick was missed once in a full-suite run; the health is compared around
     * the call, so a zombie that burned in the meantime cannot pass for a damaged one.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void undeadEffectSemanticsMatchVanilla(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Zombie healedByHarm = undeadAt(h, 2, 2, 2, 50.0f);
        Zombie hurtByHealing = undeadAt(h, 12, 2, 12, 100.0f);
        h.runAfterDelay(2, () -> {
            float beforeHeal = healedByHarm.getHealth();
            float beforeHurt = hurtByHealing.getHealth();
            splash(h, c, healedByHarm, Potions.HARMING);
            splash(h, c, hurtByHealing, Potions.HEALING);
            h.assertTrue(
                    healedByHarm.getHealth() > beforeHeal,
                    "harming did not heal the undead: " + beforeHeal + " -> " + healedByHarm.getHealth());
            h.assertTrue(
                    hurtByHealing.getHealth() < beforeHurt,
                    "healing did not hurt the undead: " + beforeHurt + " -> " + hurtByHealing.getHealth());
            h.succeed();
        });
    }

    /** Spawns an undead target with a wide health bar and fails loudly when the level did not take it. */
    private static Zombie undeadAt(GameTestHelper h, int x, int y, int z, float health) {
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, x, y, z);
        zombie.setNoAi(true);
        zombie.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH)
                .setBaseValue(100.0);
        zombie.setHealth(health);
        h.assertTrue(
                h.getLevel().getEntity(zombie.getId()) == zombie,
                "the zombie at " + x + " " + y + " " + z + " was not added to the level");
        return zombie;
    }

    @GameTest(structure = GameTestArenas.ARENA_24, maxTicks = 300)
    public void potionKillIsCreditedToCompanion(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setCombatSettings(c.combatSettings().withSplashPotions(true));
        c.inventory().addItem(PotionContents.createItemStack(Items.SPLASH_POTION, Potions.HARMING));
        var spider = h.spawnWithNoFreeWill(EntityTypes.SPIDER, 8, 2, 2);
        spider.setNoAi(true);
        spider.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH)
                .setBaseValue(20.0);
        spider.setHealth(2.0f);
        h.runAfterDelay(10, () -> c.combatController().fight(spider));
        h.succeedWhen(() -> {
            h.assertTrue(
                    spider.isDeadOrDying() || spider.isRemoved(),
                    "spider should be killed by the potion: health " + spider.getHealth() + ", state "
                            + c.combatController().state() + ", potions left "
                            + c.inventory().countItem(Items.SPLASH_POTION));
            h.assertTrue(
                    c.combatController().state() == dev.friendai.features.combat.minecraft.CombatController.State.IDLE,
                    "waiting for fight end");
            h.assertTrue(
                    c.combatController().lastFightKilled(),
                    "potion kill was not credited: " + c.combatController().lastFightOutcome());
            h.assertValueEqual(
                    c.combatController().lastFightOutcome(),
                    dev.friendai.features.combat.minecraft.CombatController.FightOutcome.KILLED,
                    "outcome");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_24, maxTicks = 300)
    public void aNonHarmfulSplashBeforeAHarmfulOneIsSkipped(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setCombatSettings(c.combatSettings().withSplashPotions(true));
        c.inventory().addItem(PotionContents.createItemStack(Items.SPLASH_POTION, Potions.HEALING));
        c.inventory().addItem(PotionContents.createItemStack(Items.SPLASH_POTION, Potions.HARMING));
        var spider = h.spawnWithNoFreeWill(EntityTypes.SPIDER, 8, 2, 2);
        spider.setNoAi(true);
        spider.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH)
                .setBaseValue(20.0);
        spider.setHealth(2.0f);
        h.runAfterDelay(10, () -> c.combatController().fight(spider));
        h.succeedWhen(() -> {
            h.assertTrue(
                    spider.isDeadOrDying() || spider.isRemoved(),
                    "the harming potion after the healing one should kill the spider: health " + spider.getHealth()
                            + ", state " + c.combatController().state() + ", potions left "
                            + c.inventory().countItem(Items.SPLASH_POTION));
            h.assertTrue(c.combatController().state() == CombatController.State.IDLE, "waiting for fight end");
            h.assertValueEqual(c.combatController().lastFightOutcome(), CombatController.FightOutcome.KILLED, "kill");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_24, maxTicks = 200)
    public void blockedThrowConsumesNothing(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setCombatSettings(c.combatSettings().withSplashPotions(true));
        c.inventory().addItem(PotionContents.createItemStack(Items.SPLASH_POTION, Potions.HARMING));
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 22, 2, 2);
        zombie.setNoAi(true);
        h.runAfterDelay(10, () -> c.combatController().fight(zombie));
        h.runAfterDelay(40, () -> {
            h.assertValueEqual(c.inventory().countItem(Items.SPLASH_POTION), 1, "an out-of-range potion was consumed");
            h.assertTrue(
                    h.getLevel()
                            .getEntitiesOfClass(
                                    ThrownSplashPotion.class, c.getBoundingBox().inflate(24.0))
                            .isEmpty(),
                    "a potion was thrown out of range");
            zombie.kill(h.getLevel());
            c.combatController().stopFight();
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void validThrowConsumesExactlyOnce(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setCombatSettings(c.combatSettings().withSplashPotions(true));
        c.inventory().addItem(PotionContents.createItemStack(Items.SPLASH_POTION, Potions.HARMING));
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 8, 2, 2);
        zombie.setNoAi(true);
        zombie.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH)
                .setBaseValue(100.0);
        zombie.setHealth(100.0f);
        h.runAfterDelay(10, () -> c.combatController().fight(zombie));
        h.succeedWhen(() -> {
            int left = c.inventory().countItem(Items.SPLASH_POTION);
            h.assertTrue(left == 0, "waiting for the potion throw");
            h.assertValueEqual(left, 0, "the potion count went negative or duplicated");
            h.assertTrue(
                    h.getLevel()
                                    .getEntitiesOfClass(
                                            ThrownSplashPotion.class,
                                            c.getBoundingBox().inflate(24.0))
                                    .size()
                            <= 1,
                    "more than one potion was thrown from one stack");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void companionEatsGoldenAppleWhileFighting(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 8);
        c.setHealth(6.0f);
        c.inventory().addItem(new ItemStack(Items.GOLDEN_APPLE));
        Zombie zombie = undeadAt(h, 9, 2, 8, 100.0f);
        c.combatController().fight(zombie);
        h.runAfterDelay(80, () -> {
            int left = c.inventory().countItem(Items.GOLDEN_APPLE)
                    + (c.getMainHandItem().is(Items.GOLDEN_APPLE) ? 1 : 0);
            h.assertValueEqual(left, 0, "the golden apple was not eaten while fighting");
            h.assertTrue(
                    c.getAbsorptionAmount() > 0.0f || c.getHealth() > 6.0f,
                    "no healing effect after eating: health " + c.getHealth() + ", absorption "
                            + c.getAbsorptionAmount());
            zombie.kill(h.getLevel());
            c.combatController().stopFight();
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aHitInterruptsEatingAndReturnsTheFood(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 8);
        c.setHealth(6.0f);
        c.inventory().addItem(new ItemStack(Items.GOLDEN_APPLE));
        Zombie zombie = undeadAt(h, 9, 2, 8, 100.0f);
        c.combatController().fight(zombie);
        boolean[] hit = {false};
        h.runAfterDelay(5, () -> {
            h.assertTrue(
                    c.combatController().state() == CombatController.State.EATING,
                    "the companion was not eating before the hit: "
                            + c.combatController().state());
            c.hurtServer(h.getLevel(), h.getLevel().damageSources().mobAttack(zombie), 2.0f);
            hit[0] = true;
        });
        h.runAfterDelay(8, () -> {
            h.assertTrue(hit[0], "the hit callback did not run");
            int total = c.inventory().countItem(Items.GOLDEN_APPLE)
                    + (c.getMainHandItem().is(Items.GOLDEN_APPLE) ? 1 : 0);
            h.assertValueEqual(total, 1, "the interrupted golden apple was lost or duplicated");
            h.assertTrue(
                    c.combatController().state() == CombatController.State.FIGHTING
                            || c.combatController().state() == CombatController.State.EATING,
                    "the companion did not return to the fight after the hit: "
                            + c.combatController().state());
            zombie.kill(h.getLevel());
            c.combatController().stopFight();
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void lastPotionNeverHitsFriendlies(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 5, 2, 2);
        zombie.setNoAi(true);
        var owner = GameTestSupport.mockPlayerAt(h, 4, 2, 2);
        c.setOwner(owner.getUUID());
        c.setCombatSettings(c.combatSettings().withSplashPotions(true));
        c.inventory().addItem(PotionContents.createItemStack(Items.SPLASH_POTION, Potions.HARMING));
        h.assertValueEqual(
                c.inventory().countItem(Items.SPLASH_POTION),
                1,
                "the test potion was not in the inventory before the fight");
        float ownerHealth = owner.getHealth();
        h.assertTrue(
                dev.friendai.world.targeting.Threats.isProtected(owner, c),
                "the mock owner must count as a protected entity");
        h.assertTrue(
                owner.distanceTo(zombie) <= 4.0,
                "the owner must be inside the impact radius, distance " + owner.distanceTo(zombie));
        h.runAfterDelay(10, () -> c.combatController().fight(zombie));
        h.runAfterDelay(80, () -> {
            h.assertValueEqual(owner.getHealth(), ownerHealth, "the owner took splash damage");
            h.assertValueEqual(
                    c.inventory().countItem(Items.SPLASH_POTION), 1, "a friendly-splash potion was consumed");
            h.assertTrue(
                    h.getLevel()
                            .getEntitiesOfClass(
                                    ThrownSplashPotion.class, c.getBoundingBox().inflate(24.0))
                            .isEmpty(),
                    "a potion was thrown despite the owner inside the impact area");
            zombie.kill(h.getLevel());
            c.combatController().stopFight();
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_24, maxTicks = 300)
    public void lingeringPotionIsThrownAndConsumed(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setCombatSettings(c.combatSettings().withSplashPotions(true));
        c.inventory().addItem(PotionContents.createItemStack(Items.LINGERING_POTION, Potions.HARMING));
        var spider = h.spawnWithNoFreeWill(EntityTypes.SPIDER, 8, 2, 2);
        spider.setNoAi(true);
        spider.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH)
                .setBaseValue(20.0);
        h.runAfterDelay(10, () -> c.combatController().fight(spider));
        h.succeedWhen(() -> {
            h.assertValueEqual(c.inventory().countItem(Items.LINGERING_POTION), 0, "the lingering potion was thrown");
            h.assertTrue(
                    spider.getHealth() < 20.0f || spider.isDeadOrDying() || spider.isRemoved(),
                    "the lingering cloud hurt the spider: " + spider.getHealth());
            h.succeed();
        });
    }
}
