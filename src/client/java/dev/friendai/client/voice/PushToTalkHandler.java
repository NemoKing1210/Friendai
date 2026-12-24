package dev.friendai.client.voice;

import com.mojang.blaze3d.platform.InputConstants;
import dev.friendai.FriendaiMod;
import dev.friendai.client.FriendaiClient;
import dev.friendai.client.tts.SpeechRuntime;
import dev.friendai.client.ui.ClientKeys;
import dev.friendai.features.speech.VoiceErrors;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.foundation.diagnostics.LogLevel;
import dev.friendai.foundation.session.ClientSessionId;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.infrastructure.config.ClientConfig;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

/** Hold the key to record, release to transcribe and send the text on. */
public final class PushToTalkHandler {
    private static final int MIN_RECORDING_BYTES = 9_600; // 0.3 s at 16 kHz, 16-bit mono

    private final MicCapture mic;
    private final Supplier<SpeechToText> stt;
    private final Supplier<ClientSessionId> session;
    private final VoiceSubmission.Sink onTranscript;
    private KeyMapping key;
    private boolean held;
    private boolean pressIgnored;
    /** The capture generation this handler last started; a completion from an older one is dropped. */
    private int recording;

    /** Told true when push-to-talk takes the microphone and false when it lets go. */
    private Consumer<Boolean> captureHook = capturing -> {};

    private ClientSessionId recordingSession;
    private SpeechToText recordingRecognizer;
    private StreamingSpeechToText.StreamingSession recordingStream;
    /** The microphone capture this press owns; a release or a failed open may only touch this one. */
    private MicCapture.Capture recordingCapture;
    /** The settings epoch and language snapshot captured with the press, never read from mutable config later. */
    private int recordingEpoch;

    private String recordingLanguage = "";
    private long recordingStartedNanos;

    /** Releases are processed in the order the owner let the key go, even when device stops complete out of order. */
    private long nextReleaseSequence;

    private long nextReleaseToProcess;

    private final Map<Long, PendingRelease> pendingReleases = new LinkedHashMap<>();

    private static final class PendingRelease {
        final long sequence;
        final int generation;
        final ClientSessionId session;
        final SpeechToText recognizer;
        final StreamingSpeechToText.StreamingSession stream;
        final int invalidationEpoch;
        final String language;
        boolean stopped;
        boolean discarded;
        long startedNanos;
        long captureEndedNanos;
        long recognitionStartedNanos;
        byte[] pcm;
        Throwable stopError;
        RuntimeException captureFailure;

        PendingRelease(
                long sequence,
                int generation,
                ClientSessionId session,
                SpeechToText recognizer,
                StreamingSpeechToText.StreamingSession stream,
                int invalidationEpoch,
                String language) {
            this.sequence = sequence;
            this.generation = generation;
            this.session = session;
            this.recognizer = recognizer;
            this.stream = stream;
            this.invalidationEpoch = invalidationEpoch;
            this.language = language == null ? "" : language;
        }
    }

    public PushToTalkHandler(
            Supplier<SpeechToText> stt, Supplier<ClientSessionId> session, VoiceSubmission.Sink onTranscript) {
        this(VoiceRuntime.mic(), stt, session, onTranscript);
    }

    /** Test seam: drive the handler with a scripted microphone capture instead of the process device. */
    PushToTalkHandler(
            MicCapture mic,
            Supplier<SpeechToText> stt,
            Supplier<ClientSessionId> session,
            VoiceSubmission.Sink onTranscript) {
        this.mic = Objects.requireNonNull(mic, "mic");
        this.stt = Objects.requireNonNull(stt, "stt");
        this.session = Objects.requireNonNull(session, "session");
        this.onTranscript = Objects.requireNonNull(onTranscript, "onTranscript");
    }

    /**
     * Hands-free listening stands down while the key is held: one microphone cannot serve two captures, and a
     * press is an explicit request that must win over the wake word.
     */
    public void onCapture(Consumer<Boolean> hook) {
        this.captureHook = Objects.requireNonNull(hook, "hook");
    }

    public void register() {
        key = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.friendai.push_to_talk", InputConstants.KEY_V, ClientKeys.category()));
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(Minecraft mc) {
        boolean down = key.isDown();
        if (down && !held) {
            held = true;
            onPressed(mc);
        } else if (!down && held) {
            held = false;
            onReleased(mc);
        }
    }

    private void onPressed(Minecraft mc) {
        ClientConfig.SttSection voice = FriendaiClient.clientConfig().voice.stt;
        int epoch = VoiceRuntime.invalidationEpoch();
        pressIgnored = true;
        ClientSessionId sessionId = session.get();
        // Ineligible presses never touch ongoing speech or the wake listener: only a capture that can really open
        // cuts the reply before the microphone starts.
        if (sessionId == null || mc.gui.screen() != null || mc.player == null || !voice.enabled) {
            return;
        }
        VoiceRuntime.SttStatus status = VoiceRuntime.sttStatus();
        if (!status.ready()) {
            VoiceState.set(VoiceState.Kind.ERROR, status.problem());
            return;
        }
        SpeechToText recognizer;
        try {
            recognizer = stt.get();
        } catch (RuntimeException e) {
            FriendaiMod.LOGGER.warn("Could not initialize speech recognition", e);
            VoiceState.set(VoiceState.Kind.ERROR, UserMessage.of("friendai.voice.error.no_model"));
            return;
        }
        if (!recognizer.isReady()) {
            VoiceState.set(VoiceState.Kind.ERROR, UserMessage.of("friendai.voice.error.no_model"));
            return;
        }
        // Never record the companion's own voice: a valid capture stops any reply before the mic opens.
        SpeechRuntime.stop();
        captureHook.accept(true);
        java.util.concurrent.atomic.AtomicInteger generation = new java.util.concurrent.atomic.AtomicInteger();
        StreamingSpeechToText.StreamingSession stream = null;
        try {
            if (recognizer instanceof StreamingSpeechToText streaming && streaming.supportsStreaming()) {
                stream = streaming.startStreaming(
                        voice.language,
                        partial -> mc.execute(() -> {
                            int current = generation.get();
                            if (current != 0
                                    && recording == current
                                    && VoiceRuntime.isCurrentInvalidation(sessionId, epoch)
                                    && VoiceState.current().kind() == VoiceState.Kind.RECORDING) {
                                VoiceState.setPartial(partial);
                            }
                        }));
            }
            recordingStartedNanos = System.nanoTime();
            MicCapture.Capture capture = startCapture(voice, stream);
            if (capture == null) {
                // Another capture owns the device; a press must not pretend it recorded.
                if (stream != null) {
                    stream.cancel();
                }
                VoiceState.set(VoiceState.Kind.ERROR, UserMessage.of("friendai.voice.error.no_mic"));
                return;
            }
            // Only a real recording supersedes an in-flight transcript; a failed press keeps it.
            recording = VoiceRuntime.nextCaptureGeneration();
            generation.set(recording);
            recordingSession = sessionId;
            recordingRecognizer = recognizer;
            recordingStream = stream;
            recordingCapture = capture;
            recordingEpoch = epoch;
            recordingLanguage = voice.language == null ? "" : voice.language;
            pressIgnored = false;
            VoiceState.set(VoiceState.Kind.RECORDING, null);
            StreamingSpeechToText.StreamingSession pressed = stream;
            int pressedGeneration = recording;
            capture.opened().whenComplete((opened, error) -> {
                if (error != null) {
                    mc.execute(() -> onOpenFailed(mc, capture, pressed, pressedGeneration, epoch));
                }
            });
        } catch (Exception e) {
            FriendaiMod.LOGGER.warn("Could not open the microphone", e);
            if (stream != null) {
                stream.cancel();
            }
            VoiceState.set(VoiceState.Kind.ERROR, UserMessage.of("friendai.voice.error.no_mic"));
        }
    }

    private MicCapture.Capture startCapture(
            ClientConfig.SttSection voice, StreamingSpeechToText.StreamingSession stream) {
        if (stream == null) {
            return mic.start(voice.inputDevice, voice.maxRecordSec);
        }
        return mic.start(voice.inputDevice, voice.maxRecordSec, stream::feed);
    }

    /** The device refused to open after the press: the press is spent and the HUD says why. */
    private void onOpenFailed(
            Minecraft mc,
            MicCapture.Capture capture,
            StreamingSpeechToText.StreamingSession stream,
            int generation,
            int epoch) {
        if (recordingCapture != capture) {
            if (stream != null) stream.cancel();
            mic.stop(capture);
            return;
        }
        boolean current = recording == generation
                && !pressIgnored
                && recordingSession != null
                && VoiceRuntime.isCurrentInvalidation(recordingSession, epoch);
        recordingCapture = null;
        recordingSession = null;
        recordingRecognizer = null;
        recordingStream = null;
        if (current) {
            FriendaiMod.LOGGER.warn("Could not open the microphone");
            pressIgnored = true;
            if (stream != null) {
                stream.cancel();
            }
            mic.stop(capture);
            VoiceState.set(VoiceState.Kind.ERROR, UserMessage.of("friendai.voice.error.no_mic"));
        } else {
            if (stream != null) stream.cancel();
            mic.stop(capture);
        }
    }

    private void onReleased(Minecraft mc) {
        captureHook.accept(false);
        ClientSessionId sessionId = recordingSession;
        SpeechToText recognizer = recordingRecognizer;
        StreamingSpeechToText.StreamingSession stream = recordingStream;
        MicCapture.Capture capture = recordingCapture;
        int generation = recording;
        int epoch = recordingEpoch;
        String language = recordingLanguage;
        recordingSession = null;
        recordingRecognizer = null;
        recordingStream = null;
        recordingCapture = null;
        recordingEpoch = 0;
        recordingLanguage = "";
        if (pressIgnored || sessionId == null || !VoiceRuntime.isCurrentSession(sessionId) || capture == null) {
            if (stream != null) {
                stream.cancel();
            }
            mic.stop(capture);
            return;
        }
        PendingRelease release =
                new PendingRelease(nextReleaseSequence++, generation, sessionId, recognizer, stream, epoch, language);
        release.startedNanos = recordingStartedNanos;
        release.captureEndedNanos = System.nanoTime();
        pendingReleases.put(release.sequence, release);
        // The device closes off this thread; the clip arrives once its reader has exited. Completions may arrive
        // out of order, so only this release queue decides reservation order.
        CompletableFuture<byte[]> stopping = mic.stop(capture);
        if (stopping == null) {
            release.stopped = true;
            release.discarded = true;
            drainReleases(mc);
            return;
        }
        stopping.whenComplete((pcm, stopError) -> mc.execute(() -> {
            release.pcm = pcm;
            release.stopError = stopError;
            release.captureFailure = capture.failure();
            release.stopped = true;
            drainReleases(mc);
        }));
    }

    /** Processes stopped releases strictly in the order the key was let go. */
    private void drainReleases(Minecraft mc) {
        while (true) {
            PendingRelease release = pendingReleases.get(nextReleaseToProcess);
            if (release == null || !release.stopped) {
                return;
            }
            pendingReleases.remove(nextReleaseToProcess++);
            processRelease(mc, release);
        }
    }

    private void processRelease(Minecraft mc, PendingRelease release) {
        boolean sessionCurrent = !release.discarded
                && VoiceRuntime.isCurrentSession(release.session)
                && VoiceRuntime.isCurrentInvalidation(release.session, release.invalidationEpoch);
        if (!sessionCurrent) {
            if (release.stream != null) release.stream.cancel();
            return;
        }
        boolean ownsHud = recording == release.generation;
        if (release.stopError != null || release.pcm == null) {
            if (release.stream != null) release.stream.cancel();
            if (ownsHud) VoiceState.set(VoiceState.Kind.ERROR, UserMessage.of("friendai.voice.error.no_mic"));
            return;
        }
        if (release.captureFailure != null) {
            FriendaiMod.LOGGER.warn("Speech capture stopped early", release.captureFailure);
            if (release.stream != null) release.stream.cancel();
            if (ownsHud) VoiceState.set(VoiceState.Kind.ERROR, VoiceErrors.userMessage(release.captureFailure));
            return;
        }
        if (release.pcm.length < MIN_RECORDING_BYTES) {
            if (release.stream != null) release.stream.cancel();
            if (ownsHud) VoiceState.set(VoiceState.Kind.IDLE, null);
            return;
        }
        // The place is taken now, in release order, so a later press cannot overtake this clip even when its
        // recognition finishes first; a newer press only takes over the indicator.
        VoiceSubmission.Reservation reservation =
                onTranscript.reserve(release.session, VoiceSubmission.Origin.PUSH_TO_TALK);
        if (reservation == null) {
            if (release.stream != null) release.stream.cancel();
            return;
        }
        if (ownsHud) VoiceState.set(VoiceState.Kind.TRANSCRIBING, null);
        String language = release.language;
        release.recognitionStartedNanos = System.nanoTime();
        CompletableFuture<dev.friendai.features.speech.SpeechRecognition> transcript = release.stream != null
                ? release.stream.finish().thenApply(dev.friendai.features.speech.SpeechRecognition::textOnly)
                : release.recognizer.recognizeClip(release.pcm, language);
        transcript.whenComplete((recognition, error) -> mc.execute(() -> {
            String text = recognition == null ? null : recognition.text();
            logInput(release, error != null ? "failed" : text == null || text.isBlank() ? "empty" : "ok");
            boolean currentEpoch = VoiceRuntime.isCurrentInvalidation(release.session, release.invalidationEpoch);
            boolean ownsIndicator = currentEpoch
                    && recording == release.generation
                    && VoiceState.current().kind() == VoiceState.Kind.TRANSCRIBING;
            if (ownsIndicator) {
                VoiceState.set(VoiceState.Kind.IDLE, null);
            }
            if (error != null) {
                if (!currentEpoch) {
                    reservation.settleResult(null);
                    return;
                }
                FriendaiMod.LOGGER.warn("Speech recognition failed", error);
                reservation.settleResult(null);
                if (ownsIndicator && VoiceRuntime.isCurrentSession(release.session)) {
                    VoiceState.set(VoiceState.Kind.ERROR, VoiceErrors.userMessage(error));
                }
                return;
            }
            if (!currentEpoch) {
                reservation.settleResult(null);
                return;
            }
            reservation.settleResult(recognition);
        }));
    }

    /** Writes metadata-only capture and recognition timings; the transcript text is never included. */
    private static void logInput(PendingRelease release, String outcome) {
        long now = System.nanoTime();
        long captureMs = release.captureEndedNanos > 0L
                ? Math.max(0L, (release.captureEndedNanos - release.startedNanos) / 1_000_000L)
                : -1L;
        long recognitionMs = release.recognitionStartedNanos > 0L
                ? Math.max(0L, (now - release.recognitionStartedNanos) / 1_000_000L)
                : -1L;
        long totalMs = release.startedNanos > 0L ? Math.max(0L, (now - release.startedNanos) / 1_000_000L) : -1L;
        java.util.Map<String, String> data = new java.util.LinkedHashMap<>();
        data.put("phase", "recognition");
        data.put("origin", VoiceSubmission.Origin.PUSH_TO_TALK.name());
        data.put("outcome", outcome);
        data.put("captureMs", Long.toString(captureMs));
        data.put("recognitionMs", Long.toString(recognitionMs));
        data.put("totalMs", Long.toString(totalMs));
        safeLogSpeech(LogLevel.INFO, LogEvents.SPEECH_INPUT, "push-to-talk recognized", null, data);
    }

    /** Resets key and recording state when the owning connection closes. */
    public void onDisconnect(ClientSessionId sessionId) {
        captureHook.accept(false);
        for (PendingRelease release : pendingReleases.values()) {
            if (release.stream != null) release.stream.cancel();
        }
        pendingReleases.clear();
        // The queued release completions are gone; reset the cursor so later releases start from the first slot.
        nextReleaseSequence = 0;
        nextReleaseToProcess = 0;
        if (sessionId.equals(recordingSession) || recordingSession == null) {
            held = false;
            pressIgnored = true;
            recordingSession = null;
            recordingRecognizer = null;
            recordingEpoch = 0;
            recordingLanguage = "";
            StreamingSpeechToText.StreamingSession stream = recordingStream;
            recordingStream = null;
            MicCapture.Capture capture = recordingCapture;
            recordingCapture = null;
            if (stream != null) {
                stream.cancel();
            }
            if (capture != null) {
                mic.stop(capture);
            } else {
                mic.stop();
            }
            VoiceState.set(VoiceState.Kind.IDLE, null);
        }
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
