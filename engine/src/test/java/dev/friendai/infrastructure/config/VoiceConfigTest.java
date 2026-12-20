package dev.friendai.infrastructure.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.speech.ResolvedStt;
import dev.friendai.features.speech.ResolvedTts;
import dev.friendai.features.speech.tts.VoiceModels;
import org.junit.jupiter.api.Test;

class VoiceConfigTest {
    @Test
    void resolvesCloudKeyFromEnvironment() {
        ClientConfig c = ClientConfig.defaults();
        c.voice.stt.provider = "openai";
        ResolvedStt r =
                VoiceConfig.resolveStt(c.voice.stt, "en_us", name -> name.equals("OPENAI_API_KEY") ? "sk-1" : null);
        assertEquals("openai", r.providerId());
        assertEquals("openai_transcriptions", r.protocol());
        assertEquals("sk-1", r.apiKey());
        assertEquals("gpt-transcribe", r.model());
        assertEquals("https://api.openai.com/v1", r.baseUrl());
        assertEquals("", r.language());
        assertTrue(r.hasKey());
    }

    @Test
    void surroundingWhitespaceInTheBaseUrlIsStripped() {
        ClientConfig c = ClientConfig.defaults();
        c.validate();
        c.voice.stt.provider = "openai";
        c.voice.stt.cloud.get("openai").baseUrl = "  https://speech.example.test/v1 \n";
        c.voice.tts.provider = "openai";
        c.voice.tts.cloud.get("openai").baseUrl = "\thttps://speech.example.test/v1  ";

        ResolvedStt stt = VoiceConfig.resolveStt(c.voice.stt, "en_us", name -> null);
        ResolvedTts tts = VoiceConfig.resolveTts(c.voice.tts, "en_us", name -> null);
        assertEquals("https://speech.example.test/v1", stt.baseUrl());
        assertEquals("https://speech.example.test/v1", tts.baseUrl());
    }

    @Test
    void providerKeysAreIsolated() {
        ClientConfig c = ClientConfig.defaults();
        c.validate();
        c.voice.stt.cloud.get("openai").apiKey = "sk-openai";
        c.voice.stt.provider = "yandex";
        ResolvedStt r = VoiceConfig.resolveStt(c.voice.stt, "ru_ru", name -> null);
        assertEquals("", r.apiKey());
        assertEquals("ru-RU", r.language());
    }

    @Test
    void yandexFolderIdAndLanguageComeFromTheEntry() {
        ClientConfig c = ClientConfig.defaults();
        c.validate();
        c.voice.stt.provider = "yandex";
        c.voice.stt.cloud.get("yandex").apiKey = "ya-key";
        c.voice.stt.cloud.get("yandex").folderId = "folder";
        ResolvedStt r = VoiceConfig.resolveStt(c.voice.stt, "ru_ru", name -> null);
        assertEquals("ya-key", r.apiKey());
        assertEquals("folder", r.folderId());
        assertEquals("yandex_stt", r.protocol());
        assertEquals("ru-RU", r.language());
    }

    @Test
    void resolvedSettingsDoNotPrintTheKey() {
        ClientConfig c = ClientConfig.defaults();
        c.validate();
        c.voice.stt.provider = "openai";
        c.voice.stt.cloud.get("openai").apiKey = "sk-secret";
        ResolvedStt stt = VoiceConfig.resolveStt(c.voice.stt, "en_us", name -> null);
        c.voice.tts.provider = "openai";
        c.voice.tts.cloud.get("openai").apiKey = "sk-secret";
        ResolvedTts tts = VoiceConfig.resolveTts(c.voice.tts, "en_us", name -> null);

        assertEquals("openai", stt.providerId());
        assertFalse(stt.toString().contains("sk-secret"), stt.toString());
        assertFalse(tts.toString().contains("sk-secret"), tts.toString());
        assertFalse(tts.toString().contains("sk"), tts.toString());
    }

    @Test
    void localTtsUsesTheLanguageDefaultVoiceAndItsSpeed() {
        ClientConfig c = ClientConfig.defaults();
        c.voice.tts.local.speed = 1.3;
        ResolvedTts ru = VoiceConfig.resolveTts(c.voice.tts, "ru_ru", name -> null);
        assertEquals("local", ru.providerId());
        assertEquals("local", ru.protocol());
        assertEquals("ru_RU-irina-medium", ru.voice());
        assertEquals(1.3, ru.speed());
        assertFalse(ru.hasKey());
        assertEquals("", ru.language());

        assertEquals(
                "en_US-lessac-medium",
                VoiceConfig.resolveTts(c.voice.tts, "en_us", name -> null).voice());
    }

    @Test
    void systemVoiceResolvesTheConfiguredOrGameLanguageWithoutAKey() {
        ClientConfig c = ClientConfig.defaults();
        c.validate();
        c.voice.tts.provider = "os";

        ResolvedTts automatic = VoiceConfig.resolveTts(c.voice.tts, "de_de", name -> null);
        assertEquals("os", automatic.providerId());
        assertEquals("os_voice", automatic.protocol());
        assertEquals("de_de", automatic.language());
        assertTrue(automatic.local());
        assertTrue(automatic.systemVoice());
        assertFalse(automatic.hasKey());

        c.voice.tts.language = "ja-JP";
        assertEquals(
                "ja-JP",
                VoiceConfig.resolveTts(c.voice.tts, "de_de", name -> null).language());
        assertNotEquals(
                VoiceConfig.ttsCacheKey(automatic),
                VoiceConfig.ttsCacheKey(VoiceConfig.resolveTts(c.voice.tts, "de_de", name -> null)));

        c.voice.tts.language = "auto";
        c.voice.tts.local.voice = "en_GB-alba-medium";
        ResolvedTts fallback = VoiceConfig.resolveLocalTts(c.voice.tts, "ru_ru");
        assertEquals("local", fallback.providerId());
        assertEquals("local", fallback.protocol());
        assertEquals("en_GB-alba-medium", fallback.voice());
    }

    @Test
    void cloudTtsUsesThePresetDefaultsAndIgnoresLanguage() {
        ClientConfig c = ClientConfig.defaults();
        c.validate();
        c.voice.tts.provider = "elevenlabs";
        ResolvedTts r = VoiceConfig.resolveTts(c.voice.tts, "ru_ru", name -> null);
        assertEquals("elevenlabs_tts", r.protocol());
        assertEquals("https://api.elevenlabs.io", r.baseUrl());
        assertEquals("eleven_multilingual_v2", r.model());
        assertNull(r.voice());
        assertEquals("", r.language());
        assertEquals(1.0, r.speed());
    }

    @Test
    void yandexTtsLanguageNeedsAConcreteTag() {
        ClientConfig c = ClientConfig.defaults();
        c.validate();
        c.voice.tts.provider = "yandex";
        c.voice.tts.cloud.get("yandex").apiKey = "ya";
        assertEquals(
                "ru-RU",
                VoiceConfig.resolveTts(c.voice.tts, "ru_ru", name -> null).language());
        assertEquals(
                "en-US",
                VoiceConfig.resolveTts(c.voice.tts, "de_de", name -> null).language());

        c.voice.tts.cloud.get("yandex").language = "kk-KK";
        assertEquals(
                "kk-KK",
                VoiceConfig.resolveTts(c.voice.tts, "ru_ru", name -> null).language());
    }

    @Test
    void googleTtsLanguageComesFromConfigOrGameLanguage() {
        ClientConfig c = ClientConfig.defaults();
        c.validate();
        c.voice.tts.provider = "google";
        c.voice.tts.cloud.get("google").apiKey = "google-key";
        assertEquals(
                "en-US",
                VoiceConfig.resolveTts(c.voice.tts, "en_us", name -> null).language());
        assertEquals(
                "de-DE",
                VoiceConfig.resolveTts(c.voice.tts, "de_de", name -> null).language());
        assertEquals(
                "ru-RU",
                VoiceConfig.resolveTts(c.voice.tts, "ru_ru", name -> null).language());
        c.voice.tts.language = "fr";
        assertEquals(
                "fr-FR",
                VoiceConfig.resolveTts(c.voice.tts, "en_us", name -> null).language());
        c.voice.tts.cloud.get("google").language = "pt-BR";
        assertEquals(
                "pt-BR",
                VoiceConfig.resolveTts(c.voice.tts, "en_us", name -> null).language());
        String key = VoiceConfig.ttsCacheKey(VoiceConfig.resolveTts(c.voice.tts, "en_us", name -> null));
        c.voice.tts.cloud.get("google").language = "es-ES";
        assertNotEquals(
                key,
                VoiceConfig.ttsCacheKey(VoiceConfig.resolveTts(c.voice.tts, "en_us", name -> null)),
                "a language change builds a fresh engine");
    }

    @Test
    void ttsCacheKeyNeverContainsTheKeyButChangesWithIt() {
        ClientConfig c = ClientConfig.defaults();
        c.validate();
        c.voice.tts.provider = "openai";
        c.voice.tts.cloud.get("openai").apiKey = "first-key";
        String first = VoiceConfig.ttsCacheKey(VoiceConfig.resolveTts(c.voice.tts, "en_us", name -> null));
        c.voice.tts.cloud.get("openai").apiKey = "second-key";
        String second = VoiceConfig.ttsCacheKey(VoiceConfig.resolveTts(c.voice.tts, "en_us", name -> null));

        assertNotEquals(first, second);
        assertFalse(first.contains("first-key"));
        assertFalse(second.contains("second-key"));
        assertTrue(first.contains("openai"));
        assertTrue(first.contains("alloy"));
    }

    @Test
    void unknownProvidersFallBackToLocal() {
        ClientConfig c = ClientConfig.defaults();
        c.voice.stt.provider = "nope";
        c.voice.tts.provider = "nope";
        assertEquals(
                "local",
                VoiceConfig.resolveStt(c.voice.stt, "en_us", name -> null).providerId());
        assertEquals(
                "local",
                VoiceConfig.resolveTts(c.voice.tts, "en_us", name -> null).providerId());
    }

    @Test
    void localVoiceCatalogDefaultsFollowLanguage() {
        assertEquals("ru_RU-irina-medium", VoiceModels.defaultFor("ru_ru").id());
        assertEquals("en_US-lessac-medium", VoiceModels.defaultFor("en_us").id());
        assertTrue(VoiceModels.byId("missing").isEmpty());
    }
}
