package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.combat.RetreatPreference;
import dev.friendai.features.combat.minecraft.CombatController;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.skeleton.Skeleton;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Blocks;

/** Melee spacing, weapon choice and action-time permission rechecks. */
public class CombatTacticsTests {

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aSwordArmedCompanionEscapesASwellingCreeperAroundATurn(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        for (int y = 2; y <= 3; y++) {
            for (int x = 5; x <= 12; x++) {
                h.setBlock(x, y, 9, Blocks.STONE);
                if (x > 6) h.setBlock(x, y, 7, Blocks.STONE);
            }
            for (int z = 4; z <= 8; z++) {
                h.setBlock(5, y, z, Blocks.STONE);
            }
        }
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 6, 2, 8);
        companion.inventory().addItem(new ItemStack(Items.STONE_SWORD));
        Creeper creeper = h.spawn(EntityTypes.CREEPER, 6, 2, 6);
        creeper.setNoAi(true);
        creeper.ignite();
        BlockPos start = h.absolutePos(new BlockPos(6, 2, 8));
        BlockPos side = h.absolutePos(new BlockPos(7, 2, 8)).subtract(start);
        int[] farthestBeforeBlast = {0};

        h.succeedWhen(() -> {
            BlockPos foot = companion.blockPosition();
            if (!creeper.isRemoved()) {
                BlockPos movement = foot.subtract(start);
                int alongPassage = movement.getX() * side.getX() + movement.getZ() * side.getZ();
                farthestBeforeBlast[0] = Math.max(farthestBeforeBlast[0], alongPassage);
            }
            h.assertTrue(companion.isAlive(), "The companion died without taking the exit around the turn");
            h.assertTrue(creeper.isRemoved(), "The fuse has not resolved");
            h.assertTrue(
                    farthestBeforeBlast[0] >= 2,
                    "The companion did not reach the side passage before the blast, farthest lateral distance="
                            + farthestBeforeBlast[0] + ", final foot=" + foot.subtract(start)
                            + ", health=" + companion.getHealth());
        });
    }

    /**
     * In a roofed tunnel with no safe step away and carried blocks, a lit creeper is sealed off behind a two-block
     * wall the companion placed. The creeper cannot reach it, the companion survives, and the wall is its own material.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void aLitCreeperInATunnelIsSealedBehindACarriedWall(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        // A straight corridor along z at x=6: floor y=1, walls at x=5 and x=7, roof at y=4. Companion at z=8 faces a
        // lit creeper at z=5; the only free cell between them is z=6 or z=7, so a wall there seals the passage.
        for (int z = 2; z <= 10; z++) {
            h.setBlock(5, 1, z, Blocks.STONE);
            h.setBlock(7, 1, z, Blocks.STONE);
            h.setBlock(5, 2, z, Blocks.STONE);
            h.setBlock(7, 2, z, Blocks.STONE);
            h.setBlock(5, 3, z, Blocks.STONE);
            h.setBlock(7, 3, z, Blocks.STONE);
            h.setBlock(4, 4, z, Blocks.STONE);
            h.setBlock(6, 4, z, Blocks.STONE);
            h.setBlock(8, 4, z, Blocks.STONE);
        }
        // Seal both corridor ends so no safe step away exists.
        for (int y = 2; y <= 3; y++) {
            h.setBlock(6, y, 2, Blocks.STONE);
            h.setBlock(6, y, 10, Blocks.STONE);
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 6, 2, 8);
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 8));
        Creeper creeper = h.spawn(EntityTypes.CREEPER, 6, 2, 5);
        creeper.setNoAi(true);
        creeper.setSwellDir(1);
        h.succeedWhen(() -> {
            int placed = 0;
            for (int y = 2; y <= 3; y++) {
                if (h.getBlockState(new net.minecraft.core.BlockPos(6, y, 7)).is(Blocks.COBBLESTONE)
                        || h.getBlockState(new net.minecraft.core.BlockPos(6, y, 6))
                                .is(Blocks.COBBLESTONE)) {
                    placed++;
                }
            }
            h.assertTrue(placed >= 1, "the companion did not seal the passage with a carried block");
            h.assertTrue(c.isAlive(), "the companion did not survive the fuse");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void wallCleanupLeavesAPlayersBlockAndCollectsItsOwn(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        // The same sealed corridor as the placement test: the only cells between the bodies can take the wall.
        for (int z = 2; z <= 10; z++) {
            h.setBlock(5, 1, z, Blocks.STONE);
            h.setBlock(7, 1, z, Blocks.STONE);
            h.setBlock(5, 2, z, Blocks.STONE);
            h.setBlock(7, 2, z, Blocks.STONE);
            h.setBlock(5, 3, z, Blocks.STONE);
            h.setBlock(7, 3, z, Blocks.STONE);
            h.setBlock(4, 4, z, Blocks.STONE);
            h.setBlock(6, 4, z, Blocks.STONE);
            h.setBlock(8, 4, z, Blocks.STONE);
        }
        for (int y = 2; y <= 3; y++) {
            h.setBlock(6, y, 2, Blocks.STONE);
            h.setBlock(6, y, 10, Blocks.STONE);
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 6, 2, 8);
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 8));
        Creeper creeper = h.spawn(EntityTypes.CREEPER, 6, 2, 5);
        creeper.setNoAi(true);
        creeper.setSwellDir(1);
        BlockPos[] playerCell = {null};
        h.succeedWhen(() -> {
            BlockPos sealed = firstCobblestoneWallCell(h);
            if (playerCell[0] == null) {
                if (sealed == null) return;
                // The creeper is dealt with; a player replaces one wall cell before the cleanup runs.
                creeper.kill(h.getLevel());
                h.setBlock(sealed, Blocks.DIRT);
                playerCell[0] = sealed;
                return;
            }
            h.assertTrue(
                    h.getBlockState(playerCell[0]).is(Blocks.DIRT),
                    "the companion broke a block a player put in the wall cell");
            h.assertTrue(firstCobblestoneWallCell(h) == null, "the companion's own wall block was never cleaned up");
            h.assertTrue(
                    c.inventory().countItem(Items.COBBLESTONE) >= 7,
                    "the broken wall block was not collected: " + c.inventory().countItem(Items.COBBLESTONE));
        });
    }

    /** One still-standing cobblestone wall cell in the corridor gap, or null when the wall is not up. */
    private static BlockPos firstCobblestoneWallCell(GameTestHelper h) {
        for (int z : new int[] {6, 7}) {
            for (int y = 2; y <= 3; y++) {
                BlockPos pos = new BlockPos(6, y, z);
                if (h.getBlockState(pos).is(Blocks.COBBLESTONE)) return pos;
            }
        }
        return null;
    }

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
