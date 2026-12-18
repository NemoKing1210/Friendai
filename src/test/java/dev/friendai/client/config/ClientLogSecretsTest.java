package dev.friendai.client.config;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.debug.LogWriterScope;
import dev.friendai.debug.LogWriterService;
import dev.friendai.foundation.diagnostics.LogCategory;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.foundation.diagnostics.LogLevel;
import dev.friendai.foundation.diagnostics.LogRecord;
import dev.friendai.foundation.diagnostics.LogSettings;
import dev.friendai.foundation.diagnostics.SecretRedactor;
import dev.friendai.infrastructure.config.ClientConfig;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClientLogSecretsTest {
    @Test
    void aConfigChangeMasksNewResolvedAndPendingOldCredentialsThenExpiresTheOldOne() {
        Map<String, String> env = Map.of("SYNTHETIC_SPEECH_ENV", "synthetic-env-old-marker");
        AtomicLong clock = new AtomicLong(1_000L);
        ClientLogSecrets secrets = new ClientLogSecrets(env::get, clock::get);
        ClientConfig config = ClientConfig.defaults();
        config.voice.stt.cloud.computeIfAbsent("openai", id -> new ClientConfig.CloudSettings()).apiKey =
                "env:SYNTHETIC_SPEECH_ENV";
        config.voice.tts.cloud.computeIfAbsent("openai", id -> new ClientConfig.CloudSettings()).apiKey =
                "synthetic-tts-old-marker";

        secrets.refresh(config);

        assertTrue(secrets.secrets().contains("synthetic-env-old-marker"));
        assertTrue(secrets.secrets().contains("synthetic-tts-old-marker"));
        assertFalse(secrets.secrets().contains("env:SYNTHETIC_SPEECH_ENV"));

        config.voice.stt.cloud.get("openai").apiKey = "";
        config.voice.tts.cloud.get("openai").apiKey = "synthetic-tts-new-marker";
        clock.set(2_000L);
        secrets.refresh(config);

        List<String> pending = secrets.secrets();
        assertTrue(pending.contains("synthetic-tts-new-marker"), "the new current key is masked at once");
        assertTrue(pending.contains("synthetic-tts-old-marker"), "a replaced key stays masked while requests may run");
        assertTrue(
                pending.contains("synthetic-env-old-marker"),
                "an environment-backed old key expires on the same grace");

        clock.set(2_000L + ClientLogSecrets.GRACE_MILLIS + 1);
        assertTrue(secrets.secrets().contains("synthetic-tts-new-marker"));
        assertFalse(secrets.secrets().contains("synthetic-tts-old-marker"));
    }

    @Test
    void theWriterMasksCurrentAndPendingMarkersAndUsesUpdatedSettings(@TempDir Path root) throws Exception {
        AtomicLong clock = new AtomicLong(1_000L);
        ClientLogSecrets secrets = new ClientLogSecrets(Map.<String, String>of()::get, clock::get);
        ClientConfig config = ClientConfig.defaults();
        config.voice.tts.cloud.computeIfAbsent("openai", id -> new ClientConfig.CloudSettings()).apiKey =
                "synthetic-old-marker";
        secrets.refresh(config);
        LogSettings info = new LogSettings(LogLevel.INFO, Set.of(), 1_000_000L, 2_000_000L, 30, 20, true);
        try (LogWriterService writer = new LogWriterService(
                root,
                LogWriterScope.CLIENT,
                "7f3c",
                "",
                "0.0.0",
                "26.3",
                uuid -> "",
                info,
                SecretRedactor.of(secrets::secrets),
                clock::get,
                64)) {
            config.voice.tts.cloud.get("openai").apiKey = "synthetic-new-marker";
            secrets.refresh(config);
            writer.offer(record(1, "synthetic-old-marker synthetic-new-marker"));
            writer.flushNow().join();

            writer.update(new LogSettings(null, Set.of(), 1_000_000L, 2_000_000L, 30, 20, true));
            writer.offer(record(2, "after-off-marker"));
            java.util.concurrent.CompletionException disabled = org.junit.jupiter.api.Assertions.assertThrows(
                    java.util.concurrent.CompletionException.class,
                    () -> writer.flushNow().join());
            assertTrue(
                    disabled.getCause().getMessage().contains("DISABLED"),
                    disabled.getCause().getMessage());
        }
        String text = writtenText(root);
        assertFalse(text.contains("synthetic-old-marker"), text);
        assertFalse(text.contains("synthetic-new-marker"), text);
        assertTrue(text.contains("*** ***"), text);
        assertFalse(text.contains("after-off-marker"), "the updated off policy must stop later records");
    }

    private static String writtenText(Path root) throws Exception {
        if (!Files.isDirectory(root)) return "";
        try (Stream<Path> files = Files.walk(root)) {
            StringBuilder out = new StringBuilder();
            for (Path file :
                    files.filter(path -> path.toString().endsWith(".jsonl")).toList()) {
                out.append(Files.readString(file, StandardCharsets.UTF_8));
            }
            return out.toString();
        }
    }

    private static LogRecord record(long seq, String message) {
        return new LogRecord(
                seq,
                1_000L,
                LogLevel.INFO,
                LogCategory.CLIENT,
                null,
                LogEvents.SERVER_START,
                null,
                null,
                "abc",
                0L,
                0L,
                0L,
                0L,
                "",
                0L,
                -1L,
                message,
                Map.of(),
                null);
    }
}
