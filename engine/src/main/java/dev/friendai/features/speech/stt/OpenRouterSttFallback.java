package dev.friendai.features.speech.stt;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.features.speech.MultipartBody;
import dev.friendai.features.speech.PreparedRequest;
import dev.friendai.features.speech.ResolvedStt;
import dev.friendai.features.speech.VoiceAuth;
import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.foundation.text.UserMessage;
import java.net.URI;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Opt-in microphone fallback that reuses the active OpenRouter/OpenAI-compatible dialogue key. It sends audio to the
 * configured base URL only when explicitly enabled, accepts only an OpenRouter or OpenAI-compatible endpoint, never
 * logs the key, discloses the provider/model destination and never retries a paid request automatically.
 */
public final class OpenRouterSttFallback implements SttProtocol {
    public static final String ID = "openrouter_stt";
    public static final boolean AUTOMATIC_RETRY = false;

    public record Eligibility(
            boolean optIn, String dialogueProvider, String baseUrl, String dialogueKey, String model) {}

    public record Destination(String providerId, String model, String baseUrl, String disclosure) {}

    @Override
    public PreparedRequest prepare(ResolvedStt settings, byte[] wav16k, byte[] pcm16k) {
        if (settings.baseUrl() == null || settings.baseUrl().isBlank()) {
            throw new UserFacingException(UserMessage.of("friendai.voice.error.failed"));
        }
        MultipartBody body = new MultipartBody(UUID.randomUUID().toString().replace("-", ""))
                .file("file", "audio.wav", "audio/wav", wav16k)
                .field(
                        "model",
                        settings.model() == null || settings.model().isBlank() ? "openai/whisper-1" : settings.model());
        return new PreparedRequest(
                OpenAiSttProtocol.join(settings.baseUrl(), "/audio/transcriptions"),
                VoiceAuth.BEARER.headers(settings.apiKey()),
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
            throw new UserFacingException(UserMessage.of("friendai.voice.error.failed"));
        }
        return text.getAsString().strip();
    }

    public static boolean eligible(Eligibility eligibility) {
        if (eligibility == null || !eligibility.optIn()) return false;
        if (eligibility.dialogueKey() == null || eligibility.dialogueKey().isBlank()) return false;
        if (eligibility.baseUrl() == null || eligibility.baseUrl().isBlank()) return false;
        String provider = eligibility.dialogueProvider() == null
                ? ""
                : eligibility.dialogueProvider().toLowerCase(Locale.ROOT);
        String base = eligibility.baseUrl().toLowerCase(Locale.ROOT);
        if (!base.startsWith("https://") && !base.startsWith("http://localhost")) return false;
        boolean openRouter = provider.contains("openrouter") || base.contains("openrouter.ai");
        boolean openAiCompatible =
                provider.contains("openai") || provider.contains("groq") || provider.contains("compatible");
        return openRouter || openAiCompatible;
    }

    public static Optional<Destination> destination(Eligibility eligibility) {
        if (!eligible(eligibility)) return Optional.empty();
        String model = eligibility.model() == null ? "" : eligibility.model().strip();
        String disclosure = "Microphone audio will be sent to " + eligibility.dialogueProvider() + " at "
                + eligibility.baseUrl() + " using the configured dialogue key for model " + model + ".";
        return Optional.of(new Destination(eligibility.dialogueProvider(), model, eligibility.baseUrl(), disclosure));
    }

    /** The base URL used by the fallback is always the dialogue profile's validated endpoint. */
    public static URI endpoint(String baseUrl) {
        return OpenAiSttProtocol.join(baseUrl, "/audio/transcriptions");
    }
}
