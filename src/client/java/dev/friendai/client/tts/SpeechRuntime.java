package dev.friendai.client.tts;

import dev.friendai.agent.llm.stream.SpeechStreamBuffer;
import dev.friendai.client.FriendaiClient;
import dev.friendai.client.audio.LocalTtsEngine;
import dev.friendai.client.audio.OsVoiceCatalog;
import dev.friendai.client.audio.OsVoiceEngine;
import dev.friendai.client.audio.VoiceModelManager;
import dev.friendai.client.render.SpeakingIndicator;
import dev.friendai.client.ui.ClientToasts;
import dev.friendai.client.voice.VoiceRuntime;
import dev.friendai.common.Components;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.speech.ResolvedTts;
import dev.friendai.features.speech.SpatialAudio;
import dev.friendai.features.speech.SpeechTiming;
import dev.friendai.features.speech.VoicePreset;
import dev.friendai.features.speech.VoiceReadiness;
import dev.friendai.features.speech.tts.OsVoice;
import dev.friendai.features.speech.tts.PlaybackGate;
import dev.friendai.features.speech.tts.SpeechContinuity;
import dev.friendai.features.speech.tts.SpeechEngine;
import dev.friendai.features.speech.tts.SpeechGate;
import dev.friendai.features.speech.tts.SpeechLookahead;
import dev.friendai.features.speech.tts.SpeechQueue;
import dev.friendai.features.speech.tts.SpeechText;
import dev.friendai.features.speech.tts.TtsClip;
import dev.friendai.features.speech.tts.TtsPresets;
import dev.friendai.features.speech.tts.VoiceModel;
import dev.friendai.features.speech.tts.VoiceModels;
import dev.friendai.features.speech.tts.VoiceVariation;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.foundation.diagnostics.LogLevel;
import dev.friendai.foundation.session.ClientSessionId;
import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.infrastructure.config.ClientConfig;
import dev.friendai.infrastructure.config.VoiceConfig;
import dev.friendai.infrastructure.speech.CloudTtsEngine;
import dev.friendai.infrastructure.speech.TtsClient;
import dev.friendai.infrastructure.speech.VoiceHttp;
import dev.friendai.protocol.speech.CompanionSpeechStreamView;
import dev.friendai.protocol.speech.CompanionSpeechView;
import dev.friendai.protocol.speech.CompanionTextSpeechView;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The client's speech output: one worker synthesizes and plays replies in order. The render thread only
 * resolves the settings, enqueues text, and shows toasts; everything else happens on the worker.
 * Spatial replies sample the world on the client tick and the worker reads the volatile mix snapshot.
 */
public final class SpeechRuntime {
    private static final Logger LOGGER = LoggerFactory.getLogger("friendai/tts");
    private static final long ERROR_TOAST_INTERVAL_MS = 10_000;
    /** One policy for stale text and kept-together continuations of a started reply. */
    private static final SpeechContinuity CONTINUITY = new SpeechContinuity();
    /** Reply groups for local replies that did not come from a stream; negative so they never collide with stream ids. */
    private static final AtomicLong NEXT_LOCAL_REPLY_GROUP = new AtomicLong(0L);

    private static final String NO_SYSTEM_VOICE = "friendai.voice.tts.error.no_system_voice";

    private static final Object LOCK = new Object();
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "friendai-tts");
        thread.setDaemon(true);
        return thread;
    });
    /** Native local synthesis runs here, so the playback worker stays free to start the current clip. */
    private static final ExecutorService LOCAL_SYNTHESIS = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "friendai-tts-local");
        thread.setDaemon(true);
        return thread;
    });

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .build();
    private static final TtsClient TTS = TtsClient.withBuiltins(new VoiceHttp(HTTP, Duration.ofSeconds(20)));
    private static final SpeechOutput OUTPUT = new SpeechOutput();
    private static final VoiceModelManager MODELS = new VoiceModelManager(
            FabricLoader.getInstance()
                    .getGameDir()
                    .resolve("friendai")
                    .resolve("models")
                    .resolve("tts"),
            HTTP);

    private static final SpeechQueue<Chunk> QUEUE = new SpeechQueue<>();
    private static final SpeechTiming TIMING = new SpeechTiming();
    private static long timingLogged;
    private static boolean draining;
    private static int generation;
    private static SpeechEngine cachedEngine;
    private static String cachedKey;
    private static long lastToastAt;
    private static String lastToastKey;
    /** The session that already received the one-time system-voice hint; guarded by LOCK. */
    private static ClientSessionId systemVoiceHintSession;

    private static volatile Plan playingPlan;
    /**
     * Syntheses in flight (the current one and at most the prefetched next chunk); a stop cancels every one so the
     * speech worker is released at once. Guarded by LOCK.
     */
    private static final Set<CompletableFuture<TtsClip>> pendingClips = new HashSet<>();

    private static volatile SpatialAudio.Mix mix = SpatialAudio.CENTER;
    private static ClientSessionId sessionId;
    private static boolean closed;
    private static final SpeechStreamBuffer STREAM = new SpeechStreamBuffer();
    /** Metadata of one streamed reply, kept per stream so two companions cannot repoint each other's sentences. */
    private record StreamMeta(String companion, UUID addressee, UUID companionId, int range, int voiceSlot) {}

    /** Sentences held back while {@code streamReplies} is off, waiting for their own stream's last sentence. */
    private static final class PendingReply {
        final StreamMeta meta;
        final List<String> texts = new ArrayList<>();

        PendingReply(StreamMeta meta) {
            this.meta = meta;
        }
    }

    private static final Map<Long, PendingReply> deferredReplies = new HashMap<>();

    private SpeechRuntime() {}

    /**
     * One resolved reply's settings, including which playback backend the owner chose, which companion speaks and
     * how far its voice carries.
     */
    private record Plan(
            ResolvedTts settings,
            double volume,
            String device,
            String backend,
            boolean spatial,
            UUID companionId,
            int range,
            int voiceSlot,
            ResolvedTts fallback,
            SpatialAudio.Mix initialMix) {
        Plan withInitialMix(SpatialAudio.Mix mix) {
            return new Plan(settings, volume, device, backend, spatial, companionId, range, voiceSlot, fallback, mix);
        }
    }

    /** One queued utterance; the plan travels with it so a newer reply cannot repoint older chunks. */
    private record Chunk(String text, Plan plan, ClientSessionId sessionId, long queuedNanos, long replyGroup) {}

    /** Where local voices are downloaded to and loaded from. */
    public static VoiceModelManager models() {
        return MODELS;
    }

    /** Queues a reply for speech. Called on the client thread. */
    public static void speak(String text) {
        ClientConfig.TtsSection cfg = section();
        if (cfg == null || !cfg.enabled) {
            return;
        }
        List<String> chunks = SpeechText.cleanAndSplit(text, cfg.maxChars);
        if (chunks.isEmpty()) {
            return;
        }
        enqueue(chunks, resolve(cfg, false, null, 0, 0), currentSession(), true, 0L);
    }

    /** Speaks the localized sample sentence, whether or not speech is enabled, and reports the outcome. */
    public static void test() {
        ClientConfig.TtsSection cfg = section();
        if (cfg == null) {
            return;
        }
        test(cfg);
    }

    /** Tests unsaved settings without publishing them to the running client. */
    public static void test(ClientConfig.TtsSection cfg) {
        stop();
        Plan plan = resolve(cfg, false, null, 0, 0);
        String sample = Component.translatable("friendai.voice.tts.sample").getString();
        int gen;
        ClientSessionId expectedSession;
        PlaybackGate.Permit permit;
        synchronized (LOCK) {
            gen = generation;
            expectedSession = sessionId;
            permit = OUTPUT.permit();
        }
        WORKER.execute(() -> {
            try {
                SpeechJob job = new SpeechJob(
                        new Chunk(sample, plan, expectedSession, System.nanoTime(), 0L), gen, permit, null);
                TtsClip clip = job.await(job.synthesize());
                job.play(clip);
                if (isCurrent(gen, expectedSession)) {
                    Minecraft.getInstance().execute(() -> {
                        if (isCurrent(gen, expectedSession)) {
                            ClientToasts.show(Component.translatable("friendai.config.voice.tts.test_result"));
                        }
                    });
                }
            } catch (UserFacingException e) {
                UserMessage message = e.userMessage();
                if (isCurrent(gen, expectedSession)) {
                    Minecraft.getInstance().execute(() -> {
                        if (isCurrent(gen, expectedSession)) ClientToasts.show(Components.of(message));
                    });
                }
            } catch (RuntimeException e) {
                LOGGER.warn("Speech test failed: {}", e.toString());
                if (isCurrent(gen, expectedSession)) {
                    Minecraft.getInstance().execute(() -> {
                        if (isCurrent(gen, expectedSession)) {
                            ClientToasts.show(Components.of(UserMessage.of("friendai.voice.tts.error.failed")));
                        }
                    });
                }
            } finally {
                OUTPUT.finish();
            }
        });
    }

    /**
     * True while a reply is queued or being spoken. Hands-free listening uses it to stand down: with open speakers the
     * companion's own voice would otherwise reach the microphone and wake it up.
     */
    public static boolean isSpeaking() {
        if (playingPlan != null) {
            return true;
        }
        synchronized (LOCK) {
            return QUEUE.size() > 0 || !pendingClips.isEmpty();
        }
    }

    /** Drops what is queued and cuts off what is playing. */
    public static void stop() {
        java.util.List<Chunk> dropped;
        synchronized (LOCK) {
            generation++;
            dropped = QUEUE.drain();
        }
        for (Chunk chunk : dropped) {
            logDroppedChunk(chunk, "queue_cleared", "queued");
        }
        SpeakingIndicator.clear();
        CONTINUITY.clear();
        reportIncompleteStream();
        // Stop cuts the reply that is playing; it must not close the buffer, or every later reply of this session
        // would be refused as stale. A disconnect invalidates the buffer instead.
        STREAM.cancelOpenStreams();
        deferredReplies.clear();
        playingPlan = null;
        mix = SpatialAudio.CENTER;
        cancelPendingSynthesis();
        OUTPUT.stop();
    }

    /**
     * Releases the speech worker from providers that have not answered yet. The worker's {@code join} then throws,
     * the stale chunk is dropped by the generation check, and the queue is drained for the next reply.
     */
    private static void cancelPendingSynthesis() {
        List<CompletableFuture<TtsClip>> pending;
        synchronized (LOCK) {
            if (pendingClips.isEmpty()) {
                return;
            }
            pending = new ArrayList<>(pendingClips);
            pendingClips.clear();
        }
        for (CompletableFuture<TtsClip> clip : pending) {
            clip.cancel(true);
        }
    }

    /** Called when the settings change: releases the engine so the next reply uses the new one. */
    public static void invalidate() {
        stop();
        SpeechEngine closing;
        synchronized (LOCK) {
            closing = cachedEngine;
            cachedEngine = null;
            cachedKey = null;
        }
        if (closing != null) {
            // Closing a local engine waits for a synthesis holding it, so it must not run on the render thread.
            WORKER.execute(closing::close);
        }
    }

    public static void onConnect(ClientSessionId connectedSession) {
        java.util.List<Chunk> dropped;
        synchronized (LOCK) {
            if (closed) return;
            sessionId = connectedSession;
            systemVoiceHintSession = null;
            generation++;
            dropped = QUEUE.drain();
        }
        for (Chunk chunk : dropped) {
            logDroppedChunk(chunk, "session_changed", "queued");
        }
        SpeakingIndicator.clear();
        CONTINUITY.clear();
        STREAM.activate();
        deferredReplies.clear();
        cancelPendingSynthesis();
        OUTPUT.stop();
    }

    public static void onDisconnect(ClientSessionId disconnectedSession) {
        synchronized (LOCK) {
            if (!disconnectedSession.equals(sessionId)) return;
            sessionId = null;
        }
        reportIncompleteStream();
        STREAM.invalidate();
        deferredReplies.clear();
        CONTINUITY.clear();
        invalidate();
    }

    /** Releases application-wide playback and worker resources at client shutdown. */
    public static void close() {
        synchronized (LOCK) {
            if (closed) return;
            closed = true;
            sessionId = null;
        }
        invalidate();
        OUTPUT.close();
        MODELS.close();
        LOCAL_SYNTHESIS.shutdownNow();
        WORKER.shutdown();
        try {
            WORKER.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** A speech packet from the server, on the client thread, tied to its originating connection. */
    public static void onCompanionSpeech(ClientSessionId expectedSession, CompanionSpeechView payload) {
        speak(
                payload.companion(),
                payload.text(),
                payload.addressee(),
                payload.companionId(),
                payload.audibleRange(),
                payload.voiceSlot(),
                expectedSession,
                0L);
    }

    /**
     * A speech packet whose text is a translation key plus arguments, resolved in the client's language before it is
     * spoken. A missing translation is skipped instead of reading the key aloud.
     */
    public static void onCompanionTextSpeech(ClientSessionId expectedSession, CompanionTextSpeechView payload) {
        String text = dev.friendai.features.speech.tts.LocalizedSpeech.resolve(
                        payload.message(),
                        key -> net.minecraft.locale.Language.getInstance().getOrDefault(key, ""))
                .orElse(null);
        if (text == null) {
            return;
        }
        speak(
                payload.companion(),
                text,
                payload.addressee(),
                payload.companionId(),
                payload.audibleRange(),
                payload.voiceSlot(),
                expectedSession,
                0L);
    }

    /**
     * A streamed sentence. Each stream id is delivered independently so two companions can speak at once;
     * {@link SpeechStreamBuffer} drops duplicates and keeps each stream's order. With {@code streamReplies} off the
     * sentences wait locally and are spoken together when that stream's last sentence is delivered.
     */
    public static void onCompanionStreamSentence(ClientSessionId expectedSession, CompanionSpeechStreamView payload) {
        if (!isCurrentSession(expectedSession)) return;
        ClientConfig.TtsSection cfg = section();
        if (cfg == null || !cfg.enabled) return;
        long streamId = payload.streamId();
        boolean knownBefore = STREAM.known(streamId);
        SpeechStreamBuffer.Sentence offer;
        try {
            offer = new SpeechStreamBuffer.Sentence(
                    streamId, payload.sessionId(), payload.sequence(), payload.text(), payload.last());
        } catch (IllegalArgumentException invalid) {
            logSpeech(
                    LogLevel.INFO,
                    LogEvents.SPEECH_DROP,
                    "malformed stream sentence",
                    payload.companionId(),
                    Map.of(
                            "stream", Long.toString(streamId),
                            "session", Long.toString(payload.sessionId()),
                            "sequence", Long.toString(payload.sequence())));
            return;
        }
        SpeechStreamBuffer.Result result = STREAM.offer(offer);
        if (!knownBefore && STREAM.known(streamId)) {
            logSpeech(
                    LogLevel.INFO,
                    LogEvents.SPEECH_STREAM,
                    "stream started",
                    payload.companionId(),
                    Map.of(
                            "stream", Long.toString(streamId),
                            "session", Long.toString(payload.sessionId()),
                            "streaming", Boolean.toString(streamReplies())));
        }
        if (result.status() != SpeechStreamBuffer.Status.DELIVERED
                && result.status() != SpeechStreamBuffer.Status.BUFFERED) {
            logSpeech(
                    LogLevel.INFO,
                    LogEvents.SPEECH_DROP,
                    "sentence " + result.status().name().toLowerCase(java.util.Locale.ROOT),
                    payload.companionId(),
                    Map.of(
                            "stream", Long.toString(streamId),
                            "session", Long.toString(payload.sessionId()),
                            "sequence", Long.toString(payload.sequence()),
                            "status", result.status().name()));
        } else if (result.status() == SpeechStreamBuffer.Status.BUFFERED) {
            logSpeech(
                    LogLevel.DEBUG,
                    LogEvents.SPEECH_STREAM,
                    "sentence buffered",
                    payload.companionId(),
                    Map.of(
                            "stream", Long.toString(streamId),
                            "sequence", Long.toString(payload.sequence()),
                            "buffered", Integer.toString(result.ready().isEmpty() ? STREAM.buffered(streamId) : 0)));
        }
        boolean streaming = streamReplies();
        StreamMeta meta = new StreamMeta(
                payload.companion(),
                payload.addressee(),
                payload.companionId(),
                Math.max(1, Math.min(128, payload.audibleRange())),
                payload.voiceSlot());
        boolean completed = false;
        for (SpeechStreamBuffer.Sentence sentence : result.ready()) {
            if (!sentence.text().isBlank()) {
                if (streaming) {
                    speak(
                            meta.companion(),
                            sentence.text(),
                            meta.addressee(),
                            meta.companionId(),
                            meta.range(),
                            meta.voiceSlot(),
                            expectedSession,
                            streamId);
                } else {
                    deferredReplies
                            .computeIfAbsent(streamId, id -> new PendingReply(meta))
                            .texts
                            .add(sentence.text());
                }
            }
            if (sentence.last()) completed = true;
        }
        if (completed) {
            PendingReply pending = deferredReplies.remove(streamId);
            if (pending != null) {
                for (String text : pending.texts) {
                    speak(
                            pending.meta.companion(),
                            text,
                            pending.meta.addressee(),
                            pending.meta.companionId(),
                            pending.meta.range(),
                            pending.meta.voiceSlot(),
                            expectedSession,
                            streamId);
                }
            }
            logSpeech(
                    LogLevel.INFO,
                    LogEvents.SPEECH_STREAM,
                    "stream finished",
                    payload.companionId(),
                    Map.of(
                            "stream", Long.toString(streamId),
                            "session", Long.toString(payload.sessionId())));
        }
    }

    private static void speak(
            String companion,
            String text,
            UUID addressee,
            UUID companionId,
            int audibleRange,
            int voiceSlot,
            ClientSessionId expectedSession,
            long replyGroup) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) {
            return;
        }
        ClientConfig.TtsSection cfg = section();
        if (cfg == null || !cfg.enabled) {
            return;
        }
        UUID playerId = minecraft.player.getUUID();
        boolean shouldSpeak = SpeechGate.shouldSpeak(
                addressee, playerId, cfg.speakGuests, VoiceRuntime.mic().isRecording());
        if (!shouldSpeak) {
            return;
        }
        Entity source = null;
        if (cfg.spatial) {
            source = minecraft.level.getEntity(companionId);
            if (!(source instanceof CompanionEntity)) {
                return;
            }
        }
        List<String> chunks = SpeechText.cleanAndSplit(text, cfg.maxChars);
        if (chunks.isEmpty()) {
            return;
        }
        int range = Math.max(1, Math.min(128, audibleRange));
        SpatialAudio.Mix clipMix = source != null ? mixFor(minecraft.player, source, range) : SpatialAudio.CENTER;
        // The mix travels with this reply's plan: queuing a later spatial reply must not repoint the clip already
        // playing toward a different companion.
        Plan plan = resolve(cfg, source != null, companionId, range, voiceSlot).withInitialMix(clipMix);
        enqueue(chunks, plan, expectedSession, playerId.equals(addressee), replyGroup);
        FriendaiClient.logSpeech(
                LogLevel.INFO,
                LogEvents.SPEECH_PLAY,
                "reply queued for speech",
                companionId,
                Map.of(
                        "chunks", Integer.toString(chunks.size()),
                        "spatial", Boolean.toString(source != null),
                        "range", Integer.toString(range),
                        "backend", String.valueOf(plan.backend()),
                        "local", Boolean.toString(plan.settings().local())));
    }

    /**
     * Keeps a playing spatial reply aligned with the player and the companion. Runs on the client thread;
     * the playback worker only reads the volatile {@link #mix} snapshot this writes.
     */
    public static void tick() {
        Plan plan = playingPlan;
        if (plan == null || plan.companionId() == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) {
            return;
        }
        CompanionEntity source = null;
        if (plan.spatial()) {
            Entity entity = minecraft.level.getEntity(plan.companionId());
            if (entity instanceof CompanionEntity body && !body.isDeadOrDying() && !body.isRemoved()) {
                source = body;
            }
        }
        switch (PlaybackPresence.tickAction(plan.spatial(), source != null)) {
            case STOP -> stop();
            case TRACK_SPATIAL -> mix = mixFor(minecraft.player, source, plan.range());
            case KEEP_CENTRED -> {}
        }
    }

    /**
     * Marks the companion whose clip just started playing, so the renderer shows a microphone over its head. A
     * different companion's mark fades out; the last mark is released once the queue has played out.
     */
    private static void markSpeaking(UUID companionId) {
        if (companionId == null) {
            SpeakingIndicator.endAll();
            return;
        }
        SpeakingIndicator.switchTo(companionId);
    }

    private static void enqueue(
            List<String> chunks, Plan plan, ClientSessionId expectedSession, boolean ownerDirected, long replyGroup) {
        List<Chunk> superseded = List.of();
        List<Chunk> evicted = new ArrayList<>();
        boolean startWorker = false;
        synchronized (LOCK) {
            if (closed || expectedSession == null || !expectedSession.equals(sessionId)) return;
            // Every reply has one bounded group id, so a started multi-chunk line keeps its remaining chunks together.
            long group = replyGroup != 0L ? replyGroup : NEXT_LOCAL_REPLY_GROUP.decrementAndGet();
            UUID companionId = plan.companionId();
            if (companionId != null) {
                // A newer reply from the same companion supersedes its older waiting chunks, except the earlier
                // sentences of the same streamed reply, which belong to the line being spoken now.
                superseded = QUEUE.removeIf(
                        existing -> companionId.equals(existing.plan().companionId())
                                && !(group != 0L && existing.replyGroup() == group));
            }
            long queuedAt = System.nanoTime();
            for (String chunk : chunks) {
                Chunk dropped = QUEUE.offer(new Chunk(chunk, plan, expectedSession, queuedAt, group), ownerDirected);
                if (dropped != null) {
                    evicted.add(dropped);
                }
            }
            if (!draining) {
                draining = true;
                startWorker = true;
            }
        }
        for (Chunk chunk : superseded) {
            CONTINUITY.forget(chunk.replyGroup());
            logDroppedChunk(chunk, "superseded", "queued");
        }
        for (Chunk chunk : evicted) {
            logDroppedChunk(chunk, "queue_full", "queued");
        }
        if (startWorker) {
            WORKER.execute(SpeechRuntime::drain);
        }
    }

    private static void drain() {
        try {
            while (true) {
                DrainContext context = new DrainContext();
                SpeechLookahead.play(
                        () -> nextJob(context), (failedJob, error) -> handleSpeechFailure(context, failedJob, error));
                return;
            }
        } finally {
            boolean resubmit;
            synchronized (LOCK) {
                resubmit = QUEUE.size() > 0;
                if (!resubmit) {
                    draining = false;
                }
            }
            if (resubmit) {
                WORKER.execute(SpeechRuntime::drain);
            } else {
                OUTPUT.finish();
                SpeakingIndicator.endAll();
            }
        }
    }

    /** Isolates one failed reply group, drops its remaining chunks with a reason, and keeps other replies queued. */
    private static void handleSpeechFailure(
            DrainContext context, SpeechLookahead.Job<TtsClip> failedJob, Throwable error) {
        playingPlan = null;
        if (!(failedJob instanceof SpeechJob job)) return;
        if (!isCurrent(job.gen, job.chunk.sessionId())) return;
        String reason;
        UserMessage message;
        if (error instanceof UserFacingException facing) {
            reason = facing.userMessage().key();
            message = facing.userMessage();
        } else if (error.getCause() instanceof UserFacingException facing) {
            reason = facing.userMessage().key();
            message = facing.userMessage();
        } else {
            reason = error.getClass().getSimpleName();
            message = UserMessage.of("friendai.voice.tts.error.failed");
            LOGGER.warn("Speech failed: {}", error.toString());
        }
        long group = job.chunk.replyGroup();
        context.failedGroups.add(group);
        List<Chunk> discarded;
        synchronized (LOCK) {
            discarded = QUEUE.removeIf(chunk -> chunk.replyGroup() == group);
        }
        for (Chunk chunk : discarded) {
            logDroppedChunk(chunk, "reply_failed", "queued");
        }
        CONTINUITY.forget(group);
        logSpeechError(reason, job.chunk);
        if (NO_SYSTEM_VOICE.equals(reason)) {
            showSystemVoiceHint(job.chunk.sessionId());
        } else {
            toastOnce(message, job.gen, job.chunk.sessionId());
        }
    }

    private static SpeechLookahead.Job<TtsClip> nextJob(DrainContext context) {
        while (true) {
            Chunk chunk;
            synchronized (LOCK) {
                chunk = QUEUE.poll();
                if (chunk == null) {
                    return null;
                }
                if (closed || !chunk.sessionId().equals(sessionId)) {
                    continue;
                }
                if (context.failedGroups.contains(chunk.replyGroup())) {
                    logDroppedChunk(chunk, "reply_failed", "queued");
                    continue;
                }
                if (!CONTINUITY.mayPlay(chunk.replyGroup(), chunk.queuedNanos(), System.nanoTime())) {
                    logDroppedChunk(chunk, "stale", "queued");
                    continue;
                }
                int gen = generation;
                // The permit is taken before synthesis; a stop invalidates it before the device opens.
                PlaybackGate.Permit permit = OUTPUT.permit();
                return new SpeechJob(chunk, gen, permit, context);
            }
        }
    }

    private static final class DrainContext {
        final Set<Long> failedGroups = new HashSet<>();
    }

    /** One queued utterance: synthesizes, waits for its clip and plays it under its own generation and permit. */
    private static final class SpeechJob implements SpeechLookahead.Job<TtsClip> {
        final Chunk chunk;
        final int gen;
        final PlaybackGate.Permit permit;
        final DrainContext context;
        final long queueWaitNanos;
        final AtomicLong completedAt = new AtomicLong(-1L);
        Plan plan;
        long engineNanos;
        long synthesisStart;
        long synthesisNanos;

        SpeechJob(Chunk chunk, int gen, PlaybackGate.Permit permit, DrainContext context) {
            this.chunk = chunk;
            this.gen = gen;
            this.permit = permit;
            this.context = context;
            this.queueWaitNanos = Math.max(0L, System.nanoTime() - chunk.queuedNanos());
        }

        @Override
        public CompletableFuture<TtsClip> synthesize() {
            activate();
            String text = chunk.text();
            Plan plan = chunk.plan();
            this.plan = plan;
            if (plan == null) {
                throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed"));
            }
            ResolvedTts settings = plan.settings();
            long engineStart = System.nanoTime();
            SpeechEngine engine;
            if (settings.systemVoice()) {
                List<OsVoice.Voice> voices = OsVoiceCatalog.voices();
                boolean matched = OsVoice.selectVoice(settings.language(), settings.language(), voices)
                        .isPresent();
                UserMessage readiness = VoiceReadiness.tts(settings, matched);
                if (readiness != null) {
                    showSystemVoiceHint(chunk.sessionId());
                    engine = fallbackEngine(plan.fallback(), settings.language());
                    if (engine == null) {
                        throw new UserFacingException(readiness);
                    }
                    logSpeech(
                            LogLevel.INFO,
                            LogEvents.SPEECH_PLAY,
                            "system voice unavailable; using local fallback",
                            plan.companionId(),
                            Map.of("reason", "no_matching_system_voice"));
                } else {
                    engine = engine(settings);
                }
            } else {
                boolean installed = true;
                if (settings.local()) {
                    VoiceModel model = VoiceModels.byId(settings.voice())
                            .orElseThrow(
                                    () -> new UserFacingException(UserMessage.of("friendai.voice.tts.error.no_voice")));
                    installed = MODELS.isInstalled(model);
                }
                UserMessage readiness = VoiceReadiness.tts(settings, installed);
                if (readiness != null) {
                    throw new UserFacingException(readiness);
                }
                engine = engine(settings);
            }
            engineNanos = System.nanoTime() - engineStart;
            synthesisStart = System.nanoTime();
            CompletableFuture<TtsClip> synthesis = engine.synthesize(text);
            synchronized (LOCK) {
                pendingClips.add(synthesis);
                // A stop between the request and the registration above would otherwise be missed, leaving the worker
                // to wait for an answer nobody will hear.
                if (!isCurrentLocked(gen, chunk.sessionId())) {
                    synthesis.cancel(true);
                }
            }
            synthesis.whenComplete((clip, error) -> {
                completedAt.compareAndSet(-1L, System.nanoTime());
                synchronized (LOCK) {
                    pendingClips.remove(synthesis);
                }
            });
            return synthesis;
        }

        @Override
        public TtsClip await(CompletableFuture<TtsClip> synthesis) {
            activate();
            playingPlan = plan;
            TtsClip clip;
            try {
                clip = synthesis.join();
            } catch (CancellationException stopped) {
                // The reply was stopped before the provider answered; there is nothing to play, but the measured
                // wait is still recorded as a cancelled synthesis outcome.
                playingPlan = null;
                long done = completedAt.get();
                logTimedSpeech(
                        LogLevel.INFO,
                        LogEvents.SPEECH_DROP,
                        "synthesis cancelled",
                        plan,
                        chunk.replyGroup(),
                        queueWaitNanos,
                        engineNanos,
                        Math.max(0L, (done >= 0 ? done : System.nanoTime()) - synthesisStart),
                        0L,
                        "cancelled",
                        "synthesis");
                throw stopped;
            } catch (CompletionException e) {
                playingPlan = null;
                Throwable cause = e.getCause();
                if (cause instanceof UserFacingException uf) {
                    throw uf;
                }
                LOGGER.warn("Speech synthesis failed: {}", cause == null ? e.toString() : cause.toString());
                throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed"));
            }
            long done = completedAt.get();
            synthesisNanos = Math.max(0L, (done >= 0 ? done : System.nanoTime()) - synthesisStart);
            return clip;
        }

        @Override
        public void play(TtsClip clip) {
            activate();
            if (context.failedGroups.contains(chunk.replyGroup())) {
                logDroppedChunk(chunk, "reply_failed", "queued");
                return;
            }
            if (plan == null) {
                throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed"));
            }
            synchronized (LOCK) {
                if (!isCurrentLocked(gen, chunk.sessionId())) {
                    playingPlan = null;
                    logTimedSpeech(
                            LogLevel.INFO,
                            LogEvents.SPEECH_DROP,
                            "playback cancelled before output",
                            plan,
                            chunk.replyGroup(),
                            queueWaitNanos,
                            engineNanos,
                            synthesisNanos,
                            0L,
                            "cancelled",
                            "output");
                    return;
                }
            }
            markSpeaking(plan.companionId());
            mix = plan.initialMix();
            playingPlan = plan;
            try {
                TtsClip varied = VoiceVariation.apply(clip, VoiceVariation.forSlot(plan.voiceSlot()));
                long playbackStart = System.nanoTime();
                CONTINUITY.playbackStarted(chunk.replyGroup(), playbackStart);
                try {
                    SpeechBackend.Outcome outcome = OUTPUT.play(
                            varied,
                            plan.backend(),
                            new SpeechBackend.Request(
                                    plan.volume(),
                                    plan.device(),
                                    plan.spatial() ? SpeechRuntime::currentMix : null,
                                    plan.companionId(),
                                    plan.range()),
                            permit);
                    boolean completed = outcome == SpeechBackend.Outcome.COMPLETED;
                    logTimedSpeech(
                            LogLevel.INFO,
                            LogEvents.SPEECH_PLAY,
                            completed ? "playback completed" : "playback cancelled",
                            plan,
                            chunk.replyGroup(),
                            queueWaitNanos,
                            engineNanos,
                            synthesisNanos,
                            Math.max(0L, System.nanoTime() - playbackStart),
                            completed ? "completed" : "cancelled",
                            "playback");
                } catch (RuntimeException failure) {
                    logTimedSpeech(
                            LogLevel.WARN,
                            LogEvents.SPEECH_ERROR,
                            "playback failed",
                            plan,
                            chunk.replyGroup(),
                            queueWaitNanos,
                            engineNanos,
                            synthesisNanos,
                            Math.max(0L, System.nanoTime() - playbackStart),
                            "failed",
                            "playback");
                    throw failure;
                }
            } finally {
                playingPlan = null;
            }
        }

        private void activate() {
            if (context != null) {
                context.current = this;
            }
        }
    }

    private static void logTimedSpeech(
            LogLevel level,
            String event,
            String message,
            Plan plan,
            long replyGroup,
            long queueNanos,
            long engineNanos,
            long synthesisNanos,
            long playbackNanos,
            String outcome,
            String phase) {
        Map<String, String> data =
                timingFacts(plan, replyGroup, queueNanos, engineNanos, synthesisNanos, playbackNanos, outcome, phase);
        logSpeech(level, event, message, plan == null ? null : plan.companionId(), data);
        long queueMs = Math.max(0L, queueNanos) / 1_000_000L;
        long engineMs = Math.max(0L, engineNanos) / 1_000_000L;
        long synthesisMs = Math.max(0L, synthesisNanos) / 1_000_000L;
        long playbackMs = Math.max(0L, playbackNanos) / 1_000_000L;
        TIMING.record(new SpeechTiming.Event(
                phase,
                outcome,
                plan == null ? "unknown" : String.valueOf(plan.backend()),
                plan != null && plan.settings().local(),
                plan == null ? null : plan.companionId(),
                queueMs,
                engineMs,
                synthesisMs,
                playbackMs));
        if (++timingLogged % 16 == 0) {
            logSpeech(LogLevel.DEBUG, LogEvents.SPEECH_SUMMARY, "speech timing summary", null, TIMING.summaryFacts());
        }
    }

    /** Reports one queued utterance dropped before synthesis, with its measured queue dwell. */
    private static void logDroppedChunk(Chunk chunk, String outcome, String phase) {
        if (chunk == null || chunk.plan() == null) return;
        long queueNanos = Math.max(0L, System.nanoTime() - chunk.queuedNanos());
        logTimedSpeech(
                LogLevel.INFO,
                LogEvents.SPEECH_DROP,
                "queued speech dropped: " + outcome,
                chunk.plan(),
                chunk.replyGroup(),
                queueNanos,
                0L,
                0L,
                0L,
                outcome,
                phase);
    }

    private static Map<String, String> timingFacts(
            Plan plan,
            long replyGroup,
            long queueNanos,
            long engineNanos,
            long synthesisNanos,
            long playbackNanos,
            String outcome,
            String phase) {
        Map<String, String> data = new java.util.LinkedHashMap<>();
        data.put("phase", phase);
        data.put("outcome", outcome);
        data.put("replyGroup", Long.toString(replyGroup));
        data.put("backend", plan == null ? "" : String.valueOf(plan.backend()));
        data.put("local", Boolean.toString(plan != null && plan.settings().local()));
        data.put("queueMs", Long.toString(Math.max(0L, queueNanos) / 1_000_000L));
        data.put("engineMs", Long.toString(Math.max(0L, engineNanos) / 1_000_000L));
        data.put("synthesisMs", Long.toString(Math.max(0L, synthesisNanos) / 1_000_000L));
        data.put("playbackMs", Long.toString(Math.max(0L, playbackNanos) / 1_000_000L));
        data.put(
                "speaker",
                plan != null && plan.companionId() != null ? plan.companionId().toString() : "local");
        return data;
    }

    private static SpatialAudio.Mix currentMix() {
        SpatialAudio.Mix current = mix;
        return current == null ? SpatialAudio.CENTER : current;
    }

    private static SpatialAudio.Mix mixFor(Player player, Entity source, int range) {
        Vec3 ears = player.getEyePosition();
        Vec3 mouth = source.getEyePosition();
        return SpatialAudio.mix(ears.x, ears.y, ears.z, player.getYRot(), mouth.x, mouth.y, mouth.z, range);
    }

    private static SpeechEngine engine(ResolvedTts settings) {
        String key = VoiceConfig.ttsCacheKey(settings);
        synchronized (LOCK) {
            if (cachedEngine != null && key.equals(cachedKey)) {
                return cachedEngine;
            }
            closeCachedLocked();
            SpeechEngine built;
            if (settings.systemVoice()) {
                built = new OsVoiceEngine(
                        OsVoiceCatalog.platform(),
                        settings.language(),
                        Duration.ofSeconds(OsVoice.DEFAULT_TIMEOUT_SECONDS),
                        OsVoiceCatalog::voices,
                        OsVoice.ProcessRunner.system());
            } else if (settings.local()) {
                VoiceModel model = VoiceModels.byId(settings.voice())
                        .orElseThrow(
                                () -> new UserFacingException(UserMessage.of("friendai.voice.tts.error.no_voice")));
                if (!MODELS.isInstalled(model)) {
                    throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.no_voice"));
                }
                // The native synthesizer has its own worker, so a long sentence cannot hold the speech worker that
                // plays the previous clip and prefetches the next one.
                built = new LocalTtsEngine(model, MODELS.dir(model), settings.speed(), LOCAL_SYNTHESIS);
            } else {
                built = new CloudTtsEngine(settings, TTS);
            }
            cachedEngine = built;
            cachedKey = key;
            return built;
        }
    }

    /**
     * The offline fallback when the selected operating-system voice cannot serve the reply: a downloaded Piper voice
     * for the same language, if one is configured. Never starts a download or a network request.
     */
    private static SpeechEngine fallbackEngine(ResolvedTts fallback, String requestedLanguage) {
        if (fallback == null || !fallback.local() || fallback.systemVoice()) return null;
        VoiceModel model = VoiceModels.byId(fallback.voice()).orElse(null);
        if (model == null || !MODELS.isInstalled(model)) return null;
        boolean sameLanguage = OsVoice.selectVoice(
                        requestedLanguage, requestedLanguage, List.of(new OsVoice.Voice(model.id(), model.language())))
                .isPresent();
        if (!sameLanguage) return null;
        try {
            return engine(fallback);
        } catch (UserFacingException unavailable) {
            return null;
        }
    }

    /** Shows the missing-system-voice hint at most once per session, never in chat; called from the speech worker. */
    private static void showSystemVoiceHint(ClientSessionId session) {
        if (session == null) return;
        synchronized (LOCK) {
            if (session.equals(systemVoiceHintSession)) return;
            systemVoiceHintSession = session;
        }
        Minecraft.getInstance().execute(() -> {
            if (isCurrentSession(session)) {
                ClientToasts.show(Components.of(UserMessage.of(NO_SYSTEM_VOICE)));
            }
        });
    }

    private static void closeCachedLocked() {
        if (cachedEngine != null) {
            cachedEngine.close();
            cachedEngine = null;
            cachedKey = null;
        }
    }

    private static void toastOnce(UserMessage message, int gen, ClientSessionId expectedSession) {
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            if (message.key().equals(lastToastKey) && now - lastToastAt < ERROR_TOAST_INTERVAL_MS) {
                return;
            }
            lastToastKey = message.key();
            lastToastAt = now;
        }
        Minecraft.getInstance().execute(() -> {
            if (isCurrent(gen, expectedSession)) ClientToasts.show(Components.of(message));
        });
    }

    private static ClientSessionId currentSession() {
        synchronized (LOCK) {
            return sessionId;
        }
    }

    private static boolean isCurrentSession(ClientSessionId expectedSession) {
        synchronized (LOCK) {
            return expectedSession != null && expectedSession.equals(sessionId) && !closed;
        }
    }

    private static boolean isCurrent(int expectedGeneration, ClientSessionId expectedSession) {
        synchronized (LOCK) {
            return isCurrentLocked(expectedGeneration, expectedSession);
        }
    }

    private static boolean isCurrentLocked(int expectedGeneration, ClientSessionId expectedSession) {
        return expectedGeneration == generation && !closed && java.util.Objects.equals(expectedSession, sessionId);
    }

    private static ClientConfig.TtsSection section() {
        ClientConfig config = FriendaiClient.clientConfig();
        return config == null || config.voice == null ? null : config.voice.tts;
    }

    private static void reportIncompleteStream() {
        if (STREAM.hasIncomplete()) {
            FriendaiClient.logSpeech(
                    LogLevel.WARN,
                    LogEvents.SPEECH_DROP,
                    "stream interrupted before its last sentence",
                    null,
                    Map.of());
            ClientToasts.show(Components.of(UserMessage.of("friendai.voice.stream_incomplete")));
        }
    }

    private static boolean streamReplies() {
        ClientConfig config = FriendaiClient.clientConfig();
        return config == null || config.voice == null || config.voice.streamReplies;
    }

    private static void logSpeech(
            LogLevel level, String event, String message, UUID companionId, Map<String, String> data) {
        FriendaiClient.logSpeech(level, event, message, companionId, data);
    }

    private static void logSpeechError(String error, Chunk chunk) {
        UUID companionId = chunk.plan() == null ? null : chunk.plan().companionId();
        logSpeech(LogLevel.WARN, LogEvents.SPEECH_ERROR, "speech failed", companionId, Map.of("error", error));
    }

    private static Plan resolve(
            ClientConfig.TtsSection cfg, boolean spatial, UUID companionId, int range, int voiceSlot) {
        String gameLanguage = Minecraft.getInstance().getLanguageManager().getSelected();
        ResolvedTts base = VoiceConfig.resolveTts(cfg, gameLanguage, System::getenv);
        ResolvedTts fallback = base.systemVoice() ? VoiceConfig.resolveLocalTts(cfg, gameLanguage) : null;
        VoiceVariation.Variation variation = VoiceVariation.forSlot(voiceSlot);
        String voice = base.voice();
        if (!base.local()) {
            VoicePreset preset = TtsPresets.require(base.providerId());
            List<String> compatible = VoiceVariation.compatibleVoices(base.voice(), preset.voices(), base.language());
            voice = VoiceVariation.selectVoice(base.voice(), compatible, variation.slot());
        }
        ResolvedTts settings = new ResolvedTts(
                base.providerId(),
                base.protocol(),
                base.baseUrl(),
                base.apiKey(),
                base.model(),
                voice,
                base.language(),
                base.folderId(),
                base.speed());
        return new Plan(
                settings,
                cfg.volume,
                cfg.outputDevice,
                cfg.playback,
                spatial,
                companionId,
                range,
                variation.slot(),
                fallback,
                SpatialAudio.CENTER);
    }
}
