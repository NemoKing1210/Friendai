package dev.friendai.llm.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.RequestAttempt;
import dev.friendai.agent.llm.RequestTelemetry;
import dev.friendai.agent.llm.model.LlmErrorKind;
import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.testutil.MockHttpServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HttpTransportTest {
    private MockHttpServer server;
    private HttpTransport transport;

    @BeforeEach
    void setUp() {
        server = new MockHttpServer();
        transport = new HttpTransport(HttpClient.newHttpClient(), Duration.ofSeconds(5), 2, Duration.ofMillis(1));
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private URI uri() {
        return server.baseUri().resolve("/x");
    }

    private static LlmException failure(CompletableFuture<?> f) {
        try {
            f.get();
            throw new AssertionError("expected failure");
        } catch (ExecutionException e) {
            return (LlmException) e.getCause();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JsonObject body(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    void postsJsonAndParsesResponse() throws Exception {
        server.enqueue(200, "{\"ok\":true}");
        JsonObject result =
                transport.postJson(uri(), Map.of(), body("{\"a\":1}")).get();
        assertTrue(result.get("ok").getAsBoolean());
        MockHttpServer.RecordedRequest r = server.requests().get(0);
        assertEquals("{\"a\":1}", r.body());
        assertEquals("application/json", r.header("Content-Type"));
    }

    @Test
    void reportsEachAttemptWithoutBodiesOrHeaders() throws Exception {
        server.enqueue(429, "{\"error\":\"SECRET-BODY\"}");
        server.enqueue(500, "{\"error\":\"SECRET-BODY\"}");
        server.enqueue(200, "{\"ok\":true}");
        List<RequestAttempt> attempts = new ArrayList<>();
        RequestTelemetry telemetry = new RequestTelemetry(7L, 3L, 1, attempts::add);

        JsonObject result = transport
                .postJson(
                        uri(), Map.of("Authorization", "Bearer SECRET-KEY"), body("{\"a\":\"SECRET-BODY\"}"), telemetry)
                .get();

        assertTrue(result.get("ok").getAsBoolean());
        assertEquals(
                List.of("start", "retry", "start", "retry", "start", "finish"),
                attempts.stream().map(RequestAttempt::stage).toList());
        assertEquals(
                List.of(1, 1, 2, 2, 3, 3),
                attempts.stream().map(RequestAttempt::attempt).toList());
        assertEquals(429, attempts.get(1).status());
        assertEquals(500, attempts.get(3).status());
        assertEquals(200, attempts.get(5).status());
        assertTrue(attempts.get(1).backoffMs() > 0L);
        assertTrue(attempts.get(0).payloadBytes() > 0L);
        assertFalse(attempts.toString().contains("SECRET"));
    }

    @Test
    void maps401ToAuth() {
        server.enqueue(401, "{}");
        LlmException e = failure(transport.postJson(uri(), Map.of(), body("{}")));
        assertEquals(LlmErrorKind.AUTH, e.kind());
        assertEquals(401, e.httpStatus());
    }

    @Test
    void maps429ToRateLimit() {
        for (int i = 0; i < 3; i++) {
            server.enqueue(429, "{}");
        }
        LlmException e = failure(transport.postJson(uri(), Map.of(), body("{}")));
        assertEquals(LlmErrorKind.RATE_LIMIT, e.kind());
        assertEquals(429, e.httpStatus());
    }

    @Test
    void maps400ToBadRequest() {
        server.enqueue(400, "{\"error\":{\"message\":\"bad model\"}}");
        LlmException e = failure(transport.postJson(uri(), Map.of(), body("{}")));
        assertEquals(LlmErrorKind.BAD_REQUEST, e.kind());
        assertEquals(400, e.httpStatus());
        assertTrue(e.getMessage().contains("bad model"));
    }

    @Test
    void maps503ToServer() {
        for (int i = 0; i < 3; i++) {
            server.enqueue(503, "{}");
        }
        LlmException e = failure(transport.postJson(uri(), Map.of(), body("{}")));
        assertEquals(LlmErrorKind.SERVER, e.kind());
        assertEquals(503, e.httpStatus());
    }

    @Test
    void retriesServerErrorsThenSucceeds() throws Exception {
        server.enqueue(503, "{}");
        server.enqueue(503, "{}");
        server.enqueue(200, "{\"ok\":true}");
        JsonObject result = transport.postJson(uri(), Map.of(), body("{}")).get();
        assertTrue(result.get("ok").getAsBoolean());
        assertEquals(3, server.requests().size());
    }

    @Test
    void doesNotRetryAuth() {
        server.enqueue(401, "{}");
        server.enqueue(200, "{\"ok\":true}");
        LlmException e = failure(transport.postJson(uri(), Map.of(), body("{}")));
        assertEquals(LlmErrorKind.AUTH, e.kind());
        assertEquals(1, server.requests().size());
    }

    @Test
    void invalidJsonIsParse() {
        server.enqueue(200, "not json");
        LlmException e = failure(transport.postJson(uri(), Map.of(), body("{}")));
        assertEquals(LlmErrorKind.PARSE, e.kind());
    }

    @Test
    void errorMessageNeverContainsApiKey() {
        server.enqueue(401, "{\"error\":{\"message\":\"Incorrect API key provided: sk-secret-123456\"}}");
        LlmException e =
                failure(transport.postJson(uri(), Map.of("Authorization", "Bearer sk-secret-123456"), body("{}")));
        assertFalse(e.getMessage().contains("sk-secret-123456"));
        assertTrue(e.getMessage().contains("401"));
    }

    @Test
    void utf8RoundTrip() throws Exception {
        server.enqueue(200, "{\"ok\":true}");
        transport.postJson(uri(), Map.of(), body("{\"t\":\"Привет\"}")).get();
        assertEquals("Привет", body(server.requests().get(0).body()).get("t").getAsString());
    }

    // A stopped turn cancels the request's future. Nothing the exchange already set in motion may run afterwards.

    @Test
    void cancellingTheRequestCancelsTheExchangeInFlight() {
        // A retryable failure, so an exchange that outlives its cancellation would try again after it.
        server.enqueueDelayed(503, "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8), 600);
        server.enqueue(200, "{\"ok\":true}");
        CompletableFuture<JsonObject> request = transport.postJson(uri(), Map.of(), body("{}"));

        // The attempt is in flight when the owner stops: its failure must not start a second one.
        awaitRequests(1);
        assertTrue(request.cancel(true));
        sleep(1200);

        assertTrue(request.isCancelled());
        assertEquals(1, server.requests().size(), "a cancelled exchange never retries");
    }

    @Test
    void cancellingDuringTheBackoffSendsNoRetry() {
        server.enqueue(503, "{}");
        server.enqueue(200, "{\"ok\":true}");
        HttpTransport slowRetry =
                new HttpTransport(HttpClient.newHttpClient(), Duration.ofSeconds(5), 2, Duration.ofMillis(1500));
        CompletableFuture<JsonObject> request = slowRetry.postJson(uri(), Map.of(), body("{}"));

        // The first attempt fails at once and the transport is now waiting out its backoff.
        awaitRequests(1);
        request.cancel(true);
        sleep(1800);

        assertEquals(1, server.requests().size(), "a cancelled exchange starts no further attempt");
    }

    @Test
    void oneBudgetBoundsEveryAttemptOfTheExchange() {
        for (int i = 0; i < 4; i++) {
            server.enqueueDelayed(503, "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8), 300);
        }
        HttpTransport budgeted = new HttpTransport(
                HttpClient.newHttpClient(), Duration.ofSeconds(5), 8, Duration.ofMillis(60), Duration.ofMillis(500));
        long started = System.nanoTime();

        LlmException e = failure(budgeted.postJson(uri(), Map.of(), body("{}")));

        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        // The attempt that overlaps the deadline fails as a timeout; the budget, not the retry count, ends it.
        assertEquals(LlmErrorKind.TIMEOUT, e.kind());
        assertTrue(
                server.requests().size() < 5,
                "the budget ends the exchange before every retry: "
                        + server.requests().size());
        assertTrue(elapsedMs < 3000, "the whole exchange keeps one budget, spent in " + elapsedMs + " ms");
    }

    @Test
    void anExplicitDeadlineCapsTheFallbackRequest() {
        server.enqueueDelayed(200, "{\"ok\":true}".getBytes(java.nio.charset.StandardCharsets.UTF_8), 2_000);
        long started = System.nanoTime();
        CompletableFuture<JsonObject> request = transport.postJson(
                uri(),
                Map.of(),
                body("{}"),
                RequestTelemetry.NONE,
                System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(250));

        LlmException e = failure(request);

        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        assertEquals(LlmErrorKind.TIMEOUT, e.kind());
        assertTrue(elapsedMs < 1_500, "the explicit deadline capped the request in " + elapsedMs + " ms");
    }

    @Test
    void retryAfterBeyondTheBudgetSkipsTheRetry() {
        server.enqueue(429, "{}", Map.of("Retry-After", "30"));
        server.enqueue(200, "{\"ok\":true}");
        long started = System.nanoTime();

        LlmException e = failure(transport.postJson(uri(), Map.of(), body("{}")));

        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        assertEquals(LlmErrorKind.RATE_LIMIT, e.kind());
        assertEquals(1, server.requests().size(), "Retry-After larger than the budget sends no retry");
        assertTrue(elapsedMs < 1_000, "the refusal was immediate in " + elapsedMs + " ms");
    }

    @Test
    void retryAfterAndRateLimitHeadersParseToDelays() {
        java.net.http.HttpHeaders seconds =
                java.net.http.HttpHeaders.of(Map.of("Retry-After", List.of("30")), (a, b) -> true);
        assertEquals(30_000L, HttpTransport.retryAfterMillis(seconds, 0L));
        java.net.http.HttpHeaders delta =
                java.net.http.HttpHeaders.of(Map.of("x-ratelimit-reset", List.of("2.5s")), (a, b) -> true);
        assertEquals(2_500L, HttpTransport.retryAfterMillis(delta, 0L));
        java.net.http.HttpHeaders epoch =
                java.net.http.HttpHeaders.of(Map.of("x-ratelimit-reset", List.of("1700000030")), (a, b) -> true);
        assertEquals(
                30_000L,
                HttpTransport.retryAfterMillis(epoch, 1_700_000_000_000L),
                "epoch seconds become a wait from the current time");
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void awaitRequests(int count) {
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (server.requests().size() < count && System.nanoTime() < limit) {
            sleep(10);
        }
    }

    @Test
    void getJsonReadsResponse() throws Exception {
        server.enqueue(200, "{\"data\":[]}");
        JsonObject result = transport.getJson(uri(), Map.of("x-api-key", "k")).get();
        assertTrue(result.has("data"));
        assertEquals("GET", server.requests().get(0).method());
        assertEquals("k", server.requests().get(0).header("x-api-key"));
    }
}
