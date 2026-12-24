package dev.friendai.agent.turn;

import dev.friendai.agent.llm.RequestAttempt;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.foundation.diagnostics.DebugLog;
import dev.friendai.foundation.diagnostics.LogCategory;
import dev.friendai.foundation.diagnostics.LogContext;
import dev.friendai.foundation.diagnostics.LogError;
import dev.friendai.foundation.diagnostics.LogEventData;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.foundation.diagnostics.LogLevel;
import dev.friendai.foundation.diagnostics.LogPipeline;
import dev.friendai.foundation.diagnostics.LogRecord;
import java.util.Map;
import java.util.UUID;

/**
 * Writes what the brain does: structured records through the pipeline (ring and files), or the historical plain text
 * when constructed with a {@link DebugLog}. Instruction-skill arguments and results are never written.
 */
public final class DebugLogObserver implements BrainObserver {
    private static final int MAX_STACK_FRAMES = 24;

    private final DebugLog legacy;
    private final UUID owner;
    private final UUID companion;
    private final String session;
    private final LogPipeline pipeline;
    private final String trace;
    private final String companionId;
    private final java.util.function.LongSupplier nanoClock;
    private volatile ToolCallSnapshot lastToolCall;
    private long turn;
    private long turnStartSeq;
    private long lastRequestSeq;
    private long lastToolCallSeq;
    private long turnStartNanos = Long.MIN_VALUE;
    private long requestStartNanos = Long.MIN_VALUE;
    private long requestIdentity;
    private String requestPurpose = "";
    private String requestProvider = "";
    private String requestModel = "";

    /** The historical form: plain text into one ring buffer. */
    public DebugLogObserver(DebugLog log) {
        this.legacy = log;
        this.owner = null;
        this.companion = null;
        this.session = "";
        this.pipeline = null;
        this.trace = opaqueTrace();
        this.companionId = "";
        this.nanoClock = System::nanoTime;
    }

    public DebugLogObserver(UUID owner, UUID companion, String session, LogPipeline pipeline) {
        this(owner, companion, session, pipeline, opaqueTrace());
    }

    /** {@code trace} is the opaque session token every record and invocation of this brain carries. */
    public DebugLogObserver(UUID owner, UUID companion, String session, LogPipeline pipeline, String trace) {
        this(owner, companion, session, pipeline, trace, "");
    }

    /** Carries the stable companion identity beside the movable body UUID so digests can group respawns. */
    public DebugLogObserver(
            UUID owner, UUID companion, String session, LogPipeline pipeline, String trace, String companionId) {
        this(owner, companion, session, pipeline, trace, companionId, System::nanoTime);
    }

    /** Test seam: a monotonic clock whose value only orders events, never a wall date. */
    DebugLogObserver(
            UUID owner,
            UUID companion,
            String session,
            LogPipeline pipeline,
            String trace,
            java.util.function.LongSupplier nanoClock) {
        this(owner, companion, session, pipeline, trace, "", nanoClock);
    }

    private DebugLogObserver(
            UUID owner,
            UUID companion,
            String session,
            LogPipeline pipeline,
            String trace,
            String companionId,
            java.util.function.LongSupplier nanoClock) {
        this.legacy = null;
        this.owner = owner;
        this.companion = companion;
        this.session = session == null ? "" : session;
        this.pipeline = pipeline;
        this.trace = trace == null || trace.isBlank() ? opaqueTrace() : trace;
        this.companionId = companionId == null ? "" : companionId;
        this.nanoClock = nanoClock == null ? System::nanoTime : nanoClock;
    }

    /** The captured context of the tool call just observed, so the executor can run under it. */
    public LogContext contextForToolCall(String callId) {
        String id = callId == null ? "" : callId;
        ToolCallSnapshot snapshot = lastToolCall;
        if (!id.isEmpty() && snapshot != null && id.equals(snapshot.id())) {
            return snapshot.context();
        }
        // An unknown or mismatched call gets a detached root: never another call's provenance.
        return new LogContext(trace, turn, 0L, 0L, 0L, 0L, 0L, 0L, "", turnStartSeq);
    }

    private static String opaqueTrace() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    @Override
    public void onRouteDecision(dev.friendai.agent.route.RouteDecision decision) {
        if (decision == null) return;
        var planning = decision.planning();
        String subject = PlannerAttempt.kind(planning.subject());
        if (legacy != null) {
            legacy.add(LogKind.PLANNER, "route " + decision.mode() + ": plan " + planning.need() + " " + subject);
            return;
        }
        Map<String, String> data = new java.util.LinkedHashMap<>();
        data.put("mode", decision.mode() == null ? "" : decision.mode().name());
        data.put("reason", decision.reason());
        data.put("groups", Integer.toString(decision.groups().size()));
        data.put("need", planning.need().name());
        data.put("planningReason", planning.reason());
        data.put("subject", subject);
        long subjectId = PlannerAttempt.id(planning.subject());
        if (subjectId > 0) data.put("subjectId", Long.toString(subjectId));
        emit(
                LogLevel.INFO,
                LogCategory.BRAIN,
                LogKind.PLANNER,
                LogEvents.ROUTE_DECISION,
                turnStartSeq,
                "",
                "route " + data.get("mode") + " (" + planning.reason() + "): plan " + planning.need() + " " + subject,
                data,
                null);
    }

    @Override
    public void onPlannerAttempt(PlannerAttempt attempt) {
        if (attempt == null) return;
        if (legacy != null) {
            legacy.add(LogKind.PLANNER, "planner " + attempt.disposition() + " " + attempt.subjectKind());
            return;
        }
        if (pipeline == null) return;
        pipeline.emit(plannerRecord(owner, companion, session, trace, turn, turnStartSeq, attempt));
    }

    /**
     * One durable planner record. The subject is written as a kind token and an id; an order's text, a plan's JSON
     * and a provider message never reach the log.
     */
    public static LogRecord plannerRecord(
            UUID owner, UUID companion, String session, String trace, long turn, long cause, PlannerAttempt attempt) {
        return plannerRecord(owner, companion, session, trace, turn, cause, attempt, "");
    }

    public static LogRecord plannerRecord(
            UUID owner,
            UUID companion,
            String session,
            String trace,
            long turn,
            long cause,
            PlannerAttempt attempt,
            String companionId) {
        Map<String, String> data = new java.util.LinkedHashMap<>();
        data.put("subject", attempt.subjectKind());
        if (attempt.subjectId() > 0) data.put("subjectId", Long.toString(attempt.subjectId()));
        data.put("attempt", Integer.toString(attempt.attempt()));
        data.put("disposition", attempt.disposition());
        if (!attempt.failureCode().isEmpty()) data.put("failure", attempt.failureCode());
        attempt.facts().forEach(data::put);
        if (companionId != null && !companionId.isBlank()) data.put("companionId", companionId);
        String traceToken = trace == null ? "" : trace;
        if (!traceToken.isEmpty()) {
            data = LogEventData.build(new LogContext(traceToken, turn, 0L, 0L, 0L, 0L, 0L, 0L, "", cause), data);
        }
        String subject = attempt.subjectKind() + (attempt.subjectId() > 0 ? " #" + attempt.subjectId() : "");
        return new LogRecord(
                0L,
                0L,
                LogLevel.INFO,
                LogCategory.BRAIN,
                LogKind.PLANNER,
                plannerEvent(attempt.disposition()),
                owner,
                companion,
                session,
                turn,
                Math.max(0L, attempt.planId()),
                0L,
                0L,
                "",
                cause,
                attempt.durationMs(),
                "planner " + attempt.disposition() + " " + subject
                        + (attempt.failureCode().isEmpty() ? "" : " " + attempt.failureCode())
                        + (attempt.facts().containsKey("providerMs")
                                ? " providerMs=" + attempt.facts().get("providerMs") + " heldMs="
                                        + attempt.facts().getOrDefault("heldMs", "0")
                                : ""),
                data,
                null);
    }

    private static String plannerEvent(String disposition) {
        return switch (disposition) {
            case "request" -> LogEvents.PLAN_REQUEST;
            case "delivered" -> LogEvents.PLAN_DELIVERED;
            case "fallback" -> LogEvents.PLAN_FALLBACK;
            default -> LogEvents.PLAN_FAILED;
        };
    }

    @Override
    public void onTurnStart(long turn) {
        this.turn = turn;
        this.turnStartNanos = nanoClock.getAsLong();
        turnStartSeq = emit(
                LogLevel.INFO,
                LogCategory.BRAIN,
                LogKind.TASK,
                LogEvents.TURN_START,
                0L,
                "",
                "turn " + turn,
                Map.of("turn", Long.toString(turn)),
                null);
        if (legacy != null) legacy.add(LogKind.TASK, "[event] turn " + turn + " started");
    }

    @Override
    public void onTurnEnd(long turn, String outcome) {
        String result = outcome == null ? "" : outcome;
        emit(
                LogLevel.INFO,
                LogCategory.BRAIN,
                LogKind.TASK,
                LogEvents.TURN_END,
                turnStartSeq,
                "",
                "turn " + turn + ": " + result,
                Map.of("outcome", result),
                null,
                elapsedMs(turnStartNanos));
        turnStartNanos = Long.MIN_VALUE;
        if (legacy != null) legacy.add(LogKind.TASK, "[event] turn " + turn + " " + result);
    }

    @Override
    public void onEvent(BrainEvent e) {
        if (legacy != null) {
            legacy.add(e instanceof BrainEvent.PlayerSaid ? LogKind.USER : LogKind.TASK, e.toPromptLine());
            return;
        }
        LogKind kind = e instanceof BrainEvent.PlayerSaid ? LogKind.USER : LogKind.TASK;
        emit(
                LogLevel.INFO,
                LogCategory.BRAIN,
                kind,
                LogEvents.EVENT_POSTED,
                turnStartSeq,
                "",
                includesBodies() ? e.toPromptLine() : e.getClass().getSimpleName(),
                Map.of(),
                null);
    }

    @Override
    public void onEventDropped(BrainEvent e, String reason) {
        if (legacy != null) {
            legacy.add(
                    e instanceof BrainEvent.PlayerSaid ? LogKind.USER : LogKind.TASK,
                    "dropped (" + reason + "): " + e.toPromptLine());
            return;
        }
        LogKind kind = e instanceof BrainEvent.PlayerSaid ? LogKind.USER : LogKind.TASK;
        emit(
                EventDropReasons.level(reason),
                LogCategory.BRAIN,
                kind,
                LogEvents.EVENT_DROPPED,
                turnStartSeq,
                "",
                "dropped (" + reason + "): "
                        + (includesBodies() ? e.toPromptLine() : e.getClass().getSimpleName()),
                Map.of("reason", reason == null ? "" : reason),
                null);
    }

    @Override
    public void onAssistantText(String text) {
        if (ReplyGuard.filterDetailed(text, true, java.util.List.of(), java.util.Set.of())
                        .silence()
                == ReplyGuard.Silence.SENTINEL) {
            return;
        }
        if (legacy != null) {
            legacy.add(LogKind.ASSISTANT, text);
            return;
        }
        String body = text == null ? "" : text;
        String message = includesBodies() ? body : "reply (" + body.length() + " chars)";
        emit(
                LogLevel.INFO,
                LogCategory.BRAIN,
                LogKind.ASSISTANT,
                LogEvents.ASSISTANT_TEXT,
                lastRequestSeq,
                "",
                message,
                Map.of("chars", Integer.toString(body.length())),
                null);
    }

    @Override
    public void onReply(dev.friendai.execution.tool.Caller caller, String text) {
        if (legacy != null) {
            legacy.add(LogKind.ASSISTANT, "delivered: " + text);
            return;
        }
        String body = text == null ? "" : text;
        String message = includesBodies() ? "delivered: " + body : "delivered (" + body.length() + " chars)";
        emit(
                LogLevel.INFO,
                LogCategory.BRAIN,
                LogKind.ASSISTANT,
                LogEvents.ASSISTANT_DELIVERED,
                lastRequestSeq,
                "",
                message,
                Map.of("chars", Integer.toString(body.length())),
                null);
    }

    @Override
    public void onDirectLine(String translationKey) {
        String key = translationKey == null ? "" : translationKey;
        if (legacy != null) {
            legacy.add(LogKind.ASSISTANT, "delivered translation key: " + key);
            return;
        }
        emit(
                LogLevel.INFO,
                LogCategory.BRAIN,
                LogKind.ASSISTANT,
                LogEvents.ASSISTANT_DIRECT,
                lastRequestSeq,
                "",
                "delivered translation key: " + key,
                Map.of("key", key),
                null);
    }

    @Override
    public void onReplySuppressed(String reason) {
        String why = reason == null ? "" : reason;
        if (legacy != null) {
            legacy.add(LogKind.ASSISTANT, "reply suppressed: " + why);
            return;
        }
        emit(
                LogLevel.INFO,
                LogCategory.BRAIN,
                LogKind.ASSISTANT,
                LogEvents.ASSISTANT_SUPPRESSED,
                lastRequestSeq,
                "",
                "reply suppressed: " + why,
                Map.of("reason", why),
                null);
    }

    @Override
    public void onToolCall(ToolCall call) {
        String name = call.name() == null ? "" : call.name();
        boolean instruction = name.equals("manage_skill") || name.equals("use_skill");
        if (legacy != null) {
            legacy.add(
                    LogKind.TOOL_CALL,
                    name + (instruction ? " [instruction fields omitted]" : " " + call.rawArguments()));
            return;
        }
        String args = call.rawArguments() == null ? "" : call.rawArguments();
        String message =
                instruction ? name + " [instruction fields omitted]" : includesBodies() ? name + " " + args : name;
        String callId = call.id() == null ? "" : call.id();
        lastToolCallSeq = emit(
                LogLevel.INFO,
                LogCategory.TOOL,
                LogKind.TOOL_CALL,
                LogEvents.TOOL_CALL,
                turnStartSeq,
                callId,
                message,
                Map.of("tool", name),
                null);
        lastToolCall = new ToolCallSnapshot(
                callId, new LogContext(trace, turn, 0L, 0L, 0L, 0L, 0L, 0L, name, lastToolCallSeq));
    }

    @Override
    public void onToolResult(ToolCall call, ToolResult result) {
        String name = call.name() == null ? "" : call.name();
        boolean instruction = name.equals("manage_skill") || name.equals("use_skill");
        boolean error = result != null && result.error();
        String content = result == null ? "" : result.content();
        if (legacy != null) {
            legacy.add(
                    LogKind.TOOL_RESULT,
                    name + ": "
                            + (error ? "ERROR " : "")
                            + (instruction && !error ? "[instruction fields omitted]" : content));
            return;
        }
        String message = instruction
                ? name + ": " + (error ? "ERROR " + content : "ok [instruction fields omitted]")
                : includesBodies()
                        ? name + ": " + (error ? "ERROR " : "") + content
                        : name + ": " + (error ? "ERROR" : "ok") + " (" + content.length() + " chars)";
        emit(
                error ? LogLevel.ERROR : LogLevel.INFO,
                LogCategory.TOOL,
                LogKind.TOOL_RESULT,
                LogEvents.TOOL_RESULT,
                lastToolCallSeq,
                call.id() == null ? "" : call.id(),
                message,
                Map.of("tool", name),
                null);
    }

    @Override
    public void onInstructions(java.util.List<String> ids, int chars, int promptChars, boolean overrun) {
        String message = "instructions: " + (ids == null ? "" : ids) + "; characters=" + chars + "; prompt="
                + promptChars + "; estimated tokens=" + ((chars + 3) / 4) + "; mandatory overrun=" + overrun;
        if (legacy != null) {
            legacy.add(LogKind.TOOL_RESULT, message);
            return;
        }
        emit(
                LogLevel.DEBUG,
                LogCategory.BRAIN,
                LogKind.TOOL_RESULT,
                LogEvents.SKILL_SELECT,
                turnStartSeq,
                "",
                message,
                Map.of("chars", Integer.toString(chars)),
                null);
    }

    @Override
    public void onUsage(dev.friendai.agent.llm.model.Usage usage) {
        String message = "provider usage: " + usage;
        if (legacy != null) {
            legacy.add(LogKind.TOOL_RESULT, message);
            return;
        }
        java.util.Map<String, String> facts = new java.util.LinkedHashMap<>();
        putRequestAttribution(facts, requestPurpose, requestProvider, requestModel, requestIdentity);
        facts.put("usageAvailable", Boolean.toString(usage != null));
        if (usage != null) {
            facts.put("inputTokens", Integer.toString(usage.inputTokens()));
            facts.put("outputTokens", Integer.toString(usage.outputTokens()));
            facts.put("cacheReadTokens", Integer.toString(usage.cacheReadTokens()));
            facts.put("cacheWriteTokens", Integer.toString(usage.cacheWriteTokens()));
        }
        emit(
                LogLevel.DEBUG,
                LogCategory.BRAIN,
                LogKind.TOOL_RESULT,
                LogEvents.LLM_USAGE,
                lastRequestSeq,
                "",
                message,
                facts,
                null);
    }

    @Override
    public void onRequestContext(String purpose, String provider, String model, long requestId) {
        requestIdentity = requestId;
        requestPurpose = purpose == null ? "" : purpose;
        requestProvider = provider == null ? "" : provider;
        requestModel = model == null ? "" : model;
    }

    private static void putRequestAttribution(
            Map<String, String> facts, String purpose, String provider, String model, long requestId) {
        if (requestId > 0L) facts.put("request", Long.toString(requestId));
        if (purpose != null && !purpose.isBlank()) facts.put("purpose", purpose);
        if (provider != null && !provider.isBlank()) facts.put("provider", provider);
        if (model != null && !model.isBlank()) facts.put("model", model);
    }

    @Override
    public void onRequest(
            String system,
            java.util.List<dev.friendai.agent.llm.model.Message> messages,
            java.util.List<dev.friendai.agent.llm.model.ToolSpec> tools) {
        int systemChars = system == null ? 0 : system.length();
        int historyChars = 0;
        for (dev.friendai.agent.llm.model.Message message : messages) {
            historyChars += message.text() == null ? 0 : message.text().length();
        }
        StringBuilder text =
                new StringBuilder("request: system=").append(systemChars).append(" chars; messages=");
        if (includesBodies()) {
            for (dev.friendai.agent.llm.model.Message message : messages) {
                text.append(message.role())
                        .append(' ')
                        .append(preview(message.text()))
                        .append("; ");
            }
        } else {
            text.append(messages.size()).append(';');
            if (historyChars > 0) text.append(" history=").append(historyChars).append(" chars;");
            text.append(' ');
        }
        text.append("tools=")
                .append(tools.stream()
                        .map(dev.friendai.agent.llm.model.ToolSpec::name)
                        .toList());
        int schemaChars = 0;
        for (dev.friendai.agent.llm.model.ToolSpec tool : tools) {
            schemaChars += tool.parametersSchema() == null
                    ? 0
                    : tool.parametersSchema().toString().length();
        }
        if (legacy != null) {
            legacy.add(LogKind.REQUEST, text.toString());
            return;
        }
        requestStartNanos = nanoClock.getAsLong();
        Map<String, String> requestFacts = new java.util.LinkedHashMap<>();
        putRequestAttribution(requestFacts, requestPurpose, requestProvider, requestModel, requestIdentity);
        requestFacts.put("messages", Integer.toString(messages.size()));
        requestFacts.put("systemChars", Integer.toString(systemChars));
        requestFacts.put("historyChars", Integer.toString(historyChars));
        requestFacts.put("tools", Integer.toString(tools.size()));
        requestFacts.put("schemaChars", Integer.toString(schemaChars));
        lastRequestSeq = emit(
                LogLevel.DEBUG,
                LogCategory.BRAIN,
                LogKind.REQUEST,
                LogEvents.LLM_REQUEST,
                turnStartSeq,
                "",
                text.toString(),
                requestFacts,
                null);
    }

    @Override
    public void onResponse(dev.friendai.agent.llm.model.LlmResponse response) {
        String text = "reply: tools="
                + response.toolCalls().stream().map(ToolCall::name).toList()
                + "; stop=" + response.stopReason()
                + "; usage=" + response.usage();
        if (legacy != null) {
            legacy.add(
                    LogKind.RESPONSE,
                    "reply: text=" + preview(response.text()) + "; tools="
                            + response.toolCalls().stream().map(ToolCall::name).toList()
                            + "; stop=" + response.stopReason()
                            + "; usage=" + response.usage());
            return;
        }
        String message = includesBodies() ? text + "; text=" + preview(response.text()) : text;
        java.util.Map<String, String> facts = new java.util.LinkedHashMap<>();
        putRequestAttribution(facts, requestPurpose, requestProvider, requestModel, requestIdentity);
        facts.put("tools", Integer.toString(response.toolCalls().size()));
        facts.put(
                "stop",
                response.stopReason() == null ? "" : response.stopReason().name());
        var usage = response.usage();
        facts.put("usageAvailable", Boolean.toString(usage != null));
        if (usage != null) {
            facts.put("inputTokens", Integer.toString(usage.inputTokens()));
            facts.put("outputTokens", Integer.toString(usage.outputTokens()));
            facts.put("cacheReadTokens", Integer.toString(usage.cacheReadTokens()));
            facts.put("cacheWriteTokens", Integer.toString(usage.cacheWriteTokens()));
        }
        emit(
                LogLevel.DEBUG,
                LogCategory.BRAIN,
                LogKind.RESPONSE,
                LogEvents.LLM_RESPONSE,
                lastRequestSeq,
                "",
                message,
                facts,
                null,
                elapsedMs(requestStartNanos));
        requestStartNanos = Long.MIN_VALUE;
    }

    @Override
    public void onRequestAttempt(long requestId, RequestAttempt attempt) {
        if (legacy != null || attempt == null) return;
        Map<String, String> facts = new java.util.LinkedHashMap<>();
        putRequestAttribution(facts, requestPurpose, requestProvider, requestModel, requestId);
        facts.put("attempt", Integer.toString(attempt.attempt()));
        facts.put("stage", attempt.stage());
        if (attempt.status() > 0) facts.put("status", Integer.toString(attempt.status()));
        if (!attempt.errorKind().isEmpty()) facts.put("error", attempt.errorKind());
        if (attempt.durationMs() >= 0L) facts.put("durationMs", Long.toString(attempt.durationMs()));
        if (attempt.backoffMs() > 0L) facts.put("backoffMs", Long.toString(attempt.backoffMs()));
        if (attempt.payloadBytes() > 0L) facts.put("bytes", Long.toString(attempt.payloadBytes()));
        emit(
                attempt.retry() ? LogLevel.WARN : LogLevel.INFO,
                LogCategory.BRAIN,
                LogKind.REQUEST,
                attempt.retry() ? LogEvents.LLM_RETRY : LogEvents.LLM_ATTEMPT,
                lastRequestSeq,
                "",
                "request " + requestId + " attempt " + attempt.attempt() + " " + attempt.stage(),
                facts,
                null);
    }

    @Override
    public void onRequestDiscarded(long requestId, String reason) {
        if (legacy != null) return;
        Map<String, String> discarded = new java.util.LinkedHashMap<>();
        putRequestAttribution(discarded, requestPurpose, requestProvider, requestModel, requestId);
        discarded.put("reason", reason == null ? "" : reason);
        emit(
                LogLevel.INFO,
                LogCategory.BRAIN,
                LogKind.REQUEST,
                LogEvents.LLM_DISCARDED,
                lastRequestSeq,
                "",
                "request " + requestId + " discarded",
                discarded,
                null);
    }

    @Override
    public void onError(Throwable error) {
        String type = error == null ? "" : error.getClass().getName();
        String message = error == null ? "" : String.valueOf(error);
        if (legacy != null) {
            legacy.add(LogKind.ERROR, message);
            return;
        }
        emit(
                LogLevel.ERROR,
                LogCategory.BRAIN,
                LogKind.ERROR,
                LogEvents.LLM_ERROR,
                lastRequestSeq,
                "",
                message,
                Map.of(),
                new LogError(type, message, stack(error), frames(error)));
    }

    private boolean includesBodies() {
        return pipeline != null && pipeline.includesBodies();
    }

    private long emit(
            LogLevel level,
            LogCategory category,
            LogKind kind,
            String event,
            long cause,
            String toolCall,
            String message,
            Map<String, String> data,
            LogError error) {
        return emit(level, category, kind, event, cause, toolCall, message, data, error, -1L);
    }

    private long emit(
            LogLevel level,
            LogCategory category,
            LogKind kind,
            String event,
            long cause,
            String toolCall,
            String message,
            Map<String, String> data,
            LogError error,
            long durationMs) {
        if (pipeline == null) return 0L;
        Map<String, String> facts = new java.util.LinkedHashMap<>(data);
        if (!companionId.isEmpty()) facts.putIfAbsent("companionId", companionId);
        if (!trace.isEmpty()) {
            facts = LogEventData.build(new LogContext(trace, turn, 0L, 0L, 0L, 0L, 0L, 0L, "", cause), facts);
        }
        return pipeline.emit(new LogRecord(
                0L,
                0L,
                level,
                category,
                kind,
                event,
                owner,
                companion,
                session,
                turn,
                0L,
                0L,
                0L,
                toolCall,
                cause,
                durationMs,
                message,
                facts,
                error));
    }

    /** A monotonic duration between two readings of the injected clock, or -1 when the start is unknown. */
    private long elapsedMs(long startNanos) {
        if (startNanos == Long.MIN_VALUE) return -1L;
        return Math.max(0L, (nanoClock.getAsLong() - startNanos) / 1_000_000L);
    }

    private static String preview(String text) {
        String flat = text == null ? "" : text.replace('\n', ' ').replace('\r', ' ');
        return flat.length() <= 120 ? flat : flat.substring(0, 120) + "…";
    }

    private record ToolCallSnapshot(String id, LogContext context) {}

    private static int frames(Throwable error) {
        return error == null || error.getStackTrace() == null ? 0 : error.getStackTrace().length;
    }

    private static String stack(Throwable error) {
        if (error == null || error.getStackTrace() == null) return "";
        StringBuilder text = new StringBuilder();
        StackTraceElement[] frames = error.getStackTrace();
        for (int i = 0; i < Math.min(frames.length, MAX_STACK_FRAMES); i++) {
            text.append(frames[i]).append('\n');
        }
        return text.toString();
    }
}
