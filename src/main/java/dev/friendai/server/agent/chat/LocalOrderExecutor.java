package dev.friendai.server.agent.chat;

import com.google.gson.JsonObject;
import dev.friendai.agent.chat.LocalControlIntents;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * Opt-in local control layer: runs a narrow allowlist of short addressed owner orders through the same control tools
 * the model calls, without spending a model request. Off unless {@code chat.localControlIntents} is enabled; guests,
 * other players, negated or multi-clause lines and open dialogue still go to the model exactly as before.
 */
public final class LocalOrderExecutor {
    private LocalOrderExecutor() {}

    public static boolean tryRun(ServerRuntime runtime, ServerPlayer sender, UUID owner, String text) {
        return tryRun(runtime, sender, owner, text, null);
    }

    public static boolean tryRun(
            ServerRuntime runtime,
            ServerPlayer sender,
            UUID owner,
            String text,
            dev.friendai.foundation.companion.CompanionId target) {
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
        Optional<LocalControlIntents.Intent> parsed = LocalControlIntents.parse(text, companionName, cfg.chat.prefix);
        if (parsed.isEmpty()) {
            return false;
        }
        LocalControlIntents.Intent intent = parsed.get();
        runtime.sessions()
                .debug()
                .logOf(owner)
                .add(
                        LogKind.MANUAL,
                        "local control " + intent.name().toLowerCase(Locale.ROOT) + " for " + companionName);
        if (intent == LocalControlIntents.Intent.WHERE) {
            sender.sendSystemMessage(where(companion));
            runtime.sessions().logDirectDelivery(owner, "friendai.local_order.where");
            return true;
        }
        if (intent == LocalControlIntents.Intent.STOP) {
            runtime.sessions().stopOne(companion, "stopped by owner order");
            sender.sendSystemMessage(Component.translatable("friendai.local_order.stop"));
            runtime.sessions().logDirectDelivery(owner, "friendai.local_order.stop");
            return true;
        }
        ToolCall call = toolFor(intent);
        ToolResult result = runtime.sessions()
                .runOwnerOrder(companion, call, sender.getName().getString());
        sender.sendSystemMessage(message(intent, result));
        runtime.sessions().logDirectDelivery(owner, result.error() ? "friendai.local_order.failed" : keyFor(intent));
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
            // STOP and WHERE are handled before a tool call is built.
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
        };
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
