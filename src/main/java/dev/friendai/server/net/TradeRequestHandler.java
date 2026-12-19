package dev.friendai.server.net;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.FriendaiMod;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.features.trading.TradeQuery;
import dev.friendai.features.trading.minecraft.task.InspectTraderTask;
import dev.friendai.features.trading.minecraft.task.RefreshTradesTask;
import dev.friendai.features.trading.minecraft.tool.TradingTools;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.protocol.trading.TradeRequest;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/** Authenticated owner-only endpoint for the typed Traders menu requests. */
public final class TradeRequestHandler {
    private TradeRequestHandler() {}

    public static void handle(AuthenticatedRequestContext context, TradeRequest request) {
        ServerPlayer player = context.player();
        ServerRuntime runtime = context.runtime();
        long requestId = context.requestId();
        if (!runtime.config().tasks.trading.enabled) return;
        UUID owner = player.getUUID();
        UUID queryId = queryId(request);
        if (request instanceof TradeRequest.Subscribe) {
            CompanionId target =
                    SnapshotBuilder.selectedCompanion(runtime, owner).orElse(null);
            runtime.protocolConnections().openTradeQuery(owner, queryId, target);
            TradeViewStream.send(runtime, player, queryId, 0, null, requestId);
            return;
        }
        if (request instanceof TradeRequest.Close) {
            runtime.protocolConnections().closeTradeQuery(owner, queryId);
            return;
        }
        var active = runtime.protocolConnections().activeTradeQuery(owner, queryId);
        if (active.isEmpty()) return; // a stale or already closed query never spends or mutates
        CompanionId bound = active.get().companion().orElse(null);
        if (bound == null) return;
        // Switching the selected companion invalidates the old tab's query immediately, even before its close arrives.
        Optional<CompanionId> selected = SnapshotBuilder.selectedCompanion(runtime, owner);
        if (selected.isEmpty() || !bound.equals(selected.get())) return;
        if (!runtime.protocolConnections().allowTradeAction(owner)) return;
        CompanionEntity companion = boundCompanion(runtime, owner, bound);
        if (companion == null) return;
        var book = runtime.trading().book(owner);
        if (request instanceof TradeRequest.Query query) {
            if (query.itemId().isBlank()) {
                TradeViewStream.send(runtime, player, queryId, query.page(), null, requestId);
            } else {
                try {
                    TradeQuery tradeQuery = new TradeQuery(
                            query.direction() == TradeRequest.Direction.BUY
                                    ? TradeQuery.Direction.BUY
                                    : TradeQuery.Direction.SELL,
                            query.itemId(),
                            query.componentsJson(),
                            TradeQuery.MAX_RESULTS);
                    TradeViewStream.send(runtime, player, queryId, query.page(), tradeQuery, requestId);
                } catch (IllegalArgumentException invalid) {
                    // Invalid domain query: do not mutate or publish an unfiltered result.
                }
            }
        } else if (request instanceof TradeRequest.Inspect inspect) {
            companion
                    .executionCoordinator()
                    .start(
                            new InspectTraderTask(inspect.traderId()),
                            "traders_menu",
                            null,
                            false,
                            ExecutionCoordinator.ORIGIN_MENU);
        } else if (request instanceof TradeRequest.Refresh refresh) {
            if (!refresh.traderIds().isEmpty()) {
                companion
                        .executionCoordinator()
                        .start(
                                new RefreshTradesTask(refresh.traderIds()),
                                "traders_menu",
                                null,
                                false,
                                ExecutionCoordinator.ORIGIN_MENU);
            }
        } else if (request instanceof TradeRequest.Forget forget) {
            if (!book.forget(forget.traderId())) {
                player.sendSystemMessage(Component.translatable("friendai.menu.traders.forget_denied"));
            } else {
                TradeViewStream.send(runtime, player, queryId, forget.page(), null, requestId);
            }
        } else if (request instanceof TradeRequest.Preview
                || request instanceof TradeRequest.Submit
                || request instanceof TradeRequest.Wait
                || request instanceof TradeRequest.Barter) {
            // Revalidate once more at the spend/admission boundary; a retired or unloaded target never falls back.
            CompanionEntity live = boundCompanion(runtime, owner, bound);
            if (live == null || !sameSelected(runtime, owner, bound)) return;
            orderAction(player, runtime, request, live);
        }
    }

    private static CompanionEntity boundCompanion(ServerRuntime runtime, UUID owner, CompanionId bound) {
        Optional<CompanionEntity> loaded = runtime.companions().findById(bound);
        if (loaded.isEmpty()
                || !owner.equals(loaded.get().ownerUuid())
                || loaded.get().isRemoved()) return null;
        var entry = runtime.companions().roster().roster().entry(bound);
        return entry.filter(row -> row.owner().equals(owner)
                        && row.state() != dev.friendai.foundation.companion.CompanionRoster.State.RETIRED)
                .map(row -> loaded.get())
                .orElse(null);
    }

    private static boolean sameSelected(ServerRuntime runtime, UUID owner, CompanionId bound) {
        return SnapshotBuilder.selectedCompanion(runtime, owner)
                .filter(bound::equals)
                .isPresent();
    }

    private static UUID queryId(TradeRequest request) {
        if (request instanceof TradeRequest.Subscribe value) return value.queryId();
        if (request instanceof TradeRequest.Query value) return value.queryId();
        if (request instanceof TradeRequest.Close value) return value.queryId();
        if (request instanceof TradeRequest.Inspect value) return value.queryId();
        if (request instanceof TradeRequest.Refresh value) return value.queryId();
        if (request instanceof TradeRequest.Preview value) return value.queryId();
        if (request instanceof TradeRequest.Submit value) return value.queryId();
        if (request instanceof TradeRequest.Wait value) return value.queryId();
        if (request instanceof TradeRequest.Forget value) return value.queryId();
        if (request instanceof TradeRequest.Barter value) return value.queryId();
        throw new IllegalArgumentException("unknown trade request");
    }

    private static void orderAction(
            ServerPlayer player, ServerRuntime runtime, TradeRequest request, CompanionEntity companion) {
        {
            String json = request instanceof TradeRequest.Preview value
                    ? value.argumentsJson()
                    : request instanceof TradeRequest.Submit value
                            ? value.argumentsJson()
                            : request instanceof TradeRequest.Wait value
                                    ? value.argumentsJson()
                                    : ((TradeRequest.Barter) request).argumentsJson();
            JsonObject args;
            try {
                var parsed = JsonParser.parseString(json);
                if (!parsed.isJsonObject()) return;
                args = parsed.getAsJsonObject();
            } catch (RuntimeException malformed) {
                return;
            }
            Caller caller = new Caller(player.getUUID(), player.getName().getString(), AccessLevel.OWNER);
            try {
                if (request instanceof TradeRequest.Preview) {
                    if (args.has("kind") && "barter".equals(args.get("kind").getAsString())) {
                        int max = args.has("max_ingots")
                                ? args.get("max_ingots").getAsInt()
                                : runtime.config().tasks.trading.barterDefaultIngots;
                        player.sendSystemMessage(Component.translatable("friendai.menu.traders.barter_warning", max));
                        return;
                    }
                    var result = TradingTools.previewFromMenu(runtime.tradingAccess(), companion, caller, args);
                    player.sendSystemMessage(
                            Component.translatable("friendai.menu.traders.preview_result", result.content()));
                } else if (request instanceof TradeRequest.Submit) {
                    caller = runtime.tradingAccess()
                            .tradeAuthorityFor(player.getUUID())
                            .begin(caller, true);
                    companion
                            .executionCoordinator()
                            .start(
                                    TradingTools.submitFromMenu(runtime.tradingAccess(), companion, caller, args),
                                    "traders_menu");
                } else if (request instanceof TradeRequest.Barter) {
                    args.remove("kind");
                    caller = runtime.tradingAccess()
                            .tradeAuthorityFor(player.getUUID())
                            .begin(caller, true);
                    companion
                            .executionCoordinator()
                            .start(
                                    TradingTools.barterFromMenu(runtime.tradingAccess(), companion, caller, args),
                                    "traders_menu");
                } else {
                    companion
                            .executionCoordinator()
                            .start(
                                    TradingTools.waitFromMenu(runtime.tradingAccess(), companion, caller, args),
                                    "traders_menu");
                }
            } catch (RuntimeException invalid) {
                FriendaiMod.LOGGER.warn("Trading menu action failed for {}", player.getUUID(), invalid);
                player.sendSystemMessage(Component.translatable("friendai.menu.traders.action_failed"));
            }
        }
    }
}
