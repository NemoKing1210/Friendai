package dev.friendai.client.voice;

import dev.friendai.FriendaiMod;
import dev.friendai.client.FriendaiClient;
import dev.friendai.features.speech.AudioLevel;
import dev.friendai.features.speech.PcmConverter;
import dev.friendai.features.speech.VoiceErrors;
import dev.friendai.features.speech.wake.WakeCaptureSession;
import dev.friendai.features.speech.wake.WakeModelCatalog;
import dev.friendai.features.speech.wake.WakeWordPolicy;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.foundation.diagnostics.LogLevel;
import dev.friendai.foundation.session.ClientSessionId;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.infrastructure.config.ClientConfig;
import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Hands-free listening: while the owner has the wake word enabled, this keeps the microphone open in monitoring mode,
 * asks the local detector for a hit on every captured chunk, and once the phrase is heard records the utterance that
 * follows and sends it through the same transcript path push-to-talk uses.
 *
 * <p>Every rule that decides whether audio may be captured lives here and nowhere else: the wake setting off, no
 * client session, an open screen, no player, or the companion speaking all stop the microphone and clear the
 * pending utterance, so a disconnect or a menu can never leave a stale phrase to be transcribed later. A hit in the
 * wrong state, a hit for another phrase the bundle carries, and a quiet recording all send no turn at all.
 *
 * <p>The handler owns no clock and no Minecraft type: the game facts arrive through {@link Host}, the microphone
 * through {@link Capture}, and the detector through {@link Detector}. That is also what lets the unit tests drive the
 * whole path with a fake detector and a fake microphone.
 */
public final class WakeWordHandler {
    /** The shortest utterance worth transcribing: 0.3 s at 16 kHz, 16-bit mono, like push-to-talk. */
    static final int MIN_UTTERANCE_BYTES = 9_600;

    /** Pre-roll the session keeps so the first syllable after the phrase is not clipped; never uploaded on its own. */
    static final int SESSION_PRE_ROLL_BYTES = 16_000;

    /** Loudness above which the utterance is alive; below it the silence counter runs. */
    static final float SPEECH_LEVEL = 0.02f;

    /** How long a microphone that refused to open or a detector that cannot run is left alone before retry. */
    static final long MIC_RETRY_MILLIS = 10_000;
    /** How long an error notice owns the HUD before a still-listening wake session shows listening again. */
    static final long ERROR_RESTORE_MILLIS = 3_000;

    /** A local detector. It must never upload audio; production uses the native keyword spotter. */
    public interface Detector extends AutoCloseable {
        /** Starts loading in the background; repeated calls are ignored. */
        default void prepare() {}

        /** Feeds one chunk of 16 kHz mono audio and reports a hit for the configured phrase. */
        boolean hit(float[] samples16k);

        /** Why the detector cannot run, or null while it can (or is still loading). */
        default UserMessage problem() {
            return null;
        }

        @Override
        default void close() {}
    }

    /** Receives ordered 16 kHz 16-bit mono PCM on the capture thread; the array is reused after the call returns. */
    @FunctionalInterface
    public interface ChunkSink {
        void onChunk(byte[] pcm16le, int length);
    }

    /** The microphone, in the two modes the wake word needs. */
    public interface Capture extends AutoCloseable {
        /**
         * Opens the line and delivers chunks without accumulating a clip. The future completes when the device is
         * open, or exceptionally when it could not be opened; nothing blocks the caller.
         */
        CompletableFuture<Void> startMonitoring(int preRollSeconds, ChunkSink chunks);

        /** Closes this listener's own line, never another capture's. Safe to call when nothing is open. */
        void stop();

        /**
         * Called once per client tick while monitoring, on the client thread. A source that delivers audio only while
         * the player transmits uses it to mark the end of transmission with a quiet chunk, so the utterance can end.
         */
        default void tick() {}

        @Override
        default void close() {
            stop();
        }
    }

    /** The game-side facts the handler asks for, so the pipeline has no Minecraft dependency of its own. */
    public interface Host {
        /** True when listening is currently allowed: session, player, no screen, both switches on, companion silent. */
        boolean canListen();

        /** True while this session and capture generation are still the live one. */
        boolean isCurrent(ClientSessionId session, int generation);

        /** Starts a new capture generation, invalidating every in-flight transcript. */
        int nextGeneration();

        /** Runs a completion on the client thread. */
        void execute(Runnable task);

        /** Wall-clock milliseconds for retry cooldowns; tests may advance it. */
        default long nowMillis() {
            return System.currentTimeMillis();
        }
    }

    private final Capture capture;
    private final Host host;
    private final Supplier<ClientConfig> config;
    private final Supplier<SpeechToText> stt;
    /** Recognition readiness from the runtime (provider key/folder/language), so a wake utterance is not sent blind. */
    private Supplier<VoiceRuntime.SttStatus> readiness = () -> new VoiceRuntime.SttStatus(true, null);

    private final Supplier<ClientSessionId> session;
    private final VoiceSubmission.Sink onTranscript;
    private final Supplier<Detector> detectors;
    private final WakeWordPolicy.Config policyTemplate;

    private WakeCaptureSession wake;
    /** Identifies the current arm; a late microphone-open failure only counts when its token is still current. */
    private Object armToken = new Object();

    private Detector detector;
    private String detectorPhrase;
    private ClientSessionId listeningSession;
    private boolean reportedProblem;
    private boolean pushToTalk;
    private boolean closed;
    private long micRetryAt;

    /**
     * Production constructor: the microphone source (the client's own line, or voice chat's when it is installed)
     * and the real policy timings.
     */
    public WakeWordHandler(
            Capture capture,
            Host host,
            Supplier<ClientConfig> config,
            Supplier<SpeechToText> stt,
            Supplier<ClientSessionId> session,
            VoiceSubmission.Sink onTranscript,
            Supplier<Detector> detectors) {
        this(
                capture,
                host,
                config,
                stt,
                session,
                onTranscript,
                detectors,
                new WakeWordPolicy.Config(
                        true,
                        WakeWordPolicy.Config.DEFAULTS.cooldownTicks(),
                        WakeWordPolicy.Config.DEFAULTS.maxUtteranceTicks(),
                        WakeWordPolicy.Config.DEFAULTS.silenceTicks()));
        this.readiness = VoiceRuntime::sttStatus;
    }

    /** Test seam: the readiness check the wake path consults before opening the microphone. */
    WakeWordHandler withReadiness(Supplier<VoiceRuntime.SttStatus> readiness) {
        this.readiness = java.util.Objects.requireNonNull(readiness);
        return this;
    }

    /** Test seam: a scripted microphone and policy so a whole utterance can be driven without a device. */
    WakeWordHandler(
            Capture capture,
            Host host,
            Supplier<ClientConfig> config,
            Supplier<SpeechToText> stt,
            Supplier<ClientSessionId> session,
            VoiceSubmission.Sink onTranscript,
            Supplier<Detector> detectors,
            WakeWordPolicy.Config policy) {
        this.capture = capture;
        this.host = host;
        this.config = config;
        this.stt = stt;
        this.session = session;
        this.onTranscript = onTranscript;
        this.detectors = detectors;
        this.policyTemplate = policy;
    }

    /**
     * Registers the production microphone behind the wake-word seam. The adapter remembers the capture it opened and
     * stops only that one, so a tick that stands hands-free listening down cannot cut a push-to-talk recording short.
     */
    public static Capture microphone(MicCapture mic, Supplier<String> deviceName) {
        return new Capture() {
            private MicCapture.Capture current;

            @Override
            public synchronized CompletableFuture<Void> startMonitoring(int preRollSeconds, ChunkSink chunks) {
                MicCapture.Capture opened = mic.startMonitoring(deviceName.get(), preRollSeconds, chunks::onChunk);
                if (opened == null) {
                    return CompletableFuture.failedFuture(new IllegalStateException("the microphone is recording"));
                }
                current = opened;
                return opened.opened();
            }

            @Override
            public synchronized void stop() {
                MicCapture.Capture capture = current;
                current = null;
                if (capture != null) {
                    mic.stop(capture);
                }
            }
        };
    }

    /** Called once per client tick by the registration in {@code FriendaiClient}. */
    public void tick() {
        if (closed) {
            return;
        }
        ClientConfig.VoiceSection voice = config.get().voice;
        if (!voice.wake.enabled) {
            // The switch is the arm: off means the microphone closes and the native detector is released.
            if (detector != null || listening()) {
                disarm();
            }
            return;
        }
        if (pushToTalk || !host.canListen()) {
            suspend();
            return;
        }
        // An error notice owns the HUD for its display window; once it faded, hands-free listening says so again
        // instead of leaving the indicator blank while the microphone is still armed. Checked before the listening
        // early-return, because a still-armed session has nothing else to do this tick.
        if (listening()
                && VoiceState.current().kind() == VoiceState.Kind.ERROR
                && System.currentTimeMillis() - VoiceState.current().sinceMillis() >= ERROR_RESTORE_MILLIS) {
            restoreIndicator();
        }
        if (!listening()) {
            if (!ensureListening(voice)) {
                return;
            }
        }
        Detector running;
        synchronized (this) {
            running = detector;
        }
        if (running != null && running.problem() != null) {
            // The native detector failed after the line opened: report once, close the microphone and back off.
            reportOnce(running.problem());
            micRetryAt = host.nowMillis() + MIC_RETRY_MILLIS;
            disarm();
            return;
        }
        WakeCaptureSession active;
        synchronized (this) {
            active = wake;
        }
        if (active == null) {
            return;
        }
        capture.tick();
        Optional<byte[]> finished;
        synchronized (active) {
            finished = active.tick();
        }
        finished.ifPresent(this::onUtterance);
    }

    /** Push-to-talk owns the microphone while it is held; the wake word goes quiet and re-arms on release. */
    public void setPushToTalkCapturing(boolean capturing) {
        pushToTalk = capturing;
        if (capturing) {
            suspend();
        }
    }

    /** The owner turned the switch off, the phrase or device changed, or the connection ended. */
    public void disarm() {
        suspend();
        Detector closing;
        synchronized (this) {
            closing = detector;
            detector = null;
        }
        if (closing != null) {
            closing.close();
        }
    }

    /** Closes the current listener and detector so the next tick opens them with the changed wake settings. */
    public void rearm() {
        disarm();
    }

    /** Drops the microphone and everything captured so far; a running transcript becomes stale. */
    public void onDisconnect(ClientSessionId disconnected) {
        boolean ours;
        synchronized (this) {
            ours = listeningSession == null || listeningSession.equals(disconnected);
        }
        if (!ours) {
            return;
        }
        disarm();
        // A transcript from the closed connection can no longer be delivered, so the indicator must not keep it.
        VoiceState.set(VoiceState.Kind.IDLE, null);
    }

    public void close() {
        closed = true;
        disarm();
    }

    private boolean listening() {
        synchronized (this) {
            return wake != null;
        }
    }

    /**
     * Opens the microphone in monitoring mode and arms the policy. A detector that is still loading is fine: the
     * chunks are dropped until it is ready, so the indicator can appear immediately after the owner asks for it.
     */
    private boolean ensureListening(ClientConfig.VoiceSection voice) {
        long now = host.nowMillis();
        if (now < micRetryAt) {
            return false;
        }
        // A cooldown elapsed: allow a single fresh error to be published if the retry still fails.
        synchronized (this) {
            reportedProblem = false;
        }
        ClientSessionId sessionId = session.get();
        if (sessionId == null) {
            return false;
        }
        VoiceRuntime.SttStatus status = readiness.get();
        if (!status.ready()) {
            // A missing key, model folder or unsupported language is a setup problem, not a microphone one: report
            // what is missing instead of recording utterances the recognizer could never transcribe.
            micRetryAt = now + MIC_RETRY_MILLIS;
            reportOnce(status.problem() != null ? status.problem() : UserMessage.of("friendai.voice.error.no_model"));
            return false;
        }
        String phrase = WakeModelCatalog.normalize(voice.wake.phrase);
        Detector stale = null;
        Detector active;
        synchronized (this) {
            if (detector != null && !phrase.equals(detectorPhrase)) {
                // A new phrase needs a detector opened with its own keyword; the old one is released off this tick.
                stale = detector;
                detector = null;
            }
            if (detector == null) {
                detector = detectors.get();
                detectorPhrase = phrase;
            }
            active = detector;
        }
        if (stale != null) {
            stale.close();
        }
        if (active == null) {
            return false;
        }
        active.prepare();
        UserMessage problem = active.problem();
        // A detector that failed to load is dead for good. Drop it before the retry check, so even a problem first
        // reported on this tick is never reused.
        Detector failed = null;
        synchronized (this) {
            if (detector != null && detector.problem() != null) {
                failed = detector;
                detector = null;
                detectorPhrase = null;
            }
        }
        if (failed != null) failed.close();
        if (problem != null) {
            micRetryAt = now + MIC_RETRY_MILLIS;
            reportOnce(problem);
            return false;
        }
        CompletableFuture<Void> starting;
        try {
            starting = capture.startMonitoring(voice.wake.preRollSec, this::onChunk);
        } catch (RuntimeException unavailable) {
            microphoneUnavailable(now);
            return false;
        }
        Object token = new Object();
        synchronized (this) {
            WakeCaptureSession created =
                    new WakeCaptureSession(armedPolicy(policyTemplate), this::detect, SESSION_PRE_ROLL_BYTES);
            created.arm();
            wake = created;
            listeningSession = sessionId;
            armToken = token;
            reportedProblem = false;
        }
        VoiceState.set(VoiceState.Kind.LISTENING, null);
        // The device opens off this tick; a refusal stands this arm down once, without blocking the game. A late
        // failure from an earlier arm must not suspend the one that replaced it, even on the same connection.
        Object openedFor = token;
        starting.whenComplete((opened, error) -> {
            if (error != null) {
                host.execute(() -> {
                    boolean currentArm;
                    synchronized (this) {
                        currentArm = armToken == openedFor;
                    }
                    if (currentArm) {
                        microphoneUnavailable(host.nowMillis());
                    }
                });
            }
        });
        return true;
    }

    /** The device refused to open: report it once, stand listening down, and leave it alone for a while. */
    private void microphoneUnavailable(long now) {
        if (closed || pushToTalk) {
            // Push-to-talk owns the microphone now; its own open reports its own failure.
            return;
        }
        FriendaiMod.LOGGER.warn("Could not open the microphone for the wake word");
        micRetryAt = now + MIC_RETRY_MILLIS;
        suspend();
        reportOnce(UserMessage.of("friendai.voice.error.no_mic"));
    }

    /** One captured chunk, on the capture thread: pre-roll until a hit, the utterance afterwards. */
    private void onChunk(byte[] pcm, int length) {
        WakeCaptureSession active;
        synchronized (this) {
            active = wake;
        }
        if (active == null || pcm == null || length <= 0) {
            return;
        }
        boolean loud = AudioLevel.of(pcm, length) >= SPEECH_LEVEL;
        Optional<byte[]> finished;
        synchronized (active) {
            finished = active.feed(pcm, length, loud);
        }
        // The capture thread never touches Minecraft or client state; hand the finished utterance to the client thread.
        finished.ifPresent(utterance -> host.execute(() -> onUtterance(utterance)));
    }

    /** The detector seam the session calls; the bytes are converted on the capture thread it already runs on. */
    private boolean detect(byte[] pcm, int length) {
        Detector active;
        synchronized (this) {
            active = detector;
        }
        if (active == null) {
            return false;
        }
        int valid = Math.max(0, Math.min(length, pcm.length));
        if (valid <= 0) {
            return false;
        }
        return active.hit(PcmConverter.toFloat(Arrays.copyOf(pcm, valid)));
    }

    /** A finished utterance: transcribe it and hand the text on, unless a newer capture has taken over. */
    private void onUtterance(byte[] pcm) {
        ClientSessionId sessionId;
        synchronized (this) {
            sessionId = listeningSession;
        }
        if (sessionId == null || pcm == null || pcm.length < MIN_UTTERANCE_BYTES) {
            return;
        }
        SpeechToText recognizer;
        try {
            recognizer = stt.get();
        } catch (RuntimeException failure) {
            FriendaiMod.LOGGER.warn("Could not initialize speech recognition for the wake word", failure);
            reportOnce(UserMessage.of("friendai.voice.error.no_model"));
            return;
        }
        if (!recognizer.isReady()) {
            reportOnce(UserMessage.of("friendai.voice.error.no_model"));
            return;
        }
        int generation = host.nextGeneration();
        // The place is taken when the utterance ended, so a second phrase recorded while this one is still
        // recognizing cannot overtake it; the queue sends them in the order the owner spoke.
        VoiceSubmission.Reservation reservation = onTranscript.reserve(sessionId, VoiceSubmission.Origin.WAKE_WORD);
        if (reservation == null) {
            // The refusal already owns the HUD; restoring listening here would hide the queue-full/error notice.
            return;
        }
        VoiceState.set(VoiceState.Kind.TRANSCRIBING, null);
        long recognitionStart = System.nanoTime();
        CompletableFuture<dev.friendai.features.speech.SpeechRecognition> transcript =
                transcribe(recognizer, pcm, config.get().voice.stt.language);
        transcript.whenComplete((recognition, error) -> host.execute(() -> {
            String text = recognition == null ? null : recognition.text();
            long recognitionMs = Math.max(0L, (System.nanoTime() - recognitionStart) / 1_000_000L);
            safeLogSpeech(
                    LogLevel.INFO,
                    LogEvents.SPEECH_INPUT,
                    "wake-word recognized",
                    null,
                    java.util.Map.of(
                            "phase",
                            "recognition",
                            "origin",
                            VoiceSubmission.Origin.WAKE_WORD.name(),
                            "outcome",
                            error != null ? "failed" : text == null || text.isBlank() ? "empty" : "ok",
                            "recognitionMs",
                            Long.toString(recognitionMs)));
            if (error != null) {
                FriendaiMod.LOGGER.warn("Wake word speech recognition failed", error);
                reservation.settleResult(null);
                if (host.isCurrent(sessionId, generation)) {
                    VoiceState.set(VoiceState.Kind.ERROR, VoiceErrors.userMessage(error));
                }
                return;
            }
            // A disconnect, a newer press or a disabled switch already owns the HUD, but the recording keeps its place:
            // the queue drops it on its own when the connection is gone, so nothing stale is ever dispatched.
            if (host.isCurrent(sessionId, generation)) {
                restoreIndicator();
            }
            reservation.settleResult(recognition);
        }));
    }

    /** Streaming recognizers need their session for the whole clip; a clip-only one is called directly. */
    private CompletableFuture<dev.friendai.features.speech.SpeechRecognition> transcribe(
            SpeechToText recognizer, byte[] pcm, String language) {
        if (!(recognizer instanceof StreamingSpeechToText streaming) || !streaming.supportsStreaming()) {
            return recognizer.recognizeClip(pcm, language);
        }
        return CompletableFuture.supplyAsync(() -> PcmConverter.toFloat(pcm), SpeechWorker.executor())
                .thenCompose(samples -> {
                    StreamingSpeechToText.StreamingSession utterance;
                    try {
                        utterance = streaming.startStreaming(language, null);
                    } catch (RuntimeException failure) {
                        return CompletableFuture.<dev.friendai.features.speech.SpeechRecognition>failedFuture(failure);
                    }
                    try {
                        utterance.feed(samples);
                    } catch (RuntimeException overflow) {
                        utterance.cancel();
                        return CompletableFuture.<dev.friendai.features.speech.SpeechRecognition>failedFuture(overflow);
                    }
                    return utterance.finish().thenApply(dev.friendai.features.speech.SpeechRecognition::textOnly);
                });
    }

    /** Puts the HUD back to listening when the wake word is still armed, and to idle when it is not. */
    private void restoreIndicator() {
        boolean listening = listening();
        VoiceState.set(listening ? VoiceState.Kind.LISTENING : VoiceState.Kind.IDLE, null);
    }

    /** Closes the microphone and clears the pending utterance, dropping anything captured so far. */
    private void suspend() {
        WakeCaptureSession closing;
        boolean wasListening;
        synchronized (this) {
            closing = wake;
            wasListening = closing != null;
            wake = null;
            listeningSession = null;
            armToken = new Object();
        }
        if (closing != null) {
            synchronized (closing) {
                closing.disarm();
            }
        }
        capture.stop();
        if (wasListening && VoiceState.current().kind() == VoiceState.Kind.LISTENING) {
            VoiceState.set(VoiceState.Kind.IDLE, null);
        }
    }

    private void reportOnce(UserMessage message) {
        synchronized (this) {
            if (reportedProblem) {
                return;
            }
            reportedProblem = true;
        }
        VoiceState.set(VoiceState.Kind.ERROR, message);
    }

    /** The policy the handler runs is always enabled: the settings switch, read every tick, is the real gate. */
    private static WakeWordPolicy armedPolicy(WakeWordPolicy.Config template) {
        return new WakeWordPolicy(new WakeWordPolicy.Config(
                true, template.cooldownTicks(), template.maxUtteranceTicks(), template.silenceTicks()));
    }

    private static void safeLogSpeech(
            dev.friendai.foundation.diagnostics.LogLevel level,
            String event,
            String message,
            java.util.UUID companionId,
            java.util.Map<String, String> data) {
        try {
            FriendaiClient.logSpeech(level, event, message, companionId, data);
        } catch (RuntimeException | LinkageError ignored) {
            // Speech timing never breaks recognition or submission, including headless unit fixtures.
        }
    }
}
