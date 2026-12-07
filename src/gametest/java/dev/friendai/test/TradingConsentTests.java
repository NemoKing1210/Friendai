package dev.friendai.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.route.IntentVocabulary;
import dev.friendai.agent.route.TurnRouter;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolExecutor;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.trading.TraderRecord;
import dev.friendai.server.agent.perception.PerceptionContext;
import dev.friendai.server.agent.tools.FriendaiTools;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.task.Task;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;

/**
 * TODO 140 / 140.1: a real merchant, real inventory and the owner's own words. The spending flag is never passed by
 * hand — it comes from the same {@link TurnRouter} decision the brain makes — so a routing regression fails this test
 * before an item can move.
 */
public final class TradingConsentTests {
    private static final TurnRouter ROUTER = new TurnRouter(IntentVocabulary.load());

    private static ToolExecutor tools(CompanionEntity companion) {
        ServerRuntime state = GameTestSupport.runtime(companion.level().getServer());
        return FriendaiTools.build(
                        () -> 32,
                        () -> 32,
                        dev.friendai.features.memory.minecraft.tool.MemoryAccess.DISABLED,
                        () -> new PerceptionContext(state.resourceCandidates(), state.settings(), state.freeTime()),
                        () -> true,
                        () -> true,
                        state.resourceCandidates(),
                        state.tradingAccess())
                .registry()
                .bind(companion);
    }

    private static ToolResult run(ToolExecutor tools, String name, String json, Caller caller) {
        JsonObject args = JsonParser.parseString(json).getAsJsonObject();
        return tools.execute(new ToolCall("1", name, args, json, null), caller);
    }

    private static String tradeArgs(TraderRecord quote, int emeraldCap) {
        return "{\"trader\":\"" + quote.id() + "\",\"offer_ref\":\""
                + quote.offers().getFirst().ref()
                + "\",\"revision\":" + quote.revision() + ",\"desired_output_count\":1,"
                + "\"input_caps\":[{\"item_id\":\"minecraft:emerald\",\"max_count\":" + emeraldCap + "}],"
                + "\"allow_overshoot\":false,\"allow_partial\":false,\"deadline_ticks\":200}";
    }

    private static int count(CompanionEntity companion, net.minecraft.world.item.Item item) {
        return companion.inventory().countItem(item);
    }

    private static Villager librarian(GameTestHelper h) {
        Villager villager = h.spawn(EntityTypes.VILLAGER, 5, 2, 4);
        villager.setNoAi(true);
        villager.setVillagerData(
                villager.getVillagerData().withProfession(h.getLevel().registryAccess(), VillagerProfession.LIBRARIAN));
        villager.setOffers(new MerchantOffers());
        villager.getOffers()
                .add(new MerchantOffer(new ItemCost(Items.EMERALD, 1), new ItemStack(Items.BREAD, 1), 8, 4, 0.05F));
        return villager;
    }

    /**
     * The owner refused in words; the model then writes a purchase call anyway. The words mint no scope, so the call
     * is refused and neither the bag nor the merchant stock changes.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void aDiscussedTradeNeverSpendsRealStock(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        // A real online owner: a disconnected owner suspends the companion, and the queue would never run.
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "consent-refused", 6, 2, 6, true)
                .player();
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        companion.setOwner(owner.getUUID());
        companion.inventory().setItem(0, new ItemStack(Items.EMERALD, 4));
        Villager villager = librarian(h);
        MerchantOffer offer = villager.getOffers().getFirst();

        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        TraderRecord quote = state.merchantAdapter()
                .inspect(companion, villager, h.getLevel().getGameTime())
                .orElseThrow();
        // A refusal the owner said in words: the consent decision rejects it at the clause level, not by routing.
        String line = "Don't buy bread from the villager";
        Caller caller = state.sessions()
                .tradeAuthorityFor(owner.getUUID())
                .begin(new Caller(owner.getUUID(), "owner", AccessLevel.OWNER), ROUTER.explicitlyRequestsTrading(line));

        ToolResult result = run(tools(companion), "trade_item", tradeArgs(quote, 1), caller);

        h.assertTrue(result.error(), "a trade the owner never ordered must be refused: " + result.content());
        h.assertTrue(result.content().contains("has not asked"), result.content());
        h.assertValueEqual(4, count(companion, Items.EMERALD), "the companion's emeralds");
        h.assertValueEqual(0, count(companion, Items.BREAD), "the companion's bread");
        h.assertValueEqual(0, offer.getUses(), "the merchant keeps its stock");
        h.succeed();
    }

    /**
     * The owner gives a plain order. The same words mint the scope, the queued task walks to the exact merchant, one
     * vanilla fill runs, and the bag shows exactly the payment and the result.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void anAffirmativeOrderBuysOneRealFill(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        // A real online owner: a disconnected owner suspends the companion, and the queue would never run.
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "consent-ordered", 6, 2, 6, true)
                .player();
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        companion.setOwner(owner.getUUID());
        companion.inventory().setItem(0, new ItemStack(Items.EMERALD, 4));
        Villager villager = librarian(h);
        MerchantOffer offer = villager.getOffers().getFirst();

        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        TraderRecord quote = state.merchantAdapter()
                .inspect(companion, villager, h.getLevel().getGameTime())
                .orElseThrow();
        String line = "Buy a bread from the villager";
        Caller caller = state.sessions()
                .tradeAuthorityFor(owner.getUUID())
                .begin(new Caller(owner.getUUID(), "owner", AccessLevel.OWNER), ROUTER.explicitlyRequestsTrading(line));

        ToolResult result = run(tools(companion), "trade_item", tradeArgs(quote, 1), caller);
        h.assertFalse(result.error(), "the ordered purchase was refused: " + result.content());

        // The call starts the task directly, and a settled direct job leaves the queue, so the world result is the
        // only proof: wait for the fill, then read the bag and the merchant's stock.
        h.succeedWhen(() -> {
            Task current = companion.executionCoordinator().current().orElse(null);
            h.assertTrue(
                    offer.getUses() == 1,
                    "expected exactly one vanilla fill, uses=" + offer.getUses() + ", bag="
                            + count(companion, Items.EMERALD) + " emeralds / " + count(companion, Items.BREAD)
                            + " bread, task="
                            + (current == null ? "none" : current.type() + ":" + current.resultSummary()));
            h.assertValueEqual(3, count(companion, Items.EMERALD), "emeralds after one fill");
            h.assertValueEqual(1, count(companion, Items.BREAD), "bread after one fill");
        });
    }
}
