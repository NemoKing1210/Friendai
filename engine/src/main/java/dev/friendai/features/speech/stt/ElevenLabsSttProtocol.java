package dev.friendai.features.speech.stt;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.features.speech.MultipartBody;
import dev.friendai.features.speech.PreparedRequest;
import dev.friendai.features.speech.ResolvedStt;
import dev.friendai.features.speech.VoiceAuth;
import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.foundation.text.UserMessage;
import java.util.UUID;

/** ElevenLabs speech-to-text: multipart WAV + model to {@code /v1/speech-to-text} with the xi-api-key header. */
public final class ElevenLabsSttProtocol implements SttProtocol {
    public static final String ID = "elevenlabs_stt";

    @Override
    public PreparedRequest prepare(ResolvedStt settings, byte[] wav16k, byte[] pcm16k) {
        MultipartBody body = new MultipartBody(UUID.randomUUID().toString().replace("-", ""))
                .file("file", "audio.wav", "audio/wav", wav16k)
                .field(
                        "model_id",
                        settings.model() == null || settings.model().isBlank() ? "scribe_v1" : settings.model());
        String language = settings.language();
        if (language != null && !language.isBlank() && !language.equalsIgnoreCase("auto")) {
            body.field("language_code", language);
        }
        return new PreparedRequest(
                OpenAiSttProtocol.join(settings.baseUrl(), "/v1/speech-to-text"),
                VoiceAuth.ELEVENLABS.headers(settings.apiKey()),
                body.build(),
                body.contentType());
    }

    @Override
    public String parse(JsonObject response) {
        JsonElement text = response == null ? null : response.get("text");
        if (text == null
                || !text.isJsonPrimitive()
                || !text.getAsJsonPrimitive().isString()
                || text.getAsString().isBlank()) {
            throw failed();
        }
        return text.getAsString().strip();
    }

    private static UserFacingException failed() {
        return new UserFacingException(UserMessage.of("friendai.voice.error.failed"));
    }
}
