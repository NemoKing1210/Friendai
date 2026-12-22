package dev.friendai.features.speech.stt;

import com.google.gson.JsonObject;
import dev.friendai.features.speech.PreparedRequest;
import dev.friendai.features.speech.ResolvedStt;
import dev.friendai.features.speech.SpeechRecognition;

/** One speech-recognition wire format. */
public interface SttProtocol {
    /** @param wav16k the recording as a WAV file; @param pcm16k the same audio as raw 16 kHz PCM */
    PreparedRequest prepare(ResolvedStt settings, byte[] wav16k, byte[] pcm16k);

    /**
     * Extracts the transcript from the provider answer.
     *
     * @throws dev.friendai.foundation.text.UserFacingException when the answer carries no usable text
     */
    String parse(JsonObject response);

    /**
     * The full result when the provider publishes alternatives or confidence. A text-only protocol keeps the default
     * and reports only its primary text with unknown confidence.
     */
    default SpeechRecognition recognize(JsonObject response) {
        return SpeechRecognition.textOnly(parse(response));
    }
}
