package dev.friendai.server.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalStatus;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.plan.PlanProposal;
import dev.friendai.agent.plan.PlannerInput;
import dev.friendai.agent.turn.BrainScheduler;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.debug.DebugService;
import dev.friendai.debug.LogWriterScope;
import dev.friendai.debug.LogWriterService;
import dev.friendai.features.memory.MemoryBook;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.diagnostics.LogCategory;
import dev.friendai.foundation.diagnostics.LogJson;
import dev.friendai.foundation.diagnostics.LogLevel;
import dev.friendai.foundation.diagnostics.LogRecord;
import dev.friendai.foundation.diagnostics.LogSettings;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.configuration.ServerSettings;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Planner attempt diagnostics survive the world as bounded, redacted JSONL records. */
class PlannerAdapterLogTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final String SECRET = "sk-live-secret-347";
    private static final String SESSION = "plan-session";
    private static final JsonObject SCHEMA =
            JsonParser.parseString("{\"type\":\"object\",\"properties\":{}}").getAsJsonObject();
    private static final long NOW = 1_700_000_000_000L;

    private static final BrainScheduler INLINE = new BrainScheduler() {
        @Override
        public void execute(Runnable task) {
            task.run();
        }

        @Override
        public void schedule(Runnable task, long delayMs) {
            task.run();
        }

        @Override
        public long nowMillis() {
            return NOW;
        }
    };

    private static PlannerInput input() {
        Goal goal = new Goal(1, "hop", List.of(), GoalStatus.ACTIVE, 0, 0, List.of(), 0, false);
        return new PlannerInput(
                goal, "w", "t", "", Optional.empty(), List.of(), "", Map.of("jump", SCHEMA), Set.of("jump"));
    }

    private static LogSettings settings() {
        return new LogSettings(LogLevel.INFO, Set.of(), 10_000_000L, 100_000_000L, 30, 20, false);
    }

    private static UnaryOperator<String> redactor() {
        return text -> text.replace(SECRET, "***");
    }

    private static List<Path> jsonl(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(path -> path.toString().endsWith(".jsonl")).toList();
        }
    }

    private static final class ConstantGateway implements LlmGateway {
        private final LlmResponse response;

        ConstantGateway(LlmResponse response) {
            this.response = response;
        }

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            return CompletableFuture.completedFuture(response);
        }
    }

    /** A gateway whose one answer never arrives, so a consultation stays in flight for a cancellation. */
    private static final class PendingGateway implements LlmGateway {
        final CompletableFuture<LlmResponse> answer = new CompletableFuture<>();

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            return answer;
        }
    }

    private static CompanionSession session(LlmGateway gateway) {
        CompanionSession session = new CompanionSession(CompanionId.create(), OWNER, new MemoryBook());
        session.gatewayOverride(gateway);
        session.logSession(SESSION);
        return session;
    }

    @Test
    void aFailedPlannerAttemptWritesRedactedBoundedDetailAndReplyToTheDurableJsonl(@TempDir Path root)
            throws IOException {
        LogSettings settings = settings();
        try (LogWriterService writer = new LogWriterService(
                root,
                LogWriterScope.SERVER,
                "boot",
                "World",
                "0.285.0",
                "26.3",
                uuid -> "Alex",
                settings,
                redactor(),
                () -> NOW,
                64)) {
            DebugService debug = new DebugService(redactor(), () -> NOW, () -> settings, writer);
            AgentGatewayFactory gateways = new AgentGatewayFactory();
            PlannerAdapter adapter =
                    new PlannerAdapter(INLINE, debug, gateways, ServerConfig::new, () -> ServerSettings.DEFAULTS);
            String reply = "{\"steps\":[{\"tool\":\"" + SECRET + "\",\"args\":{}}]}";
            CompanionSession session = session(new ConstantGateway(new LlmResponse(
                    reply + " " + "x".repeat(1000),
                    List.of(),
                    StopReason.END,
                    new dev.friendai.agent.llm.model.Usage(1, 1))));

            adapter.propose(session, input()).handle((proposal, error) -> null).join();
            writer.flushNow().join();
        }

        List<Path> files = jsonl(root);
        assertEquals(1, files.size(), "one owner JSONL file: " + files);
        List<String> lines = Files.readAllLines(files.getFirst(), StandardCharsets.UTF_8);
        List<LogRecord> records =
                lines.stream().map(LogJson::decode).flatMap(Optional::stream).toList();
        LogRecord attempt = records.stream()
                .filter(record -> "planner.attempt".equals(record.event()))
                .filter(record -> record.data().get("failure") != null)
                .filter(record -> "given up".equals(record.data().get("disposition")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no terminal planner.attempt record in " + lines));
        assertEquals(LogCategory.BRAIN, attempt.category());
        assertEquals(OWNER, attempt.owner());
        assertEquals(SESSION, attempt.session());
        assertEquals("STEPS_INVALID", attempt.data().get("failure"));
        assertTrue(
                attempt.data().get("detail").contains("unknown tool"),
                attempt.data().toString());
        assertTrue(attempt.data().get("reply").contains("***"), attempt.data().toString());
        assertFalse(lines.stream().anyMatch(line -> line.contains(SECRET)), "the secret must not reach JSONL");
        assertTrue(
                attempt.data().get("detail").length() <= dev.friendai.foundation.diagnostics.LogLimits.MAX_VALUE_CHARS);
        assertTrue(
                attempt.data().get("reply").length() <= dev.friendai.foundation.diagnostics.LogLimits.MAX_VALUE_CHARS);
        String text = Files.readString(files.getFirst(), StandardCharsets.UTF_8);
        assertTrue(text.contains("planner.attempt"), "the event token is durable: " + text);
    }

    @Test
    void aCancelledConsultationWritesItsStartAndOneTerminalRecord(@TempDir Path root) throws IOException {
        LogSettings settings = settings();
        try (LogWriterService writer = new LogWriterService(
                root,
                LogWriterScope.SERVER,
                "boot",
                "World",
                "0.285.0",
                "26.3",
                uuid -> "Alex",
                settings,
                redactor(),
                () -> NOW,
                64)) {
            DebugService debug = new DebugService(redactor(), () -> NOW, () -> settings, writer);
            AgentGatewayFactory gateways = new AgentGatewayFactory();
            PlannerAdapter adapter =
                    new PlannerAdapter(INLINE, debug, gateways, ServerConfig::new, () -> ServerSettings.DEFAULTS);
            PendingGateway pending = new PendingGateway();
            CompanionSession session = session(pending);

            CompletableFuture<PlanProposal> future = adapter.propose(session, input());
            future.cancel(true);
            writer.flushNow().join();
        }

        List<LogRecord> records = plannerRecords(root);
        assertEquals(
                List.of("start", "given up"), dispositions(records), "start then exactly one terminal: " + records);
        LogRecord start = records.get(0);
        LogRecord terminal = records.get(1);
        assertEquals("planner.attempt", start.event());
        assertEquals("planner.attempt", terminal.event());
        assertEquals("CANCELLED", terminal.data().get("failure"));
        assertEquals(start.data().get("request"), terminal.data().get("request"), "both rows name one consultation");
        assertTrue(start.data().get("promptChars").compareTo("0") > 0, "the start reports the prompt size: " + start);
        assertTrue(start.data().containsKey("deadlineMs"), "the start reports its deadline");
    }

    private static List<LogRecord> plannerRecords(Path root) throws IOException {
        List<Path> files = jsonl(root);
        assertTrue(!files.isEmpty(), "the writer produced a JSONL file");
        return Files.readAllLines(files.getFirst(), StandardCharsets.UTF_8).stream()
                .map(LogJson::decode)
                .flatMap(Optional::stream)
                .filter(record -> "planner.attempt".equals(record.event()))
                .toList();
    }

    private static List<String> dispositions(List<LogRecord> records) {
        return records.stream().map(record -> record.data().get("disposition")).toList();
    }

    @Test
    void aTruncatedReplyIsBoundedAndTheMenuRingStaysBounded(@TempDir Path root) throws IOException {
        LogSettings settings = settings();
        DebugService debug = new DebugService(redactor(), () -> NOW, () -> settings, null);
        AgentGatewayFactory gateways = new AgentGatewayFactory();
        PlannerAdapter adapter =
                new PlannerAdapter(INLINE, debug, gateways, ServerConfig::new, () -> ServerSettings.DEFAULTS);
        String reply = "{\"steps\":[" + SECRET + "," + "y".repeat(900) + "]";
        CompanionSession session = session(new ConstantGateway(new LlmResponse(
                reply, List.of(), StopReason.MAX_TOKENS, new dev.friendai.agent.llm.model.Usage(1, 1))));

        int rounds = DebugService.LOG_CAPACITY + 20;
        for (int i = 0; i < rounds; i++) {
            adapter.propose(session, input()).handle((proposal, error) -> null).join();
        }

        var entries = debug.logOf(OWNER).after(0, DebugService.LOG_CAPACITY + 50);
        assertEquals(DebugService.LOG_CAPACITY, entries.size(), "the menu ring stays at its capacity");
        assertTrue(
                entries.stream().allMatch(entry -> entry.kind() == dev.friendai.foundation.diagnostics.LogKind.PLANNER),
                "planner attempts reach the menu ring as planner rows");
        assertTrue(
                entries.stream().anyMatch(entry -> entry.text().contains("reply was cut at the output token limit")),
                "the failure detail stays readable in the ring: "
                        + entries.getLast().text());
        for (var entry : entries) {
            assertFalse(entry.text().contains(SECRET), "the ring must not show the secret: " + entry.text());
            assertTrue(entry.text().length() <= DebugService.LOG_TEXT_CHARS);
        }
    }
}
