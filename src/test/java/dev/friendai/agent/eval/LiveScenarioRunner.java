package dev.friendai.agent.eval;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.friendai.agent.llm.provider.ProviderRegistry;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.llm.LlmClient;
import dev.friendai.llm.http.HttpTransport;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Runs the scenarios against a real provider and writes {@code build/eval/<timestamp>.md}. Opt in with
 * {@code -Dfriendai.live=true -Dfriendai.live.config=<path to friendai-server.json>}. The tools are the test fake,
 * so the report measures requests per scenario and what the model says, not real world actions.
 */
class LiveScenarioRunner {
    @Test
    @DisabledIfSystemProperty(named = "friendai.live", matches = "true")
    void liveRunnerIsSkippedByDefault() {
        assertFalse(Boolean.getBoolean("friendai.live"), "the live runner must not be enabled in a normal build");
    }

    @Test
    @EnabledIfSystemProperty(named = "friendai.live", matches = "true")
    void runAgainstTheConfiguredProvider() throws IOException {
        String configPath = System.getProperty("friendai.live.config");
        assertTrue(configPath != null && !configPath.isBlank(), "pass -Dfriendai.live.config=<server config>");
        Gson gson = new Gson();
        ServerConfig config =
                gson.fromJson(Files.readString(Path.of(configPath), StandardCharsets.UTF_8), ServerConfig.class);
        HttpTransport transport = new HttpTransport(
                HttpClient.newHttpClient(),
                Duration.ofSeconds(config.brain.requestTimeoutSec),
                2,
                Duration.ofMillis(500));
        var profile = config.toLlmProfile(System::getenv);
        LlmGateway live = new LlmClient(ProviderRegistry.withBuiltins(transport), profile);
        var redact = dev.friendai.foundation.diagnostics.SecretRedactor.of(
                () -> java.util.Collections.singletonList(profile.apiKey()));

        List<Scenario> scenarios = ScenarioResources.loadAll();
        int samples = Integer.getInteger("friendai.live.samples", 1);
        assertTrue(samples >= 1 && samples <= 20, "friendai.live.samples must be between 1 and 20");
        List<EvaluationMetrics.ScenarioRow> rows = new ArrayList<>();
        List<String> report = new ArrayList<>();
        report.add("# Live evaluation " + LocalDateTime.now());
        report.add("");
        report.add("Wall-clock provider responses, fake world tools. No audio or world completion measured.");
        report.add("| scenario | samples | passed | first reply p50 / p95 (ms) | first action p50 / p95 (ms) |");
        report.add("|---|---:|---:|---|---|");
        for (Scenario scenario : scenarios) {
            if (scenario.stopAfterFirstRequest() || scenario.followUpPlayerSays() != null) {
                report.add("| " + scenario.name() + " | 0 | skipped: needs concurrent real-server delivery | - | - |");
                continue;
            }
            List<ScenarioRunner.Result> measured = new ArrayList<>();
            for (int sample = 0; sample < samples; sample++) {
                measured.add(ScenarioRunner.run(scenario, live, Duration.ofSeconds(config.brain.requestTimeoutSec)));
            }
            EvaluationMetrics.ScenarioRow row = EvaluationMetrics.ScenarioRow.of(scenario, measured);
            rows.add(row);
            long passed =
                    measured.stream().filter(ScenarioRunner.Result::passed).count();
            report.add("| " + scenario.name() + " | " + samples + " | " + passed + " | "
                    + percentiles(row.firstReplyMs()) + " | " + percentiles(row.firstActionMs()) + " |");
        }
        Path out = Path.of("build/eval");
        Files.createDirectories(out);
        String name = "headless-live-"
                + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now());
        Files.write(out.resolve(name + ".md"), report);
        Files.writeString(
                out.resolve(name + ".json"),
                new GsonBuilder()
                        .serializeNulls()
                        .setPrettyPrinting()
                        .create()
                        .toJson(Map.of(
                                "format",
                                EvaluationMetrics.FORMAT,
                                "mode",
                                "live-provider-wall-ms-fake-tools",
                                "revision",
                                System.getProperty("eval.revision", "working-tree"),
                                "java",
                                System.getProperty("java.version"),
                                "os",
                                System.getProperty("os.name") + " " + System.getProperty("os.arch"),
                                "provider",
                                redact.apply(java.util.Objects.toString(profile.provider(), "unknown")),
                                "model",
                                redact.apply(java.util.Objects.toString(profile.model(), "unknown")),
                                "reasoning",
                                profile.reasoningEffort().name(),
                                "scenarios",
                                rows)));
    }

    private static String percentiles(EvaluationMetrics.Distribution measurement) {
        return measurement.p50() + " / " + measurement.p95() + " (" + measurement.observed() + " observed)";
    }
}
