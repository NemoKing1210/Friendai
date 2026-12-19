package dev.friendai.server.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.debug.LogWriterScope;
import dev.friendai.debug.LogWriterService;
import dev.friendai.foundation.diagnostics.LogCategory;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.foundation.diagnostics.LogLevel;
import dev.friendai.foundation.diagnostics.LogRecord;
import dev.friendai.foundation.diagnostics.LogSettings;
import dev.friendai.foundation.diagnostics.SecretRotation;
import dev.friendai.infrastructure.config.ServerConfig;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentGatewayFactoryTest {
    private static final String OLD_KEY = "sk-old-rotation-marker";
    private static final String NEW_KEY = "sk-new-rotation-marker";

    private static ServerConfig config(String key) {
        ServerConfig cfg = ServerConfig.defaults();
        cfg.profiles.get("main").apiKey = key;
        return cfg;
    }

    @Test
    void aReplacedServerKeyStaysMaskedDuringTheGraceWindow() {
        AtomicLong clock = new AtomicLong(1_000L);
        AgentGatewayFactory factory = new AgentGatewayFactory(Map.<String, String>of()::get, clock::get);
        factory.reload(config(OLD_KEY));
        UnaryOperator<String> redactor = factory.redactor();
        assertEquals("*** next", redactor.apply(OLD_KEY + " next"));

        factory.reload(config(NEW_KEY));
        assertEquals("*** and ***", redactor.apply(OLD_KEY + " and " + NEW_KEY));

        clock.set(1_000L + SecretRotation.DEFAULT_GRACE_MILLIS + 1);
        assertEquals(OLD_KEY + " and ***", redactor.apply(OLD_KEY + " and " + NEW_KEY));
    }

    @Test
    void aQueuedRecordWithTheReplacedKeyIsStillRedactedWhenWritten(@TempDir Path root) throws Exception {
        AtomicLong clock = new AtomicLong(1_000L);
        AgentGatewayFactory factory = new AgentGatewayFactory(Map.<String, String>of()::get, clock::get);
        factory.reload(config(OLD_KEY));
        LogSettings settings = new LogSettings(LogLevel.INFO, Set.of(), 1_000_000L, 2_000_000L, 30, 20, true);
        try (LogWriterService writer = new LogWriterService(
                root,
                LogWriterScope.SERVER,
                "boot",
                "World",
                "0.0.0",
                "26.3",
                uuid -> "",
                settings,
                factory.redactor(),
                clock::get,
                64)) {
            factory.reload(config(NEW_KEY));
            writer.offer(record(1, OLD_KEY + " then " + NEW_KEY));
            writer.flushNow().join();
        }
        String text = writtenText(root);
        assertTrue(text.contains("*** then ***"), text);
        assertFalse(text.contains(OLD_KEY), text);
        assertFalse(text.contains(NEW_KEY), text);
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
                LogCategory.SERVER,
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
