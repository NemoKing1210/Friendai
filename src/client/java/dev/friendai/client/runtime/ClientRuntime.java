package dev.friendai.client.runtime;

import dev.friendai.FriendaiMod;
import dev.friendai.client.build.BuildGhostState;
import dev.friendai.client.companion.session.CompanionClientSession;
import dev.friendai.client.config.ClientConfigurationCoordinator;
import dev.friendai.client.debug.ActionDebugState;
import dev.friendai.client.debug.MovementDebugState;
import dev.friendai.client.skin.SkinCache;
import dev.friendai.client.tts.SpeechRuntime;
import dev.friendai.client.voice.PushToTalkHandler;
import dev.friendai.client.voice.VoiceRuntime;
import dev.friendai.client.voice.VoiceSubmission;
import dev.friendai.client.voice.WakeWordHandler;
import dev.friendai.foundation.session.ClientSessionId;
import dev.friendai.infrastructure.config.ClientConfig;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.infrastructure.config.VoiceConfigChanges;
import dev.friendai.protocol.ClientRequest;
import dev.friendai.protocol.ProtocolCapabilities;
import dev.friendai.protocol.ProtocolClientRequestGate;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import java.nio.file.Path;
import java.util.Objects;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;

/** Owns client connection state, application resources and configuration side effects. */
public final class ClientRuntime implements AutoCloseable {
    private final ClientLifecycle lifecycle = new ClientLifecycle(
            failure -> FriendaiMod.LOGGER.warn("Could not close a client runtime resource", failure));
    private final ClientConfigurationCoordinator configuration;
    private CompanionClientSession companionSession;
    private PushToTalkHandler pushToTalk;
    private WakeWordHandler wakeWord;
    private ClientSessionId protocolSessionId;
    private ProtocolClientRequestGate protocolGate;
    private VoiceConfigChanges.Snapshot voiceSettings;

    public ClientRuntime() {
        Path configDirectory = FabricLoader.getInstance().getConfigDir();
        configuration = new ClientConfigurationCoordinator(
                configDirectory, this::applyIntegratedServer, this::onClientConfigChanged);
        voiceSettings = VoiceConfigChanges.Snapshot.of(configuration.load().voice);
        // Downloads and reusable workers belong to this client process, not to one server connection.
        lifecycle.ownApplication(VoiceRuntime::close);
        lifecycle.ownApplication(SpeechRuntime::close);
    }

    public ClientConfigurationCoordinator configuration() {
        return configuration;
    }

    public ClientSessionId sessionId() {
        synchronized (this) {
            return companionSession == null || companionSession.isClosed() ? null : companionSession.id();
        }
    }

    public boolean accepts(ClientSessionId sessionId) {
        return lifecycle.accepts(sessionId);
    }

    public CompanionClientSession companionSession() {
        synchronized (this) {
            if (companionSession != null && !companionSession.isClosed()) {
                return companionSession;
            }
        }
        onConnect();
        synchronized (this) {
            return companionSession;
        }
    }

    public synchronized CompanionClientSession activeCompanionSession() {
        return companionSession == null || companionSession.isClosed() ? null : companionSession;
    }

    public ClientSessionId onConnect() {
        return onConnect(false);
    }

    /** Opens a client connection and records whether the peer exposes the required accept channel. */
    public ClientSessionId onConnect(boolean canSendProtocolAccept) {
        ClientSessionId id = lifecycle.onConnect();
        CompanionClientSession next = new CompanionClientSession(id);
        ProtocolClientRequestGate nextProtocolGate =
                new ProtocolClientRequestGate(ProtocolCapabilities.friendai(), canSendProtocolAccept);
        synchronized (this) {
            companionSession = next;
            protocolSessionId = id;
            protocolGate = nextProtocolGate;
        }
        VoiceRuntime.onConnect(id);
        SpeechRuntime.onConnect(id);
        BuildGhostState.reset();
        lifecycle.ownSession(id, BuildGhostState::reset);
        lifecycle.ownSession(id, () -> closeCompanionSession(id, next));
        lifecycle.ownSession(id, () -> closeProtocolSession(id, nextProtocolGate));
        lifecycle.ownSession(id, () -> VoiceRuntime.onDisconnect(id));
        lifecycle.ownSession(id, () -> SpeechRuntime.onDisconnect(id));
        lifecycle.ownSession(id, () -> VoiceSubmission.onDisconnect(id));
        lifecycle.ownSession(id, MovementDebugState::reset);
        lifecycle.ownSession(id, ActionDebugState::reset);
        lifecycle.ownSession(id, SkinCache::clear);
        PushToTalkHandler handler;
        WakeWordHandler wake;
        synchronized (this) {
            handler = pushToTalk;
            wake = wakeWord;
        }
        if (handler != null) {
            lifecycle.ownSession(id, () -> handler.onDisconnect(id));
        }
        if (wake != null) {
            lifecycle.ownSession(id, () -> wake.onDisconnect(id));
        }
        return id;
    }

    public synchronized java.util.Optional<ProtocolClientRequestGate.HelloResult> acceptProtocolHello(
            ClientSessionId expectedSession, byte[] encoded) {
        if (!lifecycle.accepts(expectedSession) || !expectedSession.equals(protocolSessionId) || protocolGate == null)
            return java.util.Optional.empty();
        return java.util.Optional.of(protocolGate.acceptHello(encoded));
    }

    public synchronized boolean protocolAccepted(ClientSessionId expectedSession) {
        return lifecycle.accepts(expectedSession)
                && expectedSession.equals(protocolSessionId)
                && protocolGate != null
                && protocolGate.state() == dev.friendai.protocol.ProtocolClientSession.State.ACCEPTED;
    }

    public synchronized boolean allowsProtocol(ClientSessionId expectedSession, ProtocolFamily family) {
        return protocolAccepted(expectedSession) && protocolGate.allowsFamily(family);
    }

    public synchronized boolean allowsAppearance(ClientSessionId expectedSession) {
        return protocolAccepted(expectedSession) && protocolGate.allowsAppearance();
    }

    /** Whether the accepted peer offers one capability, for an operation the client sends only when it is there. */
    public synchronized boolean supportsCapability(ClientSessionId expectedSession, String capability) {
        return protocolAccepted(expectedSession) && protocolGate.supports(capability);
    }

    public synchronized java.util.Optional<ProtocolClientRequestGate.EncodedRequest> createProtocolRequest(
            ClientSessionId expectedSession, ClientRequest request) {
        if (!lifecycle.accepts(expectedSession) || !expectedSession.equals(protocolSessionId) || protocolGate == null)
            return java.util.Optional.empty();
        return protocolGate.createRequest(request);
    }

    public synchronized boolean acceptsProtocolView(
            ClientSessionId expectedSession, ProtocolFamily family, long requestId) {
        return protocolAccepted(expectedSession) && protocolGate.acceptsView(family, requestId);
    }

    public void onDisconnect() {
        onDisconnect(sessionId());
    }

    /** Closes only the captured connection when a network callback is delivered on the client thread. */
    public void onDisconnect(ClientSessionId expectedSession) {
        dev.friendai.client.audio.CampfireMusicPlayer.stop();
        if (expectedSession != null) {
            lifecycle.onDisconnect(expectedSession);
        }
    }

    public void registerPushToTalk(PushToTalkHandler handler) {
        Objects.requireNonNull(handler, "handler");
        ClientSessionId current;
        synchronized (this) {
            pushToTalk = handler;
            current = companionSession == null ? null : companionSession.id();
        }
        if (current != null) {
            lifecycle.ownSession(current, () -> handler.onDisconnect(current));
        }
    }

    /** Hands-free listening belongs to the client process, and its microphone to the current connection. */
    public void registerWakeWord(WakeWordHandler handler) {
        Objects.requireNonNull(handler, "handler");
        ClientSessionId current;
        synchronized (this) {
            wakeWord = handler;
            current = companionSession == null ? null : companionSession.id();
        }
        lifecycle.ownApplication(handler::close);
        if (current != null) {
            lifecycle.ownSession(current, () -> handler.onDisconnect(current));
        }
    }

    @Override
    public void close() {
        lifecycle.close();
    }

    private void onClientConfigChanged(ClientConfig config) {
        dev.friendai.client.FriendaiClient.applyClientLogConfig(config);
        VoiceConfigChanges.Changes changes = VoiceConfigChanges.changes(voiceSettings, config.voice);
        voiceSettings = VoiceConfigChanges.Snapshot.of(config.voice);
        if (changes.recognition()) {
            // Only a changed recognizer drops the queued text and the recording it heard.
            VoiceRuntime.invalidate();
        }
        if (changes.wake()) {
            WakeWordHandler listener;
            synchronized (this) {
                listener = wakeWord;
            }
            if (listener != null) {
                listener.rearm();
            }
        }
        if (changes.speech()) {
            SpeechRuntime.invalidate();
        }
    }

    private void applyIntegratedServer(ServerConfig config) {
        MinecraftServer integrated = Minecraft.getInstance().getSingleplayerServer();
        if (integrated != null) {
            integrated.execute(
                    () -> ServerRuntimeRegistry.find(integrated).ifPresent(runtime -> runtime.applyConfig(config)));
        }
    }

    private void closeCompanionSession(ClientSessionId id, CompanionClientSession expected) {
        expected.close();
        synchronized (this) {
            if (companionSession == expected && companionSession.id().equals(id)) {
                companionSession = null;
            }
        }
    }

    private synchronized void closeProtocolSession(ClientSessionId id, ProtocolClientRequestGate expected) {
        if (protocolSessionId == null || !protocolSessionId.equals(id) || protocolGate != expected) return;
        protocolSessionId = null;
        protocolGate = null;
    }
}
