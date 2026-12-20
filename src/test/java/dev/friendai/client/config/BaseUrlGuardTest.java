package dev.friendai.client.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.infrastructure.config.ClientConfig;
import dev.friendai.infrastructure.config.ServerConfig;
import java.util.List;
import org.junit.jupiter.api.Test;

class BaseUrlGuardTest {
    private static ServerConfig server(String key, String baseUrl) {
        ServerConfig config = ServerConfig.defaults();
        ServerConfig.ProfileConfig profile = config.profiles.get(config.activeProfile);
        profile.apiKey = key;
        profile.baseUrl = baseUrl;
        return config;
    }

    @Test
    void profileBaseUrlChangeNeedsConfirmationWithAStoredKeyAndReturnsOnlyTheNewHost() {
        ServerConfig before = server("sk-secret-value", "https://api.openai.com/v1");
        ServerConfig after = server("sk-secret-value", "https://evil.example.com/v1?x=1");

        List<String> hosts = BaseUrlGuard.changedHosts(before, after, ClientConfig.defaults(), ClientConfig.defaults());

        assertEquals(List.of("evil.example.com"), hosts);
        assertFalse(hosts.toString().contains("sk-secret"));
        assertFalse(hosts.toString().contains("/v1"));

        assertEquals(
                List.of(),
                BaseUrlGuard.changedHosts(
                        before,
                        server("sk-secret-value", "https://api.openai.com/v2"),
                        ClientConfig.defaults(),
                        ClientConfig.defaults()),
                "the same host needs no confirmation");
        assertEquals(
                List.of(),
                BaseUrlGuard.changedHosts(
                        before,
                        server("", "https://evil.example.com/v1"),
                        ClientConfig.defaults(),
                        ClientConfig.defaults()),
                "without a stored key no warning is needed");
    }

    @Test
    void voiceCloudBaseUrlChangeWithAStoredKeyNamesOnlyTheNewHost() {
        ClientConfig before = ClientConfig.defaults();
        before.validate();
        ClientConfig after = ClientConfig.defaults();
        after.validate();
        before.voice.tts.cloud.get("openai").apiKey = "tts-secret";
        after.voice.tts.cloud.get("openai").apiKey = "tts-secret";
        before.voice.tts.cloud.get("openai").baseUrl = "https://api.openai.com/v1";
        after.voice.tts.cloud.get("openai").baseUrl = "https://speech.example.net/v1";
        before.voice.stt.cloud.get("openai").apiKey = "";
        after.voice.stt.cloud.get("openai").apiKey = "";
        after.voice.stt.cloud.get("openai").baseUrl = "https://ignored.example.org/v1";

        List<String> hosts = BaseUrlGuard.changedHosts(null, null, before, after);

        assertEquals(List.of("speech.example.net"), hosts);

        after.voice.tts.cloud.get("openai").apiKey = "";
        assertEquals(
                List.of(),
                BaseUrlGuard.changedHosts(null, null, before, after),
                "a keyless cloud entry never asks for confirmation");
    }

    @Test
    void quickStartStateComesFromTheActiveProfile() {
        ServerConfig config = server("sk-live", null);
        config.activeProfile = "work";
        ServerConfig.ProfileConfig work = new ServerConfig.ProfileConfig();
        work.provider = "openrouter";
        work.apiKey = "sk-work";
        config.profiles.put("work", work);

        assertTrue(BaseUrlGuard.quickStartKeyPresent(config));
        assertEquals("openrouter", BaseUrlGuard.activeProvider(config));

        work.apiKey = "  ";
        assertFalse(BaseUrlGuard.quickStartKeyPresent(config));
        assertFalse(BaseUrlGuard.quickStartKeyPresent(null));
    }
}
