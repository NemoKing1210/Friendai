package dev.friendai.server.agent;

import dev.friendai.agent.plan.LlmPlanner;
import dev.friendai.agent.plan.PlanFailure;
import dev.friendai.agent.plan.PlanProposal;
import dev.friendai.agent.plan.Planner;
import dev.friendai.agent.plan.PlannerInput;
import dev.friendai.agent.turn.BrainScheduler;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.debug.DebugService;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.foundation.diagnostics.LogCategory;
import dev.friendai.foundation.diagnostics.LogContext;
import dev.friendai.foundation.diagnostics.LogEventData;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.foundation.diagnostics.LogLevel;
import dev.friendai.foundation.diagnostics.LogRecord;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.configuration.ServerSettings;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Adapts the selected planner profile and keeps planner diagnostics on the server thread. */
public final class PlannerAdapter {
    private final BrainScheduler scheduler;
    private final DebugService debug;
    private final AgentGatewayFactory gateways;
    private final Supplier<ServerConfig> config;
    private final Supplier<ServerSettings> settings;

    public PlannerAdapter(
            BrainScheduler scheduler,
            DebugService debug,
            AgentGatewayFactory gateways,
            Supplier<ServerConfig> config,
            Supplier<ServerSettings> settings) {
        this.scheduler = scheduler;
        this.debug = debug;
        this.gateways = gateways;
        this.config = config;
        this.settings = settings;
    }

    public CompletableFuture<PlanProposal> propose(CompanionSession session, PlannerInput input) {
        return propose(session, input, () -> false);
    }

    /** The same consultation, abandoned when the turn that asked for it is stopped. */
    public CompletableFuture<PlanProposal> propose(
            CompanionSession session, PlannerInput input, BooleanSupplier cancelled) {
        return plannerFor(session).propose(input, cancelled);
    }

    public String model() {
        return gateways.plannerModel();
    }

    private Planner plannerFor(CompanionSession session) {
        Planner override = session.plannerOverride();
        if (override != null) return override;

        String selectedProfile = String.valueOf(gateways.plannerProfileName());
        String selectedModel = String.valueOf(gateways.plannerModel());
        LlmGateway selectedGateway = gateways.planner(session);
        ServerConfig cfg = config.get();
        int attempts = Math.max(1, Math.min(4, cfg.agent.plannerRetries));
        return new LlmPlanner(
                () -> selectedGateway,
                gateways.redactor(),
                cfg.agent.plannerTimeoutSec,
                Math.min(12, settings.get().tasks().queueMaxStepsPerAdd()),
                8192,
                49152,
                attempts,
                event -> scheduler.execute(() -> emitAttempt(session, selectedProfile, selectedModel, event)),
                signal -> scheduler.execute(() -> emitSignal(session, selectedProfile, selectedModel, signal)));
    }

    /** A planner request in flight: its send started, or its wait grew long enough to report before the deadline. */
    private void emitSignal(
            CompanionSession session, String selectedProfile, String selectedModel, LlmPlanner.Signal signal) {
        Map<String, String> facts = new LinkedHashMap<>();
        putPlannerIdentity(facts, session, selectedProfile, selectedModel);
        facts.put("attempt", Integer.toString(signal.attempt()));
        facts.put("request", Long.toString(signal.requestId()));
        facts.put("disposition", signal.stage());
        facts.put("promptChars", Integer.toString(signal.promptChars()));
        if (!signal.model().isBlank()) facts.put("model", signal.model());
        if (signal.deadlineMs() > 0L) facts.put("deadlineMs", Long.toString(signal.deadlineMs()));
        if (signal.elapsedMs() >= 0L) facts.put("elapsedMs", Long.toString(signal.elapsedMs()));
        String message = "planner profile=" + selectedProfile + " request=" + signal.requestId() + " attempt="
                + signal.attempt() + " disposition=" + signal.stage();
        emitPlannerRecord(session, signal.elapsedMs(), message, facts);
    }

    /**
     * Persists one model-backed planner attempt through the same bounded redacted pipeline as every other durable
     * record, so a failure detail and reply survive the world closing and the menu ring still receives the row.
     */
    private void emitAttempt(
            CompanionSession session, String selectedProfile, String selectedModel, LlmPlanner.Event event) {
        PlanFailure failure = event.failure();
        String reply = event.reply() == null ? "" : event.reply();
        String disposition = event.disposition() == null ? "" : event.disposition();
        Map<String, String> facts = new LinkedHashMap<>();
        putPlannerIdentity(facts, session, selectedProfile, selectedModel);
        facts.put("attempt", Integer.toString(event.attempt()));
        if (event.requestId() > 0L) facts.put("request", Long.toString(event.requestId()));
        facts.put("disposition", disposition);
        // The evidence a reader needs comes before the optional spend detail: the record caps its key count and
        // keeps the first facts it was given. The measured duration is already the record's own field.
        if (failure != null) {
            facts.put("failure", failure.code().name());
            if (!failure.detail().isBlank()) facts.put("detail", failure.detail());
            failure.facts().forEach(facts::putIfAbsent);
        }
        if (!reply.isBlank()) facts.put("reply", reply);
        putUsage(facts, event.usage());
        String message = "planner profile=" + selectedProfile + " model=" + selectedModel + " attempt="
                + event.attempt() + " disposition=" + disposition
                + (failure == null ? "" : " failure=" + failure.code())
                + (reply.isBlank() ? "" : " reply=" + reply);
        emitPlannerRecord(session, event.durationMs(), message, facts);
    }

    /** The identity every planner record of one consultation carries, whatever its stage. */
    private static void putPlannerIdentity(
            Map<String, String> facts, CompanionSession session, String selectedProfile, String selectedModel) {
        facts.put("profile", selectedProfile);
        facts.put("model", selectedModel);
        facts.put("purpose", "planner");
        CompanionEntity body = session.companion();
        if (body != null) {
            body.companionId().ifPresent(id -> facts.put("companionId", id.toString()));
        }
    }

    private static void putUsage(Map<String, String> facts, dev.friendai.agent.llm.model.Usage usage) {
        facts.put("usageAvailable", Boolean.toString(usage != null));
        if (usage == null) return;
        facts.put("inputTokens", Integer.toString(usage.inputTokens()));
        facts.put("outputTokens", Integer.toString(usage.outputTokens()));
        facts.put("cacheReadTokens", Integer.toString(usage.cacheReadTokens()));
        facts.put("cacheWriteTokens", Integer.toString(usage.cacheWriteTokens()));
    }

    /** One durable planner row through the same bounded redacted pipeline as every other record. */
    private void emitPlannerRecord(
            CompanionSession session, long durationMs, String message, Map<String, String> facts) {
        CompanionEntity companion = session.companion();
        UUID companionId = companion == null ? null : companion.getUUID();
        String trace = session.logSession() == null ? "" : session.logSession();
        Map<String, String> data = LogEventData.build(new LogContext(trace, 0L, 0L, 0L, 0L, 0L, 0L, 0L, "", 0L), facts);
        debug.pipeline()
                .emit(new LogRecord(
                        0L,
                        0L,
                        LogLevel.INFO,
                        LogCategory.BRAIN,
                        LogKind.PLANNER,
                        LogEvents.PLANNER_ATTEMPT,
                        session.owner(),
                        companionId,
                        trace,
                        0L,
                        0L,
                        0L,
                        0L,
                        "",
                        0L,
                        durationMs,
                        message,
                        data,
                        null));
    }
}
