package dev.friendai.server.agent.chat;

import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;

/** Legacy hook kept for callers that still probe for a local shortcut; ordinary chat is always model-routed. */
public final class LocalOrderExecutor {
    private LocalOrderExecutor() {}

    public static boolean tryRun(ServerRuntime runtime, ServerPlayer sender, UUID owner, String text) {
        return false;
    }

    public static boolean tryRun(
            ServerRuntime runtime, ServerPlayer sender, UUID owner, String text, CompanionId target) {
        return false;
    }
}
