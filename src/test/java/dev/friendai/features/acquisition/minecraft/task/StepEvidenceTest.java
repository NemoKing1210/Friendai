package dev.friendai.features.acquisition.minecraft.task;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.acquisition.ObtainStep;
import dev.friendai.features.acquisition.ToolNeed;
import dev.friendai.features.acquisition.TradingContext;
import dev.friendai.features.trading.TradeBudget;
import dev.friendai.features.trading.TradeCost;
import dev.friendai.features.trading.TradeItem;
import dev.friendai.features.trading.TradeOffer;
import dev.friendai.features.trading.TraderRecord;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StepEvidenceTest {
    @Test
    void exploreAcceptsTheResolvedSourceBlocksOfItsPlannedBlock() {
        Set<String> blocks = StepEvidence.blocks(
                new ObtainStep.Explore("minecraft:cobblestone", true, 16), Set.of("minecraft:stone"));

        assertTrue(blocks.contains("minecraft:cobblestone"), "planned block should stay in the set: " + blocks);
        assertTrue(blocks.contains("minecraft:stone"), "resolved source block should count: " + blocks);
    }

    @Test
    void anotherStepDoesNotGainResolvedExploreBlocks() {
        Set<String> blocks = StepEvidence.blocks(
                new ObtainStep.Mine("minecraft:oak_log", 1, ToolNeed.HAND), Set.of("minecraft:stone"));

        assertEquals(Set.of("minecraft:oak_log"), blocks);
    }

    @Test
    void anIntermediatePickupIsJudgedByItsOwnItemNotTheFinalTarget() {
        assertEquals(
                "minecraft:apple",
                StepEvidence.productOf(new ObtainStep.Pickup("minecraft:apple", 2), "minecraft:cake", null, null));
    }

    @Test
    void aTradeStepUsesItsOfferOutputAsItsProduct() {
        UUID owner = new UUID(0, 1);
        UUID trader = new UUID(0, 2);
        TradeCost cost = new TradeCost("minecraft:emerald", "{}", 3);
        TradeItem output = new TradeItem("minecraft:bread", "{}", 2);
        TradeOffer offer = new TradeOffer(
                "offer",
                TradeOffer.fingerprint(List.of(cost), output, 0),
                List.of(cost),
                List.of(cost),
                output,
                0,
                12,
                1,
                owner,
                100);
        TraderRecord record = new TraderRecord(
                trader,
                "minecraft:villager",
                "minecraft:overworld",
                1,
                2,
                3,
                "Ada",
                "minecraft:farmer",
                2,
                1,
                100,
                100,
                1,
                TraderRecord.Status.VERIFIED,
                List.of(offer));
        TradingContext trading = new TradingContext(
                UUID.randomUUID(),
                List.of(record),
                new TradeBudget(java.util.Map.of("minecraft:emerald", 6), java.util.Map.of(), java.util.Map.of()),
                owner,
                100);

        String product = StepEvidence.productOf(
                new ObtainStep.Trade(trader, "offer", 1, 1, trading.scopeId()), "minecraft:cake", null, trading);

        assertEquals("minecraft:bread", product);
    }
}
