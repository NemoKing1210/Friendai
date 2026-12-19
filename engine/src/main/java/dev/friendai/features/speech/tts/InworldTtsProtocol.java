package dev.friendai.features.speech.tts;

import com.google.gson.JsonObject;
import dev.friendai.features.speech.PcmAudio;
import dev.friendai.features.speech.PcmConverter;
import dev.friendai.features.speech.PreparedRequest;
import dev.friendai.features.speech.ResolvedTts;
import dev.friendai.features.speech.VoiceAuth;
import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.foundation.text.UserMessage;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Inworld text-to-speech: JSON request with Basic auth in a header and base64 PCM/MP3 reply. */
public final class InworldTtsProtocol implements TtsProtocol {
    public static final String ID = "inworld_tts";
    public static final int SAMPLE_RATE = 24000;

    @Override
    public PreparedRequest prepare(ResolvedTts settings, String text) {
        if (settings.voice() == null || settings.voice().isBlank()) {
            throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.no_voice"));
        }
        JsonObject body = new JsonObject();
        body.addProperty("text", text);
        body.addProperty("voiceId", settings.voice());
        if (settings.model() != null && !settings.model().isBlank()) body.addProperty("modelId", settings.model());
        return new PreparedRequest(
                OpenAiTtsProtocol.join(settings.baseUrl(), "/tts/v1/voice"),
                VoiceAuth.INWORLD.headers(settings.apiKey()),
                body.toString().getBytes(StandardCharsets.UTF_8),
                "application/json");
    }

    @Override
    public PcmAudio parse(byte[] body, ResolvedTts settings) {
        if (body == null || body.length == 0) {
            throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed"));
        }
        try {
            String json = new String(body, StandardCharsets.UTF_8).strip();
            if (json.startsWith("{")) {
                JsonObject object = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
                String encoded =
                        object.has("audioContent") ? object.get("audioContent").getAsString() : "";
                if (encoded.isBlank()) throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed"));
                byte[] pcm = Base64.getDecoder().decode(encoded);
                return new PcmAudio(PcmConverter.fromFloat(PcmConverter.toFloat(pcm)), SAMPLE_RATE);
            }
            return new PcmAudio(body, SAMPLE_RATE);
        } catch (UserFacingException e) {
            throw e;
        } catch (RuntimeException invalid) {
            throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed"));
        }
    }
}
