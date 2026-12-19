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

/** Inworld speech-to-text: multipart WAV to {@code /stt/v1/transcribe} with Basic auth in a header only. */
public final class InworldSttProtocol implements SttProtocol {
    public static final String ID = "inworld_stt";

    @Override
    public PreparedRequest prepare(ResolvedStt settings, byte[] wav16k, byte[] pcm16k) {
        MultipartBody body = new MultipartBody(UUID.randomUUID().toString().replace("-", ""))
                .file("audio", "audio.wav", "audio/wav", wav16k);
        if (settings.model() != null && !settings.model().isBlank()) body.field("modelId", settings.model());
        if (settings.language() != null
                && !settings.language().isBlank()
                && !settings.language().equalsIgnoreCase("auto")) {
            body.field("language", settings.language());
        }
        return new PreparedRequest(
                OpenAiSttProtocol.join(settings.baseUrl(), "/stt/v1/transcribe"),
                VoiceAuth.INWORLD.headers(settings.apiKey()),
                body.build(),
                body.contentType());
    }

    @Override
    public String parse(JsonObject response) {
        if (response == null) throw failed();
        JsonElement text = response.has("text") ? response.get("text") : response.get("transcript");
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
