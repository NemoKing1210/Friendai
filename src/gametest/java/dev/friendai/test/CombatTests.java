package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.combat.minecraft.CombatController;
import dev.friendai.features.combat.minecraft.task.AttackPlayerTask;
import dev.friendai.features.combat.minecraft.task.DefendVillageTask;
import dev.friendai.features.combat.minecraft.task.HuntTask;
import dev.friendai.features.inventory.minecraft.task.EquipTask;
import dev.friendai.features.knowledge.search.ExpeditionKitPolicy;
import dev.friendai.features.mining.minecraft.task.MineBlocksTask;
import dev.friendai.features.survival.minecraft.task.EatTask;
import dev.friendai.foundation.movement.PaceMode;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.block.BlockMatcher;
import dev.friendai.world.equipment.Equipment;
import dev.friendai.world.food.Food;
import dev.friendai.world.targeting.Threats;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.PoiTypeTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.chicken.Chicken;
import net.minecraft.world.entity.animal.rabbit.Rabbit;
import net.minecraft.world.entity.animal.wolf.Wolf;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.skeleton.Skeleton;
import net.minecraft.world.entity.monster.zombie.Husk;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.monster.zombie.ZombieVillager;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.raid.Raid;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Blocks;

/** Survival and combat behaviour. Every test spawns its own mobs in its own area. */
public class CombatTests {
    private static final class Notices implements TaskEventSink {
        final List<String> texts = Collections.synchronizedList(new ArrayList<>());
        final List<ItemStack> heldAtStart = Collections.synchronizedList(new ArrayList<>());

        TaskStatus finalStatus;
        String finalSummary;
        final List<String> cancelled = Collections.synchronizedList(new ArrayList<>());

        void reset() {
            finalStatus = null;
            finalSummary = null;
        }

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {
            finalStatus = status;
            finalSummary = summary;
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {
            cancelled.add(toolName + ":" + reason);
        }

        @Override
        public void onNotice(String text) {
            texts.add(text);
        }
    }

    private static void assertClose(GameTestHelper h, double actual, double expected, String what) {
        h.assertTrue(Math.abs(actual - expected) < 1e-6, what + " was " + actual + ", expected " + expected);
    }

    private static Notices listen(CompanionEntity c) {
        Notices notices = new Notices();
        c.executionCoordinator().setEventSink(new TaskEventSink() {
            @Override
            public void onFinished(int id, String toolName, TaskStatus status, String summary) {
                notices.finalStatus = status;
                notices.finalSummary = summary;
            }

            @Override
            public void onCancelled(int id, String toolName, String reason) {}

            @Override
            public void onNotice(String text) {
                notices.texts.add(text);
                if (text.contains("attacked me")) {
                    notices.heldAtStart.add(c.getMainHandItem().copy());
                }
            }
        });
        return notices;
    }

    @GameTest
    public void attributesLikePlayer(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        assertClose(h, c.getAttributeValue(Attributes.ATTACK_DAMAGE), 1.0, "attack damage");
        assertClose(h, c.getAttributeValue(Attributes.ATTACK_SPEED), 4.0, "attack speed");
        h.succeed();
    }

    @GameTest
    public void equipmentTextFormat(GameTestHelper h) {
        CompanionEntity empty = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.assertTrue(
                empty.equipmentText().equals("Wearing: nothing; holding: nothing; combat: bodyguard/balanced"),
                "empty text was " + empty.equipmentText());

        CompanionEntity dressed = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        dressed.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
        dressed.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
        dressed.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_SWORD));
        dressed.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.TORCH));
        h.assertTrue(
                dressed.equipmentText()
                        .equals(
                                "Wearing: iron_helmet, iron_chestplate; holding: iron_sword (offhand: torch); combat: bodyguard/balanced"),
                "dressed text was " + dressed.equipmentText());

        CompanionEntity runner = h.spawn(FriendaiEntities.COMPANION, 6, 2, 6);
        runner.setPaceMode(PaceMode.RUN);
        h.assertTrue(
                runner.equipmentText()
                        .equals("Wearing: nothing; holding: nothing; combat: bodyguard/balanced; pace: run"),
                "run text was " + runner.equipmentText());
        h.succeed();
    }

    /**
     * A fair fight: the live battery's "kill that zombie" ended with the companion slain by a husk while holding an iron
     * sword at full health. With the owner beside it and a husk walking in to fight back, the companion must win.
     */
    @GameTest(
            structure = GameTestArenas.ARENA_24,
            maxTicks = 1200,
            skyAccess = true,
            environment = "friendai-gametest:combat_duel")
    public void winsAFairFightAgainstAHuskWithAnIronSword(GameTestHelper h) {
        GameTestSupport.platform(h, 20);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 5, 2, 4);
        c.setOwner(owner.getUUID());
        c.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_SWORD));
        Notices notices = listen(c);
        Husk husk = h.spawn(EntityTypes.HUSK, 16, 2, 16);
        // Health at the kill, read once: regeneration afterwards must not hide a fight that was nearly lost.
        float[] healthAtKill = {-1.0F};
        h.succeedWhen(() -> {
            h.assertTrue(c.isAlive() && !c.isDeadOrDying(), "the companion died: " + notices.texts);
            h.assertTrue(
                    husk.isDeadOrDying() || husk.isRemoved(),
                    "husk still alive: " + husk.getHealth() + ", companion health " + c.getHealth() + ", state "
                            + c.combatController().state() + ", notices " + notices.texts);
            if (healthAtKill[0] < 0.0F) {
                healthAtKill[0] = c.getHealth();
            }
            // A sword recharges faster than a husk strikes, so the companion trades better than one hit for one.
            h.assertTrue(
                    healthAtKill[0] >= c.getMaxHealth() / 2.0F,
                    "won the duel at only " + healthAtKill[0] + " health: " + notices.texts);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void ownerKillIsNotCreditedToCompanion(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 3, 2, 3);
        c.setOwner(owner.getUUID());
        c.inventory().addItem(new ItemStack(Items.STONE_SWORD));
        Notices notices = listen(c);
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 5, 2, 2);
        zombie.setNoAi(true);
        zombie.setCustomName(Component.literal("test-owner-kill-zombie"));
        zombie.getAttribute(Attributes.MAX_HEALTH).setBaseValue(100.0);
        zombie.setHealth(100.0f);
        roof(h, 5, 2);
        h.runAfterDelay(
                20,
                () -> c.hurtServer(h.getLevel(), h.getLevel().damageSources().mobAttack(zombie), 1.0F));
        h.runAfterDelay(40, () -> {
            h.assertTrue(
                    c.combatController().state() == CombatController.State.FIGHTING,
                    "companion should be fighting: " + c.combatController().state());
            zombie.hurtServer(h.getLevel(), h.getLevel().damageSources().playerAttack(owner), 1000.0F);
        });
        h.succeedWhen(() -> {
            h.assertTrue(c.combatController().state() == CombatController.State.IDLE, "waiting for fight end");
            h.assertFalse(c.combatController().lastFightKilled(), "the owner's kill was credited to the companion");
            h.assertValueEqual(
                    c.combatController().lastFightOutcome(),
                    CombatController.FightOutcome.KILLED_BY_OTHER,
                    "fight outcome");
            h.assertTrue(
                    notices.texts.stream().noneMatch(n -> n.contains("killed")), "no killed claim: " + notices.texts);
            h.assertTrue(
                    notices.texts.stream().anyMatch(n -> n.contains("died to someone else")),
                    "notice: " + notices.texts);
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void ownerKillDoesNotAdvanceHuntQuota(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 3, 2, 3);
        c.setOwner(owner.getUUID());
        c.inventory().addItem(new ItemStack(Items.STONE_SWORD));
        Notices notices = listen(c);
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 5, 2, 2);
        zombie.setNoAi(true);
        zombie.getAttribute(Attributes.MAX_HEALTH).setBaseValue(100.0);
        zombie.setHealth(100.0f);
        roof(h, 5, 2);
        h.runAfterDelay(
                10,
                () -> c.executionCoordinator()
                        .start(new HuntTask(type -> type == EntityTypes.ZOMBIE, "minecraft:zombie", 1, 16), "attack"));
        h.runAfterDelay(
                30,
                () -> zombie.hurtServer(
                        h.getLevel(), h.getLevel().damageSources().playerAttack(owner), 1000.0F));
        h.succeedWhen(() -> {
            if (notices.finalStatus == null) {
                return;
            }
            h.assertTrue(
                    notices.finalStatus == TaskStatus.FAILED,
                    "status " + notices.finalStatus + " " + notices.finalSummary);
            h.assertTrue(!notices.finalSummary.startsWith("killed"), "hunt quota advanced: " + notices.finalSummary);
            h.assertFalse(c.combatController().lastFightKilled(), "owner kill credited in the hunt");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void fightsBackZombie(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.STONE_SWORD));
        Notices notices = listen(c);
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 5, 2, 2);
        zombie.setCustomName(Component.literal("test-fight-zombie"));
        // Isolate melee from sunlight even after the first full-reach sword hit knocks the zombie back.
        for (int x = 3; x <= 10; x++) {
            for (int z = 0; z <= 5; z++) h.setBlock(x, 6, z, Blocks.STONE);
        }
        h.runAfterDelay(
                20,
                () -> c.hurtServer(h.getLevel(), h.getLevel().damageSources().mobAttack(zombie), 1.0F));
        h.succeedWhen(() -> {
            h.assertTrue(
                    zombie.isDeadOrDying() || zombie.isRemoved(),
                    "zombie still alive: " + zombie.getHealth()
                            + ", companion health " + c.getHealth()
                            + ", state " + c.combatController().state()
                            + ", held " + notices.heldAtStart
                            + ", notices " + notices.texts);
            h.assertTrue(
                    notices.texts.stream().anyMatch(n -> n.startsWith("a zombie attacked me; fighting back")),
                    "notices " + notices.texts);
            h.assertTrue(
                    notices.texts.stream().anyMatch(n -> n.startsWith("fight over: killed 1 zombie")),
                    "notices " + notices.texts);
            h.assertTrue(
                    notices.heldAtStart.stream().anyMatch(s -> s.is(Items.STONE_SWORD)),
                    "held during the fight: " + notices.heldAtStart);
            h.assertTrue(c.getMainHandItem().isEmpty(), "main hand not restored: " + c.getMainHandItem());
        });
    }

    /**
     * The stack a fight displaces stays in the inventory, where death, saving and the menu already look for it; the swap
     * restores it to the hand instead of keeping it in a controller field.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void swappedWeaponWaitsInTheInventory(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_PICKAXE));
        c.inventory().addItem(new ItemStack(Items.STONE_SWORD));
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 5, 2, 2);
        zombie.setCustomName(Component.literal("test-swap-zombie"));
        roof(h, 5, 2);
        AtomicBoolean swapped = new AtomicBoolean();
        h.runAfterDelay(
                20,
                () -> c.hurtServer(h.getLevel(), h.getLevel().damageSources().mobAttack(zombie), 1.0F));
        h.succeedWhen(() -> {
            if (c.getMainHandItem().is(Items.STONE_SWORD)) {
                swapped.set(true);
                h.assertValueEqual(
                        c.inventory().countItem(Items.DIAMOND_PICKAXE),
                        1,
                        "the displaced pickaxe must wait in the inventory during the fight");
            }
            h.assertTrue(
                    zombie.isDeadOrDying() || zombie.isRemoved(),
                    "zombie still alive: " + zombie.getHealth() + ", state "
                            + c.combatController().state() + ", held " + c.getMainHandItem());
            h.assertTrue(swapped.get(), "the companion never drew the sword");
            h.assertTrue(
                    c.getMainHandItem().is(Items.DIAMOND_PICKAXE),
                    "the pickaxe is back in the hand: " + c.getMainHandItem());
            h.assertValueEqual(c.inventory().countItem(Items.STONE_SWORD), 1, "the sword went back to the bag");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void defendsOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        owner.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setOwner(owner.getUUID());
        c.inventory().addItem(new ItemStack(Items.STONE_SWORD));
        Notices notices = listen(c);
        Husk husk = h.spawnWithNoFreeWill(EntityTypes.HUSK, 6, 2, 2);
        husk.setCustomName(Component.literal("test-owner-husk"));
        // removeFreeWill clears goals but leaves target goals; NoAI stops them picking the companion.
        husk.setNoAi(true);
        h.runAfterDelay(
                100,
                () -> owner.hurtServer(
                        h.getLevel(), h.getLevel().damageSources().mobAttack(husk), 1.0F));
        h.succeedWhen(() -> {
            h.assertTrue(
                    husk.isDeadOrDying() || husk.isRemoved(),
                    "husk still alive: " + husk.getHealth()
                            + ", state " + c.combatController().state()
                            + ", target " + c.combatController().target()
                            + ", distance " + c.distanceTo(husk)
                            + ", companion health " + c.getHealth() + "/alive " + c.isAlive()
                            + ", main hand " + c.getMainHandItem());
            String expected = "a husk attacked " + owner.getName().getString() + "; defending";
            h.assertTrue(notices.texts.stream().anyMatch(n -> n.startsWith(expected)), "notices " + notices.texts);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void guardAttacksUnprovoked(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setOwner(owner.getUUID());
        c.setCombatSettings(c.combatSettings().withProtection(dev.friendai.features.combat.ProtectionPolicy.GUARD));
        c.inventory().addItem(new ItemStack(Items.STONE_SWORD));
        ZombieVillager zombieVillager = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE_VILLAGER, 8, 2, 2);
        roof(h, 8, 2);
        h.succeedWhen(() -> h.assertTrue(
                zombieVillager.isDeadOrDying() || zombieVillager.isRemoved(),
                "guard did not attack: " + zombieVillager.getHealth()
                        + ", companion health " + c.getHealth()
                        + ", state " + c.combatController().state()));
    }

    /**
     * The arena is walled off from the neighbouring structures: tests of this class share one world and run in
     * parallel, and the controller's eight-block threat scan otherwise reaches a monster of another test that can pick
     * this companion as its target, which is a fight this test never asked for.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void defensiveIgnoresUnprovoked(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        GameTestSupport.enclose(h, 1, 15, 3);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 5, 2, 5);
        Notices notices = listen(c);
        var unprovoked = h.spawnWithNoFreeWill(EntityTypes.CREEPER, 12, 2, 2);
        unprovoked.setCustomName(Component.literal("test-unprovoked-creeper"));
        // removeFreeWill clears goals but leaves target goals; NoAI stops them picking the companion.
        unprovoked.setNoAi(true);
        h.runAfterDelay(200, () -> {
            h.assertTrue(
                    unprovoked.getHealth() == unprovoked.getMaxHealth(),
                    "unprovoked mob was attacked: " + unprovoked.getHealth()
                            + ", state " + c.combatController().state()
                            + ", target " + c.combatController().target()
                            + ", companion attacker " + c.getLastHurtByMob()
                            + ", companion health " + c.getHealth()
                            + ", drowned target " + unprovoked.getTarget()
                            + ", notices " + notices.texts
                            + ", protection " + c.combatSettings().protection());
            h.assertTrue(
                    c.combatController().state() == CombatController.State.IDLE,
                    "state was " + c.combatController().state() + " against "
                            + c.combatController().target());
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void guardIgnoresProtected(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerPlayer other = GameTestSupport.mockPlayerAt(h, 14, 2, 14);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setOwner(owner.getUUID());
        c.setCombatSettings(c.combatSettings().withProtection(dev.friendai.features.combat.ProtectionPolicy.GUARD));
        Wolf wolf = h.spawn(EntityTypes.WOLF, 6, 2, 2);
        wolf.tame(other);
        Villager villager = h.spawn(EntityTypes.VILLAGER, 7, 2, 3);
        h.assertTrue(Threats.isProtected(wolf, c), "another player's wolf must be protected");
        h.assertTrue(Threats.isProtected(villager, c), "a villager must be protected");
        h.runAfterDelay(200, () -> {
            h.assertTrue(wolf.getHealth() == wolf.getMaxHealth(), "wolf was attacked: " + wolf.getHealth());
            h.assertTrue(
                    villager.getHealth() == villager.getMaxHealth(), "villager was attacked: " + villager.getHealth());
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void neverHitsOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setOwner(owner.getUUID());
        h.runAfterDelay(
                10,
                () -> c.hurtServer(h.getLevel(), h.getLevel().damageSources().playerAttack(owner), 1.0F));
        h.runAfterDelay(80, () -> {
            h.assertTrue(owner.getHealth() == owner.getMaxHealth(), "owner was hit: " + owner.getHealth());
            h.assertTrue(
                    c.combatController().state() == CombatController.State.IDLE,
                    "state was " + c.combatController().state());
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void targetKilledByOthersEndsFight(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.STONE_SWORD));
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 5, 2, 2);
        zombie.setCustomName(Component.literal("test-other-kill-zombie"));
        zombie.getAttribute(Attributes.MAX_HEALTH).setBaseValue(200.0);
        zombie.setHealth(200.0F);
        h.runAfterDelay(
                20,
                () -> c.hurtServer(h.getLevel(), h.getLevel().damageSources().mobAttack(zombie), 1.0F));
        h.runAfterDelay(60, () -> zombie.kill(h.getLevel()));
        h.runAfterDelay(120, () -> {
            h.assertTrue(
                    c.combatController().state() == CombatController.State.IDLE,
                    "state was " + c.combatController().state());
            h.assertTrue(!c.executionCoordinator().paused(), "the runner must be unpaused");
            h.assertTrue(c.getMainHandItem().isEmpty(), "main hand not restored: " + c.getMainHandItem());
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void shootsFarSkeleton(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.BOW));
        c.inventory().addItem(new ItemStack(Items.ARROW, 5));
        Skeleton skeleton = h.spawnWithNoFreeWill(EntityTypes.SKELETON, 13, 2, 2);
        skeleton.setCustomName(Component.literal("test-bow-skeleton"));
        roof(h, 13, 2);
        h.runAfterDelay(
                20,
                () -> c.hurtServer(h.getLevel(), h.getLevel().damageSources().mobAttack(skeleton), 1.0F));
        h.succeedWhen(() -> {
            int arrows = c.inventory().countItem(Items.ARROW);
            boolean arrowFlying = !h.getLevel()
                    .getEntitiesOfClass(AbstractArrow.class, c.getBoundingBox().inflate(20.0))
                    .isEmpty();
            h.assertTrue(
                    arrows < 5 || arrowFlying || skeleton.getHealth() < skeleton.getMaxHealth(),
                    "no arrow: arrows " + arrows + ", skeleton health " + skeleton.getHealth() + ", held "
                            + c.getMainHandItem());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void passiveRunsAway(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 7);
        c.setCombatSettings(
                c.combatSettings().withProtection(dev.friendai.features.combat.ProtectionPolicy.AVOID_COMBAT));
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 10, 2, 7);
        zombie.setCustomName(Component.literal("test-passive-zombie"));
        roof(h, 10, 7);
        float before = c.distanceTo(zombie);
        h.runAfterDelay(
                20,
                () -> c.hurtServer(h.getLevel(), h.getLevel().damageSources().mobAttack(zombie), 1.0F));
        h.runAfterDelay(160, () -> {
            h.assertTrue(
                    c.distanceTo(zombie) > before + 1.0,
                    "distance before " + before + ", after " + c.distanceTo(zombie));
            h.assertTrue(zombie.getHealth() == zombie.getMaxHealth(), "zombie was hit: " + zombie.getHealth());
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void zombieTargetsTheCompanionUnprovoked(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 7);
        Zombie zombie = h.spawn(EntityTypes.ZOMBIE, 11, 2, 7);
        zombie.setCustomName(Component.literal("test-aggro-zombie"));
        h.succeedWhen(() -> h.assertTrue(
                zombie.getTarget() == c,
                "zombie target: " + zombie.getTarget() + ", zombie at " + zombie.position() + ", companion at "
                        + c.position()));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 80)
    public void creativeCompanionIsIgnoredUnlessGivenAnAttackOrder(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 7);
        c.setCreativeMode(true);
        Zombie zombie = h.spawn(EntityTypes.ZOMBIE, 10, 2, 7);
        zombie.setCustomName(Component.literal("test-creative-ignored-zombie"));

        h.runAfterDelay(20, () -> {
            h.assertTrue(zombie.getTarget() != c, "a hostile mob must not target the companion in creative mode");
            h.assertTrue(
                    c.combatController().state() == CombatController.State.IDLE,
                    "the companion must ignore nearby mobs without an attack order");
            c.combatController().fight(zombie);
            h.assertTrue(
                    c.combatController().state() == CombatController.State.FIGHTING,
                    "an explicit attack order must still allow a creative companion to fight");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void retreatsAtLowHealth(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 7);
        c.setHealth(4.0F);
        Notices notices = listen(c);
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 10, 2, 7);
        zombie.setCustomName(Component.literal("test-retreat-zombie"));
        roof(h, 10, 7);
        zombie.setTarget(c);
        float before = c.distanceTo(zombie);
        h.succeedWhen(() -> {
            h.assertTrue(
                    notices.texts.stream().anyMatch(n -> n.equals("retreating: health 4/20, I have no food")),
                    "notices " + notices.texts);
            h.assertTrue(
                    c.distanceTo(zombie) > before + 1.0,
                    "distance before " + before + ", after " + c.distanceTo(zombie)
                            + ", state " + c.combatController().state()
                            + ", zombie target " + zombie.getTarget()
                            + ", nav done " + c.getNavigation().isDone()
                            + ", notices " + notices.texts);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void fleesSwellingCreeper(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 7);
        Creeper creeper = h.spawnWithNoFreeWill(EntityTypes.CREEPER, 10, 2, 7);
        creeper.setCustomName(Component.literal("test-swell-creeper"));
        int[] ticks = {0};
        h.succeedWhen(() -> {
            ticks[0]++;
            if (ticks[0] <= 20) {
                creeper.setSwellDir(1);
            } else if (!creeper.isRemoved()) {
                creeper.discard();
            }
            if (ticks[0] > 60) {
                h.assertTrue(
                        c.distanceTo(creeper) > 6.0,
                        "distance after the creeper was removed: " + c.distanceTo(creeper));
            }
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void unreachableTargetIsDropped(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        boxIn(h, 6, 2, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 6, 2, 2);
        zombie.setCustomName(Component.literal("test-boxed-zombie"));
        h.runAfterDelay(
                10,
                () -> c.hurtServer(h.getLevel(), h.getLevel().damageSources().mobAttack(zombie), 1.0F));
        h.runAfterDelay(320, () -> {
            h.assertTrue(
                    c.combatController().state() == CombatController.State.IDLE,
                    "state was " + c.combatController().state());
            h.assertTrue(!c.executionCoordinator().paused(), "the runner must be unpaused");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void eatsWhenHurt(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        // Hurt, below the regeneration thresholds: only the health reflex can start eating.
        c.hunger().load(10, 0.0F, 0.0F);
        c.setHealth(8.0F);
        c.inventory().addItem(new ItemStack(Items.COOKED_BEEF));
        c.inventory().addItem(new ItemStack(Items.ROTTEN_FLESH));
        h.runAfterDelay(120, () -> {
            h.assertValueEqual(c.hunger().food(), 18, "food after the steak");
            h.assertValueEqual(c.inventory().countItem(Items.COOKED_BEEF), 0, "beef was not eaten");
            h.assertValueEqual(c.inventory().countItem(Items.ROTTEN_FLESH), 1, "rotten flesh must be kept");
            h.assertTrue(c.getHealth() < 16.0F, "eating must not heal directly: health " + c.getHealth());
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void doesNotEatUnsafe(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        // Hurt and hungry below the regeneration thresholds: food can only change by eating.
        c.hunger().load(10, 0.0F, 0.0F);
        c.setHealth(8.0F);
        c.inventory().addItem(new ItemStack(Items.SPIDER_EYE));
        h.runAfterDelay(120, () -> {
            h.assertValueEqual(c.hunger().food(), 10, "food changed without safe food");
            h.assertValueEqual(c.inventory().countItem(Items.SPIDER_EYE), 1, "the spider eye must be kept");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void foodChoiceFollowsTheOwnerRules(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(UUID.randomUUID());
        c.hunger().load(10, 0.0F, 0.0F);
        c.inventory().addItem(new ItemStack(Items.BREAD));
        c.inventory().addItem(new ItemStack(Items.SPIDER_EYE));
        c.setFoodRule("minecraft:bread", false);
        c.setFoodRule("minecraft:spider_eye", true);
        int slot = Food.choose(c, false).orElseThrow();
        h.assertTrue(
                c.inventory().getItem(slot).is(Items.SPIDER_EYE),
                "the chosen food was " + c.inventory().getItem(slot));
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void eatTaskEatsFoodTheOwnerAllowed(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(UUID.randomUUID());
        Notices notices = listen(c);
        c.inventory().addItem(new ItemStack(Items.ROTTEN_FLESH));
        c.setFoodRule("minecraft:rotten_flesh", true);
        c.executionCoordinator().start(new EatTask(Items.ROTTEN_FLESH), "eat");
        h.runAfterDelay(100, () -> {
            h.assertTrue(
                    notices.finalStatus == TaskStatus.SUCCESS,
                    "status " + notices.finalStatus + " " + notices.finalSummary);
            h.assertValueEqual(
                    c.inventory().countItem(Items.ROTTEN_FLESH), 0, "the allowed rotten flesh must be eaten");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void eatingHoldsFoodInTheUsingHand(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.BREAD));
        c.executionCoordinator().start(new EatTask(Items.BREAD), "eat");
        // The renderer raises the arm from this use state, the same pose a player eating shows.
        h.runAfterDelay(10, () -> {
            ItemStack used = c.getUseItem();
            h.assertTrue(c.isUsingItem(), "the companion is not using an item");
            h.assertTrue(used.is(Items.BREAD), "the used item is " + used);
            h.assertTrue(used.get(DataComponents.FOOD) != null, "the used item is not food: " + used);
            h.assertTrue(used.getUseAnimation() == ItemUseAnimation.EAT, "use animation " + used.getUseAnimation());
            h.assertTrue(c.getUsedItemHand() == InteractionHand.MAIN_HAND, "used hand " + c.getUsedItemHand());
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void eatingInterruptedKeepsFood(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.hunger().load(10, 0.0F, 0.0F);
        c.setHealth(9.0F);
        c.inventory().addItem(new ItemStack(Items.BAKED_POTATO));
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 4, 2, 2);
        zombie.setCustomName(Component.literal("test-eating-zombie"));
        h.runAfterDelay(
                10,
                () -> c.hurtServer(h.getLevel(), h.getLevel().damageSources().mobAttack(zombie), 1.0F));
        h.runAfterDelay(16, () -> {
            h.assertTrue(
                    c.inventory().countItem(Items.BAKED_POTATO) == 1,
                    "the baked potato must stay in the inventory, held " + c.getMainHandItem() + ", inventory "
                            + c.inventory().countItem(Items.BAKED_POTATO));
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void wearsBetterArmor(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.IRON_CHESTPLATE));
        h.runAfterDelay(60, () -> {
            h.assertTrue(c.getArmorValue() == 6, "armor value was " + c.getArmorValue());
            h.assertTrue(
                    c.getItemBySlot(EquipmentSlot.CHEST).is(Items.IRON_CHESTPLATE),
                    "worn " + c.getItemBySlot(EquipmentSlot.CHEST));
            c.inventory().addItem(new ItemStack(Items.LEATHER_CHESTPLATE));
        });
        h.runAfterDelay(160, () -> {
            h.assertTrue(c.getArmorValue() == 6, "the leather chestplate replaced iron: " + c.getArmorValue());
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void armorDoesNotFlipFlop(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.IRON_CHESTPLATE));
        c.inventory().addItem(new ItemStack(Items.IRON_CHESTPLATE));
        ItemStack cursedHelmet = new ItemStack(Items.IRON_HELMET);
        cursedHelmet.enchant(
                h.getLevel()
                        .registryAccess()
                        .lookupOrThrow(Registries.ENCHANTMENT)
                        .getOrThrow(Enchantments.BINDING_CURSE),
                1);
        c.setItemSlot(EquipmentSlot.HEAD, cursedHelmet);
        c.inventory().addItem(new ItemStack(Items.DIAMOND_HELMET));

        ItemStack[] worn = new ItemStack[1];
        h.runAfterDelay(60, () -> {
            h.assertTrue(
                    c.getItemBySlot(EquipmentSlot.CHEST).is(Items.IRON_CHESTPLATE),
                    "chestplate not worn: " + c.getItemBySlot(EquipmentSlot.CHEST));
            worn[0] = c.getItemBySlot(EquipmentSlot.CHEST);
        });
        h.runAfterDelay(260, () -> {
            h.assertTrue(
                    c.getItemBySlot(EquipmentSlot.CHEST) == worn[0],
                    "the equal chestplate was swapped: " + c.getItemBySlot(EquipmentSlot.CHEST));
            h.assertTrue(
                    c.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET),
                    "the binding helmet was removed: " + c.getItemBySlot(EquipmentSlot.HEAD));
            h.succeed();
        });
    }

    /**
     * The current stage chose a fire-protection chestplate; a plain diamond one is numerically better but gives up
     * the enchantment the stage selected, so it stays in the bag.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void aDeliberateEnchantmentKeepsTheWornPiece(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ItemStack chosen = new ItemStack(Items.IRON_CHESTPLATE);
        chosen.enchant(
                h.getLevel()
                        .registryAccess()
                        .lookupOrThrow(Registries.ENCHANTMENT)
                        .getOrThrow(Enchantments.FIRE_PROTECTION),
                3);
        c.setItemSlot(EquipmentSlot.CHEST, chosen);
        c.inventory().addItem(new ItemStack(Items.DIAMOND_CHESTPLATE));
        Equipment.equipBestArmor(c, ExpeditionKitPolicy.relevantEnchantments(ExpeditionKitPolicy.Stage.NETHER));
        h.assertTrue(
                c.getItemBySlot(EquipmentSlot.CHEST).is(Items.IRON_CHESTPLATE),
                "the chosen fire-protection chestplate was displaced: " + c.getItemBySlot(EquipmentSlot.CHEST));
        h.assertValueEqual(
                c.inventory().countItem(Items.DIAMOND_CHESTPLATE), 1, "the plain diamond chestplate stays in the bag");
        // Without a stage choice the plain piece wins, as it always did.
        Equipment.equipBestArmor(c);
        h.assertTrue(
                c.getItemBySlot(EquipmentSlot.CHEST).is(Items.DIAMOND_CHESTPLATE),
                "ordinary armor selection no longer wears the better piece: " + c.getItemBySlot(EquipmentSlot.CHEST));
        h.succeed();
    }

    /**
     * A stage that only asks for ordinary armor keeps the existing behavior: an equal piece is not swapped and a
     * better one is worn.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void stageRelevantArmorStillTakesABetterPieceWithTheSameEnchantment(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ItemStack worn = new ItemStack(Items.IRON_HELMET);
        worn.enchant(
                h.getLevel()
                        .registryAccess()
                        .lookupOrThrow(Registries.ENCHANTMENT)
                        .getOrThrow(Enchantments.RESPIRATION),
                1);
        c.setItemSlot(EquipmentSlot.HEAD, worn);
        ItemStack better = new ItemStack(Items.DIAMOND_HELMET);
        better.enchant(
                h.getLevel()
                        .registryAccess()
                        .lookupOrThrow(Registries.ENCHANTMENT)
                        .getOrThrow(Enchantments.RESPIRATION),
                1);
        c.inventory().addItem(better);
        Equipment.equipBestArmor(c, ExpeditionKitPolicy.relevantEnchantments(ExpeditionKitPolicy.Stage.OCEAN));
        h.assertTrue(
                c.getItemBySlot(EquipmentSlot.HEAD).is(Items.DIAMOND_HELMET),
                "a better piece carrying the same required enchantment was refused: "
                        + c.getItemBySlot(EquipmentSlot.HEAD));
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void huntKillsChickens(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Notices notices = listen(c);
        Chicken first = h.spawnWithNoFreeWill(EntityTypes.CHICKEN, 5, 2, 2);
        Chicken second = h.spawnWithNoFreeWill(EntityTypes.CHICKEN, 7, 2, 2);
        c.executionCoordinator()
                .start(new HuntTask(type -> type == EntityTypes.CHICKEN, "minecraft:chicken", 2, 16), "attack");
        h.succeedWhen(() -> {
            h.assertTrue(
                    notices.finalStatus == TaskStatus.SUCCESS,
                    "status " + notices.finalStatus + " " + notices.finalSummary
                            + ", state " + c.combatController().state()
                            + ", target " + c.combatController().target()
                            + ", first " + first.isRemoved() + "/" + first.getHealth()
                            + ", second " + second.isRemoved() + "/" + second.getHealth());
            h.assertTrue(notices.finalSummary.equals("killed 2 minecraft:chicken"), "summary " + notices.finalSummary);
            h.assertTrue(c.inventory().countItem(Items.CHICKEN) > 0, "no raw chicken collected");
            h.assertTrue(
                    (first.isDeadOrDying() || first.isRemoved()) && (second.isDeadOrDying() || second.isRemoved()),
                    "both chickens must be gone: " + first.isRemoved() + "/" + first.getHealth()
                            + ", " + second.isRemoved() + "/" + second.getHealth()
                            + ", state " + c.combatController().state()
                            + ", target " + c.combatController().target());
        });
    }

    /**
     * A heal in the middle of a hunt is a pause, not a lost target: the hunt waits through the meal and then finishes
     * the fight instead of reporting the live target as unreachable. The controller starts the meal itself when the
     * companion is hurt and the target is far enough away to spend the use ticks.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1600)
    public void aHuntWaitsThroughAMealAndFinishesTheFight(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.STONE_SWORD));
        c.inventory().addItem(new ItemStack(Items.BREAD, 8));
        Notices notices = listen(c);
        // A far, slow target: the companion has to walk in, and is hurt and hungry enough to eat on the way.
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 11, 2, 11);
        zombie.setNoAi(true);
        roof(h, 11, 11);
        c.hunger().load(8, 0.0f, 0.0f);
        c.setHealth(6.0f);
        c.executionCoordinator()
                .start(new HuntTask(type -> type == EntityTypes.ZOMBIE, "minecraft:zombie", 1, 32), "attack");
        boolean[] healed = {false};
        h.succeedWhen(() -> {
            if (c.combatController().state() == CombatController.State.EATING) healed[0] = true;
            // A bare return inside succeedWhen counts as success, so waiting must assert.
            h.assertTrue(
                    notices.finalStatus != null && notices.finalStatus != TaskStatus.RUNNING,
                    "waiting for the hunt to settle: " + notices.finalStatus + " " + notices.finalSummary + ", state "
                            + c.combatController().state() + ", healed " + healed[0]);
            h.assertValueEqual(notices.finalSummary, "killed 1 minecraft:zombie", "the hunt reports its kill");
            h.assertTrue(healed[0], "the hunt really paused to eat before finishing, not just passed through");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void stopDuringAHealEndsTheFightForGood(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.STONE_SWORD));
        c.inventory().addItem(new ItemStack(Items.BREAD, 8));
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 11, 2, 11);
        zombie.setNoAi(true);
        roof(h, 11, 11);
        c.hunger().load(8, 0.0f, 0.0f);
        c.setHealth(6.0f);
        c.combatController().fight(zombie);
        boolean[] stopped = {false};
        int[] ticksAfterStop = {0};
        h.succeedWhen(() -> {
            CombatController controller = c.combatController();
            if (!stopped[0]) {
                if (controller.state() != CombatController.State.EATING) {
                    h.assertTrue(false, "waiting for the meal: " + controller.state());
                }
                controller.stopFight();
                stopped[0] = true;
                h.assertTrue(
                        controller.state() == CombatController.State.IDLE,
                        "stopping during the meal ends the fight: " + controller.state());
            }
            ticksAfterStop[0]++;
            h.assertTrue(
                    controller.state() == CombatController.State.IDLE,
                    "the fight must stay ended after the meal: " + controller.state());
            h.assertTrue(controller.target().isEmpty(), "the target stays cleared");
            h.assertTrue(ticksAfterStop[0] >= 30, "watching for a restart: " + ticksAfterStop[0]);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void ownerOrderedHuntAttacksGolem(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        var golem = h.spawn(EntityTypes.IRON_GOLEM, 5, 2, 2);
        h.assertTrue(Threats.isProtected(golem, c), "a golem is off limits without an order");
        h.assertFalse(Threats.isProtected(golem, c, true), "the owner's order lifts the golem rule");
        c.executionCoordinator()
                .start(
                        new HuntTask(type -> type == EntityTypes.IRON_GOLEM, "minecraft:iron_golem", 1, 16, true),
                        "attack");
        h.succeedWhen(() -> {
            h.assertTrue(
                    c.combatController()
                            .target()
                            .filter(target -> target == golem)
                            .isPresent(),
                    "the ordered golem was not targeted: state "
                            + c.combatController().state()
                            + ", target " + c.combatController().target()
                            + ", task "
                            + c.executionCoordinator()
                                    .current()
                                    .map(task -> task.type())
                                    .orElse("none"));
            // Leave nothing fighting behind in the shared test world.
            golem.kill(h.getLevel());
            c.executionCoordinator().stop("test");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void huntSkipsNamedMob(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Notices notices = listen(c);
        Rabbit named = h.spawnWithNoFreeWill(EntityTypes.RABBIT, 5, 2, 2);
        named.setCustomName(Component.literal("Bunny"));
        Rabbit other = h.spawnWithNoFreeWill(EntityTypes.RABBIT, 7, 2, 2);
        c.executionCoordinator()
                .start(new HuntTask(type -> type == EntityTypes.RABBIT, "minecraft:rabbit", 1, 16), "attack");
        h.succeedWhen(() -> {
            h.assertTrue(
                    notices.finalStatus == TaskStatus.SUCCESS,
                    "status " + notices.finalStatus + " " + notices.finalSummary
                            + ", state " + c.combatController().state()
                            + ", target " + c.combatController().target()
                            + ", named alive " + named.isAlive()
                            + ", other " + other.isRemoved() + "/" + other.getHealth());
            h.assertTrue(
                    notices.finalSummary.equals("killed 1 minecraft:rabbit; skipped 1 that belong to someone"),
                    "summary " + notices.finalSummary);
            h.assertTrue(named.isAlive(), "the named rabbit must be alive");
            h.assertTrue(
                    other.isDeadOrDying() || other.isRemoved(),
                    "the unnamed rabbit must be gone: removed " + other.isRemoved()
                            + ", health " + other.getHealth() + ", state "
                            + c.combatController().state()
                            + ", target " + c.combatController().target());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void huntNothingNearby(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Notices notices = listen(c);
        c.executionCoordinator()
                .start(new HuntTask(type -> type == EntityTypes.MOOSHROOM, "minecraft:mooshroom", 1, 16), "attack");
        h.succeedWhen(() -> {
            h.assertTrue(
                    notices.finalStatus == TaskStatus.FAILED,
                    "status " + notices.finalStatus + " " + notices.finalSummary);
            h.assertTrue(
                    notices.finalSummary.equals("no minecraft:mooshroom within 16 blocks"),
                    "summary " + notices.finalSummary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void attackPlayerHits(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        owner.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        ServerPlayer target = GameTestSupport.mockPlayerAt(h, 5, 2, 2);
        target.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        target.getAbilities().instabuild = false;
        target.getAbilities().invulnerable = false;
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setOwner(owner.getUUID());
        c.inventory().addItem(new ItemStack(Items.STONE_SWORD));
        Notices notices = listen(c);
        List<String> probe = Collections.synchronizedList(new ArrayList<>());
        h.runAfterDelay(150, () -> {
            probe.add("canHarm=" + owner.canHarmPlayer(target)
                    + " pvp=" + h.getLevel().isPvpAllowed()
                    + " targetCreative=" + target.isCreative()
                    + " targetSpectator=" + target.isSpectator()
                    + " ownerTeam=" + owner.getTeam()
                    + " targetTeam=" + target.getTeam()
                    + " ownerMode=" + owner.gameMode.getGameModeForPlayer()
                    + " targetMode=" + target.gameMode.getGameModeForPlayer());
            c.executionCoordinator()
                    .start(
                            new AttackPlayerTask(
                                    target.getUUID(), target.getName().getString()),
                            "attack_player");
        });
        h.runAfterDelay(600, () -> {
            h.assertTrue(
                    target.getHealth() < target.getMaxHealth(),
                    "target health " + target.getHealth() + ", state "
                            + c.combatController().state()
                            + ", task " + notices.finalStatus + " " + notices.finalSummary
                            + ", owner " + c.owner().isPresent()
                            + ", probe " + probe);
            h.assertTrue(notices.finalStatus != TaskStatus.FAILED, "attack failed: " + notices.finalSummary);
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void equipArmorAndOffhand(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Notices notices = listen(c);
        c.inventory().addItem(new ItemStack(Items.GOLDEN_HELMET));
        c.inventory().addItem(new ItemStack(Items.TORCH));
        c.executionCoordinator().start(new EquipTask(Items.GOLDEN_HELMET, null), "equip_item");
        h.runAfterDelay(4, () -> {
            h.assertTrue(
                    notices.finalStatus == TaskStatus.SUCCESS,
                    "helmet status " + notices.finalStatus + " " + notices.finalSummary);
            h.assertTrue(
                    notices.finalSummary.equals("now wearing minecraft:golden_helmet"),
                    "helmet summary " + notices.finalSummary);
            h.assertTrue(c.getItemBySlot(EquipmentSlot.HEAD).is(Items.GOLDEN_HELMET), "helmet not worn");
            notices.reset();
            c.executionCoordinator().start(new EquipTask(Items.TORCH, EquipmentSlot.OFFHAND), "equip_item");
        });
        h.runAfterDelay(8, () -> {
            h.assertTrue(
                    notices.finalStatus == TaskStatus.SUCCESS,
                    "torch status " + notices.finalStatus + " " + notices.finalSummary);
            h.assertTrue(
                    notices.finalSummary.equals("now holding minecraft:torch in the offhand"),
                    "torch summary " + notices.finalSummary);
            h.assertTrue(c.getItemBySlot(EquipmentSlot.OFFHAND).is(Items.TORCH), "torch not in the offhand");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void equipWrongSlot(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Notices notices = listen(c);
        c.inventory().addItem(new ItemStack(Items.IRON_BOOTS));
        c.executionCoordinator().start(new EquipTask(Items.IRON_BOOTS, EquipmentSlot.HEAD), "equip_item");
        h.runAfterDelay(4, () -> {
            h.assertTrue(
                    notices.finalStatus == TaskStatus.FAILED,
                    "status " + notices.finalStatus + " " + notices.finalSummary);
            h.assertTrue(
                    notices.finalSummary.equals("minecraft:iron_boots can't be worn on head"),
                    "summary " + notices.finalSummary);
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void eatTaskResults(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Notices notices = listen(c);
        c.inventory().addItem(new ItemStack(Items.BREAD));
        c.executionCoordinator().start(new EatTask(Items.BREAD), "eat");
        h.runAfterDelay(100, () -> {
            h.assertTrue(
                    notices.finalStatus == TaskStatus.SUCCESS,
                    "bread status " + notices.finalStatus + " " + notices.finalSummary);
            h.assertTrue(
                    notices.finalSummary.equals("ate minecraft:bread, hunger 20/20, health 20/20"),
                    "bread summary " + notices.finalSummary);
            notices.reset();
            c.executionCoordinator().start(new EatTask(null), "eat");
        });
        h.runAfterDelay(104, () -> {
            h.assertTrue(
                    notices.finalStatus == TaskStatus.FAILED,
                    "no food status " + notices.finalStatus + " " + notices.finalSummary);
            h.assertTrue(
                    notices.finalSummary.equals("I have no food I can eat"), "no food summary " + notices.finalSummary);
            notices.reset();
            c.inventory().addItem(new ItemStack(Items.DIRT));
            c.executionCoordinator().start(new EatTask(Items.DIRT), "eat");
        });
        h.runAfterDelay(108, () -> {
            h.assertTrue(
                    notices.finalStatus == TaskStatus.FAILED,
                    "dirt status " + notices.finalStatus + " " + notices.finalSummary);
            h.assertTrue(
                    notices.finalSummary.equals("minecraft:dirt is not food"), "dirt summary " + notices.finalSummary);
            notices.reset();
            c.inventory().addItem(new ItemStack(Items.ROTTEN_FLESH));
            c.executionCoordinator().start(new EatTask(Items.ROTTEN_FLESH), "eat");
        });
        h.runAfterDelay(112, () -> {
            h.assertTrue(
                    notices.finalStatus == TaskStatus.FAILED,
                    "rotten flesh status " + notices.finalStatus + " " + notices.finalSummary);
            h.assertTrue(
                    notices.finalSummary.equals("I won't eat minecraft:rotten_flesh"),
                    "rotten flesh summary " + notices.finalSummary);
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void avoidCombatDoesNotCancelOwnerOrderedAttack(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        owner.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        ServerPlayer target = GameTestSupport.mockPlayerAt(h, 5, 2, 2);
        target.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setOwner(owner.getUUID());
        c.setCombatSettings(
                c.combatSettings().withProtection(dev.friendai.features.combat.ProtectionPolicy.AVOID_COMBAT));
        c.inventory().addItem(new ItemStack(Items.STONE_SWORD));
        c.executionCoordinator()
                .start(new AttackPlayerTask(target.getUUID(), target.getName().getString()), "attack_player");
        h.runAfterDelay(20, () -> {
            h.assertTrue(
                    c.combatController().state() == CombatController.State.FIGHTING,
                    "the owner's order was cancelled by avoid_combat: "
                            + c.combatController().state());
            h.assertTrue(
                    c.combatController().target().filter(t -> t == target).isPresent(),
                    "target was " + c.combatController().target());
            c.executionCoordinator().stop("test");
            target.kill(h.getLevel());
        });
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void stopCancelsOrderedAttackWithoutAutonomousReengagement(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        owner.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        ServerPlayer target = GameTestSupport.mockPlayerAt(h, 5, 2, 2);
        target.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setOwner(owner.getUUID());
        c.setCombatSettings(
                c.combatSettings().withProtection(dev.friendai.features.combat.ProtectionPolicy.AVOID_COMBAT));
        c.inventory().addItem(new ItemStack(Items.STONE_SWORD));
        c.executionCoordinator()
                .start(new AttackPlayerTask(target.getUUID(), target.getName().getString()), "attack_player");
        h.runAfterDelay(
                20,
                () -> h.assertTrue(
                        c.combatController().state() == CombatController.State.FIGHTING,
                        "fight did not start: " + c.combatController().state()));
        h.runAfterDelay(30, () -> c.executionCoordinator().stop("test"));
        h.runAfterDelay(140, () -> {
            h.assertTrue(
                    c.combatController().state() == CombatController.State.IDLE,
                    "the companion re-engaged after stop: "
                            + c.combatController().state());
            h.assertTrue(
                    c.combatController().target().isEmpty(),
                    "target after stop: " + c.combatController().target());
            h.assertTrue(
                    c.executionCoordinator()
                            .current()
                            .map(task -> task.type())
                            .filter(type -> type.equals("attack_player"))
                            .isEmpty(),
                    "the ordered attack survived stop: "
                            + c.executionCoordinator().current().map(task -> task.type()));
            h.assertValueEqual(
                    c.combatSettings(),
                    dev.friendai.features.combat.CombatSettings.defaults()
                            .withProtection(dev.friendai.features.combat.ProtectionPolicy.AVOID_COMBAT),
                    "stop changed the protection settings");
            target.kill(h.getLevel());
            h.succeed();
        });
    }

    @GameTest
    public void perceptionDescribesProtectionAndStyle(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setCombatSettings(c.combatSettings()
                .withProtection(dev.friendai.features.combat.ProtectionPolicy.SELF_ONLY)
                .withStyle(dev.friendai.features.combat.FightingStyle.RANGED));
        var state = GameTestSupport.runtime(h.getLevel().getServer());
        String text = dev.friendai.server.agent.perception.PerceptionBuilder.brief(
                        c,
                        new dev.friendai.server.agent.perception.PerceptionContext(
                                state.resourceCandidates(), state.settings(), state.freeTime()))
                .toPromptText();
        h.assertTrue(text.contains("combat: self_only/ranged"), "perception did not describe the policy:\n" + text);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void miningResumesAfterFight(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        h.setBlock(8, 2, 2, Blocks.CRIMSON_STEM);
        h.setBlock(8, 3, 2, Blocks.CRIMSON_STEM);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, 2, 2))),
                "lower crimson stem should be directly visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, 3, 2))),
                "upper crimson stem should be directly visible");
        c.inventory().addItem(new ItemStack(Items.STONE_SWORD));
        Notices notices = listen(c);
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 5, 2, 2);
        zombie.setCustomName(Component.literal("test-mining-zombie"));
        zombie.getAttribute(Attributes.MAX_HEALTH).setBaseValue(60.0);
        zombie.setHealth(60.0F);
        zombie.getAttribute(Attributes.ATTACK_DAMAGE).setBaseValue(0.1);
        roof(h, 5, 2);
        c.executionCoordinator()
                .start(
                        new MineBlocksTask(
                                BlockMatcher.parse("minecraft:crimson_stem").orElseThrow(), 2, 8),
                        "mine_blocks");
        h.runAfterDelay(
                20,
                () -> c.hurtServer(h.getLevel(), h.getLevel().damageSources().mobAttack(zombie), 1.0F));
        h.runAfterDelay(
                120,
                () -> h.assertTrue(
                        c.executionCoordinator().paused(),
                        "the runner must be paused during the fight, state "
                                + c.combatController().state()));
        h.succeedWhen(() -> {
            h.assertTrue(
                    notices.finalStatus == TaskStatus.SUCCESS,
                    "status " + notices.finalStatus + " " + notices.finalSummary
                            + ", cancelled " + notices.cancelled
                            + ", state " + c.combatController().state());
            h.assertTrue(notices.finalSummary.contains("mined 2"), "summary " + notices.finalSummary);
            h.assertTrue(notices.cancelled.isEmpty(), "the task must not be cancelled: " + notices.cancelled);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void attackTaskLimitEndsFight(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerPlayer target = GameTestSupport.mockPlayerAt(h, 5, 2, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setOwner(owner.getUUID());
        c.inventory().addItem(new ItemStack(Items.STONE_SWORD));
        c.combatController().fight(target);
        h.assertTrue(
                c.combatController().state() == CombatController.State.FIGHTING,
                "the ordered fight did not start: " + c.combatController().state());

        AttackPlayerTask task =
                new AttackPlayerTask(target.getUUID(), target.getName().getString());
        TaskContext ctx = new TaskContext(c, h.getLevel());
        task.start(ctx);
        TaskStatus status = null;
        for (int i = 0; i < 1201; i++) {
            status = task.tick(ctx);
        }
        h.assertTrue(status == TaskStatus.FAILED, "status was " + status);
        h.assertTrue(
                task.resultSummary().equals(target.getName().getString() + " got away"),
                "summary was " + task.resultSummary());
        h.assertTrue(
                c.combatController().state() == CombatController.State.IDLE,
                "the fight must end when the task does: " + c.combatController().state());
        h.assertTrue(c.getMainHandItem().isEmpty(), "main hand not restored: " + c.getMainHandItem());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void visibleUnreachableTargetIsDropped(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        glassPen(h, 2, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 6, 2, 2);
        zombie.setCustomName(Component.literal("test-window-zombie"));
        roof(h, 6, 2);
        Notices notices = listen(c);
        h.runAfterDelay(
                10,
                () -> c.hurtServer(h.getLevel(), h.getLevel().damageSources().mobAttack(zombie), 1.0F));
        h.runAfterDelay(
                40,
                () -> h.assertTrue(
                        c.hasLineOfSight(zombie),
                        "the fence must give line of sight, eyes " + c.getEyePosition() + " -> "
                                + zombie.getEyePosition()));
        boolean[] started = {false};
        h.succeedWhen(() -> {
            if (c.combatController().state() == CombatController.State.FIGHTING) {
                started[0] = true;
            }
            if (started[0]) {
                h.assertTrue(
                        c.combatController().state() == CombatController.State.IDLE,
                        "a visible but unreachable target must be dropped, state "
                                + c.combatController().state()
                                + ", distance " + c.distanceTo(zombie)
                                + ", notices " + notices.texts);
                h.assertTrue(!c.executionCoordinator().paused(), "the runner must be unpaused");
            }
        });
    }

    /** A real raid at a village: the companion fights its raiders through every wave and earns the victory. */
    @GameTest(structure = GameTestArenas.ARENA_32, maxTicks = 12000)
    public void defendsARealRaidToVictory(GameTestHelper h) {
        GameTestSupport.platform(h, 32);
        BlockPos center = h.absolutePos(new BlockPos(16, 2, 16));
        h.setBlock(new BlockPos(16, 2, 16), Blocks.BELL);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "raid-owner", 16, 2, 18, true).player();
        owner.getAbilities().invulnerable = true;
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 16, 2, 12);
        c.setOwner(owner.getUUID());
        c.getAttribute(Attributes.MAX_HEALTH).setBaseValue(200);
        c.setHealth(200.0F);
        c.inventory().addItem(new ItemStack(Items.DIAMOND_SWORD));
        c.inventory().addItem(new ItemStack(Items.DIAMOND_HELMET));
        c.inventory().addItem(new ItemStack(Items.DIAMOND_CHESTPLATE));
        c.inventory().addItem(new ItemStack(Items.DIAMOND_LEGGINGS));
        c.inventory().addItem(new ItemStack(Items.DIAMOND_BOOTS));
        c.inventory().addItem(new ItemStack(Items.SHIELD));
        var level = h.getLevel();
        Notices notices = listen(c);
        Raid[] raid = {null};
        h.succeedWhen(() -> {
            if (raid[0] == null) {
                if (!level.isVillage(center)) {
                    level.getPoiManager().take(type -> type.is(PoiTypeTags.VILLAGE), (type, pos) -> true, center, 16);
                    return;
                }
                Raid created = level.getRaids().createOrExtendRaid(owner, center);
                h.assertTrue(created != null, "a real raid should be created at the village");
                raid[0] = created;
                c.executionCoordinator().start(new DefendVillageTask(center), "defend_village");
                return;
            }
            if (notices.finalStatus == TaskStatus.FAILED) {
                h.fail("village defence failed: " + notices.finalSummary
                        + ", raid victory=" + raid[0].isVictory()
                        + ", lost=" + raid[0].isLoss()
                        + ", stopped=" + raid[0].isStopped()
                        + ", alive=" + raid[0].getTotalRaidersAlive());
            }
            if (notices.finalStatus != TaskStatus.SUCCESS) {
                h.assertTrue(
                        !raid[0].isLoss() && !raid[0].isStopped(), "the raid ended outside the companion's victory");
                return;
            }
            h.assertTrue(raid[0].isVictory(), "success only after the real raid settles as a victory");
            h.assertTrue(raid[0].getGroupsSpawned() > 0, "at least one real wave must have spawned");
            h.assertValueEqual(raid[0].getTotalRaidersAlive(), 0, "no raiders remain");
            h.assertValueEqual(c.getHealth(), 200.0F, "the companion survived the raid");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 160)
    public void swordFightHitsAtPlayerReach(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        c.inventory().addItem(new ItemStack(Items.IRON_SWORD));
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 7, 2, 4);
        zombie.setNoAi(true);
        roof(h, 7, 4);
        var start = c.position();
        float health = zombie.getHealth();
        c.combatController().fight(zombie);
        h.succeedWhen(() -> {
            // Keep the attacker outside the old mob-distance cutoff while its combat controller ticks.
            c.setPos(start.x, start.y, start.z);
            c.setDeltaMovement(0, 0, 0);
            h.assertTrue(zombie.getHealth() < health, "sword did not hit from player reach");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void meleeCannotHitThroughWallButHitsWhenOpened(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        ItemStack sword = new ItemStack(Items.IRON_SWORD);
        c.setItemSlot(EquipmentSlot.MAINHAND, sword);
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 6, 2, 4);
        zombie.setNoAi(true);
        h.setBlock(5, 2, 4, Blocks.STONE);
        h.setBlock(5, 3, 4, Blocks.STONE);
        float health = zombie.getHealth();
        int damage = sword.getDamageValue();
        h.assertFalse(c.hands().attack(zombie), "wall should block melee");
        h.assertValueEqual(zombie.getHealth(), health, "blocked target health");
        h.assertValueEqual(sword.getDamageValue(), damage, "blocked sword durability");
        h.setBlock(5, 2, 4, Blocks.AIR);
        h.setBlock(5, 3, 4, Blocks.AIR);
        h.assertTrue(c.hands().attack(zombie), "open melee should hit");
        h.assertTrue(zombie.getHealth() < health, "open melee damaged the zombie");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void swordFightPathsAroundAWall(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        c.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_SWORD));
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 6, 2, 4);
        zombie.setNoAi(true);
        roof(h, 6, 4);
        for (int z = 3; z <= 5; z++) {
            for (int y = 2; y <= 4; y++) h.setBlock(5, y, z, Blocks.STONE);
        }
        double startZ = c.getZ();
        float health = zombie.getHealth();
        boolean[] wentAround = {false};
        c.combatController().fight(zombie);
        h.succeedWhen(() -> {
            wentAround[0] |= Math.abs(c.getZ() - startZ) > 1.25;
            h.assertTrue(
                    wentAround[0],
                    "the companion should walk around the wall: state "
                            + c.combatController().state() + ", decision "
                            + c.combatController().decision()
                            + ", offset " + (c.getZ() - startZ) + ", path "
                            + c.getNavigation().getPath()
                            + ", target health " + zombie.getHealth());
            h.assertTrue(
                    zombie.getHealth() < health,
                    "the companion should land a hit after going around the wall: "
                            + c.combatController().state() + ", position " + c.position() + ", visible "
                            + c.hasLineOfSight(zombie) + ", separation " + c.distanceTo(zombie));
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void swordSweepProtectsCompanionsAndCreditsAggroToTheBody(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        c.setOnGround(true);
        c.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_SWORD));
        var sibling = h.spawn(FriendaiEntities.COMPANION, 5, 2, 5);
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 5, 2, 4);
        Zombie other = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 5, 2, 3);
        float attackerHealth = c.getHealth();
        float siblingHealth = sibling.getHealth();
        float otherHealth = other.getHealth();
        h.assertTrue(c.hands().attack(zombie), "the sword should swing at the zombie");
        h.assertValueEqual(c.getHealth(), attackerHealth, "sweeps should spare the attacking body");
        h.assertValueEqual(sibling.getHealth(), siblingHealth, "sweeps should spare teammates");
        h.assertTrue(other.getHealth() < otherHealth, "a real sweep should still damage a nearby zombie");
        h.assertTrue(zombie.getLastHurtByMob() == c, "the target should retaliate against the companion");
        h.assertTrue(other.getLastHurtByMob() == c, "a sweep victim should also see the companion as its attacker");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void companionHandsDamageTheRealDragonAsAPlayer(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        var dragon = h.spawn(EntityTypes.ENDER_DRAGON, 3, 2, 2);
        float before = dragon.getHealth();
        h.assertTrue(c.hands().attack(dragon), "the dragon is within melee reach");
        h.assertTrue(dragon.getHealth() < before, "the Player-owned attack damaged the dragon: " + dragon.getHealth());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void companionBowDamagesTheRealDragonAsAPlayer(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.ARROW, 4));
        var dragon = h.spawn(EntityTypes.ENDER_DRAGON, 6, 2, 6);
        float before = dragon.getHealth();
        AbstractArrow[] fired = {null};
        h.succeedWhen(() -> {
            if (fired[0] == null) {
                fired[0] = c.hands().shootAt(dragon.head, new ItemStack(Items.BOW), 3.0F, 0.0F);
                h.assertTrue(fired[0] != null, "the companion fired a real arrow");
            }
            h.assertTrue(
                    dragon.getHealth() < before, "waiting for the companion's Player-owned arrow to damage the dragon");
        });
    }

    /** A one-block glass cell with a head-height window: visible, but the mob cannot walk out. */
    private static void glassPen(GameTestHelper h, int cx, int cz) {
        for (int x = cx - 1; x <= cx + 1; x++) {
            for (int z = cz - 1; z <= cz + 1; z++) {
                for (int y = 2; y <= 4; y++) {
                    if (x != cx || z != cz) {
                        h.setBlock(x, y, z, Blocks.GLASS);
                    }
                }
            }
        }
        h.setBlock(cx + 1, 3, cz, Blocks.AIR);
    }

    /** A stone roof so undead mobs do not burn in daylight during the test. */
    private static void roof(GameTestHelper h, int cx, int cz) {
        for (int x = cx - 1; x <= cx + 1; x++) {
            for (int z = cz - 1; z <= cz + 1; z++) {
                h.setBlock(x, 6, z, Blocks.STONE);
            }
        }
    }

    /** A closed glass shell with a two-block air pocket inside. */
    private static void boxIn(GameTestHelper h, int cx, int cy, int cz) {
        for (int x = cx - 1; x <= cx + 1; x++) {
            for (int z = cz - 1; z <= cz + 1; z++) {
                for (int y = cy; y <= cy + 2; y++) {
                    boolean inside = x == cx && z == cz && y <= cy + 1;
                    if (!inside) {
                        h.setBlock(x, y, z, Blocks.GLASS);
                    }
                }
            }
        }
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void aCarriedTotemMovesToTheFreeOffhand(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.TOTEM_OF_UNDYING, 1));
        Equipment.ensureTotemOffhand(c);
        h.assertTrue(
                c.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND)
                        .is(Items.TOTEM_OF_UNDYING),
                "the totem is worn in the offhand");
        h.assertValueEqual(c.inventory().countItem(Items.TOTEM_OF_UNDYING), 0, "the totem left the bag");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void triggersARaidAtAVillageWithAnOminousBottle(GameTestHelper h) {
        GameTestSupport.platformAt(h, 290, 16);
        BlockPos center = h.absolutePos(new BlockPos(8, 291, 8));
        h.setBlock(new BlockPos(8, 291, 8), Blocks.BELL);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "raid-trigger-owner", 2, 291, 2, true);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 291, 2);
        c.setOwner(ownerOnline.player().getUUID());
        c.inventory().addItem(new ItemStack(Items.OMINOUS_BOTTLE, 1));
        Notices notices = listen(c);
        boolean[] started = {false};
        h.succeedWhen(() -> {
            var level = h.getLevel();
            if (!started[0]) {
                if (!level.isVillage(center)) return;
                c.executionCoordinator()
                        .start(new dev.friendai.features.combat.minecraft.task.TriggerRaidTask(center), "trigger_raid");
                started[0] = true;
                return;
            }
            h.assertTrue(
                    notices.finalStatus == TaskStatus.SUCCESS,
                    "not finished: " + notices.finalStatus + " " + notices.finalSummary);
            h.assertTrue(level.getRaidAt(center) != null, "a real raid should exist at the village");
            h.assertTrue(notices.finalSummary.contains("raid at"), "summary was " + notices.finalSummary);
            h.assertValueEqual(c.inventory().countItem(Items.OMINOUS_BOTTLE), 0, "the ominous bottle was spent");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void refusesARaidWithoutAnOminousBottle(GameTestHelper h) {
        GameTestSupport.platformAt(h, 288, 16);
        BlockPos center = h.absolutePos(new BlockPos(8, 289, 8));
        h.setBlock(new BlockPos(8, 289, 8), Blocks.BELL);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 289, 2);
        var notices = listen(c);
        c.executionCoordinator()
                .start(new dev.friendai.features.combat.minecraft.task.TriggerRaidTask(center), "trigger_raid");
        h.startSequence()
                .thenWaitUntil(() -> {
                    if (notices.finalStatus == null) return;
                    h.assertValueEqual(notices.finalStatus, TaskStatus.FAILED, "status");
                    h.assertTrue(
                            notices.finalSummary.contains("ominous bottle") || notices.finalSummary.contains("village"),
                            "summary was " + notices.finalSummary);
                })
                .thenSucceed();
    }
}
