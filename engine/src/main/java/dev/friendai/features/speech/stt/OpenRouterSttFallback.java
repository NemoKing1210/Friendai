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
        if (!plainHttpIsLoopback(eligibility.baseUrl())) return false;
        boolean openRouter = provider.contains("openrouter") || base.contains("openrouter.ai");
        boolean openAiCompatible =
                provider.contains("openai") || provider.contains("groq") || provider.contains("compatible");
        return openRouter || openAiCompatible;
    }

    /**
     * Whether a base URL may be used: HTTPS anywhere, plain HTTP only for a real loopback host. A prefix check on
     * "http://localhost" also accepted "http://localhost.attacker.example" and "http://localhost@attacker.example",
     * which send microphone audio and the dialogue key over plain HTTP to a remote host.
     */
    public static boolean plainHttpIsLoopback(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) return false;
        java.net.URI uri;
        try {
            uri = new java.net.URI(baseUrl.strip());
        } catch (java.net.URISyntaxException invalid) {
            return false;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ("https".equals(scheme)) return true;
        if (!"http".equals(scheme)) return false;
        if (uri.getUserInfo() != null) return false;
        String host = uri.getHost();
        if (host == null) return false;
        String normalised = host.toLowerCase(Locale.ROOT);
        return normalised.equals("localhost")
                || normalised.equals("127.0.0.1")
                || normalised.equals("[::1]")
                || normalised.equals("::1");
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
