package dev.friendai.agent.llm.model;

import dev.friendai.agent.llm.ReasoningPolicy;
import java.util.List;

/**
 * One provider request.
 *
 * @param system the prompt, carrying the boundary between its stable prefix and its per-turn remainder
 * @param temperature null means "omit from the wire request"
 * @param reasoningEffort the profile's effort level; OFF sends no reasoning fields
 * @param includeReasoning false drops the reasoning fields for a fallback attempt
 * @param reasoningProtocol optional provider key that overrides the protocol id for reasoning field mapping
 * @param providerPreferences optional OpenRouter upstream routing preferences; empty emits no provider object
 */
public record LlmRequest(
        String model,
        SystemPrompt system,
        List<Message> messages,
        List<ToolSpec> tools,
        Double temperature,
        int maxTokens,
        boolean jsonObject,
        dev.friendai.agent.llm.RequestTelemetry telemetry,
        long deadlineNanos,
        ReasoningPolicy.Effort reasoningEffort,
        boolean includeReasoning,
        String reasoningProtocol,
        dev.friendai.agent.llm.provider.ProviderPreferences providerPreferences) {
    public LlmRequest {
        system = system == null ? SystemPrompt.EMPTY : system;
        telemetry = telemetry == null ? dev.friendai.agent.llm.RequestTelemetry.NONE : telemetry;
        if (deadlineNanos < 0L) deadlineNanos = 0L;
        reasoningEffort = reasoningEffort == null ? ReasoningPolicy.Effort.OFF : reasoningEffort;
        reasoningProtocol = reasoningProtocol == null ? "" : reasoningProtocol;
        providerPreferences = providerPreferences == null
                ? dev.friendai.agent.llm.provider.ProviderPreferences.EMPTY
                : providerPreferences;
    }

    public LlmRequest(
            String model,
            SystemPrompt system,
            List<Message> messages,
            List<ToolSpec> tools,
            Double temperature,
            int maxTokens,
            boolean jsonObject,
            dev.friendai.agent.llm.RequestTelemetry telemetry,
            long deadlineNanos,
            ReasoningPolicy.Effort reasoningEffort,
            boolean includeReasoning,
            String reasoningProtocol) {
        this(
                model,
                system,
                messages,
                tools,
                temperature,
                maxTokens,
                jsonObject,
                telemetry,
                deadlineNanos,
                reasoningEffort,
                includeReasoning,
                reasoningProtocol,
                dev.friendai.agent.llm.provider.ProviderPreferences.EMPTY);
    }

    public LlmRequest(
            String model,
            SystemPrompt system,
            List<Message> messages,
            List<ToolSpec> tools,
            Double temperature,
            int maxTokens,
            boolean jsonObject,
            dev.friendai.agent.llm.RequestTelemetry telemetry,
            long deadlineNanos) {
        this(
                model,
                system,
                messages,
                tools,
                temperature,
                maxTokens,
                jsonObject,
                telemetry,
                deadlineNanos,
                ReasoningPolicy.Effort.OFF,
                false,
                "",
                dev.friendai.agent.llm.provider.ProviderPreferences.EMPTY);
    }

    public LlmRequest(
            String model,
            SystemPrompt system,
            List<Message> messages,
            List<ToolSpec> tools,
            Double temperature,
            int maxTokens,
            boolean jsonObject,
            dev.friendai.agent.llm.RequestTelemetry telemetry) {
        this(model, system, messages, tools, temperature, maxTokens, jsonObject, telemetry, 0L);
    }

    /** A caller with one string knows no boundary; its text is treated as entirely volatile. */
    public LlmRequest(
            String model,
            String system,
            List<Message> messages,
            List<ToolSpec> tools,
            Double temperature,
            int maxTokens) {
        this(
                model,
                SystemPrompt.of(system),
                messages,
                tools,
                temperature,
                maxTokens,
                false,
                dev.friendai.agent.llm.RequestTelemetry.NONE);
    }

    /** The historical shape: a request with no telemetry scope. */
    public LlmRequest(
            String model,
            String system,
            List<Message> messages,
            List<ToolSpec> tools,
            Double temperature,
            int maxTokens,
            boolean jsonObject) {
        this(
                model,
                SystemPrompt.of(system),
                messages,
                tools,
                temperature,
                maxTokens,
                jsonObject,
                dev.friendai.agent.llm.RequestTelemetry.NONE);
    }

    /** The historical shape with a telemetry scope. */
    public LlmRequest(
            String model,
            String system,
            List<Message> messages,
            List<ToolSpec> tools,
            Double temperature,
            int maxTokens,
            boolean jsonObject,
            dev.friendai.agent.llm.RequestTelemetry telemetry) {
        this(model, SystemPrompt.of(system), messages, tools, temperature, maxTokens, jsonObject, telemetry);
    }

    /** A copy with the attempt's output limit and reasoning controls replaced. */
    public LlmRequest withAttempt(
            int maxTokens, ReasoningPolicy.Effort reasoningEffort, boolean includeReasoning, String reasoningProtocol) {
        return new LlmRequest(
                model,
                system,
                messages,
                tools,
                temperature,
                maxTokens,
                jsonObject,
                telemetry,
                deadlineNanos,
                reasoningEffort,
                includeReasoning,
                reasoningProtocol,
                providerPreferences);
    }
}
