package dev.friendai.client.voice;

import dev.friendai.features.speech.PcmConverter;
import dev.friendai.features.speech.SpeechRecognition;
import java.util.concurrent.CompletableFuture;

public interface SpeechToText {
    boolean isReady();

    /** @param samples16k mono samples at 16 kHz in [-1, 1) */
    CompletableFuture<String> transcribe(float[] samples16k, String language);

    /**
     * Transcribes raw 16 kHz 16-bit mono PCM. Conversion and provider preparation run on the client speech worker
     * rather than the caller's thread; recognizers that can use raw bytes directly override this.
     */
    default CompletableFuture<String> transcribeClip(byte[] pcm16k, String language) {
        return CompletableFuture.supplyAsync(() -> PcmConverter.toFloat(pcm16k), SpeechWorker.executor())
                .thenCompose(samples16k -> transcribe(samples16k, language));
    }

    /** The full recognition result with alternatives/confidence when the recognizer reports them. */
    default CompletableFuture<SpeechRecognition> recognize(float[] samples16k, String language) {
        return transcribe(samples16k, language).thenApply(SpeechRecognition::textOnly);
    }

    /** The full result for raw PCM; a text-only recognizer keeps its primary text and unknown confidence. */
    default CompletableFuture<SpeechRecognition> recognizeClip(byte[] pcm16k, String language) {
        return transcribeClip(pcm16k, language).thenApply(SpeechRecognition::textOnly);
    }
}
