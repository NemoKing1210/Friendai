package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.foundation.limits.RateLimiter;
import dev.friendai.protocol.ClientRequestCodec;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolCapabilities;
import dev.friendai.protocol.ProtocolServerRequestGate;
import dev.friendai.protocol.ProtocolView;
import dev.friendai.protocol.build.BuildProtocolViewCodec;
import dev.friendai.protocol.build.BuildRequest;
import dev.friendai.protocol.control.CompanionSnapshotProtocolCodec;
import dev.friendai.protocol.control.CompanionSnapshotView;
import dev.friendai.protocol.control.ControlRequest;
import dev.friendai.protocol.memory.MemoryRequest;
import dev.friendai.protocol.places.PlaceRequest;
import dev.friendai.server.net.AuthenticatedRequestContext;
import dev.friendai.server.net.Operators;
import dev.friendai.server.net.ServerRequestDispatcher;
import dev.friendai.server.net.SnapshotBuilder;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import dev.friendai.transport.protocol.CompanionSnapshotProtocolAdapter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;

/** Exercises connection admission and typed actor scoping at the server adapter boundary. */
public class ProtocolAccessTests {
    @GameTest(maxTicks = 100)
    public void requestBeforeHandshakeCannotSummon(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ProtocolServerRequestGate gate = new ProtocolServerRequestGate(
                h.getLevel().getServer().getTickCount(), ProtocolCapabilities.friendai(), true, true);
        byte[] summon = ClientRequestCodec.encode(1, new ControlRequest.Summon());

        ProtocolServerRequestGate.Admission admission = gate.admit(summon);
        h.assertTrue(
                admission instanceof ProtocolServerRequestGate.Rejected rejected
                        && rejected.reason() == ProtocolServerRequestGate.Rejection.SESSION_NOT_ACCEPTED,
                "a pending connection must reject feature requests");
        h.assertTrue(
                CompanionManager.get(h.getLevel().getServer())
                        .find(player.getUUID())
                        .isEmpty(),
                "a pre-handshake request must not summon a companion");
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void typedMemoryRequestUsesAuthenticatedSenderForItsBook(GameTestHelper h) {
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerPlayer guest = GameTestSupport.mockPlayerAt(h, 4, 2, 2);
        UUID connectionSession = UUID.randomUUID();
        var context = new AuthenticatedRequestContext(
                guest,
                connectionSession,
                1,
                ServerRuntimeRegistry.getOrCreate(h.getLevel().getServer()));

        ServerRequestDispatcher.handle(context, new MemoryRequest.TrustSet(owner.getUUID(), true));

        var memory = GameTestSupport.runtime(h.getLevel().getServer()).memory();
        h.assertTrue(
                memory.book(guest.getUUID()).isTrusted(owner.getUUID()), "requester trust state should be updated");
        h.assertTrue(memory.book(owner.getUUID()).trusted().isEmpty(), "target player's book must remain unchanged");
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void sameTickMenuReopenStillRegistersWhenTheSnapshotIsCoalesced(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var debug = runtime.sessions().debug();
        try {
            TestMenuRequests.handle(player, new ControlRequest.Subscribe(), 1);
            h.assertTrue(debug.subscribers().contains(player.getUUID()), "the first open subscribes");
            TestMenuRequests.handle(player, new ControlRequest.Unsubscribe(), 2);
            h.assertFalse(debug.subscribers().contains(player.getUUID()), "the close removes the first subscription");
            TestMenuRequests.handle(player, new ControlRequest.Subscribe(), 3);
            h.assertTrue(debug.subscribers().contains(player.getUUID()), "a coalesced reopen still subscribes");
        } finally {
            runtime.debugStream().closeMenu(runtime, player.getUUID());
        }
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void backToBackMemoryAndPlaceOpensBothSubscribeDespiteControlThrottle(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var connections = runtime.protocolConnections();
        RateLimiter original = connections.controlLimiter();
        RateLimiter exhausted = new RateLimiter(300, () -> 0);
        connections.setControlLimiterForTest(exhausted);
        try {
            h.assertTrue(exhausted.tryAcquire(player.getUUID()), "the control mutation throttle is closed");
            ServerRequestDispatcher.handle(
                    new AuthenticatedRequestContext(player, UUID.randomUUID(), 21, runtime), new MemoryRequest.Open());
            ServerRequestDispatcher.handle(
                    new AuthenticatedRequestContext(player, UUID.randomUUID(), 22, runtime), new PlaceRequest.Open());
            h.assertTrue(
                    runtime.memoryViewers().isOpen(player.getUUID()),
                    "the memory open subscribes without the control mutation throttle");
            h.assertTrue(
                    runtime.placeViewers().isOpen(player.getUUID()),
                    "the places open subscribes without the control mutation throttle");
        } finally {
            connections.setControlLimiterForTest(original);
            runtime.memoryViewStream().close(runtime, player);
            runtime.placeViewStream().close(runtime, player);
        }
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void throttledMenuOpenStillRegistersTheSubscription(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var connections = runtime.protocolConnections();
        RateLimiter original = connections.controlLimiter();
        RateLimiter exhausted = new RateLimiter(300, () -> 0);
        connections.setControlLimiterForTest(exhausted);
        try {
            h.assertTrue(exhausted.tryAcquire(player.getUUID()), "the first request acquires the throttle");
            var context = new AuthenticatedRequestContext(player, UUID.randomUUID(), 11, runtime);
            ServerRequestDispatcher.handle(context, new ControlRequest.Subscribe());
            h.assertTrue(
                    runtime.sessions().debug().subscribers().contains(player.getUUID()),
                    "throttle defers only delivery");
        } finally {
            connections.setControlLimiterForTest(original);
            runtime.debugStream().closeMenu(runtime, player.getUUID());
        }
        h.succeed();
    }

    /**
     * A ghost started while an unloaded sibling is selected is refused, not started on the primary: otherwise the
     * confirmation would build with the wrong companion.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aGhostForAnUnloadedSelectedSiblingIsRefused(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "ghost-unloaded-owner", 4, 2, 4, true)
                .player();
        var manager = CompanionManager.get(h.getLevel().getServer());
        manager.create(owner, "Ada").body().orElseThrow();
        CompanionEntity second = manager.create(owner, "Beck").body().orElseThrow();
        dev.friendai.foundation.companion.CompanionId secondId =
                second.companionId().orElseThrow();
        // Take the body out of the world without retiring its identity: the selection stays live, the body is gone.
        second.discard();
        manager.unregister(second);
        runtime.sessions().debug().subscribe(owner.getUUID());
        runtime.debugStream().selectCompanion(runtime, owner.getUUID(), secondId);
        h.assertTrue(
                CompanionManager.get(h.getLevel().getServer())
                        .find(owner.getUUID())
                        .isPresent(),
                "the primary is loaded, so a fallback would have produced an ACTIVE ghost");
        var connections = runtime.protocolConnections();
        connections.negotiateForTest(owner, ProtocolCapabilities.friendai());
        connections.setControlLimiterForTest(new RateLimiter(0, System::currentTimeMillis));
        connections.setBuildLimiterForTest(new RateLimiter(0, System::currentTimeMillis));
        List<byte[]> frames = new ArrayList<>();
        connections.setViewSenderForTest((player, frame) -> frames.add(frame));

        BlockPos origin = h.absolutePos(new BlockPos(5, 2, 5));
        ServerRequestDispatcher.handle(
                new AuthenticatedRequestContext(owner, UUID.randomUUID(), 1, runtime),
                new BuildRequest.GhostStart("generator:platform", origin.getX(), origin.getY(), origin.getZ(), 0));

        var start = BuildProtocolViewCodec.decodeGhost(frames.getLast());
        @SuppressWarnings("unchecked")
        var started = ((DecodeResult.Valid<ProtocolView<dev.friendai.protocol.build.BuildGhostView>>) start)
                .value()
                .value();
        h.assertValueEqual(
                started.outcome(),
                dev.friendai.protocol.build.BuildGhostView.Outcome.REFUSED,
                "a selected, unloaded sibling refuses the ghost instead of using the primary");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void buildCatalogueGhostFlowIsOwnerScopedAndStartsTheOrdinaryBuild(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        dev.friendai.server.runtime.ServerRuntime runtime = GameTestSupport.runtime(h);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "build-protocol-owner", 4, 2, 4, true)
                .player();
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        companion.bindCompanionId(dev.friendai.foundation.companion.CompanionId.create());
        CompanionManager.get(h.getLevel().getServer()).register(companion);
        var connections = runtime.protocolConnections();
        connections.negotiateForTest(owner, ProtocolCapabilities.friendai());
        RateLimiter originalLimiter = connections.controlLimiter();
        RateLimiter originalBuildLimiter = connections.buildLimiterForTest();
        connections.setControlLimiterForTest(new RateLimiter(0, System::currentTimeMillis));
        connections.setBuildLimiterForTest(new RateLimiter(0, System::currentTimeMillis));
        List<byte[]> frames = new ArrayList<>();
        connections.setViewSenderForTest((player, frame) -> frames.add(frame));
        try {
            long[] ids = {1};
            ServerRequestDispatcher.handle(
                    new AuthenticatedRequestContext(owner, UUID.randomUUID(), ids[0]++, runtime),
                    new BuildRequest.Catalogue("house"));
            h.assertValueEqual(frames.size(), 1, "the catalogue request gets one view");
            var catalogue = BuildProtocolViewCodec.decodeCatalogue(frames.getLast());
            h.assertTrue(catalogue instanceof DecodeResult.Valid<?>, "catalogue decodes: " + catalogue);
            @SuppressWarnings("unchecked")
            var catalogueRows = ((DecodeResult.Valid<ProtocolView<dev.friendai.protocol.build.BuildCatalogueView>>)
                            catalogue)
                    .value()
                    .value()
                    .rows();
            h.assertTrue(
                    catalogueRows.stream().anyMatch(row -> row.id().equals("generator:house")),
                    "generator:house is listed");
            h.assertTrue(
                    catalogueRows.stream()
                            .allMatch(row -> row.name().toLowerCase().contains("house")),
                    "the query filters the catalogue");

            BlockPos origin = h.absolutePos(new BlockPos(5, 2, 5));
            ServerRequestDispatcher.handle(
                    new AuthenticatedRequestContext(owner, UUID.randomUUID(), ids[0]++, runtime),
                    new BuildRequest.GhostStart("generator:platform", origin.getX(), origin.getY(), origin.getZ(), 0));
            var start = BuildProtocolViewCodec.decodeGhost(frames.getLast());
            h.assertTrue(start instanceof DecodeResult.Valid<?>, "ghost start decodes: " + start);
            @SuppressWarnings("unchecked")
            var started = ((DecodeResult.Valid<ProtocolView<dev.friendai.protocol.build.BuildGhostView>>) start)
                    .value()
                    .value();
            h.assertValueEqual(started.outcome(), dev.friendai.protocol.build.BuildGhostView.Outcome.ACTIVE, "active");
            h.assertTrue(!started.blocks().isEmpty(), "the ghost carries its world cells");
            var sessionId = started.sessionId().orElseThrow();

            ServerRequestDispatcher.handle(
                    new AuthenticatedRequestContext(owner, UUID.randomUUID(), ids[0]++, runtime),
                    new BuildRequest.GhostUpdate(sessionId, 1, 0, 1, 1));
            var updated = ((DecodeResult.Valid<ProtocolView<dev.friendai.protocol.build.BuildGhostView>>)
                            BuildProtocolViewCodec.decodeGhost(frames.getLast()))
                    .value()
                    .value();
            h.assertValueEqual(updated.outcome(), dev.friendai.protocol.build.BuildGhostView.Outcome.ACTIVE, "moved");
            h.assertValueEqual(updated.originX(), origin.getX() + 1, "nudged x");
            h.assertValueEqual(updated.originY(), origin.getY() + 1, "lifted y");
            h.assertValueEqual(updated.turns(), 1, "turned");

            ServerRequestDispatcher.handle(
                    new AuthenticatedRequestContext(owner, UUID.randomUUID(), ids[0]++, runtime),
                    new BuildRequest.GhostConfirm(sessionId));
            var confirmed = ((DecodeResult.Valid<ProtocolView<dev.friendai.protocol.build.BuildGhostView>>)
                            BuildProtocolViewCodec.decodeGhost(frames.getLast()))
                    .value()
                    .value();
            h.assertValueEqual(
                    confirmed.outcome(), dev.friendai.protocol.build.BuildGhostView.Outcome.CONFIRMED, "confirmed");
            h.assertTrue(
                    companion
                            .executionCoordinator()
                            .current()
                            .map(task -> task instanceof dev.friendai.features.construction.minecraft.task.BuildTask)
                            .orElse(false),
                    "confirm starts the ordinary build task on the resolved companion");
            h.assertTrue(companion.previewIntent().isPresent(), "confirm stores the preview intent for use_preview");
            h.assertTrue(
                    dev.friendai.features.construction.minecraft.build.BlueprintStore.forLevel(h.getLevel())
                            .loadPreviewIntent(companion.getUUID())
                            .isPresent(),
                    "the confirmed preview intent is persisted");

            ServerRequestDispatcher.handle(
                    new AuthenticatedRequestContext(owner, UUID.randomUUID(), ids[0]++, runtime),
                    new BuildRequest.GhostStart("generator:platform", origin.getX(), origin.getY(), origin.getZ(), 0));
            var second = ((DecodeResult.Valid<ProtocolView<dev.friendai.protocol.build.BuildGhostView>>)
                            BuildProtocolViewCodec.decodeGhost(frames.getLast()))
                    .value()
                    .value();
            var secondId = second.sessionId().orElseThrow();
            ServerRequestDispatcher.handle(
                    new AuthenticatedRequestContext(owner, UUID.randomUUID(), ids[0]++, runtime),
                    new BuildRequest.GhostCancel(secondId));
            var cancelled = ((DecodeResult.Valid<ProtocolView<dev.friendai.protocol.build.BuildGhostView>>)
                            BuildProtocolViewCodec.decodeGhost(frames.getLast()))
                    .value()
                    .value();
            h.assertValueEqual(
                    cancelled.outcome(), dev.friendai.protocol.build.BuildGhostView.Outcome.CANCELLED, "cancelled");
            ServerRequestDispatcher.handle(
                    new AuthenticatedRequestContext(owner, UUID.randomUUID(), ids[0]++, runtime),
                    new BuildRequest.GhostConfirm(secondId));
            var stale = ((DecodeResult.Valid<ProtocolView<dev.friendai.protocol.build.BuildGhostView>>)
                            BuildProtocolViewCodec.decodeGhost(frames.getLast()))
                    .value()
                    .value();
            h.assertValueEqual(
                    stale.outcome(), dev.friendai.protocol.build.BuildGhostView.Outcome.REFUSED, "cancelled is stale");
            h.assertValueEqual(
                    stale.refusal(),
                    Optional.of(dev.friendai.features.construction.catalogue.GhostPreview.ConfirmResult.Reason.STALE),
                    "a consumed session refuses a late confirm as stale");

            ServerRequestDispatcher.handle(
                    new AuthenticatedRequestContext(owner, UUID.randomUUID(), ids[0]++, runtime),
                    new BuildRequest.GhostStart("generator:platform", 500, 64, 500, 0));
            var far = ((DecodeResult.Valid<ProtocolView<dev.friendai.protocol.build.BuildGhostView>>)
                            BuildProtocolViewCodec.decodeGhost(frames.getLast()))
                    .value()
                    .value();
            h.assertValueEqual(
                    far.outcome(), dev.friendai.protocol.build.BuildGhostView.Outcome.REFUSED, "far start refused");
            h.assertValueEqual(
                    far.refusal(),
                    Optional.of(
                            dev.friendai.features.construction.catalogue.GhostPreview.ConfirmResult.Reason
                                    .OUT_OF_RANGE),
                    "typed out-of-range refusal");
        } finally {
            connections.setViewSenderForTest(null);
            connections.setControlLimiterForTest(originalLimiter);
            // Restore the limiter this test replaced, not a new default: the runtime is shared by every parallel test.
            connections.setBuildLimiterForTest(originalBuildLimiter);
            companion.executionCoordinator().stopWithoutCleanup("test");
        }
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void typedSnapshotCodecRemovesDebugFieldsForGuest(GameTestHelper h) {
        ServerPlayer guest = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        h.assertTrue(!Operators.isOperator(guest), "mock player should be a guest");
        var state = GameTestSupport.runtime(h.getLevel().getServer());
        state.sessions().debug().logOf(guest.getUUID()).add(LogKind.ERROR, "private debug detail");

        var runtime = ServerRuntimeRegistry.getOrCreate(h.getLevel().getServer());
        var snapshot = SnapshotBuilder.build(runtime, guest, 0);
        byte[] encoded = CompanionSnapshotProtocolCodec.encodeForRecipient(
                CompanionSnapshotProtocolAdapter.toProtocol(snapshot), false, 1);
        DecodeResult<ProtocolView<CompanionSnapshotView>> decoded = CompanionSnapshotProtocolCodec.decode(encoded);

        h.assertTrue(decoded instanceof DecodeResult.Valid<?>, "snapshot frame should decode");
        if (decoded instanceof DecodeResult.Valid<ProtocolView<CompanionSnapshotView>> valid) {
            var view = valid.value().value();
            h.assertTrue(!view.operator(), "guest view must not claim operator access");
            h.assertTrue(view.newLog().isEmpty(), "guest view must omit operator log entries");
            h.assertTrue(view.perception().isEmpty(), "guest view must omit detailed perception");
            h.assertTrue(view.toolNames().isEmpty(), "guest view must omit operator tool names");
        }
        h.succeed();
    }
}
