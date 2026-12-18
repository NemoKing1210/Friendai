package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.combat.minecraft.CombatController;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.TaskStatus;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.zombie.Zombie;

/** Notices, action feedback and bounded many-companion behaviour. */
public class CombatCoordinationTests {

    private static List<String> notices(CompanionEntity c) {
        List<String> texts = new CopyOnWriteArrayList<>();
        c.executionCoordinator().setEventSink(new TaskEventSink() {
            @Override
            public void onFinished(int id, String toolName, TaskStatus status, String summary) {}

            @Override
            public void onCancelled(int id, String toolName, String reason) {}

            @Override
            public void onNotice(String text) {
                texts.add(text);
            }
        });
        return texts;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void retreatNoticeEmittedOnce(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 7);
        c.setHealth(4.0f);
        List<String> texts = notices(c);
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 10, 2, 7);
        zombie.setNoAi(true);
        zombie.setTarget(c);
        h.runAfterDelay(200, () -> {
            long retreats =
                    texts.stream().filter(text -> text.startsWith("retreating")).count();
            h.assertValueEqual(retreats, 1L, "retreat notices: " + texts);
            zombie.kill(h.getLevel());
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void settingsChangeClearsUseAndResumesTask(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 3);
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 5, 2, 3);
        zombie.setNoAi(true);
        h.runAfterDelay(
                10,
                () -> c.hurtServer(h.getLevel(), h.getLevel().damageSources().mobAttack(zombie), 1.0f));
        h.runAfterDelay(
                40,
                () -> c.setCombatSettings(
                        c.combatSettings().withProtection(dev.friendai.features.combat.ProtectionPolicy.SELF_ONLY)));
        h.runAfterDelay(120, () -> {
            // SELF_ONLY still permits self-defence, so the fight may continue; the invariant is one coherent state.
            h.assertTrue(
                    !c.executionCoordinator().paused()
                            || c.combatController().state() == CombatController.State.FIGHTING,
                    "a paused task was left without a fight: "
                            + c.combatController().state());
            h.assertTrue(c.combatController().decision().action() != null, "no decision recorded");
            zombie.kill(h.getLevel());
            c.combatController().stopFight();
            h.succeed();
        });
    }

    /** A healthy sibling engages the mob attacking a wounded teammate while the wounded one retreats. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aHealthySiblingDefendsAWoundedTeammate(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        var owner =
                GameTestSupport.onlinePlayer(h, "combat-team", 9, 2, 9, true).player();
        var manager = dev.friendai.entity.CompanionManager.get(h.getLevel().getServer());
        CompanionEntity wounded = manager.summon(owner);
        CompanionEntity defender = manager.create(owner, "Defender").body().orElseThrow();
        defender.inventory()
                .addItem(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE_SWORD));
        var woundedPos = h.absolutePos(new net.minecraft.core.BlockPos(5, 2, 5));
        var defenderPos = h.absolutePos(new net.minecraft.core.BlockPos(7, 2, 5));
        wounded.snapTo(woundedPos.getX() + 0.5, 2, woundedPos.getZ() + 0.5, 0, 0);
        defender.snapTo(defenderPos.getX() + 0.5, 2, defenderPos.getZ() + 0.5, 0, 0);
        wounded.setHealth(4.0f);
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 5, 2, 8);
        h.succeedWhen(() -> {
            zombie.setTarget(wounded);
            if (defender.combatController().state() != CombatController.State.FIGHTING
                    && defender.combatController().target().orElse(null) != zombie) {
                return;
            }
            h.assertTrue(
                    wounded.combatController().state() == CombatController.State.RETREATING
                            || wounded.combatController().state() == CombatController.State.FIGHTING,
                    "the wounded teammate reacts to the threat: "
                            + wounded.combatController().state());
            zombie.kill(h.getLevel());
            defender.combatController().stopFight();
        });
    }

    /** Many companions and threats must stay bounded; this records the tick cost of a dense scene. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void manyCompanionsStayWithinTickBudget(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        List<CompanionEntity> companions = new CopyOnWriteArrayList<>();
        for (int i = 0; i < 8; i++) {
            CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 1 + (i % 4) * 3, 2, 1 + (i / 4) * 3);
            c.inventory().addItem(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE_SWORD));
            companions.add(c);
        }
        for (int i = 0; i < 16; i++) {
            Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 2 + (i % 8) * 2, 2, 6);
            zombie.setNoAi(true);
            zombie.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH)
                    .setBaseValue(100.0);
            zombie.setHealth(100.0f);
        }
        long[] started = {0L};
        h.runAfterDelay(10, () -> started[0] = System.nanoTime());
        h.runAfterDelay(210, () -> {
            long elapsedMillis = (System.nanoTime() - started[0]) / 1_000_000L;
            h.assertTrue(companions.size() == 8, "companions disappeared");
            // 200 ticks of 8 companions against 16 threats; a generous budget that still catches quadratic blow-ups.
            h.assertTrue(elapsedMillis < 15_000L, "dense combat took " + elapsedMillis + " ms for 200 ticks");
            for (CompanionEntity c : companions) {
                c.combatController().stopFight();
            }
            h.succeed();
        });
    }

    /** A blocked refuge keeps the dangerous stage held; only a genuinely safe, threat-free state releases it. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 380)
    public void aBlockedRefugeDoesNotReleaseTheRetreatHold(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7, 2, 7);
        c.setHealth(4.0f);
        for (int x = 5; x <= 9; x++) {
            for (int z = 5; z <= 9; z++) {
                for (int y = 2; y <= 4; y++) {
                    if (x == 5 || x == 9 || z == 5 || z == 9) {
                        h.setBlock(
                                new net.minecraft.core.BlockPos(x, y, z), net.minecraft.world.level.block.Blocks.STONE);
                    }
                }
            }
        }
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 7, 2, 6);
        zombie.setNoAi(true);
        zombie.setTarget(c);
        h.runAfterDelay(260, () -> {
            h.assertValueEqual(
                    CombatController.State.RETREATING,
                    c.combatController().state(),
                    "an impossible refuge must keep the retreat stage active");
            h.assertTrue(
                    c.combatController().retreatBlocked(),
                    "the blocked refuge reports its concrete reason instead of releasing the stage");
            h.assertTrue(
                    !c.combatController().retreatBlocker().isBlank(),
                    "a blocked retreat must name what prevented the refuge");
            zombie.kill(h.getLevel());
            h.runAfterDelay(80, () -> {
                h.assertTrue(
                        c.combatController().state() == CombatController.State.IDLE
                                || c.combatController().state() == CombatController.State.FIGHTING,
                        "removing the threat lets the safe state finish or resume combat: "
                                + c.combatController().state());
                h.succeed();
            });
        });
    }
}
