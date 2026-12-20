package dev.friendai.client;

import dev.friendai.client.build.BuildGhostController;
import dev.friendai.client.companion.session.CompanionClientSession;
import dev.friendai.client.debug.ActionDebugRenderer;
import dev.friendai.client.debug.MovementDebugRenderer;
import dev.friendai.client.net.ClientProtocolNetworking;
import dev.friendai.client.render.CompanionRenderer;
import dev.friendai.client.runtime.ClientRuntime;
import dev.friendai.client.tts.SpeechKeybind;
import dev.friendai.client.tts.SpeechRuntime;
import dev.friendai.client.ui.CompanionInventoryScreen;
import dev.friendai.client.ui.OutlineKeybind;
import dev.friendai.client.ui.PauseMenuButton;
import dev.friendai.client.voice.PushToTalkHandler;
import dev.friendai.client.voice.VoiceHud;
import dev.friendai.client.voice.VoiceRuntime;
import dev.friendai.client.voice.VoiceSubmission;
import dev.friendai.client.voice.WakeWordHandler;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.foundation.diagnostics.IntegratedPauseWatch;
import dev.friendai.menu.FriendaiMenus;
import dev.friendai.transport.payload.ProtocolAcceptC2SPayload;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.client.renderer.entity.EntityRenderers;

public class FriendaiClient implements ClientModInitializer {
    private static final ClientRuntime RUNTIME = new ClientRuntime();
    /** A disconnect reported off the client thread, drained on the next client tick if execute() is dropped. */
    private static final java.util.concurrent.atomic.AtomicReference<dev.friendai.foundation.session.ClientSessionId>
            PENDING_DISCONNECT = new java.util.concurrent.atomic.AtomicReference<>();

    public static ClientRuntime runtime() {
        return RUNTIME;
    }

    private static volatile dev.friendai.debug.LogWriterService fileLog;
    /** One monotonic sequence owner for every direct, bridged and generated client log record in this boot. */
    private static final java.util.concurrent.atomic.AtomicLong CLIENT_SEQUENCE =
            new java.util.concurrent.atomic.AtomicLong();

    private static final dev.friendai.client.config.ClientLogSecrets LOG_SECRETS =
            new dev.friendai.client.config.ClientLogSecrets(System::getenv, System::currentTimeMillis);

    private static void startFileLog() {
        try {
            dev.friendai.infrastructure.config.ClientConfig config = clientConfig();
            LOG_SECRETS.refresh(config);
            fileLog = new dev.friendai.debug.LogWriterService(
                    dev.friendai.debug.LogPaths.gameRoot(
                            net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir()),
                    dev.friendai.debug.LogWriterScope.CLIENT,
                    dev.friendai.foundation.diagnostics.LogNames.bootId(),
                    "",
                    modVersion("friendai"),
                    modVersion("minecraft"),
                    uuid -> "",
                    config.logging.toSettings(),
                    dev.friendai.foundation.diagnostics.SecretRedactor.of(LOG_SECRETS::secrets),
                    System::currentTimeMillis);
            fileLog.useSequenceSource(CLIENT_SEQUENCE::incrementAndGet);
            dev.friendai.debug.LogSinkHub.add(fileLog);
        } catch (RuntimeException ignored) {
            // The client keeps working without a file log.
        }
    }

    private static void applyPendingDisconnect() {
        var endingSession = PENDING_DISCONNECT.getAndSet(null);
        if (endingSession != null) RUNTIME.onDisconnect(endingSession);
    }

    /**
     * Applies changed client logging settings and refreshes the redactor after a validated save. The log writer is
     * the same one from startup; unrelated speech and network services are not reconnected.
     */
    public static void applyClientLogConfig(dev.friendai.infrastructure.config.ClientConfig config) {
        dev.friendai.debug.LogWriterService writer = fileLog;
        if (writer == null || config == null) return;
        LOG_SECRETS.refresh(config);
        writer.update(config.logging.toSettings());
        writer.updateRedactor(dev.friendai.foundation.diagnostics.SecretRedactor.of(LOG_SECRETS::secrets));
    }

    private static void stopFileLog() {
        if (fileLog == null) return;
        dev.friendai.debug.LogSinkHub.remove(fileLog);
        fileLog.close();
        fileLog = null;
    }

    private static String modVersion(String id) {
        return net.fabricmc.loader.api.FabricLoader.getInstance()
                .getModContainer(id)
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse("unknown");
    }

    /**
     * Writes one bounded client speech record into the client log tree. The writer applies the configured level,
     * categories and redaction; without an open client writer the call is a no-op. Callers pass metadata only,
     * never spoken text or provider credentials.
     */
    public static void logSpeech(
            dev.friendai.foundation.diagnostics.LogLevel level,
            String event,
            String message,
            java.util.UUID companionId,
            java.util.Map<String, String> data) {
        dev.friendai.debug.LogWriterService writer = fileLog;
        if (writer == null) return;
        writer.accept(new dev.friendai.foundation.diagnostics.LogRecord(
                0L,
                System.currentTimeMillis(),
                level,
                dev.friendai.foundation.diagnostics.LogCategory.SPEECH,
                null,
                event,
                null,
                companionId,
                "",
                0L,
                0L,
                0L,
                0L,
                "",
                0L,
                -1L,
                message,
                data,
                null));
    }

    public static dev.friendai.infrastructure.config.ClientConfig clientConfig() {
        return RUNTIME.configuration().load();
    }

    /** Returns the active menu session, creating one for an already-open integrated-world UI if necessary. */
    public static CompanionClientSession companionSession() {
        return RUNTIME.companionSession();
    }

    @Override
    public void onInitializeClient() {
        dev.friendai.debug.FriendaiLogAppender.install();
        startFileLog();
        EntityRenderers.register(FriendaiEntities.COMPANION, CompanionRenderer::new);
        MenuScreens.register(FriendaiMenus.TYPE, CompanionInventoryScreen::new);
        clientConfig();
        VoiceHud.register();
        MovementDebugRenderer.register();
        ActionDebugRenderer.register();
        SpeechKeybind.register();
        OutlineKeybind.register();
        BuildGhostController.register();
        dev.friendai.client.render.GhostPlacementRenderer.register();
        ClientTickEvents.END_CLIENT_TICK.register(client -> SpeechRuntime.tick());
        // The server cannot see the pause menu, and it stops ticking before it could ask: record the wall time here
        // so a gap that resumes afterwards can be told from a slow tick or an unattributed freeze.
        ClientTickEvents.END_CLIENT_TICK.register(
                client -> IntegratedPauseWatch.observe(client.isPaused(), System.currentTimeMillis()));
        PauseMenuButton.register();
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) ->
                RUNTIME.onConnect(ClientPlayNetworking.canSend(ProtocolAcceptC2SPayload.TYPE)));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            var endingSession = RUNTIME.sessionId();
            if (endingSession == null) return;
            PENDING_DISCONNECT.set(endingSession);
            // The event can arrive on the network thread while disconnect() clears the client task queue, so the
            // tick handler below is the fallback that guarantees the session is still cleaned up on the client thread.
            client.execute(FriendaiClient::applyPendingDisconnect);
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> applyPendingDisconnect());
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            stopFileLog();
            RUNTIME.close();
        });
        ClientProtocolNetworking.register(RUNTIME);

        PushToTalkHandler pushToTalk =
                new PushToTalkHandler(VoiceRuntime::stt, RUNTIME::sessionId, VoiceSubmission::reserve);
        RUNTIME.registerPushToTalk(pushToTalk);
        pushToTalk.register();

        WakeWordHandler.Capture ownMicrophone =
                WakeWordHandler.microphone(VoiceRuntime.mic(), () -> clientConfig().voice.stt.inputDevice);
        // With Simple Voice Chat installed the companion listens to what the player says in voice chat; the class
        // behind it names that mod's API, so it is reached only when the mod is loaded.
        WakeWordHandler.Capture wakeMicrophone =
                net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("voicechat")
                        ? dev.friendai.client.voicechat.VoiceChatMicrophone.around(
                                ownMicrophone,
                                () -> dev.friendai.features.speech.tts.PlaybackBackends.voiceChatAllowed(
                                        clientConfig().voice.tts.playback))
                        : ownMicrophone;
        WakeWordHandler wake = new WakeWordHandler(
                wakeMicrophone,
                WAKE_HOST,
                FriendaiClient::clientConfig,
                VoiceRuntime::stt,
                RUNTIME::sessionId,
                VoiceSubmission::reserve,
                () -> VoiceRuntime.wakeDetector(clientConfig().voice.wake.phrase));
        pushToTalk.onCapture(wake::setPushToTalkCapturing);
        RUNTIME.registerWakeWord(wake);
        ClientTickEvents.END_CLIENT_TICK.register(client -> wake.tick());
        ClientTickEvents.END_CLIENT_TICK.register(client -> VoiceSubmission.tick());
    }

    /**
     * The game-side facts hands-free listening needs. It is kept out of {@link WakeWordHandler} so the pipeline can be
     * unit-tested without a Minecraft client: every condition that may stop the microphone lives here, reading the
     * live configuration rather than a copy of it.
     */
    private static final WakeWordHandler.Host WAKE_HOST = new WakeWordHandler.Host() {
        @Override
        public boolean canListen() {
            dev.friendai.infrastructure.config.ClientConfig config = clientConfig();
            net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
            return RUNTIME.sessionId() != null
                    && minecraft.gui.screen() == null
                    && minecraft.player != null
                    && config.voice.stt.enabled
                    && config.voice.wake.enabled
                    && !SpeechRuntime.isSpeaking();
        }

        @Override
        public boolean isCurrent(dev.friendai.foundation.session.ClientSessionId session, int generation) {
            return VoiceRuntime.isCurrentOperation(session, generation);
        }

        @Override
        public int nextGeneration() {
            return VoiceRuntime.nextCaptureGeneration();
        }

        @Override
        public void execute(Runnable task) {
            net.minecraft.client.Minecraft.getInstance().execute(task);
        }
    };
}
