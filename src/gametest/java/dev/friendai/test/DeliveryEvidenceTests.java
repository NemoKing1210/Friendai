package dev.friendai.test;

import dev.friendai.agent.goal.Criterion;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalResult;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.queue.Guard;
import dev.friendai.features.inventory.DeliveredLedger;
import dev.friendai.task.queue.CompanionGuardFacts;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;

/**
 * TODO 235: delivery evidence lives on the body and is saved with it. A live goal may lose a reload or a backlog of
 * newer stacks between the hand-over and completion and must still prove the delivery.
 */
public final class DeliveryEvidenceTests {
    private static DeliveredLedger.Entry entry(String item, long tick) {
        return new DeliveredLedger.Entry(item, 2, tick, UUID.randomUUID(), 0);
    }

    private static Optional<Guard> handOverLogs(long afterTick) {
        return Optional.of(new Guard.HandedOver("minecraft:oak_log", 2, afterTick));
    }

    /**
     * The order's hand-over happens, later stacks bury it, the body is written and read back, and the live goal still
     * sees it.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aReferencedDeliverySurvivesBacklogAndReload(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(player);
        var board = GameTestSupport.runtime(h.getLevel().getServer()).goals().board(player.getUUID());
        long now = h.getLevel().getGameTime();

        // A delivery from before the order, then the goal, then the hand-over the goal waits for.
        companion.recordDelivery(entry("minecraft:oak_log", Math.max(0, now - 40)));
        GoalResult<Goal> set =
                board.set("Fetch the logs", List.of(new Criterion("hand over 2 logs", handOverLogs(now))), false, now);
        h.assertTrue(set.ok(), "the goal is recorded: " + set.error());
        companion.recordDelivery(entry("minecraft:oak_log", now));

        // A backlog of newer stacks pushes the hand-over out of the recent window.
        for (int i = 0; i < DeliveredLedger.MAX_ENTRIES; i++) {
            companion.recordDelivery(entry("minecraft:stone", now + 1 + i));
        }
        var facts = new CompanionGuardFacts(companion);
        facts.refresh();
        h.assertValueEqual(
                facts.handedOverItems("minecraft:oak_log", now),
                2,
                "the goal's hand-over is still proof after " + DeliveredLedger.MAX_ENTRIES + " newer stacks");

        // A reload, through the same codec the world save and death carry use.
        companion.pruneDeliveryEvidence();
        var carry = companion.captureCarry();
        CompanionEntity reloaded =
                CompanionManager.get(h.getLevel().getServer()).summon(player);
        reloaded.restoreCarry(carry);
        var afterReload = new CompanionGuardFacts(reloaded);
        afterReload.refresh();
        h.assertValueEqual(
                afterReload.handedOverItems("minecraft:oak_log", now), 2, "the evidence survived the save and load");
        h.succeed();
    }

    /**
     * A hand-over older than the criterion's own {@code after} tick does not satisfy it and is not kept for it: a
     * delivery that predates the order is not proof of the order.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aDeliveryOlderThanTheCriterionIsNotCredited(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(player);
        var board = GameTestSupport.runtime(h.getLevel().getServer()).goals().board(player.getUUID());
        long now = h.getLevel().getGameTime();
        long after = now + 100;

        companion.recordDelivery(entry("minecraft:oak_log", now));
        GoalResult<Goal> set = board.set(
                "Fetch the logs later",
                List.of(new Criterion("hand over 2 logs later", handOverLogs(after))),
                false,
                now);
        h.assertTrue(set.ok(), "the goal is recorded: " + set.error());
        for (int i = 0; i < DeliveredLedger.MAX_ENTRIES; i++) {
            companion.recordDelivery(entry("minecraft:stone", now + 1 + i));
        }

        var facts = new CompanionGuardFacts(companion);
        facts.refresh();
        h.assertValueEqual(
                facts.handedOverItems("minecraft:oak_log", after),
                0,
                "a hand-over from before the criterion's cut-off proves nothing");
        h.assertValueEqual(
                companion.delivered().entries().size(),
                DeliveredLedger.MAX_ENTRIES,
                "and the ledger does not spend its bound keeping it");
        h.succeed();
    }

    /** Stock the owner acquired elsewhere is not a receipt of the companion's own hand-over. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void anItemTheOwnerAcquiredElsewhereIsNotAHandover(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player =
                GameTestSupport.onlinePlayer(h, "evidence-owner", 4, 2, 4, true).player();
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(player);
        player.getInventory().add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.OAK_LOG, 4));
        long now = h.getLevel().getGameTime();
        var facts = new CompanionGuardFacts(companion);
        facts.refresh();
        h.assertValueEqual(facts.handedOverItems("minecraft:oak_log", now), 0, "owner stock is not a handover");
        h.assertValueEqual(companion.delivered().entries().size(), 0, "the companion delivered nothing");
        h.succeed();
    }

    /** After the goal that named a hand-over ends, the next write drops the evidence instead of keeping it. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void evidenceLeavesAfterItsLastReferenceEnds(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(player);
        var board = GameTestSupport.runtime(h.getLevel().getServer()).goals().board(player.getUUID());
        long now = h.getLevel().getGameTime();

        GoalResult<Goal> set =
                board.set("Fetch the logs", List.of(new Criterion("hand over 2 logs", handOverLogs(now))), false, now);
        h.assertTrue(set.ok(), "the goal is recorded: " + set.error());
        companion.recordDelivery(entry("minecraft:oak_log", now));
        for (int i = 0; i < DeliveredLedger.MAX_ENTRIES; i++) {
            companion.recordDelivery(entry("minecraft:stone", now + 1 + i));
        }
        h.assertValueEqual(companion.delivered().entries().size(), DeliveredLedger.MAX_ENTRIES + 1, "kept while live");

        h.assertTrue(
                board.finish(board.primary().orElseThrow().id(), true, "test").ok(), "the goal ends");
        // The board remembers the finished goal, so nothing is referenced any more: the write-time prune drops it.
        GameTestSupport.runtime(h.getLevel().getServer()).sessions().retainReferencedGoals(companion);
        companion.pruneDeliveryEvidence();

        h.assertValueEqual(
                companion.delivered().entries().size(),
                DeliveredLedger.MAX_ENTRIES,
                "the last reference ended, so the next write drops the hand-over");
        h.assertValueEqual(
                companion.delivered().handedOver("minecraft:oak_log", now, now + 500), 0, "and it proves nothing");
        h.succeed();
    }
}
