package dev.friendai.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalStatus;
import dev.friendai.agent.llm.JsonHttpTransport;
import dev.friendai.agent.llm.ReasoningPolicy;
import dev.friendai.agent.llm.RequestAttempt;
import dev.friendai.agent.llm.RequestTelemetry;
import dev.friendai.agent.llm.model.LlmErrorKind;
import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.provider.LlmProfile;
import dev.friendai.agent.llm.provider.ProviderPreferences;
import dev.friendai.agent.llm.provider.ProviderRegistry;
import dev.friendai.agent.plan.LlmPlanner;
import dev.friendai.agent.plan.PlanFailure;
import dev.friendai.agent.plan.PlannerException;
import dev.friendai.agent.plan.PlannerInput;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolExecutor;
import dev.friendai.execution.tool.ToolRegistry;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.llm.http.HttpTransport;
import dev.friendai.testutil.MockHttpServer;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LlmClientTest {
    private MockHttpServer server;
    private LlmClient client;

    @BeforeEach
    void setUp() {
        server = new MockHttpServer();
        client = client(0);
    }

    private LlmClient client(int retries) {
        HttpClient http =
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        ProviderRegistry registry = ProviderRegistry.withBuiltins(
                new HttpTransport(http, Duration.ofSeconds(5), retries, Duration.ofMillis(100)));
        return new LlmClient(registry, new LlmProfile("openai_compat", "m1", "k", server.baseUrl(), null, 0.7, 512));
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void aProfileContextOverrideWinsOverTheModelTable() {
        HttpClient http = HttpClient.newHttpClient();
        ProviderRegistry registry = ProviderRegistry.withBuiltins(
                new HttpTransport(http, Duration.ofSeconds(5), 0, Duration.ofMillis(100)));
        LlmClient table = new LlmClient(
                registry,
                new LlmProfile("openrouter", "anthropic/claude-sonnet-4", "k", server.baseUrl(), null, 0.7, 512));
        assertEquals(200_000, table.contextTokens(), "the model family table sizes a namespaced model");
        LlmClient overridden = new LlmClient(
                registry,
                new LlmProfile("openai_compat", "custom-model", "k", server.baseUrl(), null, 0.7, 512, 4_096));
        assertEquals(4_096, overridden.contextTokens());
    }

    @Test
    void completeBuildsRequestFromProfile() throws Exception {
        server.enqueue(200, "{\"choices\":[{\"message\":{\"content\":\"hi\"},\"finish_reason\":\"stop\"}]}");
        assertEquals(
                "hi",
                client.complete("SYS", List.of(Message.user("yo")), List.of())
                        .get()
                        .text());
        JsonObject body =
                JsonParser.parseString(server.requests().get(0).body()).getAsJsonObject();
        assertEquals("m1", body.get("model").getAsString());
        assertEquals(512, body.get("max_tokens").getAsInt());
        assertEquals(0.7, body.get("temperature").getAsDouble(), 1e-9);
    }

    @Test
    void completeJsonEnablesJsonModeAndMultipliesOutputLimitSafely() throws Exception {
        server.enqueue(200, "{\"choices\":[{\"message\":{\"content\":\"{}\"},\"finish_reason\":\"stop\"}]}");
        client.completeJson("SYS", List.of(Message.user("plan")), 3).get();
        JsonObject body =
                JsonParser.parseString(server.requests().get(0).body()).getAsJsonObject();
        assertEquals(1536, body.get("max_tokens").getAsInt());
        assertEquals(
                "json_object",
                body.getAsJsonObject("response_format").get("type").getAsString());
    }

    @Test
    void completeJsonSaturatesOutputLimitInsteadOfOverflowing() throws Exception {
        server.enqueue(200, "{\"choices\":[{\"message\":{\"content\":\"{}\"},\"finish_reason\":\"stop\"}]}");
        client.completeJson("SYS", List.of(Message.user("plan")), Integer.MAX_VALUE)
                .get();
        JsonObject body =
                JsonParser.parseString(server.requests().get(0).body()).getAsJsonObject();
        assertEquals(Integer.MAX_VALUE, body.get("max_tokens").getAsInt());
    }

    @Test
    void completeJsonExplicitCeilingLowersTheProfileReplyRoom() throws Exception {
        server.enqueue(200, "{\"choices\":[{\"message\":{\"content\":\"{}\"},\"finish_reason\":\"stop\"}]}");
        client.completeJson("SYS", List.of(Message.user("plan")), 1, 100, dev.friendai.agent.llm.RequestTelemetry.NONE)
                .get();
        JsonObject body =
                JsonParser.parseString(server.requests().get(0).body()).getAsJsonObject();
        assertEquals(100, body.get("max_tokens").getAsInt(), "the explicit planner ceiling caps the provider room");
    }

    @Test
    void testConnectionReportsToolCalling() throws Exception {
        server.enqueue(200, """
                {"choices":[{"message":{"content":null,"tool_calls":[
                  {"id":"c","type":"function","function":{"name":"ping","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""");
        assertEquals(
                UserMessage.of("friendai.config.test.ok_tools"),
                client.testConnection().get());
    }

    @Test
    void testConnectionReportsText() throws Exception {
        server.enqueue(200, "{\"choices\":[{\"message\":{\"content\":\"pong\"},\"finish_reason\":\"stop\"}]}");
        assertEquals(
                UserMessage.of("friendai.config.test.ok_text"),
                client.testConnection().get());
    }

    @Test
    void testConnectionReportsError() {
        server.enqueue(401, "{}");
        ExecutionException e = org.junit.jupiter.api.Assertions.assertThrows(
                ExecutionException.class, () -> client.testConnection().get());
        assertEquals(LlmErrorKind.AUTH, ((LlmException) e.getCause()).kind());
    }

    @Test
    void plannerDeadlineAbortsTheOldHttpResponseWithoutARetry() throws Exception {
        var abandoned = slowResponse(200);
        LlmPlanner planner = new LlmPlanner(() -> client, text -> text, 1, 12, 8192, 49152);

        ExecutionException error = assertThrows(
                ExecutionException.class, () -> planner.propose(plannerInput()).get(5, TimeUnit.SECONDS));

        PlanFailure failure = ((PlannerException) error.getCause()).failure();
        assertEquals(PlanFailure.Code.TIMEOUT, failure.code());
        assertAborted(abandoned);
        assertEquals(1, server.requests().size(), "the whole deadline is spent, so the request is not sent again");
    }

    @Test
    void stoppingThePlannerAbortsTheActiveHttpRetryAndSendsNoFurtherAttempt() throws Exception {
        server.enqueue(503, "{}");
        var activeRetry = slowResponse(503);
        server.enqueue(503, "{}");
        LlmClient retryingClient = client(2);
        LlmPlanner planner = new LlmPlanner(() -> retryingClient, text -> text, 7, 12, 8192, 49152);
        var proposal = planner.propose(plannerInput());
        assertTrue(awaitRequests(2, Duration.ofSeconds(3)), "the retry must reach the provider before stop");

        assertTrue(proposal.cancel(true));

        assertAborted(activeRetry);
        assertFalse(awaitRequests(3, Duration.ofMillis(500)), "a stopped planner sends no further request");
    }

    private LlmClient reasoningClient(String provider, String model, ReasoningPolicy.Effort effort, int maxTokens) {
        HttpClient http =
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        ProviderRegistry registry = ProviderRegistry.withBuiltins(
                new HttpTransport(http, Duration.ofSeconds(5), 0, Duration.ofMillis(100)));
        return new LlmClient(
                registry, new LlmProfile(provider, model, "k", server.baseUrl(), null, 0.7, maxTokens, 0, effort));
    }

    private JsonObject requestBody(int index) {
        return JsonParser.parseString(server.requests().get(index).body()).getAsJsonObject();
    }

    private static String textReply(String text) {
        return "{\"choices\":[{\"message\":{\"content\":\"" + text + "\"},\"finish_reason\":\"stop\"}]}";
    }

    private static final String EMPTY_REPLY =
            "{\"choices\":[{\"message\":{\"content\":\"\"},\"finish_reason\":\"stop\"}]}";
    private static final String TRUNCATED_REPLY =
            "{\"choices\":[{\"message\":{\"content\":\"half\"},\"finish_reason\":\"length\"}]}";
    private static final String REASONING_REJECTION =
            "{\"error\":{\"code\":\"unsupported_parameter\",\"message\":\"Unknown parameter: reasoning_effort\"}}";

    @Test
    void completeSendsTheProfileReasoningEffortAndOpenRouterMapping() throws Exception {
        server.enqueue(200, textReply("hi"));
        assertEquals(
                "hi",
                reasoningClient("openai_compat", "m1", ReasoningPolicy.Effort.HIGH, 512)
                        .complete("SYS", List.of(Message.user("yo")), List.of())
                        .get()
                        .text());
        JsonObject plain = requestBody(0);
        assertEquals("high", plain.get("reasoning_effort").getAsString());
        assertFalse(plain.has("reasoning"));

        server.enqueue(200, textReply("ok"));
        assertEquals(
                "ok",
                reasoningClient("openrouter", "anthropic/claude-sonnet-4", ReasoningPolicy.Effort.LOW, 512)
                        .complete("SYS", List.of(Message.user("yo")), List.of())
                        .get()
                        .text());
        JsonObject openrouter = requestBody(1);
        assertEquals(
                "low", openrouter.getAsJsonObject("reasoning").get("effort").getAsString());
        assertFalse(openrouter.has("reasoning_effort"));

        server.enqueue(200, textReply("plain"));
        reasoningClient("openai_compat", "m1", ReasoningPolicy.Effort.OFF, 512)
                .complete("SYS", List.of(Message.user("yo")), List.of())
                .get();
        JsonObject off = requestBody(2);
        assertFalse(off.has("reasoning_effort"));
        assertFalse(off.has("reasoning"));
    }

    @Test
    void aTypedReasoningRejectionRetriesOnceWithoutTheField() throws Exception {
        server.enqueue(400, REASONING_REJECTION);
        server.enqueue(200, textReply("recovered"));
        LlmResponse reply = reasoningClient("openai_compat", "m1", ReasoningPolicy.Effort.HIGH, 512)
                .complete("SYS", List.of(Message.user("yo")), List.of())
                .get();
        assertEquals("recovered", reply.text());
        assertEquals(2, server.requests().size());
        assertTrue(requestBody(0).has("reasoning_effort"));
        assertFalse(requestBody(1).has("reasoning_effort"));
    }

    @Test
    void reasoningFallbackIsBoundedAndOtherBadRequestsAreNotRetried() {
        server.enqueue(400, REASONING_REJECTION);
        server.enqueue(400, REASONING_REJECTION);
        ExecutionException repeated = assertThrows(
                ExecutionException.class,
                () -> reasoningClient("openai_compat", "m1", ReasoningPolicy.Effort.HIGH, 512)
                        .complete("SYS", List.of(Message.user("yo")), List.of())
                        .get());
        assertEquals(LlmErrorKind.BAD_REQUEST, ((LlmException) repeated.getCause()).kind());
        assertEquals(2, server.requests().size(), "reasoning fallback retries at most once");

        server.enqueue(
                400, "{\"error\":{\"code\":\"invalid_request_error\",\"message\":\"temperature is out of range\"}}");
        ExecutionException unrelated = assertThrows(
                ExecutionException.class,
                () -> reasoningClient("openai_compat", "m1", ReasoningPolicy.Effort.HIGH, 512)
                        .complete("SYS", List.of(Message.user("yo")), List.of())
                        .get());
        assertEquals(LlmErrorKind.BAD_REQUEST, ((LlmException) unrelated.getCause()).kind());
        assertEquals(3, server.requests().size(), "an unrelated bad request is not retried by the reasoning policy");
    }

    @Test
    void anEmptyOrTruncatedReplyRetriesOnceWithALargerBoundedTokenBudget() throws Exception {
        server.enqueue(200, EMPTY_REPLY);
        server.enqueue(200, textReply("second"));
        assertEquals(
                "second",
                client.complete("SYS", List.of(Message.user("yo")), List.of())
                        .get()
                        .text());
        assertEquals(2, server.requests().size());
        assertEquals(512, requestBody(0).get("max_tokens").getAsInt());
        assertEquals(1024, requestBody(1).get("max_tokens").getAsInt());

        server.enqueue(200, TRUNCATED_REPLY);
        server.enqueue(200, textReply("full"));
        assertEquals(
                "full",
                reasoningClient("openai_compat", "m1", ReasoningPolicy.Effort.OFF, 12000)
                        .complete("SYS", List.of(Message.user("yo")), List.of())
                        .get()
                        .text());
        assertEquals(12000, requestBody(2).get("max_tokens").getAsInt());
        assertEquals(
                ReasoningPolicy.MAX_TOKEN_CAP, requestBody(3).get("max_tokens").getAsInt());

        server.enqueue(200, EMPTY_REPLY);
        server.enqueue(200, EMPTY_REPLY);
        LlmResponse stillEmpty =
                client.complete("SYS", List.of(Message.user("yo")), List.of()).get();
        assertEquals("", stillEmpty.text());
        assertEquals(6, server.requests().size(), "never more than two attempts for the turn");
    }

    @Test
    void cancellingARequestPreventsTheEmptyReplyRetry() {
        CompletableFuture<JsonObject> pending = new CompletableFuture<>();
        AtomicInteger calls = new AtomicInteger();
        JsonHttpTransport fake = new JsonHttpTransport() {
            @Override
            public CompletableFuture<JsonObject> postJson(
                    URI uri, java.util.Map<String, String> headers, JsonObject body) {
                calls.incrementAndGet();
                return pending;
            }

            @Override
            public CompletableFuture<JsonObject> getJson(URI uri, java.util.Map<String, String> headers) {
                return CompletableFuture.failedFuture(new UnsupportedOperationException());
            }
        };
        LlmClient fakeClient = new LlmClient(
                ProviderRegistry.withBuiltins(fake),
                new LlmProfile("openai_compat", "m1", "k", "http://127.0.0.1:1", null, 0.7, 512));
        CompletableFuture<LlmResponse> reply = fakeClient.complete("SYS", List.of(Message.user("yo")), List.of());
        assertEquals(1, calls.get());
        assertTrue(reply.cancel(true));
        assertTrue(pending.isCancelled(), "cancelling the caller cancels the active exchange");
        assertEquals(1, calls.get(), "a cancelled request never starts the retry");
    }

    private CompletableFuture<Void> slowResponse(int status) {
        return server.enqueueStreamDelayed(status, Collections.nCopies(32, " ".repeat(8192)), 100);
    }

    private static void assertAborted(CompletableFuture<Void> response) {
        var failure = assertThrows(ExecutionException.class, () -> response.get(5, TimeUnit.SECONDS));
        assertInstanceOf(IOException.class, failure.getCause(), "the provider must observe the closed exchange");
    }

    private boolean awaitRequests(int count, Duration window) throws InterruptedException {
        long deadline = System.nanoTime() + window.toNanos();
        while (server.requests().size() < count && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        return server.requests().size() >= count;
    }

    private static PlannerInput plannerInput() {
        Goal goal = new Goal(1, "hop", List.of(), GoalStatus.ACTIVE, 0, 0, List.of(), 0, false);
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", new JsonObject());
        return new PlannerInput(
                goal, "", "", "", Optional.empty(), List.of(), "", Map.of("jump", schema), Set.of("jump"));
    }

    private static final String TOOL_REJECTION =
            "{\"error\":{\"code\":\"unsupported_parameter\",\"message\":\"tools is not supported\"}}";

    private static String jsonContentReply(String content) {
        JsonObject message = new JsonObject();
        message.addProperty("content", content);
        JsonObject choice = new JsonObject();
        choice.add("message", message);
        choice.addProperty("finish_reason", "stop");
        JsonArray choices = new JsonArray();
        choices.add(choice);
        JsonObject root = new JsonObject();
        root.add("choices", choices);
        return root.toString();
    }

    private static ToolSpec spec(String name) {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", new JsonObject());
        return new ToolSpec(name, name, schema);
    }

    private static Tool<Object> tool(String name, AtomicInteger count) {
        return new Tool<>() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return name;
            }

            @Override
            public JsonObject schema() {
                return spec(name).parametersSchema();
            }

            @Override
            public ToolResult execute(Object ctx, JsonObject args) {
                count.incrementAndGet();
                return ToolResult.ok("ok");
            }
        };
    }

    @Test
    void toolUnsupportedRefusalRetriesOnceWithJsonReplyAndOrderedCalls() throws Exception {
        server.enqueue(400, TOOL_REJECTION);
        server.enqueue(
                200,
                jsonContentReply("{\"reply\":\"on it\",\"steps\":[{\"tool\":\"stay\",\"args\":{}},"
                        + "{\"tool\":\"mine_blocks\",\"args\":{\"count\":2}}]}"));
        List<ToolSpec> tools = List.of(spec("stay"), spec("mine_blocks"));
        List<RequestAttempt> attempts = new java.util.ArrayList<>();
        RequestTelemetry telemetry = new RequestTelemetry(1L, 1L, 1, attempts::add);
        LlmResponse reply = client.complete("SYS", List.of(Message.user("go")), tools, telemetry)
                .get();
        assertEquals("on it", reply.text());
        assertEquals(StopReason.TOOL_USE, reply.stopReason());
        assertEquals(
                List.of("stay", "mine_blocks"),
                reply.toolCalls().stream().map(ToolCall::name).toList());
        assertEquals(2, reply.toolCalls().get(1).arguments().get("count").getAsInt());
        assertEquals(2, server.requests().size(), "exactly one fallback request");
        JsonObject first = requestBody(0);
        JsonObject second = requestBody(1);
        assertTrue(first.has("tools"));
        assertFalse(second.has("tools"), "the fallback wire body omits tools");
        assertEquals(
                "json_object",
                second.getAsJsonObject("response_format").get("type").getAsString());
        assertTrue(
                second.getAsJsonArray("messages")
                        .get(0)
                        .getAsJsonObject()
                        .get("content")
                        .getAsString()
                        .contains("Tool calling is unavailable"),
                "the fallback system prompt carries the compact JSON instruction");
        assertTrue(
                attempts.stream().anyMatch(a -> RequestAttempt.TOOL_FALLBACK.equals(a.stage())),
                "the fallback emits a redacted telemetry event: " + attempts);

        AtomicInteger stay = new AtomicInteger();
        AtomicInteger mine = new AtomicInteger();
        ToolRegistry<Object> registry = new ToolRegistry<>();
        registry.register(tool("stay", stay));
        registry.register(tool("mine_blocks", mine));
        ToolExecutor executor = registry.bind(new Object());
        Caller caller = new Caller(UUID.randomUUID(), "owner", AccessLevel.OWNER);
        for (ToolCall call : reply.toolCalls()) {
            assertFalse(executor.execute(call, caller).error());
        }
        assertEquals(1, stay.get());
        assertEquals(1, mine.get());
    }

    @Test
    void toolFallbackIsBoundedAndNormalOrToollessRequestsDoNotRetry() throws Exception {
        server.enqueue(200, """
                {"choices":[{"message":{"content":null,"tool_calls":[
                  {"id":"c1","type":"function","function":{"name":"stay","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""");
        assertFalse(client.complete("SYS", List.of(Message.user("go")), List.of(spec("stay")))
                .get()
                .toolCalls()
                .isEmpty());
        assertEquals(1, server.requests().size(), "a normal tool response sends no fallback");

        server.enqueue(400, TOOL_REJECTION);
        server.enqueue(400, TOOL_REJECTION);
        ExecutionException repeated = assertThrows(
                ExecutionException.class,
                () -> client.complete("SYS", List.of(Message.user("go")), List.of(spec("stay")))
                        .get());
        assertEquals(LlmErrorKind.BAD_REQUEST, ((LlmException) repeated.getCause()).kind());
        assertEquals(3, server.requests().size(), "a second failure ends with the typed provider error");

        server.enqueue(400, TOOL_REJECTION);
        ExecutionException toolless = assertThrows(
                ExecutionException.class,
                () -> client.complete("SYS", List.of(Message.user("go")), List.of())
                        .get());
        assertEquals(LlmErrorKind.BAD_REQUEST, ((LlmException) toolless.getCause()).kind());
        assertEquals(4, server.requests().size(), "a tool-less request never retries");
    }

    @Test
    void malformedFallbackJsonUnofferedToolAndMalformedArgumentsBecomeErrorResults() throws Exception {
        List<ToolSpec> offered = List.of(spec("stay"));
        server.enqueue(400, TOOL_REJECTION);
        server.enqueue(200, jsonContentReply("not json"));
        LlmResponse malformed =
                client.complete("SYS", List.of(Message.user("go")), offered).get();
        assertEquals(1, malformed.toolCalls().size());
        assertEquals(ToolCall.UNNAMED, malformed.toolCalls().getFirst().name());

        server.enqueue(400, TOOL_REJECTION);
        server.enqueue(200, jsonContentReply("{\"reply\":\"\",\"steps\":[{\"tool\":\"mine_blocks\",\"args\":{}}]}"));
        LlmResponse unoffered =
                client.complete("SYS", List.of(Message.user("go")), offered).get();
        assertEquals("mine_blocks", unoffered.toolCalls().getFirst().name());

        server.enqueue(400, TOOL_REJECTION);
        server.enqueue(200, jsonContentReply("{\"reply\":\"\",\"steps\":[{\"tool\":\"stay\",\"args\":\"{bad\"}]}"));
        LlmResponse badArgs =
                client.complete("SYS", List.of(Message.user("go")), offered).get();
        assertEquals("stay", badArgs.toolCalls().getFirst().name());
        assertEquals(null, badArgs.toolCalls().getFirst().arguments());

        AtomicInteger stay = new AtomicInteger();
        ToolRegistry<Object> registry = new ToolRegistry<>();
        registry.register(tool("stay", stay));
        ToolExecutor executor = registry.bind(new Object());
        Caller caller = new Caller(UUID.randomUUID(), "owner", AccessLevel.OWNER);
        assertTrue(executor.execute(malformed.toolCalls().getFirst(), caller).error());
        assertTrue(executor.execute(unoffered.toolCalls().getFirst(), caller).error());
        assertTrue(executor.execute(badArgs.toolCalls().getFirst(), caller).error());
        assertEquals(0, stay.get(), "invalid fallback calls never execute the offered tool");
    }

    @Test
    void cancellingTheCallerDropsALateToolFallback() throws Exception {
        server.enqueue(400, TOOL_REJECTION);
        var late = slowResponse(200);
        CompletableFuture<LlmResponse> reply =
                client.complete("SYS", List.of(Message.user("go")), List.of(spec("stay")));
        assertTrue(awaitRequests(2, Duration.ofSeconds(3)), "the fallback request must reach the provider");
        assertTrue(reply.cancel(true));
        assertAborted(late);
        assertFalse(awaitRequests(3, Duration.ofMillis(500)), "a cancelled fallback sends no further request");
    }

    @Test
    void openRouterProviderPreferencesReachTheWireOnlyForOpenRouterProfiles() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        ProviderRegistry registry = ProviderRegistry.withBuiltins(
                new HttpTransport(http, Duration.ofSeconds(5), 0, Duration.ofMillis(100)));
        ProviderPreferences prefs = new ProviderPreferences(true, false, List.of("anthropic"), List.of("deepseek"));

        server.enqueue(200, "{\"choices\":[{\"message\":{\"content\":\"hi\"},\"finish_reason\":\"stop\"}]}");
        LlmClient openRouter = new LlmClient(
                registry,
                new LlmProfile(
                        "openrouter",
                        "anthropic/claude-sonnet-4",
                        "k",
                        server.baseUrl(),
                        null,
                        0.7,
                        512,
                        0,
                        ReasoningPolicy.Effort.OFF,
                        prefs));
        assertEquals(
                "hi",
                openRouter
                        .complete("SYS", List.of(Message.user("yo")), List.of())
                        .get()
                        .text());
        JsonObject body =
                JsonParser.parseString(server.requests().get(0).body()).getAsJsonObject();
        JsonObject provider = body.getAsJsonObject("provider");
        assertTrue(provider != null, "the OpenRouter body carries provider preferences: " + body);
        assertTrue(provider.get("require_parameters").getAsBoolean());
        assertFalse(provider.get("allow_fallbacks").getAsBoolean());
        assertEquals("anthropic", provider.getAsJsonArray("only").get(0).getAsString());
        assertEquals("deepseek", provider.getAsJsonArray("ignore").get(0).getAsString());

        server.enqueue(200, "{\"choices\":[{\"message\":{\"content\":\"hi\"},\"finish_reason\":\"stop\"}]}");
        LlmClient other = new LlmClient(
                registry,
                new LlmProfile(
                        "openai_compat",
                        "m1",
                        "k",
                        server.baseUrl(),
                        null,
                        0.7,
                        512,
                        0,
                        ReasoningPolicy.Effort.OFF,
                        prefs));
        other.complete("SYS", List.of(Message.user("yo")), List.of()).get();
        JsonObject otherBody =
                JsonParser.parseString(server.requests().get(1).body()).getAsJsonObject();
        assertFalse(
                otherBody.has("provider"), "a non-OpenRouter profile never sends provider preferences: " + otherBody);

        server.enqueue(200, "{\"choices\":[{\"message\":{\"content\":\"hi\"},\"finish_reason\":\"stop\"}]}");
        LlmClient unset = new LlmClient(
                registry,
                new LlmProfile("openrouter", "anthropic/claude-sonnet-4", "k", server.baseUrl(), null, 0.7, 512));
        unset.complete("SYS", List.of(Message.user("yo")), List.of()).get();
        JsonObject unsetBody =
                JsonParser.parseString(server.requests().get(2).body()).getAsJsonObject();
        assertFalse(unsetBody.has("provider"), "an unset preference leaves the body unchanged: " + unsetBody);
    }
}
