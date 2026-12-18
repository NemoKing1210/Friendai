package dev.friendai.debug;

import dev.friendai.entity.CompanionManager;
import dev.friendai.foundation.diagnostics.LogSettings;
import dev.friendai.server.runtime.ServerRuntime;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.level.ServerPlayer;

/**
 * One automatic incident-capture path shared by stalls, failures and the explicit diagnose command. The snapshot is
 * built on the server thread from bounded facts; writing and scanning stay on the diagnostic worker. A disabled log
 * policy, an offline owner or a gate refusal produces no bundle and never throws into gameplay.
 */
public final class DiagnosticCapture {
    private DiagnosticCapture() {}

    /** Builds the immutable snapshot from live runtime facts; call only on the server thread. */
    public static DiagnosticSnapshot snapshot(ServerRuntime runtime, ServerPlayer target) {
        List<String> categories = new ArrayList<>();
        runtime.config().logging.toSettings().categories().forEach(category -> categories.add(category.token()));
        return new DiagnosticSnapshot(
                target.getName().getString(),
                target.getUUID(),
                LogPaths.ownerRoot(
                        runtime.server().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT),
                        target.getUUID()),
                runtime.fileLog().boot(),
                LogPaths.worldName(runtime.server().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)),
                versionOf("friendai"),
                versionOf("minecraft"),
                runtime.config().logging.level,
                categories,
                DiagnosticRuntimeFacts.effectiveSettings(runtime.config()),
                runtime.fileLog().health());
    }

    /** Writes one incident bundle for the target; call on the server thread. */
    public static CompletableFuture<Path> write(ServerRuntime runtime, ServerPlayer target, boolean includeChat) {
        Map<String, String> files = DiagnosticCollector.collect(
                runtime, target, includeChat, runtime.sessions().debug().redactor());
        return runtime.diagnostics()
                .writeIncident(
                        files,
                        snapshot(runtime, target),
                        runtime.fileLog().flushStatus(),
                        runtime.sessions().debug().redactor());
    }

    /**
     * Captures one automatic failure/stall incident when the body still exists, the owner is online, logging is not
     * off and the bounded gate admits this reason. Returns true when a capture was queued.
     */
    public static boolean automatic(ServerRuntime runtime, UUID owner, UUID companion, String reason, String detail) {
        if (runtime == null || owner == null) return false;
        LogSettings settings = runtime.config().logging.toSettings();
        if (settings.level() == null) return false;
        ServerPlayer player = runtime.server().getPlayerList().getPlayer(owner);
        if (player == null) return false;
        if (CompanionManager.get(runtime.server()).find(owner).isEmpty()) return false;
        String key = owner + "|" + (companion == null ? "" : companion) + "|" + (reason == null ? "" : reason);
        if (!runtime.incidentGate().allow(key, System.currentTimeMillis())) return false;
        try {
            write(runtime, player, false).whenComplete((path, error) -> {
                // The bundle itself is the evidence; a failed background write must never affect gameplay.
            });
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static String versionOf(String id) {
        try {
            return FabricLoader.getInstance()
                    .getModContainer(id)
                    .map(container -> container.getMetadata().getVersion().getFriendlyString())
                    .orElse("");
        } catch (RuntimeException unavailable) {
            return "";
        }
    }
}
