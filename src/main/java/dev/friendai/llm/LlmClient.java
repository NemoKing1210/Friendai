package dev.friendai.llm;

import com.google.gson.JsonObject;
import dev.friendai.FriendaiMod;
import dev.friendai.agent.llm.ReasoningPolicy;
import dev.friendai.agent.llm.RequestAttempt;
import dev.friendai.agent.llm.RequestTelemetry;
import dev.friendai.agent.llm.StreamingHttpTransport;
import dev.friendai.agent.llm.ToolFallbackPolicy;
import dev.friendai.agent.llm.model.LlmErrorKind;
import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.agent.llm.model.LlmRequest;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.protocol.ProtocolSupport;
import dev.friendai.agent.llm.protocol.StreamingProtocol;
import dev.friendai.agent.llm.provider.ContextWindows;
import dev.friendai.agent.llm.provider.LlmProfile;
import dev.friendai.agent.llm.provider.ProviderRegistry;
import dev.friendai.agent.llm.provider.Route;
import dev.friendai.agent.llm.stream.SseFrames;
import dev.friendai.agent.llm.stream.StreamAssembly;
import dev.friendai.agent.llm.stream.StreamDelta;
import dev.friendai.agent.llm.stream.StreamingLlmGateway;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.foundation.text.UserMessage;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** The configured LLM: resolves the route for the profile and sends requests through it. */
public final class LlmClient implements LlmGateway, StreamingLlmGateway {
    private final ProviderRegistry registry;
    private final LlmProfile profile;
    /** Null when the caller did not build a streaming transport; the ordinary path is then used unchanged. */
    private final StreamingHttpTransport streaming;

    /** The time one request may spend in total, stream and fallback together; null lets each call keep its own. */
    private final java.time.Duration requestBudget;

    public LlmClient(ProviderRegistry registry, LlmProfile profile) {
        this(registry, profile, null);
    }

    public LlmClient(ProviderRegistry registry, LlmProfile profile, StreamingHttpTransport streaming) {
        this(registry, profile, streaming, null);
    }

    public LlmClient(
            ProviderRegistry registry,
            LlmProfile profile,
            StreamingHttpTransport streaming,
            java.time.Duration requestBudget) {
        this.registry = registry;
        this.profile = profile;
        this.streaming = streaming;
        this.requestBudget = requestBudget;
    }

    @Override
    public int contextTokens() {
        return profile.contextTokens() > 0
                ? profile.contextTokens()
                : ContextWindows.forModel(profile.provider(), profile.model());
    }

    @Override
    public int maxOutputTokens() {
        return profile.maxTokens();
    }

    @Override
    public String providerName() {
        return String.valueOf(profile.provider());
    }

    @Override
    public String modelName() {
        return String.valueOf(profile.model());
    }

    @Override
    public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
        return complete(system, messages, tools, false, profile.maxTokens(), RequestTelemetry.NONE);
    }

    @Override
    public CompletableFuture<LlmResponse> complete(
            dev.friendai.agent.llm.model.SystemPrompt system, List<Message> messages, List<ToolSpec> tools) {
        return complete(system, messages, tools, false, profile.maxTokens(), RequestTelemetry.NONE);
    }

    @Override
    public CompletableFuture<LlmResponse> complete(
            dev.friendai.agent.llm.model.SystemPrompt system,
            List<Message> messages,
            List<ToolSpec> tools,
            RequestTelemetry telemetry) {
        return complete(system, messages, tools, false, profile.maxTokens(), telemetry);
    }

    @Override
    public CompletableFuture<LlmResponse> completeJson(String system, List<Message> messages, int outputMultiplier) {
        return complete(
                system,
                messages,
                List.of(),
                true,
                multipliedMaxTokens(profile.maxTokens(), outputMultiplier),
                RequestTelemetry.NONE);
    }

    @Override
    public CompletableFuture<LlmResponse> complete(
            String system, List<Message> messages, List<ToolSpec> tools, RequestTelemetry telemetry) {
        return complete(system, messages, tools, false, profile.maxTokens(), telemetry);
    }

    @Override
    public CompletableFuture<LlmResponse> completeJson(
            String system, List<Message> messages, int outputMultiplier, RequestTelemetry telemetry) {
        return complete(
                system,
                messages,
                List.of(),
                true,
                multipliedMaxTokens(profile.maxTokens(), outputMultiplier),
                telemetry);
    }

    @Override
    public CompletableFuture<LlmResponse> completeJson(
            String system,
            List<Message> messages,
            int outputMultiplier,
            int maxOutputTokens,
            RequestTelemetry telemetry) {
        int room = multipliedMaxTokens(profile.maxTokens(), outputMultiplier);
        if (maxOutputTokens > 0) {
            room = Math.min(room, maxOutputTokens);
            return complete(
                    dev.friendai.agent.llm.model.SystemPrompt.of(system),
                    messages,
                    List.of(),
                    true,
                    room,
                    telemetry,
                    0L,
                    true);
        }
        return complete(system, messages, List.of(), true, room, telemetry);
    }

    @Override
    public CompletableFuture<LlmResponse> completeStreaming(
            String system,
            List<Message> messages,
            List<ToolSpec> tools,
            java.util.function.Consumer<StreamDelta> onDelta) {
        return completeStreaming(system, messages, tools, onDelta, RequestTelemetry.NONE);
    }

    @Override
    public CompletableFuture<LlmResponse> completeStreaming(
            String system,
            List<Message> messages,
            List<ToolSpec> tools,
            java.util.function.Consumer<StreamDelta> onDelta,
            RequestTelemetry telemetry) {
        return completeStreaming(
                dev.friendai.agent.llm.model.SystemPrompt.of(system), messages, tools, onDelta, telemetry);
    }

    @Override
    public CompletableFuture<LlmResponse> completeStreaming(
            dev.friendai.agent.llm.model.SystemPrompt system,
            List<Message> messages,
            List<ToolSpec> tools,
            java.util.function.Consumer<StreamDelta> onDelta,
            RequestTelemetry telemetry) {
        try {
            Route route = registry.resolve(profile);
            if (!(streaming != null && route.protocol() instanceof StreamingProtocol protocol)) {
                return complete(system, messages, tools, false, profile.maxTokens(), telemetry);
            }
            ReasoningPolicy.Effort effort = profile.reasoningEffort();
            boolean includeReasoning = effort != ReasoningPolicy.Effort.OFF;
            String protocolKey = reasoningProtocol(route.protocol().id());
            RequestTelemetry scope = telemetry == null ? RequestTelemetry.NONE : telemetry;
            LlmRequest request = new LlmRequest(
                    profile.model(),
                    system,
                    messages,
                    tools,
                    profile.temperature(),
                    profile.maxTokens(),
                    false,
                    scope,
                    0L,
                    effort,
                    includeReasoning,
                    protocolKey,
                    providerPreferences());
            SseFrames frames = new SseFrames();
            CompletableFuture<LlmResponse> result = new CompletableFuture<>();
            AtomicBoolean streamFinished = new AtomicBoolean();
            StreamAssembly assembly = new StreamAssembly(delta -> {
                if (!result.isDone() && !streamFinished.get() && onDelta != null) onDelta.accept(delta);
            });
            RequestTelemetry observation = request.telemetry();
            // A deadline can end the transport on a different thread while a provider frame is being decoded.
            RequestTelemetry streamTelemetry = new RequestTelemetry(
                    observation.requestId(),
                    observation.turn(),
                    observation.generation(),
                    attempt -> {
                        synchronized (streamFinished) {
                            if (RequestAttempt.FINISH.equals(attempt.stage())) streamFinished.set(true);
                            if (!RequestAttempt.FIRST_DELTA.equals(attempt.stage()) || !streamFinished.get()) {
                                observation.accept(attempt);
                            }
                        }
                    },
                    observation.purpose(),
                    observation.provider(),
                    observation.model());
            long started = System.nanoTime();
            long exchangeStarted = System.nanoTime();
            // The ordinary request a refused stream falls back to, so cancelling the caller cancels it too.
            AtomicReference<CompletableFuture<LlmResponse>> fallback = new AtomicReference<>();
            CompletableFuture<Void> body = streaming.postStream(
                    ProtocolSupport.uri(route.endpoint(), protocol.streamingPath()),
                    ProtocolSupport.headers(route.endpoint()),
                    protocol.streamingBody(request),
                    bytes -> {
                        for (SseFrames.Frame frame : frames.feed(bytes)) {
                            if (result.isDone()) return;
                            boolean hadContent = assembly.started();
                            protocol.onFrame(frame, assembly);
                            if (!hadContent && assembly.started()) {
                                long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                                streamTelemetry.accept(
                                        new RequestAttempt(1, RequestAttempt.FIRST_DELTA, 0, "", elapsed, 0L, 0L));
                            }
                        }
                    },
                    streamTelemetry,
                    started);
            body.whenComplete((ignored, error) -> {
                try {
                    // A stop wins over every late frame, including the one that refills the assembled response.
                    if (result.isCancelled()) return;
                    Throwable failure = error instanceof CompletionException wrapped ? wrapped.getCause() : error;
                    if (failure instanceof LlmException llm
                            && (llm.kind() == LlmErrorKind.TIMEOUT
                                    || (llm.getMessage() != null
                                            && llm.getMessage().contains("size limit")))) {
                        result.completeExceptionally(llm);
                        return;
                    }
                    try {
                        for (SseFrames.Frame frame : frames.finish()) {
                            protocol.onFrame(frame, assembly);
                        }
                    } catch (LlmException tooLarge) {
                        result.completeExceptionally(tooLarge);
                        return;
                    }
                    if (assembly.started() && assembly.terminal()) {
                        // The assembled response is authoritative; deltas only told the turn what to say early.
                        LlmResponse streamed = assembly.response();
                        if (retryStreamed(
                                route,
                                system,
                                messages,
                                tools,
                                scope,
                                result,
                                fallback,
                                exchangeStarted,
                                streamed,
                                protocolKey,
                                effort,
                                includeReasoning,
                                profile.maxTokens())) {
                            return;
                        }
                        if (onDelta != null) onDelta.accept(new StreamDelta.Done());
                        result.complete(streamed);
                        return;
                    }
                    if (!assembly.started()) {
                        // Nothing usable streamed: one ordinary request, exactly as a non-streaming profile does,
                        // but only while the request's own budget still has room for it.
                        if (budgetSpent(exchangeStarted)) {
                            result.completeExceptionally(new LlmException(
                                    LlmErrorKind.TIMEOUT, "the request budget was spent before the fallback"));
                            return;
                        }
                        long fallbackDeadline = requestBudget == null ? 0L : exchangeStarted + requestBudget.toNanos();
                        fallback(system, messages, tools, telemetry, result, fallback, fallbackDeadline);
                        return;
                    }
                    // Something streamed but the provider never closed the reply: a partial answer is not an answer.
                    result.completeExceptionally(new LlmException(
                            LlmErrorKind.PARSE, "the streamed reply ended before the provider finished it"));
                } catch (RuntimeException broken) {
                    // A faulty terminal frame or a throwing delta consumer must still settle the caller's future.
                    result.completeExceptionally(broken);
                }
            });
            result.whenComplete((response, error) -> {
                if (result.isCancelled()) {
                    body.cancel(true);
                    CompletableFuture<LlmResponse> active = fallback.get();
                    if (active != null) active.cancel(true);
                }
            });
            return result;
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /**
     * One bounded retry for a streamed reply that was empty or cut off: an ordinary request with a larger capped token
     * budget. A cancelled caller or an exhausted exchange budget never starts it.
     */
    private boolean retryStreamed(
            Route route,
            dev.friendai.agent.llm.model.SystemPrompt system,
            List<Message> messages,
            List<ToolSpec> tools,
            RequestTelemetry telemetry,
            CompletableFuture<LlmResponse> result,
            AtomicReference<CompletableFuture<LlmResponse>> active,
            long exchangeStarted,
            LlmResponse streamed,
            String protocolKey,
            ReasoningPolicy.Effort effort,
            boolean includeReasoning,
            int plannedTokens) {
        if (result.isCancelled() || budgetSpent(exchangeStarted)) return false;
        boolean empty = streamed.text().isBlank() && streamed.toolCalls().isEmpty();
        boolean truncated = streamed.stopReason() == StopReason.MAX_TOKENS;
        Optional<ReasoningPolicy.Plan> retry =
                ReasoningPolicy.retryAfterEmpty(effort, plannedTokens, 1, empty, truncated, result.isCancelled());
        if (retry.isEmpty()) return false;
        ReasoningPolicy.Plan plan = retry.get();
        long deadline = requestBudget == null ? 0L : exchangeStarted + requestBudget.toNanos();
        if (deadline > 0L && deadline - System.nanoTime() <= 0L) return false;
        FriendaiMod.LOGGER.debug("Retrying an empty or truncated reply once with {} tokens", plan.maxTokens());
        CompletableFuture<LlmResponse> retryFuture = sendAttempt(
                route,
                system,
                messages,
                tools,
                false,
                plan.maxTokens(),
                telemetry,
                deadline,
                plan.attempt(),
                plan.effort(),
                plan.includeReasoning() && includeReasoning,
                protocolKey,
                false,
                false);
        active.set(retryFuture);
        if (result.isCancelled()) {
            retryFuture.cancel(true);
            return true;
        }
        retryFuture.whenComplete((reply, failure) -> {
            if (result.isCancelled()) return;
            if (failure != null) result.completeExceptionally(unwrap(failure));
            else result.complete(reply);
        });
        return true;
    }

    /** Whether one request's whole time budget is already gone, so no second paid request may start. */
    private boolean budgetSpent(long exchangeStarted) {
        return requestBudget != null && System.nanoTime() - exchangeStarted >= requestBudget.toNanos();
    }

    /** One ordinary request when the stream carried nothing usable; the caller's cancel reaches it. */
    private void fallback(
            dev.friendai.agent.llm.model.SystemPrompt system,
            List<Message> messages,
            List<ToolSpec> tools,
            RequestTelemetry telemetry,
            CompletableFuture<LlmResponse> result,
            java.util.concurrent.atomic.AtomicReference<CompletableFuture<LlmResponse>> active,
            long deadlineNanos) {
        if (result.isCancelled()) return;
        if (deadlineNanos > 0L && deadlineNanos - System.nanoTime() <= 0L) {
            result.completeExceptionally(
                    new LlmException(LlmErrorKind.TIMEOUT, "the request budget was spent before the fallback"));
            return;
        }
        CompletableFuture<LlmResponse> request =
                complete(system, messages, tools, false, profile.maxTokens(), telemetry, deadlineNanos);
        active.set(request);
        if (result.isCancelled()) {
            // Cancelled between the check above and the hand-over: the fallback must not outlive its caller.
            request.cancel(true);
            return;
        }
        request.whenComplete((response, error) -> {
            if (error != null) result.completeExceptionally(error);
            else result.complete(response);
        });
    }

    private CompletableFuture<LlmResponse> complete(
            String system,
            List<Message> messages,
            List<ToolSpec> tools,
            boolean jsonObject,
            int maxTokens,
            RequestTelemetry telemetry) {
        return complete(
                dev.friendai.agent.llm.model.SystemPrompt.of(system),
                messages,
                tools,
                jsonObject,
                maxTokens,
                telemetry);
    }

    private CompletableFuture<LlmResponse> complete(
            dev.friendai.agent.llm.model.SystemPrompt system,
            List<Message> messages,
            List<ToolSpec> tools,
            boolean jsonObject,
            int maxTokens,
            RequestTelemetry telemetry) {
        return complete(system, messages, tools, jsonObject, maxTokens, telemetry, 0L);
    }

    private CompletableFuture<LlmResponse> complete(
            dev.friendai.agent.llm.model.SystemPrompt system,
            List<Message> messages,
            List<ToolSpec> tools,
            boolean jsonObject,
            int maxTokens,
            RequestTelemetry telemetry,
            long deadlineNanos) {
        return complete(system, messages, tools, jsonObject, maxTokens, telemetry, deadlineNanos, false);
    }

    private CompletableFuture<LlmResponse> complete(
            dev.friendai.agent.llm.model.SystemPrompt system,
            List<Message> messages,
            List<ToolSpec> tools,
            boolean jsonObject,
            int maxTokens,
            RequestTelemetry telemetry,
            long deadlineNanos,
            boolean strictCeiling) {
        try {
            Route route = registry.resolve(profile);
            ReasoningPolicy.Effort effort = profile.reasoningEffort();
            return sendAttempt(
                    route,
                    system,
                    messages,
                    tools,
                    jsonObject,
                    maxTokens,
                    telemetry,
                    deadlineNanos,
                    1,
                    effort,
                    effort != ReasoningPolicy.Effort.OFF,
                    reasoningProtocol(route.protocol().id()),
                    strictCeiling,
                    false);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /**
     * Sends one attempt and chains the bounded policies: a typed reasoning-field rejection retries once without the
     * field, and an empty or truncated reply retries once with a larger capped token budget. Both share two attempts
     * and cancellation cancels the active exchange and prevents any further attempt.
     */
    private CompletableFuture<LlmResponse> sendAttempt(
            Route route,
            dev.friendai.agent.llm.model.SystemPrompt system,
            List<Message> messages,
            List<ToolSpec> tools,
            boolean jsonObject,
            int maxTokens,
            RequestTelemetry telemetry,
            long deadlineNanos,
            int attempt,
            ReasoningPolicy.Effort effort,
            boolean includeReasoning,
            String protocolKey,
            boolean strictCeiling,
            boolean toolFallback) {
        CompletableFuture<LlmResponse> outcome = new CompletableFuture<>();
        AtomicReference<CompletableFuture<LlmResponse>> active = new AtomicReference<>();
        outcome.whenComplete((response, error) -> {
            if (outcome.isCancelled()) {
                CompletableFuture<LlmResponse> current = active.get();
                if (current != null) current.cancel(true);
            }
        });
        startAttempt(
                route,
                system,
                messages,
                tools,
                jsonObject,
                maxTokens,
                telemetry,
                deadlineNanos,
                attempt,
                effort,
                includeReasoning,
                protocolKey,
                outcome,
                active,
                strictCeiling,
                toolFallback);
        return outcome;
    }

    private void startAttempt(
            Route route,
            dev.friendai.agent.llm.model.SystemPrompt system,
            List<Message> messages,
            List<ToolSpec> tools,
            boolean jsonObject,
            int maxTokens,
            RequestTelemetry telemetry,
            long deadlineNanos,
            int attempt,
            ReasoningPolicy.Effort effort,
            boolean includeReasoning,
            String protocolKey,
            CompletableFuture<LlmResponse> outcome,
            AtomicReference<CompletableFuture<LlmResponse>> active,
            boolean strictCeiling,
            boolean toolFallback) {
        if (outcome.isDone()) return;
        List<ToolSpec> wireTools = toolFallback ? List.of() : tools;
        LlmRequest request = new LlmRequest(
                profile.model(),
                system,
                messages,
                wireTools,
                profile.temperature(),
                maxTokens,
                jsonObject || toolFallback,
                telemetry,
                deadlineNanos,
                effort,
                includeReasoning,
                protocolKey,
                providerPreferences());
        CompletableFuture<LlmResponse> exchange;
        try {
            exchange = route.protocol().complete(route.endpoint(), request);
        } catch (RuntimeException e) {
            outcome.completeExceptionally(e);
            return;
        }
        if (exchange == null) {
            outcome.completeExceptionally(new LlmException(LlmErrorKind.PARSE, "Provider returned no response"));
            return;
        }
        active.set(exchange);
        if (outcome.isCancelled()) {
            exchange.cancel(true);
            return;
        }
        exchange.whenComplete((response, error) -> {
            if (outcome.isDone()) return;
            Throwable failure = unwrap(error);
            if (failure != null) {
                if (failure instanceof LlmException llm
                        && includeReasoning
                        && llm.kind() == LlmErrorKind.BAD_REQUEST
                        && ReasoningPolicy.isReasoningRejection(llm.errorCode(), llm.getMessage())) {
                    ReasoningPolicy.Plan plan = ReasoningPolicy.nextAfterRejection(effort, maxTokens, attempt);
                    if (plan.retryWithoutReasoning()) {
                        FriendaiMod.LOGGER.info("Provider rejected the reasoning field; retrying once without it");
                        startAttempt(
                                route,
                                system,
                                messages,
                                tools,
                                jsonObject,
                                plan.maxTokens(),
                                telemetry,
                                deadlineNanos,
                                plan.attempt(),
                                plan.effort(),
                                false,
                                protocolKey,
                                outcome,
                                active,
                                strictCeiling,
                                toolFallback);
                        return;
                    }
                }
                if (failure instanceof LlmException llm
                        && !toolFallback
                        && tools != null
                        && !tools.isEmpty()
                        && attempt < ReasoningPolicy.MAX_ATTEMPTS
                        && ToolFallbackPolicy.isToolUnsupported(llm)
                        && deadlineAvailable(deadlineNanos)
                        && !outcome.isCancelled()) {
                    telemetry.accept(new RequestAttempt(
                            attempt, RequestAttempt.TOOL_FALLBACK, llm.httpStatus(), "tool_unsupported", 0L, 0L, 0L));
                    FriendaiMod.LOGGER.info("Provider rejected tool calling; retrying once with a JSON reply protocol");
                    dev.friendai.agent.llm.model.SystemPrompt fallbackSystem =
                            new dev.friendai.agent.llm.model.SystemPrompt(
                                    system.stable(),
                                    system.volatileText().isEmpty()
                                            ? ToolFallbackPolicy.INSTRUCTION
                                            : system.volatileText() + "\n\n" + ToolFallbackPolicy.INSTRUCTION);
                    startAttempt(
                            route,
                            fallbackSystem,
                            messages,
                            tools,
                            true,
                            maxTokens,
                            telemetry,
                            deadlineNanos,
                            attempt + 1,
                            effort,
                            includeReasoning,
                            protocolKey,
                            outcome,
                            active,
                            strictCeiling,
                            true);
                    return;
                }
                outcome.completeExceptionally(failure);
                return;
            }
            if (response == null) {
                outcome.completeExceptionally(new LlmException(LlmErrorKind.PARSE, "Provider returned no response"));
                return;
            }
            if (toolFallback) {
                response = ToolFallbackPolicy.parseReply(response.text(), tools, response.usage());
            }
            boolean empty = response.text().isBlank() && response.toolCalls().isEmpty();
            boolean truncated = response.stopReason() == StopReason.MAX_TOKENS;
            Optional<ReasoningPolicy.Plan> retry = strictCeiling
                    ? Optional.empty()
                    : ReasoningPolicy.retryAfterEmpty(
                            effort, maxTokens, attempt, empty, truncated, outcome.isCancelled());
            if (retry.isPresent() && deadlineAvailable(deadlineNanos)) {
                ReasoningPolicy.Plan plan = retry.get();
                FriendaiMod.LOGGER.debug("Retrying an empty or truncated reply once with {} tokens", plan.maxTokens());
                startAttempt(
                        route,
                        system,
                        messages,
                        tools,
                        jsonObject,
                        plan.maxTokens(),
                        telemetry,
                        deadlineNanos,
                        plan.attempt(),
                        plan.effort(),
                        plan.includeReasoning() && includeReasoning,
                        protocolKey,
                        outcome,
                        active,
                        strictCeiling,
                        toolFallback);
                return;
            }
            outcome.complete(response);
        });
    }

    private static boolean deadlineAvailable(long deadlineNanos) {
        return deadlineNanos <= 0L || deadlineNanos - System.nanoTime() > 0L;
    }

    private static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private String reasoningProtocol(String protocolId) {
        // OpenRouter speaks the OpenAI chat protocol but documents a different reasoning field shape.
        return "openrouter".equalsIgnoreCase(String.valueOf(profile.provider())) ? "openrouter" : protocolId;
    }

    /** Upstream provider preferences apply only to the OpenRouter preset; every other profile sends no field. */
    private dev.friendai.agent.llm.provider.ProviderPreferences providerPreferences() {
        if (!"openrouter".equalsIgnoreCase(String.valueOf(profile.provider()))) {
            return dev.friendai.agent.llm.provider.ProviderPreferences.EMPTY;
        }
        var prefs = profile.providerPreferences();
        return prefs == null ? dev.friendai.agent.llm.provider.ProviderPreferences.EMPTY : prefs;
    }

    private static int multipliedMaxTokens(int maxTokens, int multiplier) {
        long product = (long) Math.max(0, maxTokens) * Math.max(1, multiplier);
        return (int) Math.min(Integer.MAX_VALUE, product);
    }

    public CompletableFuture<List<String>> listModels() {
        try {
            Route route = registry.resolveModels(profile);
            return route.protocol().listModels(route.endpoint());
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /** Sends one request with a single tool and reports whether the model called it. */
    public CompletableFuture<UserMessage> testConnection() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", new JsonObject());
        ToolSpec ping = new ToolSpec("ping", "Connectivity check. Call this tool.", schema);
        return complete(
                        "You are a connectivity test. Call the ping tool.",
                        List.of(Message.user("ping")),
                        List.of(ping),
                        false,
                        profile.maxTokens(),
                        RequestTelemetry.NONE)
                .thenApply(r -> r.toolCalls().isEmpty()
                        ? UserMessage.of("friendai.config.test.ok_text")
                        : UserMessage.of("friendai.config.test.ok_tools"));
    }
}
