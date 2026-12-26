package dev.friendai.server.runtime;

import dev.friendai.FriendaiMod;
import dev.friendai.agent.autonomy.FreeTimeService;
import dev.friendai.agent.goal.GoalService;
import dev.friendai.entity.CompanionChunkLoader;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionLifeData;
import dev.friendai.entity.CompanionManager;
import dev.friendai.features.interaction.minecraft.PlayerSeatService;
import dev.friendai.features.knowledge.search.SearchHintStore;
import dev.friendai.features.memory.CompanionProfileRepository;
import dev.friendai.features.memory.MemoryViewers;
import dev.friendai.features.memory.minecraft.tool.TrustAccess;
import dev.friendai.features.placements.minecraft.PlacedService;
import dev.friendai.features.places.minecraft.PlaceService;
import dev.friendai.features.social.SocialMemoryRepository;
import dev.friendai.features.trading.minecraft.tool.TradingToolAccess;
import dev.friendai.features.trading.minecraft.trading.BarterDropTracker;
import dev.friendai.features.trading.minecraft.trading.MerchantAdapter;
import dev.friendai.features.trading.minecraft.trading.MerchantLeases;
import dev.friendai.features.trading.minecraft.trading.PiglinBarterAdapter;
import dev.friendai.features.trading.minecraft.trading.TradeSessionGuard;
import dev.friendai.features.trading.minecraft.trading.TraderObserver;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.foundation.social.AwayBook;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.infrastructure.persistence.appearance.SkinStore;
import dev.friendai.infrastructure.persistence.coordination.ObjectiveStore;
import dev.friendai.infrastructure.persistence.goals.GoalStore;
import dev.friendai.infrastructure.persistence.knowledge.KnowledgeStore;
import dev.friendai.infrastructure.persistence.memory.MemoryStore;
import dev.friendai.infrastructure.persistence.placements.PlacedStore;
import dev.friendai.infrastructure.persistence.places.PlaceStore;
import dev.friendai.infrastructure.persistence.trading.TradeStore;
import dev.friendai.perception.resource.ObservationScheduler;
import dev.friendai.perception.resource.ResourceCandidates;
import dev.friendai.server.agent.CompanionSessions;
import dev.friendai.server.agent.chat.CampfireMusicService;
import dev.friendai.server.agent.coordination.ServerCoordination;
import dev.friendai.server.agent.social.ActivityOfferService;
import dev.friendai.server.agent.social.JokeService;
import dev.friendai.server.configuration.ServerSettings;
import dev.friendai.server.execution.persistence.TaskPersistenceCoordinator;
import dev.friendai.server.memory.TrustConfirmations;
import dev.friendai.server.net.ActionDebugStream;
import dev.friendai.server.net.DebugStream;
import dev.friendai.server.net.MemoryViewStream;
import dev.friendai.server.net.MovementDebugStream;
import dev.friendai.server.net.PlaceViewStream;
import dev.friendai.server.net.RecoveryViewStream;
import dev.friendai.server.net.ServerProtocolConnections;
import dev.friendai.server.net.SkillsViewStream;
import dev.friendai.server.net.SkinHandler;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/** One server's lifecycle owner and access point for its server-scoped services. */
public final class ServerRuntime implements AutoCloseable {

    private final MinecraftServer server;
    private final ServerServiceGraph services;
    private final Consumer<ServerRuntime> tickWork;
    private final Runnable stopWork;
    private final RuntimeResources resources;
    private final ServerProtocolConnections protocolConnections;
    private final SkinHandler skinHandler;
    private final CompanionManager companions;
    private final ServerCoordination coordination;
    private final dev.friendai.server.agent.social.SocialDirector socialDirector;
    private final DebugStream debugStream;
    private final MovementDebugStream movementDebugStream;
    private final ActionDebugStream actionDebugStream;
    private final MemoryViewStream memoryViewStream;
    private final PlaceViewStream placeViewStream;
    private final RecoveryViewStream recoveryViewStream;
    /** When this server's players left, so a genuine return can be mentioned once; dropped with the runtime. */
    private final AwayBook awayBook = new AwayBook();
    /** Player {@code /sit} seats, owned by this runtime and released on leave or close. */
    private final PlayerSeatService playerSeats = new PlayerSeatService();
    /** In-memory consent-gated small-chore offers, one per owner. */
    private final ActivityOfferService activityOffers = new ActivityOfferService();
    /** Transient conversational focus per speaker and channel, plus sequential group answer rounds. */
    private final dev.friendai.server.agent.chat.ConversationFocusService conversationFocus =
            new dev.friendai.server.agent.chat.ConversationFocusService();
    /** One search allowance shared by every companion route in the same server tick. */
    private final dev.friendai.foundation.spatial.TickSearchBudget searchBudget =
            new dev.friendai.foundation.spatial.TickSearchBudget();
    /** One planning allowance shared by every acquisition evaluating candidates in the same server tick. */
    private final dev.friendai.foundation.spatial.TickWorkBudget planningBudget =
            new dev.friendai.foundation.spatial.TickWorkBudget();
    /** Bounded automatic incident capture gate; per-runtime so worlds cannot suppress each other. */
    private final dev.friendai.foundation.diagnostics.IncidentGate incidentGate =
            new dev.friendai.foundation.diagnostics.IncidentGate();
    /** Transient owner-item requests one companion waits for; cleared on every terminal path. */
    private final dev.friendai.server.companion.OwnerItemRequests ownerItemRequests =
            new dev.friendai.server.companion.OwnerItemRequests();

    private boolean acceptingWork = true;
    private boolean closed;

    ServerRuntime(
            MinecraftServer server,
            ServerServiceGraph services,
            ServerTickPipeline tickPipeline,
            RuntimeResources resources) {
        this(server, services, tickPipeline::tick, services::stopAcceptingWork, resources);
    }

    ServerRuntime(Runnable tickWork, Runnable stopWork, RuntimeResources resources) {
        this(null, null, ignored -> tickWork.run(), stopWork, resources);
    }

    private ServerRuntime(
            MinecraftServer server,
            ServerServiceGraph services,
            Consumer<ServerRuntime> tickWork,
            Runnable stopWork,
            RuntimeResources resources) {
        this.server = server;
        this.services = services;
        this.tickWork = tickWork;
        this.stopWork = stopWork;
        this.resources = resources;
        this.socialDirector = new dev.friendai.server.agent.social.SocialDirector(
                services == null ? SocialMemoryRepository.NONE : services.socialMemoryStore());
        this.protocolConnections = server == null ? null : new ServerProtocolConnections(server);
        this.skinHandler = services == null ? null : new SkinHandler(this);
        this.companions = server == null ? null : CompanionManager.get(server);
        if (companions != null) companions.attachRuntime(this);
        this.coordination = companions == null ? null : new ServerCoordination(this);
        this.debugStream = new DebugStream();
        this.movementDebugStream = new MovementDebugStream();
        this.actionDebugStream = new ActionDebugStream();
        this.memoryViewStream = new MemoryViewStream();
        this.placeViewStream = new PlaceViewStream();
        this.recoveryViewStream = new RecoveryViewStream();
    }

    /** Starts runtime-only chunk restoration after the server has finished starting. */
    public void onServerStarted() {
        if (acceptingWork) services.chunkLoader().restore();
    }

    /** Called by the Fabric entity-load lifecycle delegate. */
    public void onEntityLoaded(Entity entity) {
        if (acceptingWork && entity instanceof CompanionEntity companion) {
            companions.register(companion);
            services.observations().register(companion);
        }
    }

    /** Called by the Fabric entity-unload lifecycle delegate, including during shutdown. */
    public void onEntityUnloaded(Entity entity) {
        if (entity instanceof CompanionEntity companion) {
            ownerItemRequests.clear(companion);
            if (acceptingWork) socialDirector.flushLoops(this, companion, true, "unload");
            services.observations().unregister(companion);
            services.resources().forget(companion);
            companions.unregister(companion);
        }
    }

    /** This server's return evidence; a leave recorded by another server is deliberately invisible here. */
    public AwayBook awayBook() {
        return awayBook;
    }

    /** Applies owner-join data on the server thread. */
    public void onOwnerJoined(ServerPlayer player) {
        if (!acceptingWork) return;
        if (protocolConnections != null) protocolConnections.join(player);
        UUID owner = player.getUUID();
        services.sessions().onOwnerJoined(owner);
        if (coordination != null) coordination.onOwnerJoined(owner);
        services.memory().book(owner);
        if (services.memory().takeCorruptionNotice(owner)) {
            String notice = "Memory file was damaged and reset; the old file was kept as a .bak copy.";
            FriendaiMod.LOGGER.warn("{} (owner {})", notice, owner);
            services.sessions().debug().logOf(owner).add(LogKind.MANUAL, notice);
        }
    }

    /** Rebinds the owner's negotiated protocol session after vanilla replaced the player on respawn. */
    public void onOwnerRespawned(ServerPlayer oldPlayer, ServerPlayer newPlayer) {
        if (!acceptingWork) return;
        if (protocolConnections != null) protocolConnections.replacePlayer(oldPlayer, newPlayer);
    }

    /** Clears connection-scoped publishers and suspends the owner's agent work. */
    public void onOwnerLeft(ServerPlayer player) {
        if (protocolConnections != null) protocolConnections.leave(player);
        debugStream.onDisconnect(this, player);
        movementDebugStream.onDisconnect(this, player);
        actionDebugStream.onDisconnect(this, player);
        memoryViewStream.onDisconnect(this, player);
        SkillsViewStream.onDisconnect(player);
        placeViewStream.onDisconnect(this, player);
        recoveryViewStream.onDisconnect(this, player);
        // A suspended companion cannot walk the leg it leased, so the owner's absence releases that ticket now
        // instead of leaving a loaded chunk behind until the lease expires.
        chunkLoader().expeditionHorizon().release(player.getUUID());
        if (player.level().getServer() != null) {
            dev.friendai.task.EndPresence.releaseOwner(player.level().getServer(), player.getUUID());
        }
        ownerItemRequests.clearForOwner(player.getUUID());
        playerSeats.release(player.getUUID(), player.level().getServer());
        activityOffers.onOwnerLeft(player.getUUID());
        conversationFocus.onOwnerLeft(player.getUUID());
        if (acceptingWork) services.sessions().onOwnerLeft(player.getUUID());
    }

    /** Runs the unchanged server tick pipeline until shutdown starts. */
    public void tick() {
        if (protocolConnections != null) protocolConnections.tick();
        if (skinHandler != null) skinHandler.retryRestore();
        if (acceptingWork) {
            tickWork.accept(this);
            if (server != null) {
                playerSeats.tick(server);
                activityOffers.expire(this, server.overworld().getGameTime());
                conversationFocus.tick(this);
            }
        }
    }

    /** The one director that decides when the companion may speak first. */
    public dev.friendai.server.agent.social.SocialDirector socialDirector() {
        return socialDirector;
    }

    /** Player {@code /sit} seats for this server. */
    public PlayerSeatService playerSeats() {
        return playerSeats;
    }

    /** Consent-gated small-chore offers for this server. */
    public ActivityOfferService activityOffers() {
        return activityOffers;
    }

    /** Transient conversational focus per speaker and channel, plus sequential group answer rounds. */
    public dev.friendai.server.agent.chat.ConversationFocusService conversationFocus() {
        return conversationFocus;
    }

    /** Bounded built-in and user-editable joke/anecdote bank. */
    public JokeService jokes() {
        return services.jokes();
    }

    /** Campfire track cache, selection and positional audio broadcast. */
    public CampfireMusicService campfireMusic() {
        return services.campfireMusic();
    }

    public ServerProtocolConnections protocolConnections() {
        if (protocolConnections == null) throw new IllegalStateException("runtime has no server connection owner");
        return protocolConnections;
    }

    public MinecraftServer server() {
        if (server == null) throw new IllegalStateException("runtime has no server");
        return server;
    }

    public CompanionManager companions() {
        if (companions == null) throw new IllegalStateException("runtime has no companion manager");
        return companions;
    }

    public ServerCoordination coordination() {
        if (coordination == null) throw new IllegalStateException("runtime has no coordination");
        return coordination;
    }

    public String companionName(UUID owner) {
        String name = profiles().profile(owner).name();
        return name == null ? config().companion.name : name;
    }

    public CompanionSessions sessions() {
        return services.sessions();
    }

    public FreeTimeService freeTime() {
        return services.freeTime();
    }

    /** Per-owner routines, backed by their own versioned records. */
    public dev.friendai.infrastructure.persistence.routines.RoutineStore routines() {
        return services.routines();
    }

    public dev.friendai.server.cartography.TerrainSamplerService terrainSampler() {
        return services.terrainSampler();
    }

    public dev.friendai.infrastructure.persistence.cartography.TerrainStore terrainStore() {
        return services.terrainStore();
    }

    public dev.friendai.features.inventory.minecraft.storage.StorageIndexService storage() {
        return services.storage();
    }

    public ResourceCandidates resourceCandidates() {
        return services.resources();
    }

    public KnowledgeStore knowledge() {
        return services.knowledge();
    }

    public SearchHintStore searchHints() {
        return services.searchHints();
    }

    public ObservationScheduler observations() {
        return services.observations();
    }

    public dev.friendai.server.companion.OwnerItemRequests ownerItemRequests() {
        return ownerItemRequests;
    }

    public ServerSettings settings() {
        return services.settings();
    }

    /** The search slice every companion route in one tick shares; see {@code TaskContext.searchBudgetNanos}. */
    public dev.friendai.foundation.spatial.TickSearchBudget searchBudget() {
        return searchBudget;
    }

    /** The planning allowance every acquisition in one tick shares; see {@code TaskContext.planningAllowance}. */
    public dev.friendai.foundation.spatial.TickWorkBudget planningBudget() {
        return planningBudget;
    }

    /** Automatic incident capture admission for failures and stalls in this server runtime. */
    public dev.friendai.foundation.diagnostics.IncidentGate incidentGate() {
        return incidentGate;
    }

    public ServerConfig config() {
        return services.config();
    }

    public dev.friendai.debug.DiagnosticService diagnostics() {
        return services.diagnostics();
    }

    public dev.friendai.debug.LogWriterService fileLog() {
        return services.fileLog();
    }

    public CompanionLifeData companionLife() {
        return services.companionLife();
    }

    public GoalService goals() {
        return services.goals();
    }

    public GoalStore goalStore() {
        return services.goalStore();
    }

    /** Per-owner active shared objective state, restored after a world reload. */
    public ObjectiveStore objectives() {
        return services.objectiveStore();
    }

    /** Owner-store health for diagnostics; the same view the periodic flush reports transitions from. */
    public java.util.Map<String, java.util.Map<java.util.UUID, dev.friendai.foundation.persistence.StoreWriteStatus>>
            storeStatuses() {
        return services.storeStatuses();
    }

    public CompanionChunkLoader chunkLoader() {
        return services.chunkLoader();
    }

    /** The shared owner-record writer a task may use for its own coalesced checkpoints. */
    public dev.friendai.infrastructure.persistence.OwnerStoreWriter storeWriter() {
        return services.storeWriter();
    }

    public TaskPersistenceCoordinator taskPersistence() {
        return services.taskPersistence();
    }

    public MemoryStore memory() {
        return services.memory();
    }

    public dev.friendai.infrastructure.persistence.transcript.TranscriptStore transcripts() {
        return services.transcripts();
    }

    public MemoryViewers memoryViewers() {
        return services.memoryViewers();
    }

    public MemoryViewers placeViewers() {
        return services.placeViewers();
    }

    public MemoryViewStream memoryViewStream() {
        return memoryViewStream;
    }

    public PlaceViewStream placeViewStream() {
        return placeViewStream;
    }

    public RecoveryViewStream recoveryViewStream() {
        return recoveryViewStream;
    }

    public MemoryViewers recoveryViewers() {
        return services.recoveryViewers();
    }

    public dev.friendai.features.knowledge.minecraft.CaveTrailService caveTrails() {
        return services.caveTrails();
    }

    public dev.friendai.features.knowledge.minecraft.SightingBook sightings() {
        return services.sightings();
    }

    public DebugStream debugStream() {
        return debugStream;
    }

    public MovementDebugStream movementDebugStream() {
        return movementDebugStream;
    }

    public ActionDebugStream actionDebugStream() {
        return actionDebugStream;
    }

    public CompanionProfileRepository profiles() {
        return services.profiles();
    }

    public dev.friendai.server.instructions.SkillService skills() {
        return services.skills();
    }

    public PlaceStore places() {
        return services.places();
    }

    public PlaceService placeService() {
        return services.placeService();
    }

    public PlacedService placedService() {
        return services.placedService();
    }

    public dev.friendai.features.animals.minecraft.PetBondService petBonds() {
        return services.petBondService();
    }

    public dev.friendai.features.animals.minecraft.HorseBondService horseBonds() {
        return services.horseBondService();
    }

    public PlacedStore placedStore() {
        return services.placed();
    }

    public TradeStore trading() {
        return services.trading();
    }

    public SkinStore skins() {
        return services.skins();
    }

    public SkinHandler skinHandler() {
        return skinHandler;
    }

    public TradingToolAccess tradingAccess() {
        return services;
    }

    public TrustAccess trustAccess() {
        return services;
    }

    public TrustConfirmations trust() {
        return services.trust();
    }

    public MerchantLeases merchantLeases() {
        return services.merchantLeases();
    }

    public TradeSessionGuard tradeSessionGuard() {
        return services.tradeSessionGuard();
    }

    public TraderObserver traderObserver() {
        return services.traderObserver();
    }

    public BarterDropTracker barterDropTracker() {
        return services.barterDropTracker();
    }

    public PiglinBarterAdapter piglinBarterAdapter() {
        return services.piglinBarterAdapter();
    }

    public MerchantAdapter merchantAdapter() {
        return services.merchantAdapter();
    }

    /** Records a barter drop captured at vanilla's item-spawn seam. */
    public void captureBarterOutput(UUID attempt, UUID piglin, UUID item, long tick) {
        if (acceptingWork) services.barterDropTracker().observeVanillaOutput(attempt, piglin, item, tick);
    }

    /** Applies a validated integrated-server config through the server-owned runtime boundary. */
    public void applyConfig(ServerConfig config) {
        if (acceptingWork) services.applyConfig(config);
    }

    /** Loads and applies the server config through its lifecycle owner. */
    public List<String> reloadConfig() {
        if (!acceptingWork) return List.of();
        return services.applyConfig(services.store().load());
    }

    public List<String> applyLoggingLevel(String level) {
        if (!acceptingWork) return List.of();
        return services.applyLoggingLevel(level);
    }

    public int pruneLogs() {
        if (!acceptingWork) return 0;
        return services.pruneLogs();
    }

    /** Rejects future runtime work and cancels server-owned activity before stores are closed. */
    public synchronized void stopAcceptingWork() {
        if (!acceptingWork) return;
        acceptingWork = false;
        if (companions != null && services != null) {
            for (CompanionEntity companion : companions.all()) {
                socialDirector.flushLoops(this, companion, true, "shutdown");
            }
        }
        if (skinHandler != null) skinHandler.stopAcceptingWork();
        activityOffers.close();
        conversationFocus.close();
        if (server != null) playerSeats.releaseAll(server);
        stopWork.run();
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        try {
            stopAcceptingWork();
        } finally {
            if (protocolConnections != null) protocolConnections.close();
            // A runtime built without a service graph (the lifecycle unit tests do) still owns its resources.
            if (services != null) services.logWorldClose();
            resources.close();
            if (services != null) services.logFinalStoreHealth();
        }
    }
}
