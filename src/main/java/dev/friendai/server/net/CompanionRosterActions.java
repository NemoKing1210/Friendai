package dev.friendai.server.net;

import dev.friendai.entity.CompanionControlResult;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.protocol.control.ControlRequest;
import dev.friendai.server.companion.CompanionNames;
import dev.friendai.server.runtime.ServerRuntime;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * The named roster actions from the companion menu: call, dismiss, rename, stop and teleport, each addressed by the
 * stable identity the owner clicked rather than by the owner's primary. Every arm resolves the exact target through
 * {@link CompanionRosterRequests}, reports the typed outcome and never substitutes a sibling.
 */
public final class CompanionRosterActions {
    private CompanionRosterActions() {}

    /** A short ChatComponent-safe name for a target, so a refusal names what the owner picked. */
    private static Component shown(ServerRuntime runtime, ServerPlayer player, CompanionId target) {
        return runtime.companions()
                .roster()
                .roster()
                .entry(target)
                .map(entry -> (Component) CompanionNames.styled(entry.name()))
                .orElse(Component.literal(target.value().toString()));
    }

    public static void call(ServerRuntime runtime, ServerPlayer player, ControlRequest.Call request) {
        CompanionControlResult result =
                CompanionRosterRequests.call(runtime.companions(), player.getUUID(), request.target());
        reportCall(runtime, player, result, shown(runtime, player, request.target()));
    }

    public static void dismiss(ServerRuntime runtime, ServerPlayer player, ControlRequest.DismissNamed request) {
        CompanionControlResult result =
                CompanionRosterRequests.dismiss(runtime.companions(), player.getUUID(), request.target());
        // Only the dismissed companion's own free-time shift ends; a sibling's shift and a refused target's shift
        // keep running. When it was the last loaded body, free time as a whole ends.
        if (result.succeeded()) {
            var freeTime = runtime.sessions().freeTime();
            boolean anySibling =
                    !runtime.companions().loadedForOwner(player.getUUID()).isEmpty();
            if (anySibling) {
                freeTime.stop(
                        player.getUUID(),
                        request.target(),
                        "dismissed",
                        dev.friendai.agent.autonomy.ShiftStopWhen.OWNER_SPOKE);
            } else {
                freeTime.stop(player.getUUID(), "dismissed");
            }
        }
        Component label = shown(runtime, player, request.target());
        Component message = switch (result) {
            case CompanionControlResult.Ok ok -> Component.translatable("friendai.command.dismissed", label);
            case CompanionControlResult.Unavailable unavailable ->
                Component.translatable("friendai.command.dismiss.unavailable", label);
            case CompanionControlResult.Missing missing ->
                Component.translatable("friendai.command.unknown_companion", label);
            default -> Component.translatable("friendai.command.dismiss.failed", label);
        };
        player.sendSystemMessage(message);
    }

    public static void rename(ServerRuntime runtime, ServerPlayer player, ControlRequest.RenameNamed request) {
        CompanionControlResult result = CompanionRosterRequests.rename(
                runtime.companions(), player.getUUID(), request.target(), request.name());
        Component message = switch (result) {
            case CompanionControlResult.Ok ok -> {
                // Keep the appearance tab's text field in step with the rename without a full snapshot wait.
                runtime.debugStream().sendNow(runtime, player, 0);
                yield Component.translatable("friendai.roster.renamed", CompanionNames.styled(request.name()));
            }
            case CompanionControlResult.NameTaken taken ->
                Component.translatable("friendai.command.create.name_taken", CompanionNames.styled(taken.name()));
            case CompanionControlResult.InvalidName invalid -> Component.translatable("friendai.menu.rename.invalid");
            case CompanionControlResult.Missing missing ->
                Component.translatable(
                        "friendai.command.unknown_companion",
                        request.target().value().toString());
            default -> Component.translatable("friendai.menu.rename.invalid");
        };
        player.sendSystemMessage(message);
    }

    public static void stop(ServerRuntime runtime, ServerPlayer player, ControlRequest.StopNamed request) {
        CompanionControlResult result = CompanionRosterRequests.stop(
                runtime.sessions(), runtime.companions(), player.getUUID(), request.target());
        Component message = switch (result) {
            case CompanionControlResult.Ok ok -> Component.translatable("friendai.command.stopped");
            case CompanionControlResult.Unavailable unavailable ->
                Component.translatable("friendai.command.companion_unloaded", shown(runtime, player, request.target()));
            case CompanionControlResult.Missing missing ->
                Component.translatable(
                        "friendai.command.unknown_companion",
                        request.target().value().toString());
            default -> Component.translatable("friendai.command.stopped");
        };
        player.sendSystemMessage(message);
    }

    /** Hands the crew's leadership to the exact companion the owner picked; the roster keeps the choice. */
    public static void promote(ServerRuntime runtime, ServerPlayer player, ControlRequest.Promote request) {
        if (CompanionRosterRequests.resolve(runtime.companions(), player.getUUID(), request.target())
                .isEmpty()) {
            player.sendSystemMessage(Component.translatable(
                    "friendai.command.unknown_companion",
                    request.target().value().toString()));
            return;
        }
        boolean changed = runtime.companions().promote(player.getUUID(), request.target());
        boolean already = runtime.companions()
                .roster()
                .roster()
                .primaryId(player.getUUID())
                .equals(java.util.Optional.of(request.target()));
        if (!changed && !already) {
            player.sendSystemMessage(Component.translatable("friendai.command.leader_failed"));
            return;
        }
        player.sendSystemMessage(
                Component.translatable("friendai.roster.leader", shown(runtime, player, request.target())));
    }

    public static void teleport(ServerRuntime runtime, ServerPlayer player, ControlRequest.TeleportNamed request) {
        // The target is resolved before any side effect: a foreign, retired or unloaded identity has no work to stop,
        // and stopping first let a client cancel another owner's companion with a name the request had not verified.
        CompanionControlResult result =
                CompanionRosterRequests.teleport(runtime.companions(), player, request.target());
        if (result instanceof CompanionControlResult.Ok) {
            runtime.companions()
                    .findById(request.target())
                    .ifPresent(body -> body.executionCoordinator().stopWithoutCleanup("teleported to the owner"));
            // A named teleport affects only the addressed companion: its turn and its planner answer are cleared, not
            // its siblings'.
            runtime.sessions().cancel(player.getUUID(), request.target());
            runtime.sessions().freeTime().invalidatePlanning(player.getUUID(), request.target());
            runtime.sessions().onEntityReplaced(player.getUUID(), request.target());
        }
        Component message = switch (result) {
            case CompanionControlResult.Ok ok -> Component.translatable("friendai.roster.teleported");
            case CompanionControlResult.Unavailable unavailable ->
                switch (unavailable.reason()) {
                    case "not-loaded" -> Component.translatable("friendai.command.call.unavailable");
                    default -> Component.translatable("friendai.command.call.failed");
                };
            case CompanionControlResult.Missing missing ->
                Component.translatable(
                        "friendai.command.unknown_companion",
                        request.target().value().toString());
            default -> Component.translatable("friendai.command.call.failed");
        };
        player.sendSystemMessage(message);
    }

    /** The Call acknowledgement, matching the legacy command's outcomes so the menu and chat agree. */
    private static void reportCall(
            ServerRuntime runtime, ServerPlayer player, CompanionControlResult result, Component shown) {
        player.sendSystemMessage(
                switch (result) {
                    case CompanionControlResult.Ok ok -> Component.translatable("friendai.command.summoned", shown);
                    case CompanionControlResult.Loading loading ->
                        Component.translatable("friendai.command.call.loading", shown);
                    case CompanionControlResult.Unavailable unavailable ->
                        Component.translatable(
                                switch (unavailable.reason()) {
                                    case "other-dimension" -> "friendai.command.summon_other_dimension";
                                    case "owner-offline" -> "friendai.command.call.owner_offline";
                                    default -> "friendai.command.call.unavailable";
                                });
                    case CompanionControlResult.Missing missing ->
                        Component.translatable("friendai.command.unknown_companion", shown);
                    default -> Component.translatable("friendai.command.call.failed");
                });
    }
}
