package dev.friendai.features.coordination.minecraft;

import dev.friendai.agent.coordination.HandoffRun;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.TaskContext;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;

/**
 * Owner-facing chat lines for the physical handoff. A throw and a receipt are separate outcomes, so they get separate
 * lines: the giving owner learns what left the world, and the receiving owner learns what actually entered the bag.
 */
public final class HandoffText {
    private HandoffText() {}

    /** Sends one playable line to both owners when both are online; a missing owner gets nothing. */
    public static void notifyOwners(TaskContext c, HandoffRun run, String key, Object... args) {
        send(c.level().getServer(), run.fromOwner(), key, args);
        if (!run.betweenTeammates()) send(c.level().getServer(), run.toOwner(), key, args);
    }

    private static void send(@Nullable MinecraftServer server, UUID owner, String key, Object... args) {
        if (server == null || owner == null) return;
        String detail = key + " " + java.util.Arrays.toString(args);
        dev.friendai.server.runtime.ServerRuntimeRegistry.find(server)
                .ifPresent(runtime -> runtime.sessions()
                        .debug()
                        .logOf(owner)
                        .add(dev.friendai.foundation.diagnostics.LogKind.TASK, detail));
        dev.friendai.FriendaiMod.LOGGER.info("Handoff outcome: {}", detail);
    }

    /** A live body for the companion the run names, or null when it died, unloaded or was never there. */
    public static @Nullable CompanionEntity body(TaskContext c, UUID id) {
        return c.level().getEntity(id) instanceof CompanionEntity found && !found.isRemoved() && found.isAlive()
                ? found
                : null;
    }
}
