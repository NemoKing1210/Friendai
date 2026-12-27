package dev.friendai.server.agent.chat;

import com.google.gson.JsonObject;
import dev.friendai.agent.chat.LocalControlIntents;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;

/**
 * Opt-in local control layer: runs a narrow allowlist of short addressed owner orders through the same control tools
 * the model calls, without spending a model request. Off unless {@code chat.localControlIntents} is enabled; guests,
 * other players, negated or multi-clause lines and open dialogue still go to the model exactly as before.
 */
public final class LocalOrderExecutor {
    private LocalOrderExecutor() {}

    public static boolean tryRun(ServerRuntime runtime, ServerPlayer sender, UUID owner, String text) {
        return tryRun(runtime, sender, owner, text, null, Audience.PUBLIC);
    }

    public static boolean tryRun(
            ServerRuntime runtime,
            ServerPlayer sender,
            UUID owner,
            String text,
            dev.friendai.foundation.companion.CompanionId target) {
        return tryRun(runtime, sender, owner, text, target, Audience.PUBLIC);
    }

    public static boolean tryRun(
            ServerRuntime runtime,
            ServerPlayer sender,
            UUID owner,
            String text,
            dev.friendai.foundation.companion.CompanionId target,
            Audience audience) {
        Audience lineAudience = audience == null ? Audience.PUBLIC : audience;
        ServerConfig cfg = runtime.config();
        if (cfg == null || cfg.chat == null || !cfg.chat.localControlIntents) {
            return false;
        }
        // The local layer is owner-only; guests and other players keep the ordinary model path and its refusals.
        if (owner == null || sender == null || !sender.getUUID().equals(owner)) {
            return false;
        }
        Optional<CompanionEntity> found = target == null
                ? runtime.companions().find(owner)
                : runtime.companions().findById(target);
        if (found.isEmpty()) {
            return false;
        }
        CompanionEntity companion = found.get();
        if (!owner.equals(companion.ownerUuid())) {
            return false;
        }
        String companionName = companion.getName().getString();
        if (companion.executionCoordinator().current().orElse(null)
                        instanceof dev.friendai.features.navigation.minecraft.task.RideVehicleTask ride
                && ride.cruise()) {
            Optional<dev.friendai.agent.chat.BoatCruiseIntents.Command> cruiseCommand =
                    dev.friendai.agent.chat.BoatCruiseIntents.parse(text, companionName, cfg.chat.prefix);
            if (cruiseCommand.isPresent()) {
                return runCruiseCommand(
                        runtime, sender, owner, companion, text, ride, cruiseCommand.get(), lineAudience);
            }
        }
        Optional<LocalControlIntents.Intent> parsed = LocalControlIntents.parse(text, companionName, cfg.chat.prefix);
        if (parsed.isEmpty()) {
            Optional<LocalResourceOrders.Order> resource =
                    LocalResourceOrders.parse(text, companionName, cfg.chat.prefix);
            if (resource.isEmpty()) {
                return false;
            }
            return runResourceOrder(runtime, sender, owner, companion, text, resource.get(), lineAudience);
        }
        LocalControlIntents.Intent intent = parsed.get();
        runtime.sessions()
                .debug()
                .logOf(owner)
                .add(
                        LogKind.MANUAL,
                        "local control " + intent.name().toLowerCase(Locale.ROOT) + " for " + companionName);
        if (intent == LocalControlIntents.Intent.WHERE) {
            Component reply = where(companion);
            sender.sendSystemMessage(reply);
            record(runtime, owner, companion, sender, text, reply, "friendai.local_order.where", lineAudience);
            return true;
        }
        if (intent == LocalControlIntents.Intent.CAPABILITIES) {
            Component reply = capabilities(runtime);
            sender.sendSystemMessage(reply);
            record(runtime, owner, companion, sender, text, reply, "friendai.local_order.capabilities", lineAudience);
            return true;
        }
        if (intent == LocalControlIntents.Intent.STATUS) {
            String activity = activity(companion);
            Component reply = activity.isBlank()
                    ? Component.translatable("friendai.local_order.status_idle")
                    : Component.translatable("friendai.local_order.status_busy", activity);
            sender.sendSystemMessage(reply);
            record(runtime, owner, companion, sender, text, reply, "friendai.local_order.status", lineAudience);
            return true;
        }
        if (intent == LocalControlIntents.Intent.GOING) {
            String activity = activity(companion);
            Component reply = activity.isBlank()
                    ? Component.translatable("friendai.local_order.going_idle")
                    : Component.translatable("friendai.local_order.going_busy", activity);
            sender.sendSystemMessage(reply);
            record(runtime, owner, companion, sender, text, reply, "friendai.local_order.going", lineAudience);
            return true;
        }
        if (intent == LocalControlIntents.Intent.STOP) {
            runtime.sessions().stopOne(companion, "stopped by owner order");
            Component reply = Component.translatable("friendai.local_order.stop");
            sender.sendSystemMessage(reply);
            record(runtime, owner, companion, sender, text, reply, "friendai.local_order.stop", lineAudience);
            return true;
        }
        ToolCall call = toolFor(intent);
        ToolResult result = runtime.sessions()
                .runOwnerOrder(companion, call, sender.getName().getString());
        Component reply = message(intent, result);
        sender.sendSystemMessage(reply);
        record(
                runtime,
                owner,
                companion,
                sender,
                text,
                reply,
                result.error() ? "friendai.local_order.failed" : keyFor(intent),
                lineAudience);
        return true;
    }

    private static boolean runCruiseCommand(
            ServerRuntime runtime,
            ServerPlayer sender,
            UUID owner,
            CompanionEntity companion,
            String ownerText,
            dev.friendai.features.navigation.minecraft.task.RideVehicleTask ride,
            dev.friendai.agent.chat.BoatCruiseIntents.Command command,
            Audience audience) {
        boolean applied = switch (command.type()) {
            case LEFT -> ride.turnCruise(true, command.value());
            case HARD_LEFT -> ride.turnCruise(true, 45);
            case RIGHT -> ride.turnCruise(false, command.value());
            case HARD_RIGHT -> ride.turnCruise(false, 45);
            case FOLLOW_COAST -> ride.followCruiseCoast(command.value());
            case PAUSE -> ride.pauseCruise();
            case CONTINUE -> ride.resumeCruise();
            case DOCK -> ride.dockCruise();
        };
        String typeKey = switch (command.type()) {
            case LEFT, HARD_LEFT -> "friendai.local_order.cruise.left";
            case RIGHT, HARD_RIGHT -> "friendai.local_order.cruise.right";
            case FOLLOW_COAST -> "friendai.local_order.cruise.coast";
            case PAUSE -> "friendai.local_order.cruise.pause";
            case CONTINUE -> "friendai.local_order.cruise.continue";
            case DOCK -> "friendai.local_order.cruise.dock";
        };
        Component reply;
        if (!applied) {
            reply = Component.translatable("friendai.local_order.cruise.refused");
        } else {
            reply = switch (command.type()) {
                case LEFT, RIGHT, HARD_LEFT, HARD_RIGHT ->
                    Component.translatable(
                            command.type() == dev.friendai.agent.chat.BoatCruiseIntents.Type.LEFT
                                            || command.type()
                                                    == dev.friendai.agent.chat.BoatCruiseIntents.Type.HARD_LEFT
                                    ? "friendai.local_order.cruise.left"
                                    : "friendai.local_order.cruise.right",
                            Integer.toString((int) Math.round(
                                    command.type() == dev.friendai.agent.chat.BoatCruiseIntents.Type.HARD_LEFT
                                                    || command.type()
                                                            == dev.friendai.agent.chat.BoatCruiseIntents.Type.HARD_RIGHT
                                            ? 45
                                            : command.value())));
                case FOLLOW_COAST ->
                    Component.translatable(
                            "friendai.local_order.cruise.coast", Integer.toString((int) Math.round(command.value())));
                case PAUSE -> Component.translatable("friendai.local_order.cruise.pause");
                case CONTINUE -> Component.translatable("friendai.local_order.cruise.continue");
                case DOCK -> Component.translatable("friendai.local_order.cruise.dock");
            };
        }
        runtime.sessions()
                .debug()
                .logOf(owner)
                .add(
                        LogKind.MANUAL,
                        "local boat cruise " + command.type().name().toLowerCase(Locale.ROOT) + " for "
                                + companion.getName().getString());
        sender.sendSystemMessage(reply);
        record(
                runtime,
                owner,
                companion,
                sender,
                ownerText,
                reply,
                applied ? typeKey : "friendai.local_order.cruise.refused",
                audience);
        return true;
    }

    /** Exact counted gathering through the same obtain and handover tools the model would call, without a provider. */
    private static boolean runResourceOrder(
            ServerRuntime runtime,
            ServerPlayer sender,
            UUID owner,
            CompanionEntity companion,
            String ownerText,
            LocalResourceOrders.Order order,
            Audience audience) {
        runtime.sessions()
                .debug()
                .logOf(owner)
                .add(
                        LogKind.MANUAL,
                        "local resource order " + order.itemId() + " x" + order.count() + " for "
                                + companion.getName().getString());
        JsonObject obtain = new JsonObject();
        obtain.addProperty("item", order.itemId());
        obtain.addProperty("count", order.count());
        ToolResult first = runtime.sessions()
                .runOwnerOrder(
                        companion,
                        call("obtain_item", obtain, obtain.toString()),
                        sender.getName().getString());
        if (first.error()) {
            Component reply = Component.translatable("friendai.local_order.failed", first.content());
            sender.sendSystemMessage(reply);
            record(runtime, owner, companion, sender, ownerText, reply, "friendai.local_order.failed", audience);
            return true;
        }
        if (order.deliver()) {
            JsonObject give = new JsonObject();
            give.addProperty("item", order.itemId());
            give.addProperty("count", order.count());
            give.addProperty("retain", 0);
            give.addProperty("strict", true);
            ToolResult second = runtime.sessions()
                    .runOwnerOrder(
                            companion,
                            call("give_items", give, give.toString()),
                            sender.getName().getString());
            if (second.error()) {
                Component reply = Component.translatable("friendai.local_order.failed", second.content());
                sender.sendSystemMessage(reply);
                record(runtime, owner, companion, sender, ownerText, reply, "friendai.local_order.failed", audience);
                return true;
            }
        }
        Component reply = Component.translatable("friendai.local_order.result", first.content());
        sender.sendSystemMessage(reply);
        record(runtime, owner, companion, sender, ownerText, reply, "friendai.local_order.result", audience);
        return true;
    }

    private static ToolCall toolFor(LocalControlIntents.Intent intent) {
        return switch (intent) {
            case FOLLOW -> call("follow_player", new JsonObject(), "{}");
            case STAY -> call("stay", new JsonObject(), "{}");
            case COME -> {
                JsonObject args = new JsonObject();
                args.addProperty("target", "owner");
                yield call("go_to", args, "{\"target\":\"owner\"}");
            }
            case SLEEP -> call("sleep", new JsonObject(), "{}");
            // STOP, WHERE and the read-only status intents are handled before a tool call is built.
            default -> throw new IllegalArgumentException("no local tool for intent " + intent);
        };
    }

    private static ToolCall call(String name, JsonObject args, String raw) {
        return new ToolCall("local", name, args, raw, null);
    }

    private static Component message(LocalControlIntents.Intent intent, ToolResult result) {
        if (result.error()) {
            return Component.translatable("friendai.local_order.failed", result.content());
        }
        return Component.translatable(keyFor(intent));
    }

    private static String keyFor(LocalControlIntents.Intent intent) {
        return switch (intent) {
            case STOP -> "friendai.local_order.stop";
            case FOLLOW -> "friendai.local_order.follow";
            case STAY -> "friendai.local_order.stay";
            case COME -> "friendai.local_order.come";
            case SLEEP -> "friendai.local_order.sleep";
            case WHERE -> "friendai.local_order.where";
            case CAPABILITIES -> "friendai.local_order.capabilities";
            case STATUS -> "friendai.local_order.status";
            case GOING -> "friendai.local_order.going";
        };
    }

    private static void record(
            ServerRuntime runtime,
            UUID owner,
            CompanionEntity companion,
            ServerPlayer sender,
            String ownerText,
            Component reply,
            String translationKey,
            Audience audience) {
        Caller caller = new Caller(sender.getUUID(), sender.getName().getString(), AccessLevel.OWNER);
        runtime.sessions()
                .recordLocalExchange(owner, companion, caller, ownerText, reply.getString(), translationKey, audience);
    }

    private static Component capabilities(ServerRuntime runtime) {
        Set<String> enabled = new LinkedHashSet<>(runtime.sessions().toolNames(AccessLevel.OWNER));
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        boolean memoryToolsEnabled = enabled.contains("remember") || enabled.contains("recall");
        for (ToolMeta meta : runtime.sessions().toolMetadata()) {
            if (!enabled.contains(meta.name())) continue;
            if (meta.group() == ToolGroup.MEMORY && !memoryToolsEnabled) continue;
            String key = capabilityKey(meta.group());
            if (key != null) keys.add(key);
        }
        if (keys.isEmpty()) return Component.translatable("friendai.local_order.capabilities_none");
        MutableComponent list = Component.empty();
        boolean first = true;
        for (String key : keys) {
            if (!first) list.append(", ");
            list.append(Component.translatable(key));
            first = false;
        }
        return Component.translatable("friendai.local_order.capabilities", list);
    }

    private static String capabilityKey(ToolGroup group) {
        if (group == null) return null;
        return switch (group) {
            case MOVEMENT -> "friendai.local_order.capability.movement";
            case GATHERING, RESOURCE -> "friendai.local_order.capability.gathering";
            case INVENTORY -> "friendai.local_order.capability.inventory";
            case BUILDING, STRUCTURE, BLUEPRINT -> "friendai.local_order.capability.building";
            case STORAGE -> "friendai.local_order.capability.storage";
            case CRAFTING -> "friendai.local_order.capability.crafting";
            case COOKING -> "friendai.local_order.capability.cooking";
            case ENCHANT -> "friendai.local_order.capability.enchanting";
            case COMBAT -> "friendai.local_order.capability.combat";
            case SURVIVAL, FIRE -> "friendai.local_order.capability.survival";
            case FARMING -> "friendai.local_order.capability.farming";
            case ANIMALS -> "friendai.local_order.capability.animals";
            case OBTAIN -> "friendai.local_order.capability.obtaining";
            case TRADING -> "friendai.local_order.capability.trading";
            case MEMORY -> "friendai.local_order.capability.memory";
            case TEAM -> "friendai.local_order.capability.team";
            case INTERACTION -> "friendai.local_order.capability.interaction";
            case PLACE -> "friendai.local_order.capability.places";
            case INFO -> "friendai.local_order.capability.information";
            case AUTONOMY -> "friendai.local_order.capability.free_time";
            case CONTROL -> "friendai.local_order.capability.control";
            case TRUST -> "friendai.local_order.capability.trust";
            default -> null;
        };
    }

    private static String activity(CompanionEntity companion) {
        var current = companion.executionCoordinator().current();
        if (current.isEmpty()) return "";
        String description = current.get().describe();
        if (description == null || description.isBlank()) return "";
        String clean = description.replaceAll("-?\\d+(?:\\s+|,\\s*)-?\\d+(?:\\s+|,\\s*)-?\\d+", "my destination");
        return clean.length() > 120 ? clean.substring(0, 120) : clean;
    }

    private static Component where(CompanionEntity companion) {
        var pos = companion.blockPosition();
        return Component.translatable(
                "friendai.local_order.where",
                Integer.toString(pos.getX()),
                Integer.toString(pos.getY()),
                Integer.toString(pos.getZ()));
    }
}
