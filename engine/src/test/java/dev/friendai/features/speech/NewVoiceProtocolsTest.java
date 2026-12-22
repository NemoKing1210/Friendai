package dev.friendai.features.speech;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.friendai.features.speech.stt.ElevenLabsSttProtocol;
import dev.friendai.features.speech.stt.InworldSttProtocol;
import dev.friendai.features.speech.stt.OpenRouterSttFallback;
import dev.friendai.features.speech.tts.InworldTtsProtocol;
import dev.friendai.foundation.text.UserFacingException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class NewVoiceProtocolsTest {
    private static ResolvedStt stt(String protocol, String base, String key) {
        return new ResolvedStt("id", protocol, base, key, "model-1", "en-US", "");
    }

    private static ResolvedTts tts(String protocol, String base, String key) {
        return new ResolvedTts("id", protocol, base, key, "model-1", "voice-1", "en", "", 1.0);
    }

    @Test
    void elevenLabsSttUsesHeaderAuthMultipartAndParsesText() {
        var request = new ElevenLabsSttProtocol()
                .prepare(
                        stt("elevenlabs_stt", "https://api.elevenlabs.io/", "secret-key"),
                        new byte[] {1, 2},
                        new byte[0]);
        assertEquals(
                "https://api.elevenlabs.io/v1/speech-to-text", request.uri().toString());
        assertEquals("secret-key", request.headers().get("xi-api-key"));
        assertFalse(request.uri().toString().contains("secret-key"));
        assertTrue(request.contentType().startsWith("multipart/form-data"));
        assertFalse(request.toString().contains("secret-key"));
        JsonObject reply = new JsonObject();
        reply.addProperty("text", "  hello  ");
        assertEquals("hello", new ElevenLabsSttProtocol().parse(reply));
        assertThrows(UserFacingException.class, () -> new ElevenLabsSttProtocol().parse(new JsonObject()));
    }

    @Test
    void inworldSttAndTtsUseBasicHeaderAndParseTheirBodies() {
        var sttRequest = new InworldSttProtocol()
                .prepare(stt("inworld_stt", "https://api.inworld.ai", "basic-token"), new byte[] {1}, new byte[0]);
        assertEquals(
                "https://api.inworld.ai/stt/v1/transcribe", sttRequest.uri().toString());
        assertEquals("Basic basic-token", sttRequest.headers().get("Authorization"));
        JsonObject sttReply = new JsonObject();
        sttReply.addProperty("transcript", "hi there");
        assertEquals("hi there", new InworldSttProtocol().parse(sttReply));

        var ttsRequest =
                new InworldTtsProtocol().prepare(tts("inworld_tts", "https://api.inworld.ai", "basic-token"), "hi");
        assertEquals("https://api.inworld.ai/tts/v1/voice", ttsRequest.uri().toString());
        assertEquals("Basic basic-token", ttsRequest.headers().get("Authorization"));
        assertEquals("application/json", ttsRequest.contentType());
        byte[] pcm = new byte[] {1, 0, 2, 0};
        JsonObject ttsReply = new JsonObject();
        ttsReply.addProperty("audioContent", Base64.getEncoder().encodeToString(pcm));
        var audio = new InworldTtsProtocol()
                .parse(
                        ttsReply.toString().getBytes(StandardCharsets.UTF_8),
                        tts("inworld_tts", "https://api.inworld.ai", "k"));
        assertEquals(InworldTtsProtocol.SAMPLE_RATE, audio.sampleRateHz());
        assertEquals(4, audio.data().length);
        assertThrows(
                UserFacingException.class,
                () -> new InworldTtsProtocol().parse(new byte[0], tts("inworld_tts", "https://api.inworld.ai", "k")));
        assertThrows(UserFacingException.class, () -> new InworldSttProtocol().parse(null));
    }

    @Test
    void openRouterFallbackRequiresOptInCompatibleEndpointAndDisclosesDestination() {
        var optIn = new OpenRouterSttFallback.Eligibility(
                true, "openrouter", "https://openrouter.ai/api/v1", "sk-secret-dialogue", "openai/whisper-1");
        assertTrue(OpenRouterSttFallback.eligible(optIn));
        var destination = OpenRouterSttFallback.destination(optIn).orElseThrow();
        assertTrue(destination.disclosure().contains("openai/whisper-1"));
        assertTrue(destination.disclosure().contains("https://openrouter.ai/api/v1"));
        assertFalse(destination.disclosure().contains("sk-secret-dialogue"));
        assertFalse(OpenRouterSttFallback.eligible(new OpenRouterSttFallback.Eligibility(
                false, "openrouter", "https://openrouter.ai/api/v1", "sk-secret", "m")));
        assertFalse(OpenRouterSttFallback.eligible(
                new OpenRouterSttFallback.Eligibility(true, "openrouter", "ftp://bad", "sk-secret", "m")));
        assertFalse(OpenRouterSttFallback.eligible(
                new OpenRouterSttFallback.Eligibility(true, "openrouter", "https://openrouter.ai/api/v1", "", "m")));
        assertTrue(OpenRouterSttFallback.destination(new OpenRouterSttFallback.Eligibility(
                        false, "openrouter", "https://openrouter.ai/api/v1", "sk", "m"))
                .isEmpty());
        assertFalse(OpenRouterSttFallback.AUTOMATIC_RETRY);
    }

    @Test
    void plainHttpIsAllowedOnlyForARealLoopbackHost() {
        // A prefix match on "http://localhost" also accepted a remote host, which would receive audio and the key.
        assertFalse(OpenRouterSttFallback.plainHttpIsLoopback("http://localhost.attacker.example/v1"));
        assertFalse(OpenRouterSttFallback.plainHttpIsLoopback("http://localhost@attacker.example/v1"));
        assertFalse(OpenRouterSttFallback.plainHttpIsLoopback("http://192.168.1.10:8080/v1"));
        assertFalse(OpenRouterSttFallback.plainHttpIsLoopback("ftp://localhost/v1"));
        assertTrue(OpenRouterSttFallback.plainHttpIsLoopback("http://localhost:8080/v1"));
        assertTrue(OpenRouterSttFallback.plainHttpIsLoopback("http://127.0.0.1:1234/v1"));
        assertTrue(OpenRouterSttFallback.plainHttpIsLoopback("http://[::1]:8080/v1"));
        assertTrue(OpenRouterSttFallback.plainHttpIsLoopback("https://openrouter.ai/api/v1"));
        assertFalse(OpenRouterSttFallback.eligible(new OpenRouterSttFallback.Eligibility(
                true, "openrouter", "http://localhost.attacker.example/v1", "sk-secret", "m")));
        assertFalse(OpenRouterSttFallback.eligible(new OpenRouterSttFallback.Eligibility(
                true, "openrouter", "http://localhost@attacker.example/v1", "sk-secret", "m")));

        var request = new OpenRouterSttFallback()
                .prepare(
                        stt("openrouter_stt", "https://openrouter.ai/api/v1/", "sk-secret-dialogue"),
                        new byte[] {1},
                        new byte[0]);
        assertEquals(
                "https://openrouter.ai/api/v1/audio/transcriptions",
                request.uri().toString());
        assertEquals("Bearer sk-secret-dialogue", request.headers().get("Authorization"));
        assertFalse(request.uri().toString().contains("sk-secret"));
        JsonObject reply = new JsonObject();
        reply.addProperty("text", "spoken");
        assertEquals("spoken", new OpenRouterSttFallback().parse(reply));
        assertThrows(UserFacingException.class, () -> new OpenRouterSttFallback().parse(new JsonObject()));
    }
}
