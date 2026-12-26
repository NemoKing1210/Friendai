package dev.friendai.server.net;

import dev.friendai.FriendaiMod;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.features.construction.catalogue.CatalogueEntry;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.protocol.ProtocolDataException;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.build.BuildCatalogueView;
import dev.friendai.protocol.build.BuildGhostView;
import dev.friendai.protocol.build.BuildProtocolViewCodec;
import dev.friendai.protocol.build.BuildRequest;
import dev.friendai.server.construction.BasePreviewService;
import dev.friendai.server.construction.BuildCatalogueService;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * Server-thread handler for the build catalogue and ghost placement protocol. The sender's connection authenticates
 * ownership, the service validates the live owner, companion, dimension, range, world bounds and expiry, and every
 * answer is a bounded correlated view on the BUILD family.
 */
public final class BuildRequestHandler {
    private BuildRequestHandler() {}

    public static void handle(AuthenticatedRequestContext context, BuildRequest request) {
        ServerPlayer player = context.player();
        ServerRuntime runtime = context.runtime();
        if (!runtime.protocolConnections().allowBuildRequest(player.getUUID())) return;
        ServerLevel level = player.level();
        long now = System.currentTimeMillis();
        long requestId = context.requestId();
        if (request instanceof BuildRequest.Catalogue catalogue) {
            List<CatalogueEntry> rows;
            try {
                rows = BuildCatalogueService.catalogue(level, catalogue.query());
            } catch (RuntimeException failure) {
                FriendaiMod.LOGGER.warn("Build catalogue query failed", failure);
                rows = List.of();
            }
            sendCatalogue(runtime, player, new BuildCatalogueView(rows), requestId);
            return;
        }
        if (request instanceof BuildRequest.GhostStart start) {
            CompanionEntity companion = resolveCompanion(runtime, player);
            BuildCatalogueService.PreviewOutcome outcome = BuildCatalogueService.start(
                    level,
                    player,
                    companion,
                    start.entryId(),
                    new Pos(start.x(), start.y(), start.z()),
                    start.turns(),
                    now);
            sendGhost(runtime, player, ghostView(outcome, Optional.empty(), start.entryId(), now), requestId);
            return;
        }
        if (request instanceof BuildRequest.BasePreviewStart start) {
            CompanionEntity companion = resolveCompanion(runtime, player);
            sendGhost(
                    runtime,
                    player,
                    BasePreviewService.start(runtime, level, player, companion, start.name(), start.variant(), now),
                    requestId);
            return;
        }
        if (request instanceof BuildRequest.BasePreviewVariant variant) {
            sendGhost(
                    runtime,
                    player,
                    BasePreviewService.switchVariant(level, player, variant.sessionId(), variant.variant(), now),
                    requestId);
            return;
        }
        if (request instanceof BuildRequest.BasePreviewConfirm confirm) {
            sendGhost(
                    runtime,
                    player,
                    BasePreviewService.confirm(runtime, level, player, confirm.sessionId(), now),
                    requestId);
            return;
        }
        if (request instanceof BuildRequest.BasePreviewCancel cancel) {
            sendGhost(runtime, player, BasePreviewService.cancel(level, player, cancel.sessionId()), requestId);
            return;
        }
        if (request instanceof BuildRequest.GhostUpdate update) {
            BuildCatalogueService.PreviewOutcome outcome = BuildCatalogueService.update(
                    level, player, update.sessionId(), update.dx(), update.dz(), update.dy(), update.turnDelta(), now);
            sendGhost(runtime, player, ghostView(outcome, Optional.of(update.sessionId()), "", now), requestId);
            return;
        }
        if (request instanceof BuildRequest.GhostConfirm confirm) {
            var result = BuildCatalogueService.confirm(level, player, confirm.sessionId(), now);
            if (result
                    instanceof
                    dev.friendai.features.construction.catalogue.GhostPreview.ConfirmResult.Confirmed confirmed) {
                var selection = confirmed.selection();
                BuildGhostView view = new BuildGhostView(
                        BuildGhostView.Outcome.CONFIRMED,
                        Optional.empty(),
                        "",
                        selection.blueprint().name(),
                        selection.origin().x(),
                        selection.origin().y(),
                        selection.origin().z(),
                        selection.turns(),
                        0,
                        selection.dimension(),
                        0,
                        List.of(),
                        Optional.empty());
                sendGhost(runtime, player, view, requestId);
            } else {
                var refused = (dev.friendai.features.construction.catalogue.GhostPreview.ConfirmResult.Refused) result;
                sendGhost(
                        runtime,
                        player,
                        new BuildGhostView(
                                BuildGhostView.Outcome.REFUSED,
                                Optional.of(confirm.sessionId()),
                                "",
                                "",
                                0,
                                0,
                                0,
                                0,
                                0,
                                "",
                                0,
                                List.of(),
                                Optional.of(refused.reason())),
                        requestId);
            }
            return;
        }
        if (request instanceof BuildRequest.GhostCancel cancel) {
            boolean cancelled = BuildCatalogueService.cancel(level, player, cancel.sessionId());
            BuildGhostView view = cancelled
                    ? new BuildGhostView(
                            BuildGhostView.Outcome.CANCELLED,
                            Optional.empty(),
                            "",
                            "",
                            0,
                            0,
                            0,
                            0,
                            0,
                            "",
                            0,
                            List.of(),
                            Optional.empty())
                    : new BuildGhostView(
                            BuildGhostView.Outcome.REFUSED,
                            Optional.of(cancel.sessionId()),
                            "",
                            "",
                            0,
                            0,
                            0,
                            0,
                            0,
                            "",
                            0,
                            List.of(),
                            Optional.of(
                                    dev.friendai.features.construction.catalogue.GhostPreview.ConfirmResult.Reason
                                            .STALE));
            sendGhost(runtime, player, view, requestId);
        }
    }

    /**
     * The companion a build ghost is started for. An explicit selection with no loaded body is refused by returning
     * null (the preview then reports NO_COMPANION) instead of silently falling back to the primary: otherwise a ghost
     * opened while an away sibling was selected would confirm on the wrong companion. With no selection the owner's
     * primary is used as before.
     */
    private static CompanionEntity resolveCompanion(ServerRuntime runtime, ServerPlayer player) {
        CompanionManager manager = CompanionManager.get(runtime.server());
        UUID owner = player.getUUID();
        return resolveCompanion(
                runtime.debugStream().viewedCompanion(owner).orElse(null),
                id -> manager.findById(id)
                        .filter(companion -> owner.equals(companion.ownerUuid()))
                        .orElse(null),
                () -> manager.find(owner).orElse(null));
    }

    /**
     * Explicit selection semantics for a build ghost: the selected companion's own loaded body, or null when that
     * body is unloaded (the preview then reports NO_COMPANION). Only with no selection does the primary apply. This
     * is the same rule the menu's own actions use, so a ghost started on an away sibling is never built by a sibling.
     */
    static <T> T resolveCompanion(
            CompanionId selected,
            java.util.function.Function<CompanionId, T> loaded,
            java.util.function.Supplier<T> primary) {
        if (selected != null) return loaded.apply(selected);
        return primary.get();
    }

    private static BuildGhostView ghostView(
            BuildCatalogueService.PreviewOutcome outcome,
            Optional<UUID> requestedSession,
            String requestedEntry,
            long now) {
        if (outcome instanceof BuildCatalogueService.PreviewOutcome.Active active) {
            var preview = active.preview();
            return new BuildGhostView(
                    BuildGhostView.Outcome.ACTIVE,
                    Optional.of(preview.sessionId()),
                    preview.entryId(),
                    preview.blueprint().name(),
                    preview.placement().base().x(),
                    preview.placement().base().y(),
                    preview.placement().base().z(),
                    preview.placement().turns(),
                    preview.placement().lift(),
                    preview.dimension(),
                    Math.max(0L, preview.expiresAtMillis() - now),
                    BuildCatalogueService.blocks(preview),
                    Optional.empty());
        }
        var refused = (BuildCatalogueService.PreviewOutcome.Refused) outcome;
        return new BuildGhostView(
                BuildGhostView.Outcome.REFUSED,
                requestedSession,
                requestedEntry,
                "",
                0,
                0,
                0,
                0,
                0,
                "",
                0,
                List.of(),
                Optional.of(refused.reason()));
    }

    private static void sendCatalogue(
            ServerRuntime runtime, ServerPlayer player, BuildCatalogueView view, long requestId) {
        try {
            runtime.protocolConnections()
                    .sendView(player, ProtocolFamily.BUILD, BuildProtocolViewCodec.encodeCatalogue(view, requestId));
        } catch (ProtocolDataException unencodable) {
            runtime.protocolConnections()
                    .sendView(
                            player,
                            ProtocolFamily.BUILD,
                            BuildProtocolViewCodec.encodeCatalogue(new BuildCatalogueView(List.of()), requestId));
        }
    }

    private static void sendGhost(ServerRuntime runtime, ServerPlayer player, BuildGhostView view, long requestId) {
        try {
            runtime.protocolConnections()
                    .sendView(player, ProtocolFamily.BUILD, BuildProtocolViewCodec.encodeGhost(view, requestId));
        } catch (ProtocolDataException unencodable) {
            BuildGhostView fallback = new BuildGhostView(
                    BuildGhostView.Outcome.REFUSED,
                    view.sessionId(),
                    view.entryId(),
                    "",
                    0,
                    0,
                    0,
                    0,
                    0,
                    "",
                    0,
                    List.of(),
                    Optional.of(
                            dev.friendai.features.construction.catalogue.GhostPreview.ConfirmResult.Reason.INVALID));
            runtime.protocolConnections()
                    .sendView(player, ProtocolFamily.BUILD, BuildProtocolViewCodec.encodeGhost(fallback, requestId));
        }
    }
}
