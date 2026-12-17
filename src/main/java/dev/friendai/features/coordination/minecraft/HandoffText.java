package dev.friendai.features.coordination.minecraft;

import dev.friendai.agent.coordination.HandoffRun;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.TaskContext;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;

/**
 * Diagnostic records for a physical handoff. The throw records what left the giving bag and the receipt records what entered the receiving bag.
 */
public final class HandoffText {
    private HandoffText() {}

    /** Records the outcome for the involved owners, once when the owner is shared. */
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
