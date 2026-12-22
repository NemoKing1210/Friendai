package dev.friendai.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolExecutor;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.server.agent.perception.PerceptionContext;
import dev.friendai.server.agent.tools.FriendaiTools;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;

public final class TradingToolsTests {
    private static final List<String> TRADING_TOOLS = List.of(
            "find_traders",
            "inspect_trader",
            "refresh_trades",
            "wait_for_restock",
            "known_trades",
            "plan_trade",
            "trade_item",
            "level_trader",
            "barter");

    private static ToolExecutor tools(CompanionEntity companion) {
        var state = GameTestSupport.runtime(companion.level().getServer());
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

    @GameTest
    public void tradingToolsAreOwnerOnlyAndRejectUnknownArguments(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        ToolExecutor tools = tools(companion);
        Set<String> ownerNames = tools.specs(AccessLevel.OWNER).stream()
                .map(spec -> spec.name())
                .collect(java.util.stream.Collectors.toSet());
        Set<String> trustedNames = tools.specs(AccessLevel.TRUSTED).stream()
                .map(spec -> spec.name())
                .collect(java.util.stream.Collectors.toSet());
        h.assertTrue(ownerNames.containsAll(TRADING_TOOLS), "owner-visible tools: " + ownerNames);
        h.assertTrue(
                TRADING_TOOLS.stream().noneMatch(trustedNames::contains), "trading tools must not be trusted-visible");

        ToolResult denied =
                run(tools, "find_traders", "{}", new Caller(UUID.randomUUID(), "trusted", AccessLevel.TRUSTED));
        h.assertTrue(denied.error(), "trusted caller should be denied");
        ToolResult guestDenied =
                run(tools, "find_traders", "{}", new Caller(UUID.randomUUID(), "guest", AccessLevel.GUEST));
        h.assertTrue(guestDenied.error(), "guest caller should be denied");

        ToolResult ownerCall = run(tools, "find_traders", "{}", new Caller(owner, "owner", AccessLevel.OWNER));
        h.assertTrue(!ownerCall.error(), "owner should be able to run discovery");

        ToolResult extra = run(
                tools,
                "known_trades",
                "{\"direction\":\"buy\",\"item_id\":\"minecraft:emerald\",\"surprise\":true}",
                new Caller(owner, "owner", AccessLevel.OWNER));
        h.assertTrue(extra.error(), "unknown fields must be rejected");

        ToolResult malformedJson = tools.execute(
                new ToolCall("2", "known_trades", null, "{\"direction\":", null),
                new Caller(owner, "owner", AccessLevel.OWNER));
        h.assertTrue(malformedJson.error(), "malformed JSON arguments must be rejected");

        ToolResult missingBudget = run(
                tools,
                "trade_item",
                "{\"trader\":\"00000000-0000-0000-0000-000000000001\",\"offer_ref\":\"offer-x\",\"revision\":1,\"desired_output_count\":1,\"allow_overshoot\":false,\"allow_partial\":false,\"deadline_ticks\":20}",
                new Caller(owner, "owner", AccessLevel.OWNER));
        h.assertTrue(missingBudget.error(), "a spending order must explicitly provide input caps");

        ToolResult overflow = run(
                tools,
                "known_trades",
                "{\"direction\":\"buy\",\"item_id\":\"minecraft:emerald\",\"limit\":2147483647}",
                new Caller(owner, "owner", AccessLevel.OWNER));
        h.assertTrue(overflow.error(), "query limit overflow must be rejected");
        h.succeed();
    }

    /**
     * The owner only discussed the trade, so no spending scope was minted. Both spending tools refuse before touching
     * the world: the villager's stock and the companion's emeralds stay exactly as they were.
     */
    @GameTest
    public void aTradeTheOwnerNeverAskedForSpendsNothing(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        companion.inventory().setItem(0, new ItemStack(Items.EMERALD, 4));
        Villager villager = h.spawn(EntityTypes.VILLAGER, 3, 2, 2);
        villager.setOffers(new MerchantOffers());
        villager.getOffers()
                .add(new MerchantOffer(new ItemCost(Items.EMERALD, 1), new ItemStack(Items.BREAD, 1), 8, 4, 0.05F));
        MerchantOffer offer = villager.getOffers().getFirst();
        ToolExecutor tools = tools(companion);
        Caller neverAsked = new Caller(owner, "owner", AccessLevel.OWNER);

        ToolResult trade = run(
                tools,
                "trade_item",
                "{\"trader\":\"" + villager.getUUID() + "\",\"offer_ref\":\"offer-x\",\"revision\":1,"
                        + "\"desired_output_count\":1,\"input_caps\":[{\"item_id\":\"minecraft:emerald\","
                        + "\"max_count\":1}],\"allow_overshoot\":false,\"allow_partial\":false,"
                        + "\"deadline_ticks\":20}",
                neverAsked);
        ToolResult barter = run(tools, "barter", "{\"piglin\":\"00000000-0000-0000-0000-000000000001\"}", neverAsked);

        h.assertTrue(trade.error(), "a purchase without owner consent must be refused: " + trade.content());
        h.assertTrue(trade.content().contains("has not asked"), trade.content());
        h.assertTrue(barter.error(), "a barter without owner consent must be refused: " + barter.content());
        h.assertTrue(barter.content().contains("has not asked"), barter.content());
        h.assertValueEqual(4, companion.inventory().countItem(Items.EMERALD), "emeralds");
        h.assertValueEqual(0, offer.getUses(), "the offer kept its uses");
        h.assertValueEqual(8, offer.getMaxUses(), "the offer kept its stock");
        h.succeed();
    }

    @GameTest
    public void inspectionRejectsMalformedTraderUuid(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        ToolResult result = run(
                tools(companion),
                "inspect_trader",
                "{\"trader\":\"not-a-uuid\"}",
                new Caller(owner, "owner", AccessLevel.OWNER));
        h.assertTrue(result.error(), "malformed UUID must be rejected");
        h.succeed();
    }

    /** With trading switched off in the world, an inspection is refused at admission rather than started and aborted. */
    @GameTest(structure = GameTestArenas.ARENA_16)
    public void anInspectionIsRefusedWhileTradingIsOff(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var config = runtime.config();
        boolean wasEnabled = config.tasks.trading.enabled;
        config.tasks.trading.enabled = false;
        runtime.applyConfig(config);
        try {
            ToolResult result = run(
                    tools(companion),
                    "inspect_trader",
                    "{\"trader\":\"" + UUID.randomUUID() + "\"}",
                    new Caller(owner, "owner", AccessLevel.OWNER));
            h.assertTrue(result.error(), "trading off must refuse the inspection: " + result.content());
            h.assertTrue(
                    result.content().toLowerCase(java.util.Locale.ROOT).contains("disabled"),
                    "the refusal names the setting: " + result.content());
            h.assertTrue(
                    companion.executionCoordinator().current().isEmpty(),
                    "no inspection task may start while trading is off");
        } finally {
            config.tasks.trading.enabled = wasEnabled;
            runtime.applyConfig(config);
        }
        h.succeed();
    }

    @GameTest
    public void tradeItemRejectsForeignTraderReference(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Caller ownerTurn = GameTestSupport.runtime(h.getLevel().getServer())
                .sessions()
                .tradeAuthorityFor(owner)
                .begin(new Caller(owner, "owner", AccessLevel.OWNER), true);
        ToolResult result = run(
                tools(companion),
                "trade_item",
                "{\"trader\":\"00000000-0000-0000-0000-000000000001\",\"offer_ref\":\"offer-x\",\"revision\":1,\"desired_output_count\":1,\"input_caps\":[{\"item_id\":\"minecraft:emerald\",\"max_count\":4}],\"allow_overshoot\":false,\"allow_partial\":false,\"deadline_ticks\":20}",
                ownerTurn);
        h.assertTrue(
                result.error() && result.content().contains("unknown trader UUID"),
                "unknown owner-book trader must be rejected: " + result.content());
        h.succeed();
    }

    @GameTest
    public void genericGoldThrowCannotBarterWithPiglin(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        companion.inventory().addItem(new ItemStack(Items.GOLD_INGOT, 4));
        h.spawn(BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.parse("minecraft:piglin")), 4, 2, 2);

        ToolResult targeted = run(
                tools(companion),
                "throw_item",
                "{\"item\":\"minecraft:gold_ingot\",\"count\":1,\"target\":\"piglin\"}",
                new Caller(owner, "owner", AccessLevel.OWNER));
        h.assertTrue(targeted.error(), "generic targeted gold throw must not initiate barter");
        h.assertTrue(companion.inventory().countItem(Items.GOLD_INGOT) == 4, "targeted gold must remain in inventory");

        ToolResult ordinary = run(
                tools(companion),
                "throw_item",
                "{\"item\":\"minecraft:gold_ingot\",\"count\":1}",
                new Caller(owner, "owner", AccessLevel.OWNER));
        h.assertTrue(!ordinary.error(), "ordinary untargeted gold drops remain available");

        ToolResult interact = run(
                tools(companion),
                "interact_entity",
                "{\"target\":\"piglin\",\"item\":\"minecraft:gold_ingot\"}",
                new Caller(owner, "owner", AccessLevel.OWNER));
        h.assertTrue(interact.error(), "generic entity interaction must not barter");
        h.succeed();
    }
}
