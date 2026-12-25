package dev.friendai.llm.http;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.JsonHttpTransport;
import dev.friendai.agent.llm.RequestAttempt;
import dev.friendai.agent.llm.RequestTelemetry;
import dev.friendai.agent.llm.model.LlmErrorKind;
import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.foundation.concurrent.CancelLink;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** JSON over HTTP with error mapping and retries. Never leaks API keys into exception messages. */
public final class HttpTransport implements JsonHttpTransport {
    private static final Pattern KEY_LIKE = Pattern.compile("(sk|key|AIza)[-_A-Za-z0-9]{6,}");
    private static final int MAX_MESSAGE_CHARS = 200;

    private final HttpClient client;
    private final Duration timeout;
    private final int maxRetries;
    private final Duration backoffBase;
    /** The whole exchange, retries and backoff included; a request never outlives it. */
    private final Duration exchangeBudget;

    public HttpTransport(HttpClient client, Duration timeout, int maxRetries, Duration backoffBase) {
        this(client, timeout, maxRetries, backoffBase, timeout);
    }

    public HttpTransport(
            HttpClient client, Duration timeout, int maxRetries, Duration backoffBase, Duration exchangeBudget) {
        if (exchangeBudget != null && (exchangeBudget.isZero() || exchangeBudget.isNegative())) {
            throw new IllegalArgumentException("the exchange budget must be positive");
        }
        this.client = client;
        this.timeout = timeout;
        this.maxRetries = maxRetries;
        this.backoffBase = backoffBase;
        this.exchangeBudget = exchangeBudget == null ? timeout : exchangeBudget;
    }

    public CompletableFuture<JsonObject> postJson(URI uri, Map<String, String> headers, JsonObject body) {
        return postJson(uri, headers, body, RequestTelemetry.NONE);
    }

    @Override
    public CompletableFuture<JsonObject> postJson(
            URI uri, Map<String, String> headers, JsonObject body, RequestTelemetry telemetry) {
        return postJson(uri, headers, body, telemetry, 0L);
    }

    @Override
    public CompletableFuture<JsonObject> postJson(
            URI uri, Map<String, String> headers, JsonObject body, RequestTelemetry telemetry, long deadlineNanos) {
        long now = System.nanoTime();
        long deadline = deadlineNanos > 0L ? deadlineNanos : now + windowNanos();
        if (deadline - now <= 0L) {
            return CompletableFuture.failedFuture(
                    new LlmException(LlmErrorKind.TIMEOUT, "the request deadline was already spent"));
        }
        HttpRequest.Builder b = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
        headers.forEach(b::header);
        long payloadBytes = body.toString().getBytes(StandardCharsets.UTF_8).length;
        return execute(b, secretsOf(headers), 0, telemetry, payloadBytes, deadline);
    }

    public CompletableFuture<JsonObject> getJson(URI uri, Map<String, String> headers) {
        return getJson(uri, headers, RequestTelemetry.NONE);
    }

    @Override
    public CompletableFuture<JsonObject> getJson(URI uri, Map<String, String> headers, RequestTelemetry telemetry) {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri).timeout(timeout).GET();
        headers.forEach(b::header);
        return execute(b, secretsOf(headers), 0, telemetry, 0L, System.nanoTime() + windowNanos());
    }

    /**
     * One exchange: the first request, then a retry for a retryable failure while the budget allows it. The returned
     * future is the caller's, so cancelling it cancels the attempt in flight, the backoff that follows it and every
     * later attempt: a stopped turn never costs another paid request.
     */
    private CompletableFuture<JsonObject> execute(
            HttpRequest.Builder builder,
            List<String> secrets,
            int attempt,
            RequestTelemetry telemetry,
            long payloadBytes,
            long deadline) {
        RequestTelemetry observation = telemetry == null ? RequestTelemetry.NONE : telemetry;
        long started = System.nanoTime();
        observation.accept(new RequestAttempt(attempt + 1, RequestAttempt.START, 0, "", -1L, 0L, payloadBytes));
        CompletableFuture<JsonObject> outcome = new CompletableFuture<>();
        // The provider does not stream here, so the reply arrives in one body; the timeout is what is left of the
        // budget, never a fresh one per attempt.
        long remainingMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(deadline - started));
        HttpRequest request = builder.timeout(Duration.ofMillis(remainingMs)).build();
        CompletableFuture<HttpResponse<InputStream>> exchange =
                client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());
        // Cancellation waits for a racing retry handoff to attach the new exchange before it returns.
        Object retryHandoff = new Object();
        java.util.concurrent.atomic.AtomicReference<InputStream> activeBody =
                new java.util.concurrent.atomic.AtomicReference<>();
        outcome.whenComplete((ignored, error) -> {
            if (outcome.isCancelled()) {
                synchronized (retryHandoff) {
                    exchange.cancel(true);
                }
                InputStream stream = activeBody.getAndSet(null);
                if (stream != null) closeQuietly(stream);
            }
        });
        exchange.whenComplete((response, error) -> {
            if (outcome.isDone()) {
                if (response != null) closeQuietly(response.body());
                return;
            }
            long elapsedMs = Math.max(0L, (System.nanoTime() - started) / 1_000_000L);
            String body = null;
            LlmException bodyFailure = null;
            if (response != null) {
                InputStream active = response.body();
                activeBody.set(active);
                try (InputStream stream = active) {
                    body = readBoundedBody(stream);
                } catch (BodyTooLarge tooLarge) {
                    bodyFailure = new LlmException(LlmErrorKind.PARSE, "Response body exceeded size limit");
                } catch (IOException readError) {
                    bodyFailure = mapTransportError(readError);
                } finally {
                    activeBody.compareAndSet(active, null);
                }
            }
            LlmException failure;
            int status = 0;
            if (error != null) {
                failure = mapTransportError(unwrap(error));
            } else if (bodyFailure != null) {
                failure = bodyFailure;
                status = response == null ? 0 : response.statusCode();
            } else if (response.statusCode() / 100 != 2) {
                status = response.statusCode();
                failure = mapStatus(response.statusCode(), body == null ? "" : body, secrets);
            } else {
                try {
                    JsonElement parsed = JsonParser.parseString(body);
                    if (!parsed.isJsonObject()) throw new IllegalStateException("not an object");
                    observation.accept(new RequestAttempt(
                            attempt + 1,
                            RequestAttempt.FINISH,
                            response.statusCode(),
                            "",
                            elapsedMs,
                            0L,
                            payloadBytes));
                    outcome.complete(parsed.getAsJsonObject());
                } catch (RuntimeException e) {
                    observation.accept(new RequestAttempt(
                            attempt + 1,
                            RequestAttempt.FINISH,
                            response.statusCode(),
                            "parse",
                            elapsedMs,
                            0L,
                            payloadBytes));
                    outcome.completeExceptionally(new LlmException(LlmErrorKind.PARSE, "Response is not valid JSON"));
                }
                return;
            }
            long delayMs = backoffBase.toMillis() << Math.min(attempt, 20);
            if (response != null && (status == 429 || status == 503)) {
                Long requested = retryAfterMillis(response.headers(), System.currentTimeMillis());
                if (requested != null) delayMs = Math.max(delayMs, requested);
            }
            boolean budgetLeft = attempt < maxRetries && hasRoom(deadline, delayMs);
            if (failure.kind().retryable() && budgetLeft) {
                observation.accept(new RequestAttempt(
                        attempt + 1,
                        RequestAttempt.RETRY,
                        status,
                        kindToken(failure),
                        elapsedMs,
                        delayMs,
                        payloadBytes));
                // The backoff belongs to this outcome: cancelling the caller cancels the timer, so a stopped turn
                // never starts the next paid attempt.
                CompletableFuture<Void> wait = new CompletableFuture<>();
                CancelLink.link(outcome, wait);
                wait.completeOnTimeout(null, delayMs, TimeUnit.MILLISECONDS)
                        .thenComposeAsync(ignored -> {
                            synchronized (retryHandoff) {
                                if (outcome.isDone()) return CompletableFuture.<JsonObject>completedFuture(null);
                                var retry = execute(builder, secrets, attempt + 1, observation, payloadBytes, deadline);
                                CancelLink.link(outcome, retry);
                                return retry;
                            }
                        })
                        .whenComplete((result, retryError) -> {
                            if (outcome.isDone()) return;
                            if (retryError != null) {
                                outcome.completeExceptionally(unwrapFailure(retryError));
                            } else if (result != null) {
                                outcome.complete(result);
                            }
                        });
                return;
            }
            observation.accept(new RequestAttempt(
                    attempt + 1, RequestAttempt.FINISH, status, kindToken(failure), elapsedMs, 0L, payloadBytes));
            outcome.completeExceptionally(failure);
        });
        return outcome;
    }

    private long windowNanos() {
        return exchangeBudget.toNanos();
    }

    /** Whether one more backoff window and its request still fit in the budget of the whole exchange. */
    private boolean hasRoom(long deadline, long delayMs) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0L) return false;
        long needed = TimeUnit.MILLISECONDS.toNanos(Math.max(0L, delayMs));
        return needed > 0L ? needed < remaining : true;
    }

    /**
     * The provider's requested wait before a retry: {@code Retry-After} seconds or HTTP date, and
     * {@code x-ratelimit-reset} duration or epoch seconds. Null when neither header is present or parseable.
     */
    static Long retryAfterMillis(java.net.http.HttpHeaders headers, long nowMillis) {
        if (headers == null) return null;
        Long retryAfter = parseRetryAfter(headers.firstValue("Retry-After").orElse(null), nowMillis);
        Long reset = parseRateLimitReset(headers.firstValue("x-ratelimit-reset").orElse(null), nowMillis);
        if (retryAfter == null) return reset;
        if (reset == null) return retryAfter;
        return Math.max(retryAfter, reset);
    }

    private static Long parseRetryAfter(String value, long nowMillis) {
        if (value == null || value.isBlank()) return null;
        String text = value.strip();
        try {
            long seconds = Long.parseLong(text);
            return Math.max(0L, Math.min(Long.MAX_VALUE / 1_000L, seconds) * 1_000L);
        } catch (NumberFormatException notSeconds) {
            // An HTTP-date is the other legal form.
        }
        try {
            long at = java.time.ZonedDateTime.parse(text, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant()
                    .toEpochMilli();
            return Math.max(0L, at - nowMillis);
        } catch (RuntimeException unparsable) {
            return null;
        }
    }

    private static Long parseRateLimitReset(String value, long nowMillis) {
        if (value == null || value.isBlank()) return null;
        String text = value.strip().toLowerCase(Locale.ROOT);
        try {
            if (text.endsWith("ms")) {
                return Math.max(0L, (long) Double.parseDouble(text.substring(0, text.length() - 2)));
            }
            if (text.endsWith("s")) {
                double seconds = Double.parseDouble(text.substring(0, text.length() - 1));
                return Math.max(0L, Math.round(seconds * 1_000.0));
            }
            long number = Long.parseLong(text);
            if (number > 1_000_000_000L) {
                return Math.max(0L, number * 1_000L - nowMillis);
            }
            return Math.max(0L, number * 1_000L);
        } catch (NumberFormatException unparsable) {
            return null;
        }
    }

    private static Throwable unwrapFailure(Throwable error) {
        Throwable cause = unwrap(error);
        return cause == null ? error : cause;
    }

    private static String kindToken(LlmException failure) {
        return failure.kind().name().toLowerCase(Locale.ROOT);
    }

    private static Throwable unwrap(Throwable t) {
        while (t instanceof CompletionException && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

    /** Bounds the ordinary response body before decoding it whole. */
    private static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;

    private static final class BodyTooLarge extends Exception {
        private BodyTooLarge() {
            super(null, null, false, false);
        }
    }

    private static String readBoundedBody(InputStream stream) throws IOException, BodyTooLarge {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        while ((read = stream.read(chunk)) != -1) {
            if (out.size() + read > MAX_RESPONSE_BYTES) throw new BodyTooLarge();
            out.write(chunk, 0, read);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static void closeQuietly(InputStream stream) {
        if (stream == null) return;
        try {
            stream.close();
        } catch (IOException ignored) {
        }
    }

    private static LlmException mapTransportError(Throwable t) {
        if (t instanceof HttpTimeoutException) {
            return new LlmException(LlmErrorKind.TIMEOUT, "Request timed out");
        }
        if (t instanceof IOException) {
            return new LlmException(
                    LlmErrorKind.NETWORK, "Network error: " + t.getClass().getSimpleName());
        }
        return new LlmException(
                LlmErrorKind.NETWORK, "Request failed: " + t.getClass().getSimpleName());
    }

    private static LlmException mapStatus(int status, String body, List<String> secrets) {
        LlmErrorKind kind;
        if (status == 401 || status == 403) {
            kind = LlmErrorKind.AUTH;
        } else if (status == 429) {
            kind = LlmErrorKind.RATE_LIMIT;
        } else if (status >= 500) {
            kind = LlmErrorKind.SERVER;
        } else {
            kind = LlmErrorKind.BAD_REQUEST;
        }
        String detail = sanitize(extractMessage(body), secrets);
        String code = sanitize(extractErrorCode(body), secrets);
        return new LlmException(kind, "HTTP " + status + ": " + detail, status, code);
    }

    /** The provider's machine-readable error code, type or status, never its prose. */
    private static String extractErrorCode(String body) {
        try {
            JsonObject o = JsonParser.parseString(body).getAsJsonObject();
            JsonElement error = o.get("error");
            if (error != null && error.isJsonObject()) {
                String code = errorCodeOf(error.getAsJsonObject());
                if (!code.isEmpty()) {
                    return code;
                }
            }
            String code = errorCodeOf(o);
            if (!code.isEmpty()) {
                return code;
            }
        } catch (RuntimeException ignored) {
            // fall through to an empty code
        }
        return "";
    }

    /** The first non-numeric code, type or status, or a numeric fallback when only one is present. */
    private static String errorCodeOf(JsonObject object) {
        String numeric = "";
        for (String field : List.of("code", "type", "status")) {
            JsonElement value = object.get(field);
            if (value == null || !value.isJsonPrimitive()) {
                continue;
            }
            String text = value.getAsString();
            if (text.isBlank()) {
                continue;
            }
            if (text.chars().allMatch(Character::isDigit)) {
                if (numeric.isEmpty()) {
                    numeric = text;
                }
                continue;
            }
            return text;
        }
        return numeric;
    }

    private static String extractMessage(String body) {
        try {
            JsonObject o = JsonParser.parseString(body).getAsJsonObject();
            JsonElement err = o.get("error");
            if (err != null && err.isJsonObject() && err.getAsJsonObject().has("message")) {
                return err.getAsJsonObject().get("message").getAsString();
            }
            if (err != null && err.isJsonPrimitive()) {
                return err.getAsString();
            }
            if (o.has("message")) {
                return o.get("message").getAsString();
            }
        } catch (RuntimeException ignored) {
            // fall through to the raw body
        }
        return body == null ? "" : body;
    }

    private static String sanitize(String text, List<String> secrets) {
        String out = text;
        for (String secret : secrets) {
            out = out.replace(secret, "***");
        }
        out = KEY_LIKE.matcher(out).replaceAll("***");
        out = out.strip();
        return out.length() > MAX_MESSAGE_CHARS ? out.substring(0, MAX_MESSAGE_CHARS) : out;
    }

    private static List<String> secretsOf(Map<String, String> headers) {
        List<String> secrets = new ArrayList<>();
        for (Map.Entry<String, String> e : headers.entrySet()) {
            String name = e.getKey().toLowerCase();
            String value = e.getValue();
            if (value == null || value.isEmpty()) {
                continue;
            }
            if (name.equals("authorization")) {
                secrets.add(value.startsWith("Bearer ") ? value.substring(7) : value);
            } else if (name.equals("x-api-key") || name.equals("x-goog-api-key")) {
                secrets.add(value);
            }
        }
        return secrets;
    }
}
