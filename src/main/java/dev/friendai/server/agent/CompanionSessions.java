package dev.friendai.server.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.FriendaiMod;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalBoard;
import dev.friendai.agent.goal.GoalService;
import dev.friendai.agent.goal.GoalStatus;
import dev.friendai.agent.goal.OrderIntent;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.Role;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.prompt.ContinuityPrompt;
import dev.friendai.agent.route.PlannerMode;
import dev.friendai.agent.turn.AccessResolver;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.turn.BrainObservers;
import dev.friendai.agent.turn.BrainSettings;
import dev.friendai.agent.turn.CompanionBrain;
import dev.friendai.agent.turn.DebugLogObserver;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.agent.turn.MemorySource;
import dev.friendai.agent.turn.Persona;
import dev.friendai.agent.turn.PlannerAttempt;
import dev.friendai.agent.turn.Speaker;
import dev.friendai.debug.DebugService;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.history.TaskRecord;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.PlanRecord;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolRegistry;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.construction.minecraft.build.ConstructionStructureBuilder;
import dev.friendai.features.instructions.minecraft.tool.SkillToolAccess;
import dev.friendai.features.memory.CompanionProfileRepository;
import dev.friendai.features.memory.MemoryActions;
import dev.friendai.features.memory.MemoryBook;
import dev.friendai.features.memory.MemoryLimits;
import dev.friendai.features.memory.MemoryPromptRenderer;
import dev.friendai.features.memory.PlayerRecord;
import dev.friendai.features.memory.PlayerRef;
import dev.friendai.features.memory.StandingAgreements;
import dev.friendai.features.memory.Subject;
import dev.friendai.features.memory.minecraft.tool.MemoryAccess;
import dev.friendai.features.memory.minecraft.tool.SelfAccess;
import dev.friendai.features.memory.minecraft.tool.TrustAccess;
import dev.friendai.features.memory.retrieval.MemoryRetrieval;
import dev.friendai.features.memory.retrieval.RetrievalCache;
import dev.friendai.features.memory.transcript.TranscriptBook;
import dev.friendai.features.memory.transcript.TranscriptEntry;
import dev.friendai.features.memory.transcript.TranscriptLimits;
import dev.friendai.features.memory.transcript.TranscriptObserver;
import dev.friendai.features.memory.transcript.TranscriptPolicy;
import dev.friendai.features.placements.minecraft.PlacedService;
import dev.friendai.features.places.PlaceCandidate;
import dev.friendai.features.places.minecraft.PlaceService;
import dev.friendai.features.social.CombatCommentary;
import dev.friendai.features.social.InteractionStyle;
import dev.friendai.features.trading.TradeAuthority;
import dev.friendai.features.trading.TradePromptSummary;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.foundation.diagnostics.DebugLog;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.foundation.teaching.TeachingContext.OutcomeKind;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.infrastructure.persistence.memory.MemoryStore;
import dev.friendai.infrastructure.persistence.places.PlaceStore;
import dev.friendai.infrastructure.persistence.trading.TradeStore;
import dev.friendai.infrastructure.persistence.transcript.TranscriptStore;
import dev.friendai.perception.resource.ResourceCandidates;
import dev.friendai.server.agent.chat.CompanionSpeaker;
import dev.friendai.server.agent.perception.PerceptionContext;
import dev.friendai.server.agent.planner.PlannerInputFactory;
import dev.friendai.server.agent.tools.FriendaiTools;
import dev.friendai.server.agent.tools.GoalToolAccess;
import dev.friendai.server.agent.tools.ToolDependencies;
import dev.friendai.server.configuration.ServerSettings;
import dev.friendai.server.execution.ExecutionCoordinator.RepairPlan;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.server.execution.persistence.TaskRestoreRegistry;
import dev.friendai.server.execution.tools.QueueToolAccess;
import dev.friendai.server.execution.tools.QueueTools;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import dev.friendai.server.execution.tools.TaskToolRuntime;
import dev.friendai.server.instructions.SkillService;
import dev.friendai.task.TaskStatus;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/** Owns one {@link CompanionBrain} per player and the LLM client they share. All methods run on the server thread. */
public final class CompanionSessions implements AutoCloseable, QueueToolAccess, GoalToolAccess, SkillToolAccess {
    private final MinecraftServer server;
    private final ServerBrainScheduler scheduler;
    private final MemoryStore memory;
    private final TranscriptStore transcripts;
    private final CompanionProfileRepository profiles;
    private final Supplier<ServerSettings> settings;
    private final SkillService skills;
    private final GoalService goals;
    private final TradeStore trading;
    private final PlaceStore places;
    private final PlaceService placeService;
    private final dev.friendai.agent.autonomy.FreeTimeService freeTimeService;
    private final PlacedService placedService;
    private final Supplier<PerceptionContext> perceptionContext;
    private final dev.friendai.features.knowledge.search.SearchHintStore searchHints;
    private final SessionRegistry sessions = new SessionRegistry();
    /** Owner-level planner test overrides, applied to every companion session of that owner. */
    private final Map<UUID, dev.friendai.agent.plan.Planner> plannerOverrides = new HashMap<>();

    private final GoalOutcomeRecorder goalOutcomes;
    private final OwnerSkillTools ownerSkills;
    private final PlannerFacade plannersFacade;

    private boolean acceptingWork = true;

    /**
     * The newest owner request transcript line visible to this companion, for task provenance links. An admission
     * captures it once, so a later unrelated owner line cannot relabel work already queued.
     */
    @Override
    public long sourceRequestId(CompanionEntity companion) {
        if (companion == null || companion.ownerUuid() == null) return 0L;
        return sourceRequestId(companion.ownerUuid(), companion);
    }

    /** The newest owner request transcript line visible to this companion, for task provenance links. */
    private long sourceRequestId(UUID owner, CompanionEntity companion) {
        try {
            var id = companion.companionId().orElse(null);
            for (TranscriptEntry entry : transcripts.book(owner).all(64, System.currentTimeMillis())) {
                if (entry.speaker() != dev.friendai.features.memory.transcript.Speaker.PLAYER) continue;
                if (!owner.equals(entry.playerUuid())) continue;
                if (id != null && entry.companion() != null && !id.equals(entry.companion())) continue;
                return entry.id();
            }
        } catch (RuntimeException ignored) {
            // Provenance is best-effort; a missing transcript must never block task history.
        }
        return 0L;
    }

    /** Queues a bounded automatic incident bundle for a real failure transition; never throws into gameplay. */
    private void maybeCaptureIncident(UUID owner, CompanionEntity companion, String reason, String detail) {
        dev.friendai.server.runtime.ServerRuntimeRegistry.find(server)
                .ifPresent(runtime -> dev.friendai.debug.DiagnosticCapture.automatic(
                        runtime, owner, companion == null ? null : companion.getUUID(), reason, detail));
    }

    /**
     * The owner's durable log directory inside the current world. One derivation, shared by {@code logs_search} and
     * the tests: a companion can only ever read the tree of the world it lives in.
     */
    public java.nio.file.Path logRootFor(UUID owner) {
        return dev.friendai.debug.LogPaths.ownerRoot(
                server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT), owner);
    }

    private final ToolRegistry<CompanionEntity> tools;
    private final dev.friendai.agent.tools.ToolCatalog toolCatalog;
    private final java.util.Set<String> restorableTaskNames;
    /** The plan-step tools by name, kept so a saved plan can be rebuilt after a reload. */
    private final Map<String, TaskToolDefinition> planTools;

    private final Map<String, TaskToolDefinition> taskTools;
    private final AgentGatewayFactory gateways = new AgentGatewayFactory();
    /**
     * One model-request allowance for this whole server: at most {@link dev.friendai.foundation.limits.RequestGate#MAX_TOTAL}
     * provider requests run at once, at most
     * {@link dev.friendai.foundation.limits.RequestGate#MAX_PER_OWNER} per owner. Every sibling brain is given this
     * same gate, so a two-body team order or ten registered companions cannot start a burst of paid requests; a turn
     * that cannot get a slot keeps its events and retries shortly.
     */
    private final dev.friendai.foundation.limits.RequestGate requestGate =
            new dev.friendai.foundation.limits.RequestGate();

    private final DebugService debug;
    private final PlannerAdapter planners;
    private final FreeTimeDriver freeTime;
    private final LookaheadDriver lookahead;
    private final RoutineDriver routines;
    private final AgentIdleTick idleTick;
    private final ConversationExtractionCoordinator conversationExtraction;
    private ServerConfig config;

    public CompanionSessions(
            MinecraftServer server,
            ServerConfig initial,
            MemoryStore memory,
            TranscriptStore transcripts,
            CompanionProfileRepository profiles,
            Supplier<ServerSettings> settings,
            SkillService skills,
            GoalService goals,
            TradeStore trading,
            PlaceStore places,
            PlaceService placeService,
            PlacedService placedService,
            ResourceCandidates resources,
            dev.friendai.agent.autonomy.FreeTimeService freeTimeService,
            dev.friendai.agent.routine.RoutineRepository routineRepository,
            dev.friendai.features.trading.minecraft.tool.TradingToolAccess tradingToolAccess,
            TrustAccess trustAccess,
            dev.friendai.features.knowledge.search.SearchHintStore searchHints,
            dev.friendai.features.inventory.minecraft.storage.StorageIndexService storage,
            dev.friendai.foundation.diagnostics.LogSink fileLog) {
        this.server = server;
        this.scheduler = new ServerBrainScheduler(server);
        this.memory = memory;
        this.goalOutcomes = new GoalOutcomeRecorder(() -> config, owner -> this.memory.book(owner));
        this.ownerSkills = new OwnerSkillTools(
                skills,
                () -> this.config,
                owner -> primarySession(owner)
                        .map(CompanionSession::skillSession)
                        .orElse(dev.friendai.agent.turn.SkillTurnSession.NONE),
                owner -> primarySession(owner)
                        .map(CompanionSession::teachingContext)
                        .orElse(null),
                this::post,
                goalOutcomes,
                gateways.redactor());
        this.transcripts = transcripts;
        this.profiles = profiles;
        this.settings = settings;
        this.skills = skills;
        this.goals = goals;
        this.trading = trading;
        this.places = places;
        this.placeService = placeService;
        this.placedService = placedService;
        this.freeTimeService = freeTimeService;
        this.searchHints = searchHints;
        this.perceptionContext = () -> new PerceptionContext(
                resources,
                settings.get(),
                freeTimeService,
                dev.friendai.server.agent.perception.PlayerRelation.of(trustAccess));
        this.debug = new DebugService(
                gateways.redactor(),
                System::currentTimeMillis,
                () -> config == null
                        ? dev.friendai.foundation.diagnostics.LogSettings.off()
                        : config.logging.toSettings(),
                fileLog);
        if (fileLog instanceof dev.friendai.debug.LogWriterService writer) {
            writer.useSequenceSource(debug.pipeline()::reserveSequence);
        }
        this.planners = new PlannerAdapter(scheduler, debug, gateways, () -> this.config, settings);
        MemoryAccess memoryAccess = new MemoryAccess() {
            @Override
            public boolean enabled() {
                return config != null && config.memory.enabled;
            }

            @Override
            public MemoryActions actions(CompanionEntity companion, Caller caller) {
                UUID owner = companion.ownerUuid();
                MemoryLimits limits = config == null ? MemoryLimits.DEFAULTS : config.memory.limits();
                return new MemoryActions(
                        memory.book(owner),
                        owner,
                        caller,
                        limits,
                        System.currentTimeMillis(),
                        name -> {
                            if (!(companion.level() instanceof ServerLevel level) || level.getServer() == null)
                                return Optional.empty();
                            for (var player : level.getServer().getPlayerList().getPlayers()) {
                                String playerName = player.getName().getString();
                                if (playerName != null && playerName.equalsIgnoreCase(name))
                                    return Optional.of(new PlayerRef(player.getUUID(), playerName));
                            }
                            return Optional.empty();
                        },
                        gateways.redactor(),
                        config == null ? 0 : config.memory.compactAtPercent,
                        config != null && config.memory.compactionEnabled);
            }
        };
        SelfAccess selfAccess = new SelfAccess() {
            @Override
            public boolean enabled() {
                return config != null && config.memory.enabled;
            }

            @Override
            public boolean chatterAvailable() {
                return true;
            }

            @Override
            public void setRoutineSpeech(UUID owner, boolean enabled) {
                dev.friendai.server.runtime.ServerRuntimeRegistry.find(server)
                        .orElseThrow(() -> new IllegalArgumentException("The crew is not available."))
                        .socialDirector()
                        .setRoutineSpeech(owner, enabled);
            }

            @Override
            public DebugLog log(UUID owner) {
                return debug.logOf(owner);
            }

            @Override
            public java.nio.file.Path logRoot(UUID owner) {
                return logRootFor(owner);
            }

            @Override
            public TranscriptBook transcript(UUID owner) {
                return transcripts.book(owner);
            }

            @Override
            public TranscriptLimits transcriptLimits() {
                return config.memory.transcriptLimits();
            }

            @Override
            public MemoryBook book(UUID owner) {
                return memory.book(owner);
            }

            @Override
            public MemoryLimits memoryLimits() {
                return config.memory.limits();
            }

            @Override
            public int promptBudget() {
                return config.agent.promptBudget;
            }

            @Override
            public int compactAtPercent() {
                return config.memory.compactAtPercent;
            }

            @Override
            public boolean compactionEnabled() {
                return config.memory.compactionEnabled;
            }

            @Override
            public UnaryOperator<String> redactor() {
                return gateways.redactor();
            }

            @Override
            public long now() {
                return System.currentTimeMillis();
            }
        };
        FriendaiTools.Builtins builtins = FriendaiTools.build(
                () -> settings.get().tasks().mineSearchRadius(),
                () -> settings.get().tasks().treeSearchRadius(),
                new ToolDependencies(
                        memoryAccess,
                        profiles,
                        companion -> perceptionContext.get(),
                        companion -> resources,
                        tradingToolAccess,
                        this,
                        this,
                        companion -> this,
                        companion -> trustAccess,
                        companion -> freeTime(),
                        this::searchHintLine,
                        placeService,
                        placedService,
                        selfAccess,
                        storage,
                        companion -> routines(),
                        new dev.friendai.server.agent.coordination.CoordinationToolAccess(server),
                        companion -> currentOrderText(companion)),
                () -> settings.get().tasks().mineCollectDrops(),
                () -> settings.get().tasks().fellCollectDrops());
        this.tools = builtins.registry();
        this.toolCatalog = builtins.catalog();
        this.restorableTaskNames = builtins.restorableTaskNames();
        this.planTools = builtins.plannable();
        this.taskTools = builtins.taskTools();
        this.plannersFacade = new PlannerFacade(
                server,
                () -> this.config,
                skills,
                planners,
                debug,
                this.perceptionContext,
                taskTools,
                planTools,
                places,
                goals,
                freeTimeService,
                tools,
                this::session,
                companion -> companion
                        .companionId()
                        .map(id -> session(id, companion.ownerUuid()))
                        .orElseGet(() -> session(companion.ownerUuid())),
                this::currentCaller,
                this);
        this.freeTime = new FreeTimeDriver(
                server,
                this,
                () -> this.config,
                settings,
                freeTimeService,
                goals,
                places,
                placeService,
                taskTools,
                planTools);
        this.lookahead = new LookaheadDriver(
                server, this, () -> this.config, goals, freeTimeService, freeTime, planTools, taskTools);
        this.freeTime.setLookahead(this.lookahead);
        this.routines = new RoutineDriver(server, this, () -> this.config, routineRepository, planTools);
        this.idleTick = new AgentIdleTick(
                server,
                () -> this.config,
                routines,
                freeTime,
                lookahead,
                goals,
                this::entryFor,
                body -> sessionFor(body).orElse(null),
                sessions::snapshot,
                (session, event) -> post(session.owner(), session.id(), event),
                owner -> dev.friendai.server.runtime.ServerRuntimeRegistry.find(server)
                        .map(runtime -> runtime.coordination().teamBlockers(owner))
                        .orElse(List.of()));
        reload(initial);
        this.conversationExtraction =
                new ConversationExtractionCoordinator(server, memory, gateways, () -> this.config, transcripts::book);
        emitStreamStart(fileLog instanceof dev.friendai.debug.LogWriterService writer ? writer.boot() : "");
    }
    /** Whether a background planning request for this body (free time or lookahead) is still pending. */
    public boolean planningInFlight(UUID owner, dev.friendai.foundation.companion.CompanionId companion) {
        if (owner == null || companion == null) return false;
        if (freeTime.planningInFlight(owner, companion)) return true;
        return lookahead != null && lookahead.planningInFlight(owner, companion);
    }

    /** Free time: the companion working on its own. */
    public FreeTimeDriver freeTime() {
        return freeTime;
    }

    /** The owner's one recurring routine. */
    public RoutineDriver routines() {
        return routines;
    }

    /** Records a direct, translated chat line in the same bounded log as brain deliveries. */
    public void logDirectDelivery(UUID owner, String translationKey) {
        // The pipeline feeds the same ring from the record below, so the line is added once.
        CompanionSession session = session(owner);
        CompanionEntity companion = session.companion();
        debug.pipeline()
                .emit(new dev.friendai.foundation.diagnostics.LogRecord(
                        0L,
                        0L,
                        dev.friendai.foundation.diagnostics.LogLevel.INFO,
                        dev.friendai.foundation.diagnostics.LogCategory.BRAIN,
                        LogKind.ASSISTANT,
                        dev.friendai.foundation.diagnostics.LogEvents.ASSISTANT_DIRECT,
                        owner,
                        companion == null ? null : companion.getUUID(),
                        session.logSession(),
                        0L,
                        0L,
                        0L,
                        0L,
                        "",
                        0L,
                        -1L,
                        "direct delivery: " + translationKey,
                        java.util.Map.of("key", translationKey),
                        null));
    }

    /**
     * Records one owner line and one direct local reply in the transcript and the companion's live history, so the
     * next model request sees the exchange without a second model turn now. The diagnostic direct-delivery record is
     * emitted exactly once here as well.
     */
    public void recordLocalExchange(
            UUID owner,
            CompanionEntity companion,
            Caller caller,
            String ownerText,
            String replyText,
            String translationKey,
            Audience audience) {
        Audience lineAudience = audience == null ? Audience.PUBLIC : audience;
        logDirectDelivery(owner, translationKey);
        if (owner == null
                || companion == null
                || caller == null
                || caller.uuid() == null
                || ownerText == null
                || ownerText.isBlank()
                || replyText == null
                || replyText.isBlank()) {
            return;
        }
        long now = System.currentTimeMillis();
        dev.friendai.foundation.companion.CompanionId companionId =
                companion.companionId().orElse(null);
        try {
            var book = transcripts.book(owner);
            String cleanOwner = gateways.redactor().apply(ownerText);
            String cleanReply = gateways.redactor().apply(replyText);
            String playerName = caller.name() == null ? "" : caller.name();
            book.add(
                    caller.uuid(),
                    playerName,
                    dev.friendai.features.memory.transcript.Speaker.PLAYER,
                    cleanOwner,
                    now,
                    lineAudience,
                    companionId);
            book.add(
                    caller.uuid(),
                    companion.getName().getString(),
                    dev.friendai.features.memory.transcript.Speaker.COMPANION,
                    cleanReply,
                    now,
                    lineAudience,
                    companionId);
        } catch (RuntimeException ignored) {
            // Transcript persistence must never break a direct local reply.
        }
        if (companionId != null) {
            brainOf(companionId)
                    .ifPresent(brain -> brain.recordLocalExchange(caller, lineAudience, ownerText, replyText));
        }
    }

    /** The durable log id of the owner's current session; empty before the brain attaches. */
    public String logSession(UUID owner) {
        return session(owner).logSession();
    }

    /** Emits a free-time record through the same durable pipeline as task records. */
    public void logFreeTime(dev.friendai.foundation.diagnostics.LogRecord record) {
        debug.pipeline().emit(record);
    }

    /**
     * The durable log id of one companion's current session, falling back to the owner's primary session when no
     * companion is named. A sibling's free-time records carry its own trace, never the primary body's.
     */
    public String logSession(CompanionEntity companion) {
        if (companion == null) {
            return "";
        }
        return sessionFor(companion).map(CompanionSession::logSession).orElse("");
    }

    /**
     * Emits one planner record for a consultation the server drives itself — a free-time shift — through the same
     * durable pipeline as the brain's own planner records.
     */
    public void logPlanner(UUID owner, PlannerAttempt attempt) {
        logPlanner(owner, null, attempt);
    }

    /**
     * Emits one planner record attributed to the companion whose shift asked for it, so a sibling's consultation
     * carries that body's id and log session. Without a companion the owner's primary body is used as before.
     */
    public void logPlanner(UUID owner, CompanionEntity companion, PlannerAttempt attempt) {
        if (attempt == null) return;
        CompanionEntity body = companion != null
                ? companion
                : CompanionManager.get(server).find(owner).orElse(null);
        String logSession = body == null ? session(owner).logSession() : logSession(body);
        debug.pipeline()
                .emit(DebugLogObserver.plannerRecord(
                        owner,
                        body == null ? null : body.getUUID(),
                        logSession,
                        logSession,
                        0L,
                        0L,
                        attempt,
                        body == null
                                ? ""
                                : body.companionId().map(Object::toString).orElse("")));
    }

    Supplier<PerceptionContext> perceptionContext() {
        return perceptionContext;
    }

    /** One planner input builder for this owner's live companion; both the brain and free time ask it. */
    PlannerInputFactory plannerInputs(UUID owner, CompanionEntity companion) {
        return plannersFacade.inputs(owner, companion);
    }
    /** Asks the owner's planner (or its test override) for a plan; may complete on any thread. */
    CompletableFuture<dev.friendai.agent.plan.PlanProposal> propose(
            UUID owner, dev.friendai.agent.plan.PlannerInput input) {
        return plannersFacade.propose(owner, input);
    }

    CompletableFuture<dev.friendai.agent.plan.PlanProposal> propose(
            UUID owner, dev.friendai.agent.plan.PlannerInput input, boolean autonomous) {
        return plannersFacade.propose(owner, input, autonomous);
    }

    CompletableFuture<dev.friendai.agent.plan.PlanProposal> propose(
            UUID owner, dev.friendai.agent.plan.PlannerInput input, BooleanSupplier cancelled) {
        return plannersFacade.propose(owner, input, cancelled);
    }

    CompletableFuture<dev.friendai.agent.plan.PlanProposal> propose(
            UUID owner, dev.friendai.agent.plan.PlannerInput input, boolean autonomous, BooleanSupplier cancelled) {
        return plannersFacade.propose(owner, input, autonomous, cancelled);
    }

    /**
     * Asks the owner's planner for one explicitly named companion's plan, attributing the attempt and instructions to
     * that companion's own session; may complete on any thread.
     */
    CompletableFuture<dev.friendai.agent.plan.PlanProposal> propose(
            UUID owner,
            CompanionEntity companion,
            dev.friendai.agent.plan.PlannerInput input,
            boolean autonomous,
            BooleanSupplier cancelled) {
        return plannersFacade.propose(owner, companion, input, autonomous, cancelled);
    }

    /** Asks the planner for one companion under an explicit principal, keeping provider settings owner-scoped. */
    CompletableFuture<dev.friendai.agent.plan.PlanProposal> propose(
            UUID owner,
            CompanionEntity companion,
            dev.friendai.agent.plan.PlannerInput input,
            boolean autonomous,
            BooleanSupplier cancelled,
            Caller consultAs) {
        return plannersFacade.propose(owner, companion, input, autonomous, cancelled, consultAs);
    }

    /** Admits a lookahead proposal through the same planner port path as an ordinary turn. */
    java.util.Optional<ToolResult> admitPrepared(
            UUID owner,
            CompanionEntity companion,
            Caller actor,
            dev.friendai.agent.plan.PlanSubject.ActiveGoal subject,
            dev.friendai.agent.goal.Goal preparedFor,
            dev.friendai.agent.plan.PlanProposal proposal) {
        return plannersFacade.admitPrepared(owner, companion, actor, subject, preparedFor, proposal);
    }
    /** Creates the owner's brain if it does not exist yet, so its task listener is installed. */
    void ensureBrain(CompanionEntity companion) {
        entryFor(companion);
    }
    /** Runs on the server thread, the way late brain work hops back. */
    void onServerThread(Runnable task) {
        scheduler.execute(task);
    }
    /** Rebuilds the LLM client from the config. A broken profile gives a gateway that reports the problem. */
    public void reload(ServerConfig cfg) {
        this.config = cfg;
        gateways.reload(cfg);
    }
    /** Test hook: use this planner instead of the model-backed one for one owner, on every body of that owner. */
    public void setPlannerOverride(UUID owner, dev.friendai.agent.plan.Planner planner) {
        if (planner == null) {
            plannerOverrides.remove(owner);
        } else {
            plannerOverrides.put(owner, planner);
        }
        for (CompanionSession session : sessions.of(owner)) {
            session.plannerOverride(planner);
        }
    }
    /** The effective model used for plan drafting, after unknown or unusable profiles fall back. */
    public String plannerModel() {
        return plannersFacade.model();
    }
    /** Adds an operator-only planner lifecycle entry. Call on the server thread. */
    public void plannerDebug(UUID owner, String text) {
        plannersFacade.debugLog(owner, text);
    }

    /** Masks every configured secret; applied to text read back out of stored records. */
    public UnaryOperator<String> redactor() {
        return gateways.redactor();
    }

    public String activeProvider() {
        return gateways.activeProvider();
    }

    public boolean modelUsable() {
        return gateways.usable();
    }

    public String activeModel() {
        return gateways.activeModel();
    }
    /** Test hook: use this gateway instead of the configured one for one owner. */
    public void setGatewayOverride(UUID owner, LlmGateway gateway) {
        session(owner).gatewayOverride(gateway);
    }

    /** Test hook: use this gateway instead of the configured one for one explicitly named companion. */
    public void setGatewayOverride(CompanionId id, LlmGateway gateway) {
        sessionForId(id).gatewayOverride(gateway);
    }

    /** Test hook: wrap the speaker of one owner's brain. Must be set before the brain is created. */
    public void setSpeakerWrapper(UUID owner, UnaryOperator<Speaker> wrapper) {
        session(owner).speakerWrapper(wrapper);
    }

    /** Test hook: wrap the speaker of one explicitly named companion. Must be set before its brain is created. */
    public void setSpeakerWrapper(CompanionId id, UnaryOperator<Speaker> wrapper) {
        sessionForId(id).speakerWrapper(wrapper);
    }

    /** One companion's session by identity, created empty when it has none yet; the body supplies its owner. */

    /**
     * The item ids the live primary goal's own checks name, so perception can keep a rare required item in the
     * inventory line even when bulk stacks would fill it. Bounded to a small set and read from the goal board only.
     */
    private java.util.Set<String> goalCriticalItems(UUID owner) {
        var primary = goals.board(owner).primary().orElse(null);
        if (primary == null) return java.util.Set.of();
        java.util.LinkedHashSet<String> items = new java.util.LinkedHashSet<>();
        for (var criterion : primary.criteria()) {
            if (items.size() >= 6) break;
            criterion.check().ifPresent(guard -> {
                String item = itemOfGuard(guard);
                if (!item.isBlank()) items.add(item);
            });
        }
        return java.util.Set.copyOf(items);
    }

    /** The item a guard checks, for the guards that name one; empty for every other guard. */
    private static String itemOfGuard(dev.friendai.execution.queue.Guard guard) {
        if (guard instanceof dev.friendai.execution.queue.Guard.HasItem has) return has.item();
        if (guard instanceof dev.friendai.execution.queue.Guard.Possesses has) return has.item();
        if (guard instanceof dev.friendai.execution.queue.Guard.PickedUp has) return has.item();
        if (guard instanceof dev.friendai.execution.queue.Guard.HandedOver has) return has.item();
        return "";
    }

    private CompanionSession sessionForId(CompanionId id) {
        UUID owner = CompanionManager.get(server)
                .findById(id)
                .map(CompanionEntity::ownerUuid)
                .orElseThrow(() -> new IllegalArgumentException("no loaded companion for " + id));
        return session(id, owner);
    }

    /** The owner's primary companion's brain; a caller that names a companion uses {@link #brainOf(CompanionId)}. */
    public Optional<CompanionBrain> brainOf(UUID owner) {
        return primarySession(owner).map(CompanionSession::brain);
    }

    /** One explicitly named companion's brain. */
    public Optional<CompanionBrain> brainOf(CompanionId id) {
        return sessions.get(id).map(CompanionSession::brain);
    }

    /** Every loaded companion's brain for one owner, in roster order, so a proposal can be found on any sibling. */
    public java.util.List<CompanionBrain> brainsOf(UUID owner) {
        java.util.List<CompanionBrain> brains = new java.util.ArrayList<>();
        for (CompanionSession session : sessions.of(owner)) {
            if (session.brain() != null) brains.add(session.brain());
        }
        return brains;
    }

    /** The owner's primary session; empty when it has no brain attached. */
    public Optional<CompanionSession> find(UUID owner) {
        return primarySession(owner);
    }

    /** One explicitly named companion's session, empty until something has attached a brain to it. */
    public Optional<CompanionSession> find(CompanionId id) {
        return sessions.get(id);
    }

    /** Companions that still wait for this player's answer to a question they asked on this channel. */
    public List<CompanionId> pendingQuestionHolders(UUID caller, Audience audience, String text) {
        if (caller == null || audience == null) return List.of();
        List<CompanionId> holders = new ArrayList<>();
        for (CompanionSession session : sessions.snapshot()) {
            if (session.hasPendingQuestion(caller, audience, text)) holders.add(session.id());
        }
        return List.copyOf(holders);
    }

    /** One explicitly named companion's session, attached to its body now; creates the session when needed. */
    public Optional<CompanionSession> entryForId(CompanionId id) {
        return Optional.ofNullable(CompanionManager.get(server).findById(id).orElse(null))
                .flatMap(this::entryFor);
    }

    public DebugService debug() {
        return debug;
    }

    public List<String> toolNames() {
        return tools.specs().stream().map(ToolSpec::name).toList();
    }

    public List<String> toolNames(AccessLevel access) {
        return tools.specs(access).stream().map(ToolSpec::name).toList();
    }

    public List<ToolRegistry.Registration> toolRegistrations() {
        return tools.registrations();
    }

    public List<dev.friendai.agent.tools.ToolMeta> toolMetadata() {
        return toolCatalog.all();
    }
    /** The system prompt the owner's next LLM request would carry; empty if they have no companion. */
    public Optional<String> currentPrompt(UUID owner) {
        return currentPrompt(owner, null);
    }

    /** The system prompt for the selected companion's next turn. */
    public Optional<String> currentPrompt(UUID owner, CompanionId target) {
        return (target == null ? entryFor(owner) : entryForId(target))
                .map(session -> session.brain().currentSystemPrompt());
    }

    /** Runs a tool by hand, as if the model had called it. Never throws. */
    public ToolResult runTool(UUID owner, String name, String argsJson) {
        CompanionEntity companion = CompanionManager.get(server).find(owner).orElse(null);
        return companion == null ? ToolResult.error("No companion") : runTool(companion, name, argsJson);
    }

    /** Runs an operator's manual tool call against the body selected in the menu. */
    public ToolResult runTool(CompanionEntity companion, String name, String argsJson) {
        UUID owner = companion.ownerUuid();
        if (owner == null) return ToolResult.error("No companion");
        entryFor(companion);
        DebugLog log = debug.logOf(owner);
        log.add(LogKind.MANUAL, "run " + name + " " + argsJson);
        JsonObject args = null;
        try {
            JsonElement parsed = JsonParser.parseString(argsJson);
            args = parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            // stays null: the registry reports invalid JSON arguments
        }
        // A manual run acts for the owner, with the owner's identity, so owner-scoped records resolve correctly.
        ToolResult result = tools.bind(companion)
                .execute(new ToolCall("manual", name, args, argsJson, null), new Caller(owner, "", AccessLevel.OWNER));
        log.add(LogKind.MANUAL, "result: " + (result.error() ? "ERROR " : "") + result.content());
        return result;
    }

    /**
     * Whether a tool queues a plannable task and may therefore be handed to a teammate. Instant controls, queue edits
     * and the team tools themselves are not assignable work.
     */
    public boolean assignableTool(String name) {
        if (name == null) {
            return false;
        }
        TaskToolDefinition definition = planTools.get(name.strip());
        // A queueable task lands in the target's queue; an interrupting tool starts immediately and is not an
        // assignment the team plan can own.
        return definition != null && !definition.queueTraits().interrupts();
    }

    /** Runs a local order with the caller's real access; a guest must not inherit the owner's level. */
    public ToolResult runTool(UUID owner, ToolCall call, Caller caller) {
        CompanionEntity companion = CompanionManager.get(server).find(owner).orElse(null);
        if (companion == null) {
            return ToolResult.error("No companion");
        }
        return runTool(companion, call, caller);
    }

    /** Runs a local order against one explicitly named body; the caller must already be authorised for its owner. */
    public ToolResult runTool(CompanionEntity companion, ToolCall call, Caller caller) {
        UUID owner = companion.ownerUuid();
        if (owner == null) {
            return ToolResult.error("No companion");
        }
        entryFor(companion);
        DebugLog log = debug.logOf(owner);
        log.add(LogKind.MANUAL, "local " + call.name() + " " + call.rawArguments());
        ToolResult result = tools.bind(companion).execute(call, caller);
        log.add(LogKind.MANUAL, "result: " + (result.error() ? "ERROR " : "") + result.content());
        return result;
    }

    /**
     * Runs one explicit owner-ordered control through the same executor the model turn uses, including the free-time
     * owner-order check and stop handling. The caller must already have verified the sender is the companion's owner.
     */
    public ToolResult runOwnerOrder(CompanionEntity companion, ToolCall call, String playerName) {
        UUID owner = companion.ownerUuid();
        if (owner == null) {
            return ToolResult.error("No companion");
        }
        entryFor(companion);
        companion.clearAutoRegroup();
        DebugLog log = debug.logOf(owner);
        log.add(LogKind.MANUAL, "local order " + call.name() + " " + call.rawArguments());
        Caller caller = new Caller(owner, playerName == null ? "" : playerName, AccessLevel.OWNER);
        ToolResult result =
                endsFreeTime(owner, companion, tools.bind(companion)).execute(call, caller, true);
        log.add(LogKind.MANUAL, "result: " + (result.error() ? "ERROR " : "") + result.content());
        return result;
    }
    /** Posts a chat-style message to the owner's brain. False if they have no companion. */
    public boolean sendMessage(UUID owner, String playerName, String text) {
        return sendMessage(owner, null, playerName, text);
    }

    /** Posts a chat-style message to the selected companion's brain. */
    public boolean sendMessage(UUID owner, CompanionId target, String playerName, String text) {
        if ((target == null ? entryFor(owner) : entryForId(target)).isEmpty()) return false;
        post(owner, target, new BrainEvent.PlayerSaid(owner, playerName, text, BrainEvent.Source.CHAT));
        return true;
    }

    public void post(UUID owner, BrainEvent event) {
        post(owner, null, event);
    }

    /**
     * Posts one event to one explicitly named companion, or to the owner's primary when {@code target} is null.
     *
     * <p>The owner-wide bookkeeping a player line triggers (nudge reset, activity, profile observation) runs once
     * for the owner whoever hears the line; only the brain that posts it is narrowed to the target.
     */
    public void post(UUID owner, CompanionId target, BrainEvent event) {
        if (event instanceof BrainEvent.PlayerSaid said) {
            session(owner).resetNudgeStreak();
            if (owner.equals(said.playerUuid())) {
                lookahead.invalidate(owner);
                CompanionId addressed =
                        target != null ? target : primaryId(owner).orElse(null);
                freeTime.ownerActivity(owner, addressed, FreeTimeDriver.now());
                dev.friendai.server.runtime.ServerRuntimeRegistry.find(server)
                        .ifPresent(runtime -> runtime.coordination().interruptConversations(owner));
                clearOtherSocialQuestions(owner, target, said);
                session(owner)
                        .profileObserver()
                        .observe(
                                said.playerName(),
                                said.text(),
                                config != null && config.memory.enabled,
                                config == null ? MemoryLimits.DEFAULTS : config.memory.limits(),
                                System.currentTimeMillis());
            }
        }
        Optional<CompanionSession> session = target == null
                ? entryFor(owner)
                : CompanionManager.get(server).findById(target).flatMap(this::entryFor);
        session.ifPresent(entry -> entry.brain().post(event));
    }

    /**
     * A new owner line ends every companion's pending small-talk question except the one this line answers. The
     * answer keeps its question so the turn that receives it can resolve it with the earlier-question context.
     */
    private void clearOtherSocialQuestions(UUID owner, CompanionId target, BrainEvent.PlayerSaid said) {
        CompanionId recipient = target;
        if (recipient == null) {
            recipient = entryFor(owner).map(CompanionSession::id).orElse(null);
        }
        for (CompanionSession session : sessions.of(owner)) {
            if (session.brain() == null) {
                continue;
            }
            if (session.id().equals(recipient) && session.hasPendingQuestion(owner, said.audience(), said.text())) {
                continue;
            }
            session.brain().clearSocialQuestions();
        }
    }

    /** Clears every companion's pending social question of one owner, for a dimension change or interrupt. */
    public void clearSocialQuestions(UUID owner) {
        if (owner == null) return;
        for (CompanionSession session : sessions.of(owner)) {
            if (session.brain() != null) {
                session.brain().clearSocialQuestions();
            }
        }
    }

    /** The owner's primary identity from the roster, when it is known and still live. */
    private Optional<CompanionId> primaryId(UUID owner) {
        return CompanionManager.get(server).primaryId(owner);
    }

    /**
     * The owner's primary session, for the owner-keyed compatibility adapter. A companion the roster does not know
     * yet (a world that predates it) resolves through its stable legacy identity, which is what its body's own save
     * carries, so a migrated world keeps exactly one session.
     */
    Optional<CompanionSession> primarySession(UUID owner) {
        Optional<CompanionId> primary = primaryId(owner);
        if (primary.isPresent()) {
            return sessions.get(primary.get());
        }
        return CompanionManager.get(server)
                .find(owner)
                .flatMap(body -> body.companionId())
                .flatMap(sessions::get);
    }

    /** The owner's primary session, created empty when it does not exist yet (the legacy owner-keyed adapter). */
    private CompanionSession session(UUID owner) {
        return session(primaryOrLegacy(owner), owner);
    }

    /** One companion's session, created empty when it does not exist yet. */
    private CompanionSession session(CompanionId id, UUID owner) {
        return sessions.getOrCreate(id, key -> {
            // A live session keeps a direct reference to this book; pin it so cache eviction cannot detach it.
            memory.pinOwner(owner);
            transcripts.pinOwner(owner);
            CompanionSession created = new CompanionSession(key, owner, memory.book(owner));
            dev.friendai.agent.plan.Planner override = plannerOverrides.get(owner);
            if (override != null) created.plannerOverride(override);
            return created;
        });
    }

    /** The session of one body the caller already holds, without touching the manager again. */
    private void forgetCorrelation(UUID owner, CompanionSession session) {
        CompanionEntity body = session.companion();
        if (body != null) {
            debug.clearCorrelation(owner, body.getUUID(), session.logSession());
        }
    }

    Optional<CompanionSession> sessionFor(CompanionEntity companion) {
        if (companion == null || companion.ownerUuid() == null) return Optional.empty();
        return companion.companionId().flatMap(sessions::get);
    }

    /** The owner's primary identity, or the deterministic legacy one when the roster does not know the owner yet. */
    private CompanionId primaryOrLegacy(UUID owner) {
        return primaryId(owner).orElseGet(() -> CompanionId.legacy(owner));
    }

    /** The live session for an owner's primary companion, with its brain attached to the current body. */
    private Optional<CompanionSession> entryFor(UUID owner) {
        Optional<CompanionEntity> companion = CompanionManager.get(server).find(owner);
        return companion.isPresent() ? entryFor(companion.get()) : Optional.empty();
    }

    /** The live session for one explicitly named body, with its brain attached to that body. */
    private Optional<CompanionSession> entryFor(CompanionEntity companion) {
        if (!acceptingWork) return Optional.empty();
        UUID owner = companion.ownerUuid();
        CompanionId id = companion.companionId().orElse(null);
        if (owner == null || id == null) return Optional.empty();
        // A compatibility caller may have prepared an empty session under the owner's provisional legacy id before
        // this body existed (a test hook, an observer); it must become this identity's session, not be abandoned.
        sessions.adopt(CompanionId.legacy(owner), id);
        CompanionSession session = session(id, owner);
        if (session.owner() == null || !session.owner().equals(owner)) {
            // The same logical id under a different owner is not this companion; never reuse another owner's state.
            UUID previousOwner = session.owner();
            forgetCorrelation(owner, session);
            session.invalidateBrain();
            sessions.remove(id);
            if (previousOwner != null && sessions.of(previousOwner).isEmpty()) {
                memory.unpinOwner(previousOwner);
                transcripts.unpinOwner(previousOwner);
            }
            session = session(id, owner);
        }
        if (session.brain() == null || session.companion() != companion) {
            if (session.brain() != null) session.invalidateBrain();
            create(session, companion);
        }
        return Optional.of(session);
    }

    public dev.friendai.agent.turn.SkillTurnSession skillSession(UUID owner) {
        return ownerSkills.turn(owner);
    }

    public dev.friendai.foundation.teaching.TeachingContext teachingContext(UUID owner) {
        return ownerSkills.teachingContext(owner);
    }

    public void skillOutcome(
            UUID owner, String id, dev.friendai.foundation.teaching.TeachingContext.OutcomeKind kind, String summary) {
        ownerSkills.outcome(owner, id, kind, summary);
    }

    @Override
    public dev.friendai.agent.goal.GoalService goals(ServerLevel level) {
        if (level.getServer() != server) throw new IllegalArgumentException("goal access belongs to another server");
        return goals;
    }

    @Override
    public void goalOutcome(ServerLevel level, UUID owner, GoalBoard.Finished outcome) {
        if (level.getServer() != server) {
            return;
        }
        var goal = outcome.goal();
        boolean abandoned = goal.status() == GoalStatus.ABANDONED;
        ownerSkills.outcome(
                owner,
                "goal:" + goal.id(),
                abandoned ? OutcomeKind.GOAL_FAILURE : OutcomeKind.GOAL_SUCCESS,
                goal.text(),
                abandoned ? outcome.reason() : "");
    }

    @Override
    public ToolResult request(UUID owner, String id) {
        return ownerSkills.request(owner, id);
    }

    @Override
    public ToolResult list(UUID owner, int page) {
        return ownerSkills.list(owner, page);
    }

    @Override
    public ToolResult help() {
        return ownerSkills.help();
    }

    @Override
    public ToolResult teach(UUID owner, Caller caller, JsonObject args) {
        return ownerSkills.teach(owner, caller, args);
    }

    /**
     * Stops one companion's work and model turn, from chat, voice, the menu, a named command or a named local order.
     *
     * <p>The named companion is the whole scope. A sibling keeps its work and its turn: the owner's free-time shift
     * is ended only when this body is the one carrying it, because free time is owner-scoped and runs on the primary.
     */
    public void stopOne(CompanionEntity companion, String reason) {
        UUID owner = companion.ownerUuid();
        CompanionId id = companion.companionId().orElse(null);
        if (owner != null) {
            // The named companion is the scope: only its own free-time shift ends, and only its own planner answer is
            // invalidated, so stopping one body never silently ends a sibling's shift.
            freeTime.stop(owner, id, reason, dev.friendai.agent.autonomy.ShiftStopWhen.OWNER_SPOKE);
        }
        if (owner != null) {
            if (id != null) lookahead.invalidate(owner, id);
            else lookahead.invalidate(owner);
        }
        if (owner != null
                && id != null
                && CompanionManager.get(server)
                        .roster()
                        .roster()
                        .primaryId(owner)
                        .equals(java.util.Optional.of(id))) {
            // The owner's stop on the leader also closes the team plan; the normal stop line is the only message.
            dev.friendai.server.runtime.ServerRuntimeRegistry.find(server)
                    .ifPresent(runtime -> runtime.coordination().stopTeamAssignments(owner));
        }
        var coordinator = companion.executionCoordinator();
        coordinator.markStoppedByOrder();
        coordinator.stop(reason);
        if (id != null) {
            sessions.get(id).ifPresent(session -> {
                if (session.brain() != null) session.brain().cancel();
            });
        }
    }

    /** Drops every companion's live conversation after the owner cleared the transcript; owner-wide. */
    public void clearConversationHistory(UUID owner) {
        // An extraction still holding lines from the cleared transcript, or already in the air, must not write them
        // back: the coordinator's watermark makes that pass drop silently instead of resurrecting deleted material.
        conversationExtraction.onTranscriptCleared(owner);
        // A plan prepared from the cleared lines must not be admitted after the clear: drop lookahead and in-flight
        // free-time planning for the owner.
        lookahead.invalidate(owner);
        freeTime.invalidatePlanning(owner);
        for (CompanionSession session : sessions.of(owner)) {
            if (session.brain() != null) session.brain().clearConversationHistory();
        }
    }

    /** Cancels every in-flight turn of the owner's companions; owner-wide, so revocation and logout reach all. */
    public void cancel(UUID owner) {
        lookahead.invalidate(owner);
        for (CompanionSession session : sessions.of(owner)) {
            if (session.brain() != null) session.brain().cancel();
        }
    }

    /** Cancels only one companion's in-flight turn, leaving its siblings' turns untouched. */
    public void cancel(UUID owner, CompanionId companion) {
        if (companion == null) {
            cancel(owner);
            return;
        }
        lookahead.invalidate(owner, companion);
        sessions.get(companion).ifPresent(session -> {
            if (session.brain() != null) session.brain().cancel();
        });
    }

    /**
     * One companion's body is gone (death, dismissal, unload): drop its brain and any planner answer for it.
     *
     * <p>The free-time driver is owner-scoped, so it is invalidated only when the owner has no live session left;
     * a sibling that is still working must not lose its shift because another body unloaded.
     */
    public void onCompanionRemoved(UUID owner) {
        lookahead.invalidate(owner);
        for (CompanionSession session : sessions.of(owner)) {
            forgetCorrelation(owner, session);
            session.invalidateBrain();
            debug.forgetCompanion(session.id());
        }
        freeTime.onCompanionInvalidated(owner);
    }

    /** One explicitly named companion went away; its siblings keep their sessions and work. */
    public void onCompanionRemoved(UUID owner, CompanionId id) {
        lookahead.invalidate(owner, id);
        // A retired identity's goal links can never be driven again; releasing them lets the owner's goal take a new
        // plan instead of waiting on a body that will never return.
        if (id != null) {
            goals.board(owner).releasePlanForOwner(id);
            goals.save(owner);
        }
        debug.forgetCompanion(id);
        sessions.get(id).ifPresent(session -> {
            if (session.owner().equals(owner)) {
                forgetCorrelation(owner, session);
                session.invalidateBrain();
            }
        });
        // The session outlives its brain (it holds the collected facts), so an empty session says nothing about
        // whether a body is left; the loaded roster does. With none left, a planner answer still in flight has no
        // body it could ever reach.
        if (CompanionManager.get(server).loadedForOwner(owner).isEmpty()) {
            freeTime.onCompanionInvalidated(owner);
        } else {
            freeTime.onCompanionInvalidated(owner, id);
        }
    }

    /** Invalidates every body's entity-bound work; used where the replacement's identity is not known. */
    public void onEntityReplaced(UUID owner) {
        onCompanionRemoved(owner);
    }

    /** Invalidates one replaced body's work before it receives a new session brain; siblings keep theirs. */
    public void onEntityReplaced(UUID owner, CompanionId id) {
        onCompanionRemoved(owner, id);
    }

    /** The owner left the game: keep the task (a build can resume), but make no progress while they are away. */
    public void onOwnerLeft(UUID owner) {
        conversationExtraction.onOwnerLeft(owner);
        freeTime.onOwnerLeft(owner);
        cancel(owner);
        lookahead.invalidate(owner);
        // A turn already parked behind the gate belongs to nobody now; the owner rejoins with a fresh place in line.
        requestGate.forget(owner);
        // The checkability view describes one turn's reading of the goal board; a later join captures it again.
        // The collected facts and the session itself stay: the session's task-event sink is what routes an
        // offline free-time result to the driver, and a goal's evidence must survive a logout.
        goalOutcomes.forget(owner);
        debug.forget(owner);
        boolean allowOffline = config != null && config.freeTime.whileOffline;
        for (CompanionEntity companion : CompanionManager.get(server).loadedForOwner(owner)) {
            if (allowOffline && companion.executionCoordinator().hasOwnerGuardedWork()) {
                // Independent steps may finish; steps guarded by owner presence wait for the meeting on their own.
                continue;
            }
            if (companion.creativeMode()) companion.executionCoordinator().cancelForCapabilityChange();
            companion.executionCoordinator().suspend();
        }
    }

    /** The owner came back to still-loaded companions; every body's offline shift settles once. */
    public void onOwnerJoined(UUID owner) {
        CompanionManager.get(server)
                .loadedForOwner(owner)
                .forEach(c -> c.executionCoordinator().resume());
        freeTime.onOwnerJoined(owner);
        conversationExtraction.onOwnerJoined(owner);
    }

    /**
     * Applies owner-wide policy to every live body of the owner, not only the primary: a sibling holds the same
     * authority ledger and must leave the world with its owner exactly like the primary does.
     */
    private void suspendEvery(UUID owner) {
        for (CompanionEntity companion : CompanionManager.get(server).loadedForOwner(owner)) {
            if (companion.creativeMode()) companion.executionCoordinator().cancelForCapabilityChange();
            companion.executionCoordinator().suspend();
        }
    }

    public TaskRestoreRegistry taskRestoreRegistry() {
        return new TaskRestoreRegistry(taskTools, planTools, restorableTaskNames, settings, this::currentCaller);
    }

    /**
     * The task tools this server registered, for the checks a retry runs before it replays anything. The menu button
     * and the model's queue edit answer from the same definitions, so neither can replay a tool the other refuses.
     */
    public Map<String, TaskToolDefinition> taskTools() {
        return taskTools;
    }

    /** Installs event routing before TaskPersistenceCoordinator publishes any restore notices. */
    public void prepareForTaskRestore(CompanionEntity companion) {
        if (companion != null && companion.ownerUuid() != null) entryFor(companion);
    }

    /**
     * The owner's trust book changed: every job admitted under the old grant is rechecked against the live book on
     * every live body, so a revoked player's running, frozen or restored order stops instead of finishing with
     * authority it no longer has. A sibling is not spared because the primary's queue was the one checked.
     */
    public void authorityChanged(UUID owner) {
        CompanionManager.get(server)
                .loadedForOwner(owner)
                .forEach(companion -> companion.executionCoordinator().revalidateAuthority());
    }

    /** Reconstructs a caller from current owner/trust data; queue saves never carry an access level. */
    private Caller currentCaller(UUID owner, UUID principal) {
        if (principal == null) return new Caller(null, "", AccessLevel.GUEST);
        AccessLevel access = principal.equals(owner)
                ? AccessLevel.OWNER
                : owner != null && memory.book(owner).isTrusted(principal) ? AccessLevel.TRUSTED : AccessLevel.GUEST;
        return new Caller(principal, "", access);
    }

    @Override
    public Caller currentCaller(CompanionEntity companion, UUID principal) {
        return currentCaller(companion.ownerUuid(), principal);
    }

    /** The phrase the owner used in the active player turn; empty when the turn is an event or a panel edit. */
    public String currentOrderText(CompanionEntity companion) {
        return sessionFor(companion)
                .filter(session -> session.brain() != null)
                .map(session -> session.brain().currentPlayerText())
                .orElse("");
    }

    @Override
    public void goalCreated(CompanionEntity companion, Goal goal) {
        UUID owner = companion.ownerUuid();
        CompanionSession session = sessionFor(companion).orElse(null);
        if (session == null || session.brain() == null) return;
        long turn = session.brain().playerTurnId(owner);
        if (turn > 0) session.noteCreatedGoal(turn, goal.id());
    }

    /**
     * Whether a goal's plan link names this body's plan. A recorded plan owner always decides; a legacy link with no
     * owner matches only when this body is the unique loaded holder of that plan number.
     */
    static boolean goalMatchesPlan(
            UUID owner, dev.friendai.agent.goal.Goal goal, long planId, CompanionEntity companion) {
        if (goal == null || goal.planId() != planId || companion == null) return false;
        CompanionId bodyId = companion.companionId().orElse(null);
        if (goal.planOwner() != null) return goal.planOwner().equals(bodyId);
        if (bodyId == null || companion.level() == null || companion.level().getServer() == null) return false;
        java.util.List<CompanionEntity> holders =
                CompanionManager.get(companion.level().getServer()).loadedForOwner(owner).stream()
                        .filter(body ->
                                body.executionCoordinator().queue().plan(planId).isPresent())
                        .toList();
        return holders.size() == 1
                && bodyId.equals(holders.getFirst().companionId().orElse(null));
    }

    @Override
    public Optional<String> rejectExistingPlan(CompanionEntity companion, UUID owner, long planId, String objective) {
        var board = goals.board(owner);
        if (board.all().stream().anyMatch(goal -> goalMatchesPlan(owner, goal, planId, companion))) {
            return Optional.of("the plan already serves a goal");
        }
        var queue = companion.executionCoordinator().queue();
        var plan = queue.plan(planId).orElse(null);
        if (plan == null) return Optional.of("the requested plan is no longer queued");
        var jobs = queue.jobsOfPlan(planId);
        if (jobs.stream().anyMatch(job -> !owner.equals(job.principal()))
                || (plan.definition() != null && !planOwnedBy(plan.definition().nodes(), owner))
                || (jobs.isEmpty() && plan.definition() == null)) {
            return Optional.of("the requested plan is not owned by the goal owner");
        }
        if (!plan.goal().strip().equalsIgnoreCase(objective.strip())) {
            return Optional.of("the plan objective does not match this goal");
        }
        return Optional.empty();
    }

    private static boolean planOwnedBy(List<PlanNode> nodes, UUID owner) {
        return nodes.stream().allMatch(node -> switch (node) {
            case PlanNode.Action action -> owner.equals(action.step().principal());
            case PlanNode.Conditional branch ->
                planOwnedBy(branch.thenNodes(), owner) && planOwnedBy(branch.elseNodes(), owner);
            case PlanNode.Repeat repeat -> planOwnedBy(repeat.body(), owner);
        });
    }

    @Override
    public Optional<Goal> goalForPlan(CompanionEntity companion, Caller caller, Long goalId) {
        UUID owner = companion.ownerUuid();
        if (owner == null || !owner.equals(caller.uuid())) {
            if (goalId != null) throw new IllegalArgumentException("only the owner may link a goal");
            return Optional.empty();
        }
        if (goalId == null) {
            CompanionSession session = sessionFor(companion).orElse(null);
            if (session == null || session.brain() == null) return Optional.empty();
            long sameTurnGoal = session.goalCreatedInTurn(session.brain().playerTurnId(owner));
            if (sameTurnGoal == 0) return Optional.empty();
            goalId = sameTurnGoal;
        }
        var goal = goals.board(owner).find(goalId).orElse(null);
        // A link to a plan that is no longer queued names work that ended without this session seeing its boundary
        // (a restart archived it, a capability change cleared the queue); the goal may take the next plan, whose
        // link replaces the stale id. The plan number alone is not evidence: it is counted per companion queue, so
        // the recorded owner decides which body's queue is asked, and a legacy link falls back to the owner's bodies.
        if (goal == null) {
            throw new IllegalArgumentException("goal #" + goalId
                    + " was not found; use goal_list to find the stored goal id and its exact objective");
        }
        if (goal.status() != GoalStatus.ACTIVE) {
            throw new IllegalArgumentException("goal #" + goal.id() + " is "
                    + goal.status().name().toLowerCase(java.util.Locale.ROOT)
                    + ", not active; stored objective: \"" + goal.text() + "\"");
        }
        if (goalPlanLive(owner, goal, companion)) {
            CompanionEntity holder = goalPlanHolder(owner, goal, companion);
            String where = holder == null ? "" : " on " + holder.getName().getString();
            throw new IllegalArgumentException("goal #" + goal.id() + " already has live plan #" + goal.planId() + where
                    + "; stored objective: \"" + goal.text()
                    + "\"; use queue_show to inspect that plan or queue_edit to change it");
        }
        return Optional.of(goal);
    }

    /** Whether the goal's linked plan is still queued on the body that owns it, or on a legacy link's body. */
    private boolean goalPlanLive(UUID owner, Goal goal, CompanionEntity acting) {
        if (goal == null || goal.planId() <= 0) {
            return false;
        }
        CompanionId planOwner = goal.planOwner();
        if (planOwner != null) {
            CompanionEntity holder =
                    CompanionManager.get(server).findById(planOwner).orElse(null);
            if (holder != null)
                return holder.executionCoordinator().queue().plan(goal.planId()).isPresent();
            // No loaded body: parked only while the owner's roster still lists it as a live companion. A retired
            // identity's plan is gone for good, so the goal must be free to take a new plan instead of waiting on
            // a body that will never return.
            boolean liveRosterEntry = CompanionManager.get(server)
                    .roster()
                    .roster()
                    .entry(planOwner)
                    .filter(entry -> entry.owner().equals(owner))
                    .filter(entry ->
                            CompanionManager.get(server).roster().roster().live(planOwner))
                    .isPresent();
            return liveRosterEntry;
        }
        if (acting.executionCoordinator().queue().plan(goal.planId()).isPresent()) {
            return true;
        }
        return CompanionManager.get(server).loadedForOwner(owner).stream()
                .anyMatch(body ->
                        body.executionCoordinator().queue().plan(goal.planId()).isPresent());
    }

    /**
     * The loaded body that actually holds the goal's plan, or null when no body does. Used by the prompt so a
     * sibling reads the live plan and its status instead of "no longer queued".
     */
    private CompanionEntity goalPlanHolder(UUID owner, Goal goal, CompanionEntity acting) {
        if (goal == null || goal.planId() <= 0) {
            return null;
        }
        CompanionId planOwner = goal.planOwner();
        if (planOwner != null) {
            return CompanionManager.get(server)
                    .findById(planOwner)
                    .filter(body -> body.executionCoordinator()
                            .queue()
                            .plan(goal.planId())
                            .isPresent())
                    .orElse(null);
        }
        // A legacy link names no body, and plan ids are counted per companion queue: the goal belongs to the unique
        // loaded holder, or to no one when two siblings carry the same number. Picking the first was a coin toss.
        java.util.List<CompanionEntity> holders = CompanionManager.get(server).loadedForOwner(owner).stream()
                .filter(body ->
                        body.executionCoordinator().queue().plan(goal.planId()).isPresent())
                .toList();
        return holders.size() == 1 ? holders.getFirst() : null;
    }

    @Override
    public void onPlanQueued(CompanionEntity companion) {
        retainReferencedGoals(companion);
    }

    @Override
    public PlanDefinition splitLeaderPlan(CompanionEntity companion, Caller caller, PlanDefinition plan) {
        var runtime =
                dev.friendai.server.runtime.ServerRuntimeRegistry.find(server).orElse(null);
        return runtime == null ? plan : runtime.coordination().splitLeaderPlan(companion, caller, plan);
    }

    /**
     * Queues one already-divided teammate slice through the ordinary plan path, without linking an owner goal or
     * running order admission a second time. The caller owns the returned plan id and its job refs.
     */
    public long queueCrewSlice(CompanionEntity worker, Caller caller, JsonArray steps) {
        java.util.Set<Long> before = new java.util.HashSet<>();
        for (PlanRecord plan : worker.executionCoordinator().queue().plans()) {
            before.add(plan.id());
        }
        JsonObject args = new JsonObject();
        args.add("steps", steps);
        ToolResult result = QueueTools.addCrewSlicePlan(this, worker, caller, args, planTools);
        if (result.error()) {
            throw new IllegalStateException(result.content());
        }
        for (PlanRecord plan : worker.executionCoordinator().queue().plans()) {
            if (!before.contains(plan.id())) {
                return plan.id();
            }
        }
        throw new IllegalStateException("the teammate plan did not enter the queue");
    }

    @Override
    public void linkPlan(CompanionEntity companion, long planId, Goal snapshot) {
        UUID owner = companion.ownerUuid();
        var board = goals.board(owner);
        if (board.find(snapshot.id()).filter(snapshot::equals).isEmpty()) {
            throw new IllegalArgumentException("the goal changed before the plan could be linked");
        }
        // The places this plan will build at become the goal's own evidence scope, kept after the plan ends.
        var definition = companion
                .executionCoordinator()
                .queue()
                .plan(planId)
                .map(dev.friendai.execution.queue.PlanRecord::definition)
                .orElse(null);
        board.linkPlan(
                snapshot.id(),
                planId,
                sitesInCompanionWorld(companion, definition),
                companion.companionId().orElse(null));
        goals.save(owner);
    }

    /**
     * The places a goal's plan will build at, with the companion's own world filled in for a build step that names
     * none: completion is proved where the companion builds, and the same XYZ in another dimension is another place.
     */
    private static java.util.List<OrderIntent.BuildNeed> sitesInCompanionWorld(
            CompanionEntity companion, dev.friendai.execution.queue.PlanDefinition plan) {
        return dev.friendai.agent.goal.GoalCoverage.sitesInWorld(
                plan, companion.level().dimension().identifier().toString());
    }

    @Override
    public java.util.Optional<OrderIntent> orderForNewPlan(
            CompanionEntity companion,
            Caller caller,
            java.util.Optional<Goal> linked,
            String objective,
            dev.friendai.execution.queue.PlanDefinition plan) {
        // A linked goal's own stored order is the contract; a goal that carried none measures nothing.
        if (linked.isPresent())
            return java.util.Optional.of(linked.get().intent().withBuildSites(sitesInCompanionWorld(companion, plan)));
        // Without a goal the order is the line the owner just spoke, or - when no player turn is live, as for a menu
        // request or a restored session - the plan's own objective. A trusted guest's plan answers somebody else's
        // order, so it is measured against nothing.
        if (companion == null || caller == null || caller.access() != AccessLevel.OWNER) {
            return java.util.Optional.empty();
        }
        String text = currentOrderText(companion);
        if (text.isBlank()) text = objective;
        return text == null || text.isBlank()
                ? java.util.Optional.empty()
                : java.util.Optional.of(OrderIntent.parse(text).withBuildSites(sitesInCompanionWorld(companion, plan)));
    }

    /**
     * Keeps the finished goal records that queued work still names, and drops the history beyond the board's own
     * bound once nothing refers to it. Called wherever a plan enters or leaves the queue: a held dependent step's
     * {@code goal_met} guard must keep answering after the goal settled, and must stop holding a record once its own
     * plan is gone.
     */
    public void retainReferencedGoals(CompanionEntity companion) {
        UUID owner = companion.ownerUuid();
        if (owner == null) return;
        var board = goals.board(owner);
        var manager = CompanionManager.get(server);
        java.util.Set<Long> referenced = new java.util.HashSet<>();
        java.util.Set<CompanionId> loaded = new java.util.HashSet<>();
        for (CompanionEntity body : manager.loadedForOwner(owner)) {
            body.companionId().ifPresent(loaded::add);
            referenced.addAll(body.executionCoordinator().queue().referencedGoalIds());
        }
        // A published sibling that is not loaded may hold a saved queue whose guards name finished goals. Its
        // current references cannot be read here, so keep the previously pinned evidence until it loads and the
        // authoritative union replaces this conservative set.
        boolean unavailableSavedBody = manager.roster().roster().all().stream()
                .anyMatch(entry -> entry.owner().equals(owner)
                        && entry.state() == dev.friendai.foundation.companion.CompanionRoster.State.PUBLISHED
                        && !loaded.contains(entry.id()));
        if (unavailableSavedBody) {
            referenced.addAll(board.retainedGoalIds());
            board.retainedFinished().forEach(goal -> referenced.add(goal.id()));
        }
        if (board.finished().isEmpty() && referenced.isEmpty()) return;
        board.releaseFinished(referenced);
        goals.save(owner);
    }

    /**
     * A plan ended, so the goal it served is free to accept the next one. Called after the terminal event's facts,
     * which charge a failed attempt to the goal through that same link.
     */
    private void releaseEndedPlan(UUID owner, long planId, CompanionId planOwner) {
        var board = goals.board(owner);
        if (board.all().stream().noneMatch(goal -> goal.planId() == planId)) return;
        board.releasePlan(planId, planOwner);
        goals.save(owner);
    }

    private String searchHintLine(CompanionEntity companion) {
        if (companion.ownerUuid() == null || companion.level().getServer() != server) return "";
        long now = server.overworld().getGameTime();
        return searchHints
                .get(companion.ownerUuid(), now)
                .map(hint -> "\nsearch hint: " + hint.describe(now))
                .orElse("\nsearch hint: none");
    }

    public void tick() {
        scheduler.tick();
        idleTick.tick();
    }

    /** Ticks the scheduled brain work and the once-per-second idle pass as two attributed pipeline substages. */
    public void tick(dev.friendai.foundation.diagnostics.TickStageTimer timer) {
        if (timer == null) {
            tick();
            return;
        }
        long mark = timer.begin();
        scheduler.tick();
        timer.end("sessions.scheduled", mark);
        mark = timer.begin();
        idleTick.tick();
        timer.end("sessions.idle", mark);
    }

    /** Cancels in-flight model work while the server and its owner-thread state are still available. */
    public void stopAcceptingWork() {
        if (!acceptingWork) return;
        acceptingWork = false;
        if (lookahead != null) lookahead.close();
        freeTime.close();
        for (CompanionSession session : sessions.snapshot()) session.invalidateBrain();
        invalidateTradingAuthorities("server stopping");
    }

    /** Whether this runtime still accepts new work; a late planner answer checks it before applying anything. */
    boolean acceptingWork() {
        return acceptingWork;
    }

    @Override
    public void close() {
        stopAcceptingWork();
        conversationExtraction.close();
        for (CompanionSession session : sessions.snapshot()) {
            if (session.owner() != null) {
                memory.unpinOwner(session.owner());
                transcripts.unpinOwner(session.owner());
            }
        }
        sessions.clear();
        plannerOverrides.clear();
        requestGate.reset();
    }

    /** Announces the server stream once: boot, scope and the versions an investigator correlates files with. */
    private void emitStreamStart(String boot) {
        java.util.Map<String, String> data = new java.util.LinkedHashMap<>();
        if (!boot.isBlank()) data.put("boot", boot);
        data.put("scope", "server");
        data.put("mod", modVersion());
        debug.pipeline()
                .emit(new dev.friendai.foundation.diagnostics.LogRecord(
                        0L,
                        0L,
                        dev.friendai.foundation.diagnostics.LogLevel.INFO,
                        dev.friendai.foundation.diagnostics.LogCategory.SERVER,
                        null,
                        dev.friendai.foundation.diagnostics.LogEvents.STREAM_START,
                        null,
                        null,
                        "",
                        0L,
                        0L,
                        0L,
                        0L,
                        "",
                        0L,
                        -1L,
                        "server stream started",
                        data,
                        null));
    }

    private static String modVersion() {
        try {
            return net.fabricmc.loader.api.FabricLoader.getInstance()
                    .getModContainer("friendai")
                    .map(container -> container.getMetadata().getVersion().getFriendlyString())
                    .orElse("");
        } catch (RuntimeException unavailable) {
            return "";
        }
    }

    /**
     * An owner's stop or follow order also ends free time: both mean "leave your own work". A companion's own event
     * turn may call the same tool to drop its current task, which must not end free time for the whole owner or hold
     * later automatic work as an owner's stop.
     */
    private dev.friendai.execution.tool.ToolExecutor endsFreeTime(
            UUID owner, CompanionEntity companion, dev.friendai.execution.tool.ToolExecutor inner) {
        return new dev.friendai.execution.tool.ToolExecutor() {
            @Override
            public List<ToolSpec> specs(AccessLevel access) {
                return inner.specs(access);
            }

            @Override
            public ToolResult execute(ToolCall call, Caller caller) {
                return execute(call, caller, false);
            }

            @Override
            public void beginAnnouncement() {
                companion.executionCoordinator().beginAnnouncement();
            }

            @Override
            public void endAnnouncement() {
                companion.executionCoordinator().releaseAnnouncement();
            }

            @Override
            public void cancelAnnouncement() {
                companion.executionCoordinator().cancelAnnouncement();
            }

            @Override
            public ToolResult execute(ToolCall call, Caller caller, boolean ownerOrdered) {
                Optional<String> refused = freeTime.refusalDuringShift(owner, companion, call.name());
                if (refused.isEmpty()) {
                    refused = freeTime.refusalDuringChoice(owner, companion, call.name());
                }
                if (refused.isPresent()) {
                    return ToolResult.error(refused.get());
                }
                boolean ownerCall = caller != null && caller.access() == AccessLevel.OWNER;
                boolean ownerOrder = ownerCall && ownerOrdered;
                boolean stop = "stop".equals(call.name());
                if (ownerOrder && (stop || "follow_player".equals(call.name()))) {
                    // End this companion's own free time, so its plan is released, not recorded as a failed shift;
                    // a sibling's shift is not the one the owner addressed.
                    freeTime.stop(
                            owner,
                            companion.companionId().orElse(null),
                            "owner asked to " + call.name().replace('_', ' '),
                            dev.friendai.agent.autonomy.ShiftStopWhen.OWNER_SPOKE);
                }
                ToolResult result = inner.execute(call, caller);
                if (stop && ownerCall && !ownerOrder && freeTime.state(owner).on()) {
                    // The companion's own stop cancels the current task; free time carries on with the next activity.
                    companion.executionCoordinator().releaseSelfStop();
                }
                return result;
            }
        };
    }

    /**
     * The continuity block for one owner turn: a milestone, the active project, a known place, the last verified
     * outcome and a remembered preference, each only when it already exists. Empty for anyone but the owner, so a
     * trusted player or guest never reads the owner's history.
     */
    private String continuity(UUID owner, CompanionSession session, Caller caller) {
        if (caller.access() != AccessLevel.OWNER || !owner.equals(caller.uuid())) {
            return "";
        }
        MemoryBook book = memory.book(owner);
        var primary = goals.board(owner).primary();
        return ContinuityPrompt.render(
                book.journal(owner),
                primary.map(dev.friendai.agent.goal.Goal::text).orElse(""),
                config.places.enabled ? places.book(owner).all() : List.of(),
                // The last line only quotes work the active goal itself verified; another order's delivery would
                // read as stock this one may count on. The clock is the world's game time, the same one receipts
                // are stamped with: a server tick count restarts with the process and would make every old receipt
                // look fresh for a whole session after loading an existing world.
                session.verifiedFacts(
                        primary.map(dev.friendai.agent.goal.Goal::id).orElse(0L),
                        primary.map(dev.friendai.agent.goal.Goal::planId).orElse(0L),
                        gameTime()),
                config.memory.enabled ? book.facts(Subject.player(owner)) : List.of(),
                gateways.redactor());
    }

    /** The overworld's game time: the clock a persisted receipt was stamped with. */
    private long gameTime() {
        return server.overworld().getGameTime();
    }

    /** Every tool a queued plan can run, both branches of a condition and every repeat body included. */
    private static List<String> toolsOf(PlanRecord plan) {
        List<String> tools = new ArrayList<>();
        if (plan.definition() != null) {
            collectTools(plan.definition().nodes(), tools);
        }
        return tools;
    }

    private static void collectTools(List<PlanNode> nodes, List<String> tools) {
        for (PlanNode node : nodes) {
            if (node instanceof PlanNode.Action action) {
                tools.add(action.step().tool());
            } else if (node instanceof PlanNode.Conditional conditional) {
                collectTools(conditional.thenNodes(), tools);
                collectTools(conditional.elseNodes(), tools);
            } else {
                collectTools(((PlanNode.Repeat) node).body(), tools);
            }
        }
    }

    /**
     * The delivered lines a recreated conversation may start from: this caller's own rows in the owner's transcript,
     * newest first, inside the transcript's retention window. The transcript's own policy decides visibility — the
     * owner reads everything, a trusted player their own rows, a guest nothing — and this method narrows every
     * caller to their own UUID, so one principal's text never enters another principal's history. The transcript is
     * per world, so another world has nothing to restore.
     */
    private List<Message> recentConversation(
            UUID owner, Caller caller, int limit, boolean privateTurn, CompanionId companion) {
        return recentConversation(owner, caller, limit, privateTurn, companion, 0);
    }

    private List<Message> recentConversation(
            UUID owner, Caller caller, int limit, boolean privateTurn, CompanionId companion, int tokenBudget) {
        if (caller == null || caller.uuid() == null || config == null || limit < 1) {
            return List.of();
        }
        if (!TranscriptPolicy.canRead(owner, caller, caller.uuid())) {
            return List.of();
        }
        TranscriptLimits limits = config.memory.transcriptLimits();
        long now = System.currentTimeMillis();
        long since = limits.retentionMillis() > 0 ? now - limits.retentionMillis() : 0L;
        // The audience filter runs inside the query before the row limit, so newer private rows cannot starve
        // a public restore seed.
        List<TranscriptEntry> rows =
                transcripts.book(owner).query(caller.uuid(), since, 0, limit, true, companion, privateTurn);
        return RecentConversation.messages(rows, limit, privateTurn, tokenBudget);
    }

    private String recentSummary(UUID owner, Caller caller, Audience audience, CompanionId companion) {
        if (caller == null || caller.uuid() == null || config == null || audience == null) {
            return "";
        }
        if (!TranscriptPolicy.canRead(owner, caller, caller.uuid())) {
            return "";
        }
        return transcripts
                .book(owner)
                .summary(caller.uuid(), audience, companion)
                .map(text -> gateways.redactor().apply(text))
                .orElse("");
    }

    private String rememberSummary(
            UUID owner, Caller caller, Audience audience, CompanionId companion, String summary) {
        if (caller == null || caller.uuid() == null || summary == null || summary.isBlank()) {
            return summary;
        }
        String redacted = gateways.redactor().apply(summary);
        transcripts
                .book(owner)
                .setSummary(
                        caller.uuid(),
                        audience == null ? Audience.PUBLIC : audience,
                        companion,
                        redacted,
                        System.currentTimeMillis());
        return redacted;
    }

    /** The memory block, the continuity block and the tone line, each only when it has text. */
    private static String joinBlocks(String... blocks) {
        StringBuilder out = new StringBuilder();
        for (String block : blocks) {
            if (block == null || block.isBlank()) {
                continue;
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(block);
        }
        return out.toString();
    }

    private CompanionSession create(CompanionSession session, CompanionEntity companion) {
        UUID owner = session.owner();
        CompanionSpeaker speaker = new CompanionSpeaker(
                server,
                owner,
                () -> companion.getName().getString(),
                () -> config.chat.maxReplyChars,
                companion::setThinking,
                companion::getUUID,
                () -> config.chat.hearingRadius);
        // With the owner away (free time can keep working) the companion has nobody to talk to.
        Speaker effective = session.speakerWrapper()
                .apply(new dev.friendai.agent.turn.OwnerPresentSpeaker(
                        speaker, () -> companion.owner().isPresent()));
        if (!session.logSession().isEmpty()) {
            debug.clearCorrelation(owner, companion.getUUID(), session.logSession());
        }
        String logSession = Long.toString(System.currentTimeMillis(), 36);
        session.logSession(logSession);
        DebugLogObserver debugObserver = new DebugLogObserver(
                owner,
                companion.getUUID(),
                logSession,
                debug.pipeline(),
                logSession,
                companion.companionId().map(Object::toString).orElse(""));
        // One retrieval cache per companion session, owned there and subscribed to the memory book: a session belongs
        // to one owner, so a slot built for one principal can never be published into another one, and a fact edit
        // empties the affected vectors at the mutation instead of on that principal's next prompt.
        RetrievalCache retrievalCache = session.retrievalCache();
        CompanionBrain brain = new CompanionBrain(
                () -> {
                    String summary = profiles.description(
                                    companion.companionId().orElse(null), owner)
                            .summary();
                    return new Persona(
                            companion.getName().getString(),
                            summary.isEmpty() ? config.companion.description : summary,
                            config.companion.language,
                            memory.book(owner).ownerLanguage(owner).orElse(null));
                },
                () -> new BrainSettings(
                        config.brain.maxToolStepsPerTurn,
                        config.brain.historyMessages,
                        config.brain.cooldownMs,
                        config.chat.guestCooldownMs),
                (dev.friendai.agent.turn.GatewayPort) purpose -> gateways.forPurpose(session, purpose),
                new DiagnosticToolExecutor(
                        endsFreeTime(owner, companion, tools.bind(companion)),
                        debugObserver,
                        companion.executionCoordinator()),
                new CompanionPerception(companion, perceptionContext).withGoalItems(this::goalCriticalItems),
                effective,
                scheduler,
                AccessResolver.of(owner, p -> memory.book(owner).isTrusted(p)),
                new MemorySource() {
                    @Override
                    public String describe(Caller caller) {
                        return describe(caller, "");
                    }

                    @Override
                    public String describe(Caller caller, String playerText) {
                        if (!config.memory.enabled) {
                            return "";
                        }
                        MemoryBook book = memory.book(owner);
                        // Standing agreements are not ranked against this line: an owner who forbids something does
                        // not repeat it in every later order, so the block is carried before any retrieved facts.
                        String agreements = StandingAgreements.block(book, owner, caller, gateways.redactor());
                        MemoryRetrieval.Result retrieved = MemoryRetrieval.lookup(
                                book,
                                owner,
                                caller,
                                playerText,
                                config.memory.retrievalSettings(),
                                retrievalCache,
                                gateways.redactor());
                        String memoryText = retrieved.text();
                        if (memoryText.isEmpty()) {
                            // Off, no backend or a stale index still renders the ordinary bounded book. A working
                            // index with no match does not: ranking an unrelated line against the whole book is
                            // exactly how old facts used to fill the prompt. A blank query (an event turn with no
                            // goal or event text at all) has nothing to rank, so it falls back to the bounded book.
                            boolean blankQuery = playerText == null || playerText.isBlank();
                            memoryText = retrieved.status() == MemoryRetrieval.Status.NO_MATCH && !blankQuery
                                    ? MemoryPromptRenderer.NOTHING_RELEVANT
                                    : MemoryPromptRenderer.render(
                                            book,
                                            owner,
                                            caller,
                                            config.memory.limits(),
                                            config.memory.compactAtPercent,
                                            config.memory.retrievalMaxChars,
                                            gateways.redactor());
                        }
                        return agreements.isEmpty() ? memoryText : agreements + memoryText;
                    }
                },
                toolCatalog);
        brain.setLeaderSource(() -> companion
                .companionId()
                .filter(id -> id.equals(primaryId(owner).orElse(null)))
                .isPresent());
        // Tone, bond/mood and continuity are not memory facts: they stay in the prompt when memory is switched off.
        brain.setSocialPromptSource(caller -> joinBlocks(
                continuity(owner, session, caller),
                InteractionStyle.appendTo(
                        config.companion.interactionStyle,
                        dev.friendai.features.social.BondPrompt.line(
                                companion.bondTier(),
                                companion.syncedMood(),
                                companion.bondReasons(),
                                companion.traits(),
                                caller.access() == AccessLevel.OWNER && owner.equals(caller.uuid())))));
        brain.setMannerSource(() -> companion.traits().toneLine());
        brain.setTeammateBondSource(partner -> {
            var self = companion.companionId().orElse(null);
            if (self == null || partner == null) return "";
            int day = (int) (server.overworld().getGameTime() / 24_000L);
            return dev.friendai.server.runtime.ServerRuntimeRegistry.find(server)
                    .map(runtime -> runtime.socialDirector().teammateBondLine(owner, self, partner, day))
                    .orElse("");
        });
        brain.setTradingTurnPort(session.tradingAuthority());
        // Every sibling of every owner asks the same server-wide allowance before spending a provider request.
        brain.setRequestGate(requestGate);
        // A public turn reads only what others heard; a private turn may also read the whispers it was part of.
        brain.setRecentConversationSource(new dev.friendai.agent.turn.RecentConversationSource() {
            @Override
            public List<Message> recent(Caller principal, int limit) {
                return recentConversation(
                        owner, principal, limit, false, companion.companionId().orElse(null));
            }

            @Override
            public List<Message> recent(Caller principal, int limit, Audience audience) {
                return recentConversation(
                        owner,
                        principal,
                        limit,
                        !audience.broadcast(),
                        companion.companionId().orElse(null));
            }

            @Override
            public List<Message> recent(Caller principal, int limit, Audience audience, int tokenBudget) {
                return recentConversation(
                        owner,
                        principal,
                        limit,
                        !audience.broadcast(),
                        companion.companionId().orElse(null),
                        tokenBudget);
            }

            @Override
            public String summary(Caller principal, Audience audience) {
                return recentSummary(
                        owner, principal, audience, companion.companionId().orElse(null));
            }

            @Override
            public String rememberSummary(Caller principal, Audience audience, String summary) {
                return CompanionSessions.this.rememberSummary(
                        owner, principal, audience, companion.companionId().orElse(null), summary);
            }
        });
        // The planner grounds a follow-up in the same delivered lines and the same visible facts the reply prompt
        // uses, so "the second one" or "there" is resolved from evidence instead of guessed. A guest sees their own
        // lines and their own facts only; a trusted player never sees the owner's private block.
        session.dialogueEvidence(new CompanionSession.DialogueEvidence() {
            @Override
            public CompanionSession.Dialogue forCaller(Caller caller, String playerText) {
                return forCaller(caller, playerText, session.brain().activeConversationIsPrivate());
            }

            @Override
            public CompanionSession.Dialogue forCaller(Caller caller, String playerText, boolean privateTurn) {
                // The planner must see the same audience the reply prompt does: a private turn's follow-up can only be
                // resolved from the private lines it was part of.
                List<Message> rows = recentConversation(
                        owner,
                        caller,
                        dev.friendai.agent.turn.RecentConversationSource.BUDGET_MESSAGES,
                        privateTurn,
                        companion.companionId().orElse(null));
                // The line being planned is already the order itself; leaving its own echo in the dialogue would let a
                // reference "resolve" from the sentence that makes it, so the current line is never evidence.
                if (!rows.isEmpty()
                        && playerText != null
                        && !playerText.isBlank()
                        && rows.get(rows.size() - 1).role() == Role.USER
                        && playerText
                                .strip()
                                .equals(rows.get(rows.size() - 1).text().strip())) {
                    rows = rows.subList(0, rows.size() - 1);
                }
                List<String> spoken = new ArrayList<>();
                for (Message message : rows) {
                    String prefix = message.role() == Role.USER
                            ? (caller == null || owner.equals(caller.uuid()) ? "Owner: " : "Player: ")
                            : "Companion: ";
                    spoken.add(prefix + message.text());
                }
                String remembered = "";
                boolean memoryGrounds = false;
                if (config.memory.enabled) {
                    MemoryBook book = memory.book(owner);
                    MemoryRetrieval.Result retrieved = MemoryRetrieval.lookup(
                            book,
                            owner,
                            caller,
                            playerText,
                            config.memory.retrievalSettings(),
                            retrievalCache,
                            gateways.redactor());
                    // Only a retrieval hit says memory speaks to this line. The render fallback below keeps the prompt
                    // whole, but a merely nonempty block (a language fact, say) grounds no reference.
                    memoryGrounds = retrieved.selected();
                    remembered = retrieved.text();
                    boolean blankQuery = playerText == null || playerText.isBlank();
                    if (remembered.isEmpty() && (retrieved.status() != MemoryRetrieval.Status.NO_MATCH || blankQuery)) {
                        remembered = MemoryPromptRenderer.render(
                                book,
                                owner,
                                caller,
                                config.memory.limits(),
                                config.memory.compactAtPercent,
                                config.memory.retrievalMaxChars,
                                gateways.redactor());
                    }
                    if (MemoryPromptRenderer.NOTHING_REMEMBERED.equals(remembered)) remembered = "";
                }
                return CompanionSession.Dialogue.of(spoken, remembered, memoryGrounds);
            }
        });
        brain.setTradingPromptSource((caller, request) -> {
            if (caller.access() != AccessLevel.OWNER
                    || !owner.equals(caller.uuid())
                    || !(companion.level() instanceof ServerLevel level)) return "";
            var book = trading.book(owner);
            var tradingConfig = settings.get().trading();
            return TradePromptSummary.render(
                    book,
                    companion.hands().player().getUUID(),
                    request,
                    level.getServer().overworld().getGameTime(),
                    tradingConfig.quoteFreshTicks(),
                    tradingConfig.locationFreshTicks());
        });
        brain.setSkillSource((caller, message, turn) -> skills.begin(
                owner,
                caller,
                message,
                turn,
                companion.executionCoordinator().currentToolName(),
                brain.isSkillFreeTimeTurn(),
                false,
                companion.combatController().state()
                        != dev.friendai.features.combat.minecraft.CombatController.State.IDLE,
                companion.companionId().orElse(null)));
        brain.setObserver(BrainObservers.of(
                debugObserver,
                new dev.friendai.agent.turn.BrainObserver() {
                    @Override
                    public void onReply(Caller caller, String text, Audience audience, List<BrainEvent> events) {
                        CompanionId self = companion.companionId().orElse(null);
                        dev.friendai.server.runtime.ServerRuntimeRegistry.find(server)
                                .ifPresent(runtime -> {
                                    runtime.socialDirector()
                                            .companionSpoke(
                                                    owner,
                                                    runtime.server().overworld().getGameTime());
                                    runtime.conversationFocus().onReply(runtime, self, caller.uuid(), audience, events);
                                });
                        conversationExtraction.observeReply(session, owner, text);
                    }

                    @Override
                    public void onEvent(BrainEvent event) {
                        if (event instanceof BrainEvent.PlayerSaid said && owner.equals(said.playerUuid())) {
                            conversationExtraction.observePlayer(session, owner, said.text());
                        }
                    }

                    @Override
                    public void onCrewAssignmentReplyMissing(BrainEvent.AssignmentGiven assignment) {
                        dev.friendai.server.runtime.ServerRuntimeRegistry.find(server)
                                .ifPresent(runtime ->
                                        runtime.coordination().assignmentReplyMissing(companion, assignment));
                    }
                },
                new TranscriptObserver(
                        transcripts.book(owner),
                        owner,
                        System::currentTimeMillis,
                        gateways.redactor(),
                        uuid -> memory.book(owner)
                                .player(uuid)
                                .map(PlayerRecord::lastName)
                                .orElse(""),
                        companion.companionId().orElse(null))));
        brain.setPlannerPort(plannersFacade.portFor(owner, companion, session));
        brain.setAllowRoutineSpeech(() -> dev.friendai.server.runtime.ServerRuntimeRegistry.find(server)
                .map(runtime -> runtime.socialDirector().allowsRoutineSpeech(owner))
                .orElse(true));
        brain.setAgentSettings(() -> new dev.friendai.agent.turn.AgentSettings(
                config.agent.toolRouting,
                dev.friendai.agent.turn.AgentSettings.Initiative.parse(config.agent.initiative),
                config.agent.maxReplans,
                config.agent.goalTickSec,
                config.agent.promptBudget,
                config.agent.plannerTimeoutSec,
                PlannerMode.parse(config.agent.plannerMode)));
        brain.setPlaceSource(caller -> config.places.enabled ? placeService.promptBlock(companion, caller) : "");
        brain.setPlacedSource(caller -> config.places.enabled ? placedService.promptBlock(companion, caller) : "");
        brain.setGoalSource(caller -> {
            var board = goals.board(owner);
            goalOutcomes.captureCheckability(owner, board);
            var primary = board.primary();
            String plan = "";
            List<String> tools = List.of();
            boolean planQueued = false;
            if (primary.isPresent() && primary.get().planId() != 0) {
                Goal goal = primary.get();
                long planId = goal.planId();
                CompanionEntity holder = goalPlanHolder(owner, goal, companion);
                if (holder != null) {
                    var queue = holder.executionCoordinator().queue();
                    var queued = queue.plan(planId);
                    boolean otherBody = holder != companion;
                    plan = "plan #" + planId + " "
                            + queue.planStatus(planId)
                                    .name()
                                    .toLowerCase(java.util.Locale.ROOT)
                                    .replace('_', ' ')
                            + (otherBody ? " on companion " + holder.getName().getString() : "");
                    tools = queued.map(CompanionSessions::toolsOf).orElse(List.of());
                    // A structured plan materializes jobs lazily and may hold none yet, but it is still live work: the
                    // goal must not be re-planned by a sibling just because the holder's plan has no job rows.
                    planQueued = queued.isPresent();
                } else if (goal.planOwner() != null
                        && CompanionManager.get(server)
                                .findById(goal.planOwner())
                                .isEmpty()) {
                    // The owning body is not loaded now, so its plan is parked with it. Saying it is gone would
                    // invite this sibling to queue the same work a second time.
                    String holderName = CompanionManager.get(server)
                            .roster()
                            .roster()
                            .entry(goal.planOwner())
                            .map(dev.friendai.foundation.companion.CompanionRoster.Entry::name)
                            .filter(name -> !name.isBlank())
                            .orElse("another companion");
                    plan = "plan #" + planId + " is parked with companion " + holderName;
                } else {
                    plan = "plan #" + planId + " is no longer queued";
                }
            }
            var facts = new dev.friendai.task.queue.CompanionGuardFacts(companion);
            facts.refresh();
            return board.view(plan, facts, tools, companion.level().getGameTime(), planQueued);
        });
        // Every finished task lands in two histories: the owner-wide one every legacy reader uses, and the body's own,
        // so a menu tab showing one companion lists that companion's work and not a sibling's.
        Consumer<TaskRecord> record = row -> {
            debug.historyOf(owner).add(row);
            companion.companionId().ifPresent(id -> debug.historyOf(id).add(row));
        };
        SessionEvents agent = new SessionEvents(
                owner,
                companion,
                session,
                goals,
                goalOutcomes,
                debug,
                (goalId, success, text) -> skillOutcome(
                        owner,
                        "goal:" + goalId,
                        success
                                ? dev.friendai.foundation.teaching.TeachingContext.OutcomeKind.GOAL_SUCCESS
                                : dev.friendai.foundation.teaching.TeachingContext.OutcomeKind.GOAL_FAILURE,
                        text));
        agent.onGoalClosed(() -> lookahead.invalidate(owner));
        companion.executionCoordinator().setStructureBuilder(new ConstructionStructureBuilder());
        // The building switch is enforced where a step starts, from the registry's own classification of the tool.
        companion.executionCoordinator().setBuildTools(taskTools);
        // A retry continues what its failed attempt committed, through the same decoders a reload uses.
        TaskRestoreRegistry retryRegistry = taskRestoreRegistry();
        companion.executionCoordinator().setRetryRestore(retryRegistry.retryRestorer());
        companion.executionCoordinator().setCommitsWorldEffects(retryRegistry::commitsWorldEffects);
        // A crash summary can reach a prompt or the owner, so it is masked with the same configured secrets.
        companion.executionCoordinator().setRedactor(gateways.redactor());
        companion.executionCoordinator().setRepairFactory((principal, args) -> {
            var definition = taskTools.get("obtain_item");
            if (definition == null) return Optional.empty();
            // Plan repair consent is permission to try a remedy inside the requester's own authority, never a way to
            // borrow the companion's: the registered definition's minimum access is checked against the requester's
            // live trust when the remedy is admitted and again when it activates, so a guest or a revoked trusted
            // player starts no gathering work.
            return Optional.of(new RepairPlan(
                    TaskToolRuntime.principalStepFactory(definition, principal, args), definition.creativeSensitive()));
        });
        companion.executionCoordinator().setEventSink(new TaskEventSink() {
            private long teamExecution;
            private long teamJob;
            private final Map<Long, Long> requestByExecution = new HashMap<>();

            @Override
            public void onFinished(int id, String toolName, TaskStatus status, String summary) {
                onFinished(id, 0, toolName, status, summary);
            }

            @Override
            public void onFinished(int id, long planId, String toolName, TaskStatus status, String summary) {
                onFinished(id, planId, toolName, status, summary, Optional.empty());
            }

            @Override
            public void onFinished(
                    int id,
                    long planId,
                    String toolName,
                    TaskStatus status,
                    String summary,
                    Optional<TaskWorkResult> workResult) {
                onFinished(
                        id,
                        planId,
                        toolName,
                        status == TaskStatus.SUCCESS ? TaskDisposition.SUCCESS : TaskDisposition.FAILED,
                        summary,
                        workResult,
                        0);
            }

            @Override
            public void onFinished(
                    int id,
                    long planId,
                    String toolName,
                    TaskDisposition disposition,
                    String summary,
                    Optional<TaskWorkResult> workResult,
                    long execution) {
                if (!isCurrent(session, companion)) return;
                if (disposition == TaskDisposition.FAILED || disposition == TaskDisposition.TIMED_OUT) {
                    maybeCaptureIncident(
                            owner, companion, "task_" + disposition.name().toLowerCase(), toolName + ": " + summary);
                }
                // The structured lifecycle producer owns task.finish; this callback keeps history and speech only.
                Long captured = execution > 0L ? requestByExecution.remove(execution) : null;
                long sourceRequest = captured != null ? captured : sourceRequestId(owner, companion);
                record.accept(new TaskRecord(id, toolName, disposition, summary, workResult, sourceRequest));
                boolean ok = disposition == TaskDisposition.SUCCESS;
                if (ok && companion.owner().isPresent()) {
                    // A direct job that succeeded while the owner was there is shared work; a free-time shift is a
                    // plan.
                    companion.noteSharedWork();
                }
                long goalId = planId == 0
                        ? 0
                        : goals.board(owner).all().stream()
                                .filter(goal -> goalMatchesPlan(owner, goal, planId, companion))
                                .mapToLong(dev.friendai.agent.goal.Goal::id)
                                .findFirst()
                                .orElse(0);
                String extra = agent.extra(disposition, execution, planId, toolName, summary, workResult);
                boolean delegated = teamJob > 0 && (execution > 0 ? teamExecution == execution : teamJob == id);
                if (!delegated && ok && workResult.isPresent()) {
                    creditWorkExperience(owner, companion, toolName, workResult);
                }
                if (delegated) {
                    teamJob = 0;
                    teamExecution = 0;
                    return;
                }
                postFromSession(
                        session,
                        companion,
                        owner,
                        new BrainEvent.TaskFinished(
                                id, planId, goalId, toolName, disposition, summary, extra, workResult));
            }

            @Override
            public void onCancelled(int id, String toolName, String reason) {
                onCancelled(id, 0, toolName, reason);
            }

            @Override
            public void onCancelled(int id, long execution, String toolName, String reason) {
                if (!isCurrent(session, companion)) return;
                // The structured lifecycle producer owns task.cancel; this callback keeps history and speech only.
                agent.cancelled(execution);
                Long captured = execution > 0L ? requestByExecution.remove(execution) : null;
                long sourceRequest = captured != null ? captured : sourceRequestId(owner, companion);
                record.accept(new TaskRecord(id, toolName, TaskDisposition.CANCELLED, reason, sourceRequest));
                postFromSession(session, companion, owner, new BrainEvent.TaskCancelled(id, toolName, reason));
            }

            @Override
            public void onJobFinished(long jobId, long planId, String toolName, TaskStatus status, String summary) {
                onJobFinished(
                        jobId,
                        planId,
                        toolName,
                        status == TaskStatus.SUCCESS ? TaskDisposition.SUCCESS : TaskDisposition.FAILED,
                        summary,
                        0);
            }

            @Override
            public void onJobFinished(
                    long jobId,
                    long planId,
                    String toolName,
                    TaskDisposition disposition,
                    String summary,
                    long execution) {
                onJobFinished(jobId, planId, toolName, disposition, summary, execution, Optional.empty());
            }

            @Override
            public void onJobFinished(
                    long jobId,
                    long planId,
                    String toolName,
                    TaskDisposition disposition,
                    String summary,
                    long execution,
                    Optional<TaskWorkResult> workResult) {
                // A plan job is recorded through onJobFinished only, so its start entry is dropped here even when
                // the session is no longer current; otherwise the map grows with every plan activation.
                if (planId != 0 && execution > 0L) requestByExecution.remove(execution);
                // A crew order's jobs are ordinary direct jobs; the team report needs their verified receipts even
                // when this body's conversation is no longer the current one.
                boolean delegated = dev.friendai.server.runtime.ServerRuntimeRegistry.find(server)
                        .map(runtime -> runtime.coordination()
                                .onTeamJobFinished(
                                        owner, companion.companionId().orElse(null), jobId, disposition, workResult))
                        .orElse(false);
                if (planId == 0) {
                    teamJob = delegated ? jobId : 0;
                    teamExecution = delegated ? execution : 0;
                }
                if (!delegated && (disposition == TaskDisposition.FAILED || disposition == TaskDisposition.TIMED_OUT)) {
                    maybeCaptureIncident(
                            owner, companion, "job_" + disposition.name().toLowerCase(), toolName + ": " + summary);
                }
                if (!isCurrent(session, companion)) return;
                if (planId != 0) { // direct jobs are recorded through onFinished/onCancelled
                    if (!delegated && disposition == TaskDisposition.SUCCESS && workResult.isPresent()) {
                        creditWorkExperience(owner, companion, toolName, workResult);
                    }
                    var queue = companion.executionCoordinator().queue();
                    long source = queue.sourceOfJob(jobId);
                    if (source <= 0L) source = queue.sourceOfPlan(planId);
                    record.accept(new TaskRecord((int) jobId, toolName, disposition, summary, workResult, source));
                    agent.jobSettled(disposition, execution, planId, jobId, toolName, workResult);
                }
            }

            @Override
            public void onPlanFinished(long planId, String goal, boolean success, String summary) {
                onPlanFinished(planId, goal, success ? TaskDisposition.SUCCESS : TaskDisposition.FAILED, summary);
            }

            @Override
            public void onPlanFinished(long planId, String goal, TaskDisposition disposition, String summary) {
                onPlanFinished(planId, goal, disposition, summary, Optional.empty());
            }

            @Override
            public void onPlanFinished(
                    long planId,
                    String goal,
                    TaskDisposition disposition,
                    String summary,
                    Optional<TaskWorkResult> workResult) {
                emitTask(dev.friendai.execution.log.TaskLogEvents.planFinish(
                        owner, companion.getUUID(), logSession, planId, "", disposition, summary));
                if (disposition == TaskDisposition.FAILED || disposition == TaskDisposition.TIMED_OUT) {
                    maybeCaptureIncident(
                            owner,
                            companion,
                            "plan_" + disposition.name().toLowerCase(),
                            "plan #" + planId + ": " + summary);
                }
                if (!isCurrent(session, companion)) return;
                // A settled plan starts fresh if its id is ever reused, and its budget entry stops growing.
                session.planReplans().settled(planId);
                if (session.replacedPlans().remove(planId)
                        || freeTime.onPlanEnded(owner, companion, planId, disposition, summary, workResult)) {
                    return;
                }
                boolean teamPlan = dev.friendai.server.runtime.ServerRuntimeRegistry.find(server)
                        .map(runtime -> runtime.coordination()
                                .isTeamPlan(owner, companion.companionId().orElse(null), planId))
                        .orElse(false);
                if (teamPlan) {
                    releaseEndedPlan(owner, planId, companion.companionId().orElse(null));
                    retainReferencedGoals(companion);
                    return;
                }
                // Facts and the replan charge are read while the goal still owns the plan; the plan's end then frees
                // the goal before the model's recovery turn can ask to link the next one.
                String extra = agent.extra(disposition, 0, planId, goal, summary, workResult);
                releaseEndedPlan(owner, planId, companion.companionId().orElse(null));
                retainReferencedGoals(companion);
                if (lookahead.onPlanBoundary(owner, companion, planId)) {
                    // The prepared next stage was admitted on this boundary tick; no model turn or speech is needed.
                    return;
                }
                postFromSession(
                        session,
                        companion,
                        owner,
                        new BrainEvent.PlanFinished(planId, goal, disposition, summary, extra, workResult));
            }

            @Override
            public void onPlanBlocked(
                    long planId,
                    String goal,
                    long jobId,
                    String toolName,
                    String reason,
                    int remaining,
                    boolean remainingExact) {
                onPlanBlocked(planId, goal, jobId, toolName, reason, remaining, remainingExact, Optional.empty());
            }

            @Override
            public void onPlanBlocked(
                    long planId,
                    String goal,
                    long jobId,
                    String toolName,
                    String reason,
                    int remaining,
                    boolean remainingExact,
                    Optional<TaskWorkResult> workResult) {
                if (!isCurrent(session, companion)) return;
                // The blocked plan may have stopped holding a finished goal; keep only what the queue still names.
                retainReferencedGoals(companion);
                emitTask(dev.friendai.execution.log.TaskLogEvents.queueBlock(
                        owner, companion.getUUID(), logSession, planId, jobId, toolName, reason, remaining));
                if (session.replacedPlans().contains(planId)
                        || freeTime.onPlanEnded(owner, companion, planId, false, reason)) {
                    return;
                }
                if (dev.friendai.server.runtime.ServerRuntimeRegistry.find(server)
                        .map(runtime -> runtime.coordination()
                                .isTeamPlan(owner, companion.companionId().orElse(null), planId))
                        .orElse(false)) {
                    retainReferencedGoals(companion);
                    return;
                }
                postFromSession(
                        session,
                        companion,
                        owner,
                        new BrainEvent.PlanBlocked(
                                planId,
                                goal,
                                jobId,
                                toolName,
                                reason,
                                remaining,
                                remainingExact,
                                agent.extra(false, planId, toolName, reason, workResult),
                                workResult));
            }

            @Override
            public void onNotice(String text) {
                if (!isCurrent(session, companion)) return;
                if (CombatCommentary.isCombatNotice(text)) {
                    if (config != null && !config.chat.ambientSpeech) return;
                    var runtime = dev.friendai.server.runtime.ServerRuntimeRegistry.find(server);
                    if (runtime.isPresent()
                            && !runtime.get()
                                    .socialDirector()
                                    .allowCombatNotice(
                                            owner,
                                            text,
                                            runtime.get().server().overworld().getGameTime(),
                                            true)) {
                        return;
                    }
                }
                postFromSession(session, companion, owner, new BrainEvent.WorldNotice(text));
            }

            @Override
            public void onPlace(PlaceCandidate candidate, String toolName) {
                if (!isCurrent(session, companion)) return;
                // Not news for the model: a successful task quietly refreshes the owner's place book.
                placeService.autoRegister(companion, candidate);
            }

            @Override
            public void onDiagnostic(dev.friendai.execution.log.TaskLogEvent event) {
                if (!isCurrent(session, companion) || event == null) return;
                if (dev.friendai.foundation.diagnostics.LogEvents.TASK_START.equals(event.event())) {
                    long execution = event.context().execution();
                    if (execution > 0L) {
                        var queue = companion.executionCoordinator().queue();
                        long jobId = event.context().job();
                        long planId = event.context().plan();
                        long source = jobId > 0L ? queue.sourceOfJob(jobId) : 0L;
                        if (source <= 0L && planId > 0L) source = queue.sourceOfPlan(planId);
                        // A task with no queue row keeps the legacy latest-line link; queued autonomous work has
                        // its own explicit zero and must not inherit an unrelated owner line.
                        if (jobId == 0L && planId == 0L) source = sourceRequestId(owner, companion);
                        requestByExecution.put(execution, source);
                    }
                    agent.started(execution);
                }
                if (dev.friendai.foundation.diagnostics.LogEvents.TASK_CANCEL.equals(event.event())
                        || dev.friendai.foundation.diagnostics.LogEvents.TASK_FINISH.equals(event.event())
                                && "start_failed".equals(event.facts().get("reason")))
                    agent.cancelled(event.context().execution());
                debug.emitTaskDiagnostic(
                        owner,
                        companion.getUUID(),
                        logSession,
                        companion.companionId().map(Object::toString).orElse(""),
                        event);
            }

            @Override
            public void onDebug(String text) {
                if (!isCurrent(session, companion)) return;
                // The pipeline already projects this record into the owner's ring and the file, so the menu and the
                // JSONL each receive it once; appending the raw text here as well would show every line twice.
                emitTask(dev.friendai.execution.log.TaskLogEvents.progress(
                        owner, companion.getUUID(), logSession, 0L, text));
            }
        });
        session.attach(companion, brain);
        // A queue restored from disk may hold a guard naming a goal that settled before the last save; the record is
        // kept before anything runs, so a reload never turns a settled goal into an unknown one.
        retainReferencedGoals(companion);
        FriendaiMod.LOGGER.debug("Created brain for {}", owner);
        return session;
    }

    /** Credits verified productive outcomes to the acting companion; failures, cancellations and no-ops earn nothing. */
    private void creditWorkExperience(
            UUID owner, CompanionEntity companion, String toolName, Optional<TaskWorkResult> workResult) {
        if (owner == null || companion == null || workResult == null || workResult.isEmpty()) return;
        var result = workResult.get();
        int verified =
                result.lines().stream().mapToInt(TaskWorkResult.Line::verified).sum();
        if (verified <= 0) return;
        var id = companion.companionId().orElse(null);
        if (id == null) return;
        if (dev.friendai.agent.coordination.WorkExperience.categoryOf(toolName) == null) return;
        var book = memory.book(owner);
        book.setCompanionExperience(
                id,
                dev.friendai.agent.coordination.WorkExperience.credit(
                        book.companionExperience(id), toolName, verified));
    }

    private void postFromSession(CompanionSession session, CompanionEntity companion, UUID owner, BrainEvent event) {
        if (!isCurrent(session, companion)) return;
        // A work report gets a turn of its own: the social director holds its openings back for a moment, so the
        // report is not batched with small talk and the companion can still act on it.
        dev.friendai.server.runtime.ServerRuntimeRegistry.find(server)
                .ifPresent(runtime -> runtime.socialDirector()
                        .workReported(owner, runtime.server().overworld().getGameTime()));
        post(owner, session.id(), event);
    }

    private void emitTask(dev.friendai.foundation.diagnostics.LogRecord record) {
        debug.pipeline().emit(record);
    }

    private boolean isCurrent(CompanionSession session, CompanionEntity companion) {
        return sessions.get(session.id()).orElse(null) == session && session.companion() == companion;
    }

    /** The single runtime authority ledger for this owner; tasks must reuse it and never rebuild scopes. */
    public TradeAuthority tradeAuthorityFor(UUID owner) {
        if (owner == null) throw new IllegalArgumentException("trade authority owner is required");
        CompanionId id = primaryOrLegacy(owner);
        return session(id, owner).tradingAuthority().authority();
    }

    /** Revokes every runtime trading scope when server trading is disabled. */
    public void invalidateTradingAuthorities(String reason) {
        sessions.snapshot().forEach(session -> session.tradingAuthority().invalidateAll(reason));
    }
}
