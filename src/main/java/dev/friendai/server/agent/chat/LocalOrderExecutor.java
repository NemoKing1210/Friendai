package dev.friendai.server.agent.chat;

import dev.friendai.agent.chat.LocalOrders;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/** Runs an exact local order without opening a model turn. */
public final class LocalOrderExecutor {
    private LocalOrderExecutor() {}

    public static boolean tryRun(ServerRuntime runtime, ServerPlayer sender, UUID owner, String text) {
        return tryRun(runtime, sender, owner, text, null);
    }

    /**
     * Runs an exact local order against one explicitly named companion, or the owner's primary when {@code target}
     * is null. A named order never falls through to a sibling because the named body is merely far away.
     */
    public static boolean tryRun(
            ServerRuntime runtime, ServerPlayer sender, UUID owner, String text, CompanionId target) {
        Optional<ToolCall> parsed = LocalOrders.parse(text);
        if (parsed.isEmpty()) {
            return false;
        }
        Optional<CompanionEntity> companion = target == null
                ? runtime.companions().find(owner)
                : runtime.companions().findById(target);
        if (companion.isEmpty()) {
            return false;
        }
        Caller caller = new Caller(sender.getUUID(), sender.getName().getString(), access(runtime, owner, sender));
        ToolCall call = parsed.get();
        ToolResult result;
        if (caller.access() == AccessLevel.OWNER && "stop".equals(call.name())) {
            runtime.sessions().stopOne(companion.get(), "stopped by owner order");
            result = ToolResult.ok("stopped");
        } else {
            result = runtime.sessions().runTool(companion.get(), call, caller);
        }
        sender.sendSystemMessage(message(call.name(), result, caller));
        return true;
    }

    private static Component message(String tool, ToolResult result, Caller caller) {
        if (result.error() && caller.access() == AccessLevel.GUEST) {
            return Component.translatable("friendai.error.access");
        }
        if (result.error()) {
            return Component.translatable("friendai.local_order.failed", result.content());
        }
        return switch (tool) {
            case "follow_player" -> Component.translatable("friendai.local_order.follow");
            case "stay" -> Component.translatable("friendai.local_order.stay");
            case "go_to" -> Component.translatable("friendai.local_order.come");
            case "stop" -> Component.translatable("friendai.local_order.stop");
            case "set_leader" -> Component.translatable("friendai.local_order.leader", result.content());
            default -> Component.translatable("friendai.local_order.result", result.content());
        };
    }

    private static AccessLevel access(ServerRuntime runtime, UUID owner, ServerPlayer sender) {
        if (sender.getUUID().equals(owner)) {
            return AccessLevel.OWNER;
        }
        return runtime.memory().book(owner).isTrusted(sender.getUUID()) ? AccessLevel.TRUSTED : AccessLevel.GUEST;
    }
}
