package dev.friendai.server.runtime;

import dev.friendai.FriendaiMod;
import dev.friendai.agent.goal.GoalService;
import dev.friendai.entity.CompanionCarryData;
import dev.friendai.entity.CompanionChunkLoader;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionLifeData;
import dev.friendai.entity.CompanionManager;
import dev.friendai.features.animals.minecraft.HorseBondService;
import dev.friendai.features.animals.minecraft.PetBondService;
import dev.friendai.features.knowledge.KnowledgeLimits;
import dev.friendai.features.memory.CompanionProfileRepository;
import dev.friendai.features.memory.MemoryViewers;
import dev.friendai.features.memory.PlayerRecord;
import dev.friendai.features.memory.PlayerRef;
import dev.friendai.features.memory.TrustRequest;
import dev.friendai.features.memory.minecraft.tool.TrustAccess;
import dev.friendai.features.placements.PlacedLimits;
import dev.friendai.features.placements.minecraft.PlacedService;
import dev.friendai.features.places.PlaceSettings;
import dev.friendai.features.places.minecraft.PlaceService;
import dev.friendai.features.trading.TradeAuthority;
import dev.friendai.features.trading.TradeBook;
import dev.friendai.features.trading.TradingRuntimeSettings;
import dev.friendai.features.trading.minecraft.tool.TradingToolAccess;
import dev.friendai.features.trading.minecraft.trading.BarterDropTracker;
import dev.friendai.features.trading.minecraft.trading.MerchantAdapter;
import dev.friendai.features.trading.minecraft.trading.MerchantLeases;
import dev.friendai.features.trading.minecraft.trading.PiglinBarterAdapter;
import dev.friendai.features.trading.minecraft.trading.TradeSessionGuard;
import dev.friendai.features.trading.minecraft.trading.TraderObserver;
import dev.friendai.foundation.places.PlaceLimits;
import dev.friendai.infrastructure.config.ConfigStore;
import dev.friendai.infrastructure.config.ConfigStores;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.infrastructure.persistence.HorseBondStore;
import dev.friendai.infrastructure.persistence.OwnerStoreWriter;
import dev.friendai.infrastructure.persistence.PetBondStore;
import dev.friendai.infrastructure.persistence.appearance.SkinStore;
import dev.friendai.infrastructure.persistence.autonomy.FreeTimeStore;
import dev.friendai.infrastructure.persistence.cartography.TerrainStore;
import dev.friendai.infrastructure.persistence.coordination.ObjectiveStore;
import dev.friendai.infrastructure.persistence.goals.GoalStore;
import dev.friendai.infrastructure.persistence.knowledge.KnowledgeStore;
import dev.friendai.infrastructure.persistence.memory.CompanionProfileStore;
import dev.friendai.infrastructure.persistence.memory.MemoryStore;
import dev.friendai.infrastructure.persistence.placements.PlacedStore;
import dev.friendai.infrastructure.persistence.places.PlaceStore;
import dev.friendai.infrastructure.persistence.social.SocialMemoryStore;
import dev.friendai.infrastructure.persistence.trading.TradeStore;
import dev.friendai.infrastructure.persistence.transcript.TranscriptStore;
import dev.friendai.perception.resource.ObservationScheduler;
import dev.friendai.perception.resource.ResourceCandidates;
import dev.friendai.server.agent.CompanionSessions;
import dev.friendai.server.agent.chat.CampfireMusicService;
import dev.friendai.server.agent.social.JokeService;
import dev.friendai.server.cartography.TerrainSamplerService;
import dev.friendai.server.configuration.ServerConfiguration;
import dev.friendai.server.configuration.ServerSettings;
import dev.friendai.server.execution.persistence.TaskPersistenceCoordinator;
import dev.friendai.server.instructions.SkillService;
import dev.friendai.server.memory.TrustConfirmations;
import java.util.List;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

/** Per-server domain services, composed and owned by {@link ServerRuntime}. */
final class ServerServiceGraph implements TradingToolAccess, TrustAccess {
    private final MinecraftServer server;
    private final ConfigStore<ServerConfig> store;
    /** The bounded writer every owner record shares; tasks hand their coalesced checkpoints to it. */
    private final OwnerStoreWriter writer;

    private final ServerConfiguration configuration;
    private final CompanionSessions sessions;
    private final TaskPersistenceCoordinator taskPersistence;
    private final CompanionChunkLoader chunkLoader;
    private final MemoryStore memory;
    private final TranscriptStore transcripts;
    private final CompanionProfileStore profiles;
    private final JokeService jokes;
    private final CampfireMusicService campfireMusic;
    private final GoalStore goalStore;
    private final FreeTimeStore freeTimeStore;
    private final ObjectiveStore objectiveStore;
    private final SocialMemoryStore socialMemoryStore;
    private final TerrainStore terrainStore;
    private final TerrainSamplerService terrainSampler;
    private final dev.friendai.features.inventory.minecraft.storage.StorageIndexService storageService;
    private final SkillService skills;
    private final GoalService goals;
    private final dev.friendai.agent.autonomy.FreeTimeService freeTime;
    private final dev.friendai.infrastructure.persistence.routines.RoutineStore routines;
    private final SkinStore skins;
    private final KnowledgeStore knowledge;
    private final PlaceStore places;
    private final PlacedStore placed;
    private final PlaceService placeService;
    private final PlacedService placedService;
    private final PetBondStore petBondStore;
    private final HorseBondStore horseBondStore;
    private final PetBondService petBondService;
    private final HorseBondService horseBondService;
    private final TradeStore trading;
    private final MerchantLeases merchantLeases;
    private final TradeSessionGuard tradeSessionGuard;
    private final TraderObserver traderObserver;
    private final BarterDropTracker barterDropTracker = new BarterDropTracker();
    private final PiglinBarterAdapter piglinBarterAdapter = new PiglinBarterAdapter(barterDropTracker);
    private final MerchantAdapter merchantAdapter;
    private final ObservationScheduler observations;
    private final ResourceCandidates resources;
    private final MemoryViewers memoryViewers = new MemoryViewers();
    private final MemoryViewers placeViewers = new MemoryViewers();
    private final MemoryViewers recoveryViewers = new MemoryViewers();
    private final dev.friendai.features.knowledge.minecraft.CaveTrailService caveTrails =
            new dev.friendai.features.knowledge.minecraft.CaveTrailService();
    private final dev.friendai.features.knowledge.minecraft.SightingBook sightingBook =
            new dev.friendai.features.knowledge.minecraft.SightingBook();
    private final dev.friendai.features.knowledge.search.SearchHintStore searchHints =
            new dev.friendai.features.knowledge.search.SearchHintStore();
    private final TrustConfirmations trust;
    private final dev.friendai.debug.DiagnosticService diagnostics;
    private final dev.friendai.debug.LogWriterService fileLog;
    private final java.nio.file.Path logGameRoot;
    private final java.nio.file.Path logWorldPath;
    private final String logBoot;
    private final String logWorld;
    private ServerConfig config;
    private long lastTrustTick;
    private boolean stopping;

    ServerServiceGraph(MinecraftServer server, RuntimeResources resources) {
        this.server = server;
        this.writer = resources.own(new OwnerStoreWriter());
        // The server cannot run without a world path: the stores below need the same value unguarded, so a guarded
        // fallback here would only be a branch that never executes.
        java.nio.file.Path worldPath = server.getWorldPath(LevelResource.ROOT);
        java.nio.file.Path logRoot = dev.friendai.debug.LogPaths.worldRoot(worldPath);
        this.diagnostics = resources.own(new dev.friendai.debug.DiagnosticService(logRoot));
        this.store =
                ConfigStores.server(FabricLoader.getInstance().getConfigDir().resolve("friendai-server.json"));
        this.config = store.loadWithDefaultsOnUnsupportedVersion();
        this.configuration = new ServerConfiguration(
                entry -> FriendaiMod.LOGGER.warn("Unknown pathing break blacklist entry: {}", entry));
        logProblems(configuration.apply(config));
        String boot = dev.friendai.foundation.diagnostics.LogNames.bootId();
        this.logGameRoot =
                dev.friendai.debug.LogPaths.gameRoot(FabricLoader.getInstance().getGameDir());
        this.logWorldPath = worldPath;
        this.logBoot = boot;
        this.logWorld = dev.friendai.debug.LogPaths.worldName(worldPath);
        this.fileLog = resources.own(new dev.friendai.debug.LogWriterService(
                logRoot,
                dev.friendai.debug.LogWriterScope.SERVER,
                boot,
                logWorld,
                modVersion("friendai"),
                modVersion("minecraft"),
                owner -> "",
                config.logging.toSettings(),
                text -> text,
                System::currentTimeMillis));
        dev.friendai.debug.LogSinkHub.add(fileLog);
        dev.friendai.debug.LogWorldIndex.append(
                logGameRoot,
                config.logging.toSettings(),
                "world.load",
                logWorld,
                logWorldPath,
                logBoot,
                modVersion("friendai"),
                modVersion("minecraft"),
                System.currentTimeMillis());
        this.memory =
                resources.own(new MemoryStore(worldPath.resolve("friendai").resolve("memory"), writer));
        this.transcripts = resources.own(new TranscriptStore(
                worldPath.resolve("friendai").resolve("transcript"),
                () -> this.config.memory.transcriptLimits(),
                writer));
        this.profiles = resources.own(
                new CompanionProfileStore(worldPath.resolve("friendai").resolve("profiles"), writer));
        this.jokes = new JokeService(FabricLoader.getInstance().getConfigDir());
        this.campfireMusic = new CampfireMusicService(
                server,
                FabricLoader.getInstance().getConfigDir().resolve("friendai").resolve("music"));
        resources.onClose(campfireMusic::stopAll);
        this.skills = resources.own(
                new SkillService(worldPath.resolve("friendai").resolve("skills"), () -> this.config, profiles, writer));
        this.goalStore =
                resources.own(new GoalStore(worldPath.resolve("friendai").resolve("goals"), writer));
        this.freeTimeStore =
                resources.own(new FreeTimeStore(worldPath.resolve("friendai").resolve("free-time"), writer));
        this.objectiveStore =
                resources.own(new ObjectiveStore(worldPath.resolve("friendai").resolve("objectives"), writer));
        this.routines = resources.own(new dev.friendai.infrastructure.persistence.routines.RoutineStore(
                worldPath.resolve("friendai").resolve("routines"), writer));
        this.socialMemoryStore = resources.own(
                new SocialMemoryStore(worldPath.resolve("friendai").resolve("social"), writer));
        this.terrainStore =
                resources.own(new TerrainStore(worldPath.resolve("friendai").resolve("terrain"), writer));
        this.terrainSampler = new TerrainSamplerService(terrainStore);
        this.goals = new GoalService(goalStore, () -> this.config.agent.maxReplans);
        this.freeTime = new dev.friendai.agent.autonomy.FreeTimeService(freeTimeStore);
        this.skins = new SkinStore(worldPath.resolve("friendai").resolve("skins"));
        this.knowledge = resources.own(new KnowledgeStore(
                worldPath.resolve("friendai").resolve("knowledge"), KnowledgeLimits.DEFAULTS, writer));
        this.storageService = new dev.friendai.features.inventory.minecraft.storage.StorageIndexService(
                owner -> knowledge.book(owner), () -> dev.friendai.features.storage.StorageLimits.DEFAULTS);
        this.places = resources.own(
                new PlaceStore(worldPath.resolve("friendai").resolve("places"), PlaceLimits.DEFAULTS, writer));
        this.placed = resources.own(
                new PlacedStore(worldPath.resolve("friendai").resolve("placed"), PlacedLimits.DEFAULTS, writer));
        this.placeService = new PlaceService(places::book, this::placeSettings).onRemembered((companion, place) -> {
            UUID owner = companion.ownerUuid();
            if (owner == null) return;
            var grid = terrainSampler.grid(owner);
            grid.addSite(new dev.friendai.features.cartography.TerrainSite(
                    place.dimension(),
                    place.anchor().x(),
                    place.anchor().z(),
                    place.kind().name().toLowerCase(java.util.Locale.ROOT),
                    place.name(),
                    place.updatedTick()));
            terrainStore.save(owner, grid);
        });
        this.placedService = new PlacedService(placed::book);
        this.petBondStore =
                resources.own(new PetBondStore(worldPath.resolve("friendai").resolve("pets"), writer));
        this.horseBondStore =
                resources.own(new HorseBondStore(worldPath.resolve("friendai").resolve("horses"), writer));
        this.petBondService = new PetBondService(petBondStore::book);
        this.horseBondService = new HorseBondService(horseBondStore::book);
        this.trading =
                resources.own(new TradeStore(worldPath.resolve("friendai").resolve("trading"), writer));
        this.merchantLeases = new MerchantLeases();
        this.tradeSessionGuard = new TradeSessionGuard(merchantLeases);
        resources.onClose(() -> tradeSessionGuard.closeAll("server stopped"));
        this.traderObserver = new TraderObserver(
                trading, () -> this.config.tasks.trading.observationRadius, () -> this.config.tasks.trading.enabled);
        this.merchantAdapter = new MerchantAdapter(trading, merchantLeases, tradeSessionGuard);
        this.resources = new ResourceCandidates(knowledge);
        this.observations = new ObservationScheduler(
                this.resources::observe,
                this.resources::observeCaveEntrance,
                () -> this.config.tasks.resources.observationRadius);
        this.resources.attach(observations);
        this.sessions = resources.own(new CompanionSessions(
                server,
                config,
                memory,
                transcripts,
                profiles,
                this::settings,
                skills,
                goals,
                trading,
                places,
                placeService,
                placedService,
                this.resources,
                freeTime,
                routines,
                this,
                this,
                searchHints,
                storageService,
                fileLog));
        fileLog.updateRedactor(sessions.redactor());
        this.taskPersistence = new TaskPersistenceCoordinator(
                this::settings,
                sessions.taskRestoreRegistry(),
                sessions::prepareForTaskRestore,
                owner -> sessions.tradeAuthorityFor(owner).invalidateAll("trading authority expired after restart"),
                owner -> knowledge.book(owner).searchLedger(),
                freeTime);
        this.skills.setTeachingContextSource(sessions::teachingContext);
        this.chunkLoader = new CompanionChunkLoader(server, () -> this.config);
        resources.onClose(chunkLoader::stop);
        this.trust = new TrustConfirmations(server, memory, sessions, () -> this.config);
        CompanionManager manager = CompanionManager.get(server);
        CompanionManager.Listener listener = (owner, id) -> sessions.onCompanionRemoved(owner, id);
        manager.addListener(listener);
        CompanionCarryData.get(server).primaryIndex(owner -> manager.primaryId(owner));
        resources.onClose(() -> manager.removeListener(listener));
    }

    public ServerConfig config() {
        return config;
    }

    List<String> applyLoggingLevel(String level) {
        ServerConfig cfg = config;
        cfg.logging.level = level;
        List<String> problems = cfg.validate();
        store.save(cfg);
        applyConfig(cfg);
        return problems;
    }

    int pruneLogs() {
        return fileLog.pruneNow();
    }

    public ServerSettings settings() {
        return configuration.current();
    }

    public dev.friendai.debug.DiagnosticService diagnostics() {
        return diagnostics;
    }

    public dev.friendai.debug.LogWriterService fileLog() {
        return fileLog;
    }

    public ConfigStore<ServerConfig> store() {
        return store;
    }

    public CompanionSessions sessions() {
        return sessions;
    }

    public TaskPersistenceCoordinator taskPersistence() {
        return taskPersistence;
    }

    /** Keeps loaded companions' chunks ticking and restores them on startup. */
    public CompanionChunkLoader chunkLoader() {
        return chunkLoader;
    }

    /** The shared owner-record writer, for a task that coalesces its own checkpoints onto it. */
    public OwnerStoreWriter storeWriter() {
        return writer;
    }

    /** Per-owner auto-respawn preferences and bed checkpoints. */
    public CompanionLifeData companionLife() {
        return CompanionLifeData.get(server);
    }

    /** Each owner's free-time state, backed by its own versioned record. */
    public dev.friendai.agent.autonomy.FreeTimeService freeTime() {
        return freeTime;
    }

    /** Per-owner goal boards, backed by independent versioned records. */
    public GoalService goals() {
        return goals;
    }

    /** Every owner store's write status, keyed by a stable store name, for the runtime health view and diagnostics. */
    public java.util.Map<String, java.util.Map<java.util.UUID, dev.friendai.foundation.persistence.StoreWriteStatus>>
            storeStatuses() {
        java.util.Map<String, java.util.Map<java.util.UUID, dev.friendai.foundation.persistence.StoreWriteStatus>>
                sources = new java.util.LinkedHashMap<>();
        sources.put("memory", memory.statuses());
        sources.put("transcript", transcripts.statuses());
        sources.put("profiles", profiles.statuses());
        sources.put("skills", skills.statuses());
        sources.put("skills-server", skills.globalStatuses());
        sources.put("goals", goalStore.statuses());
        sources.put("free-time", freeTimeStore.statuses());
        sources.put("objectives", objectiveStore.statuses());
        sources.put("social", socialMemoryStore.statuses());
        sources.put("terrain", terrainStore.statuses());
        sources.put("routines", routines.statuses());
        sources.put("knowledge", knowledge.statuses());
        sources.put("places", places.statuses());
        sources.put("placed", placed.statuses());
        sources.put("pets", petBondStore.statuses());
        sources.put("horses", horseBondStore.statuses());
        sources.put("trading", trading.statuses());
        return sources;
    }

    public GoalStore goalStore() {
        return goalStore;
    }

    public FreeTimeStore freeTimeStore() {
        return freeTimeStore;
    }

    public ObjectiveStore objectiveStore() {
        return objectiveStore;
    }

    public dev.friendai.infrastructure.persistence.routines.RoutineStore routines() {
        return routines;
    }

    public TerrainStore terrainStore() {
        return terrainStore;
    }

    public dev.friendai.features.inventory.minecraft.storage.StorageIndexService storage() {
        return storageService;
    }

    public TerrainSamplerService terrainSampler() {
        return terrainSampler;
    }

    /** Per-owner raised subjects and learned taste, backed by their own versioned record. */
    public SocialMemoryStore socialMemoryStore() {
        return socialMemoryStore;
    }

    /** Instruction skills stored for each companion and for the server. */
    public SkillService skills() {
        return skills;
    }

    /** Per-owner memory books: facts, trust and player records, learned language, and food rules. */
    public MemoryStore memory() {
        return memory;
    }

    /** Per-owner conversation transcripts, kept beside the memory books. */
    public TranscriptStore transcripts() {
        return transcripts;
    }

    /** Owner-authored companion identity and communication settings. */
    public CompanionProfileRepository profiles() {
        return profiles;
    }

    /** File-backed profile store, used by the server tick flush pipeline. */
    public CompanionProfileStore profileStore() {
        return profiles;
    }

    /** Bounded built-in and user-editable joke/anecdote bank. */
    public JokeService jokes() {
        return jokes;
    }

    /** Campfire track cache, selection and positional audio broadcast. */
    public CampfireMusicService campfireMusic() {
        return campfireMusic;
    }

    /** Custom companion skins, one per owner. */
    public SkinStore skins() {
        return skins;
    }

    public KnowledgeStore knowledge() {
        return knowledge;
    }

    /** Per-owner places the companion knows. */
    public PlaceStore places() {
        return places;
    }

    public PlaceService placeService() {
        return placeService;
    }

    /** Per-owner record of the blocks the companion placed and may still be there. */
    public PlacedStore placed() {
        return placed;
    }

    public PlacedService placedService() {
        return placedService;
    }

    public PetBondStore petBondStore() {
        return petBondStore;
    }

    public HorseBondStore horseBondStore() {
        return horseBondStore;
    }

    public PetBondService petBondService() {
        return petBondService;
    }

    public HorseBondService horseBondService() {
        return horseBondService;
    }

    private PlaceSettings placeSettings() {
        var config = this.config.places;
        return new PlaceSettings(
                config.enabled,
                config.autoRemember,
                config.maxPlaces,
                config.mergeRadius,
                config.promptLimit,
                config.promptBudget);
    }
    /** Per-owner trader observations and informational order history. */
    public TradeStore trading() {
        return trading;
    }

    /** Owner-scoped trader observations for feature adapters. */
    public TradeBook tradeBook(UUID owner) {
        return trading.book(owner);
    }

    /** Current trading authority for one owner. */
    public TradeAuthority tradeAuthorityFor(UUID owner) {
        return sessions.tradeAuthorityFor(owner);
    }

    /** Immutable trading policy for feature adapters. */
    public TradingRuntimeSettings tradingSettings() {
        return settings().trading();
    }

    public MerchantLeases merchantLeases() {
        return merchantLeases;
    }

    public TradeSessionGuard tradeSessionGuard() {
        return tradeSessionGuard;
    }

    public TraderObserver traderObserver() {
        return traderObserver;
    }

    @Override
    public List<dev.friendai.features.trading.TraderRecord> observeTraders(CompanionEntity companion) {
        return traderObserver.observe(companion);
    }

    @Override
    public UUID ownerUuid(CompanionEntity companion) {
        return companion.ownerUuid();
    }

    @Override
    public boolean ownerOnline(CompanionEntity companion) {
        return companion.owner().isPresent();
    }

    @Override
    public java.util.Optional<PlayerRef> findOnlinePlayer(String name) {
        return server.getPlayerList().getPlayers().stream()
                .filter(player -> player.getName().getString().equalsIgnoreCase(name))
                .findFirst()
                .map(player -> new PlayerRef(player.getUUID(), player.getName().getString()));
    }

    @Override
    public java.util.Optional<PlayerRecord> findKnownPlayer(UUID owner, String name) {
        return memory.book(owner).findByName(name);
    }

    @Override
    public boolean isTrusted(UUID owner, UUID target) {
        return memory.book(owner).isTrusted(target);
    }

    @Override
    public boolean isKnown(UUID owner, UUID target) {
        return memory.book(owner).player(target).isPresent();
    }

    @Override
    public TrustRequest request(CompanionEntity companion, UUID target, String targetName, boolean trustPlayer) {
        var owner = companion.owner().orElseThrow(() -> new IllegalStateException("the owner is offline"));
        return trust.request(owner, target, targetName, trustPlayer);
    }

    public BarterDropTracker barterDropTracker() {
        return barterDropTracker;
    }

    public PiglinBarterAdapter piglinBarterAdapter() {
        return piglinBarterAdapter;
    }

    public MerchantAdapter merchantAdapter() {
        return merchantAdapter;
    }

    public ObservationScheduler observations() {
        return observations;
    }

    public ResourceCandidates resources() {
        return resources;
    }

    public void stopAcceptingWork() {
        if (stopping) return;
        stopping = true;
        campfireMusic.stopAll();
        sessions.stopAcceptingWork();
        tradeSessionGuard.closeAll("server stopping");
        chunkLoader.stop();
        for (CompanionEntity companion : CompanionManager.get(server).all())
            companion.executionCoordinator().suspend();
    }

    /** The name the owner gave their companion, or the configured default. */
    public String companionName(UUID owner) {
        return profiles.profile(owner).name() == null
                ? config.companion.name
                : profiles.profile(owner).name();
    }

    /** Who has the memory tab open, and the last book revision each received. */
    public MemoryViewers memoryViewers() {
        return memoryViewers;
    }

    /** Who has the places tab open, and the last registry revision each received. */
    public MemoryViewers placeViewers() {
        return placeViewers;
    }

    /** Who has the recovery tab open, and the last death-store revision each received. */
    public MemoryViewers recoveryViewers() {
        return recoveryViewers;
    }

    /** Shared cave descent recordings sampled by the tick pipeline. */
    public dev.friendai.features.knowledge.minecraft.CaveTrailService caveTrails() {
        return caveTrails;
    }

    /** Bounded per-owner cave and ore sightings. */
    public dev.friendai.features.knowledge.minecraft.SightingBook sightings() {
        return sightingBook;
    }

    /** Per-owner search hints: short-lived model steering, never a waypoint. */
    public dev.friendai.features.knowledge.search.SearchHintStore searchHints() {
        return searchHints;
    }

    /** Trust changes waiting for the owner's confirmation. */
    public TrustConfirmations trust() {
        return trust;
    }

    /** Expires pending trust requests, checked once per second. */
    public void tick(long now) {
        jokes.reloadIfChanged(now);
        skills.tick();
        if (now - lastTrustTick < 1_000) {
            return;
        }
        lastTrustTick = now;
        trust.tick(now);
    }

    /** Applies a config live: the next brain request goes through the new client. Returns the fixes made. */
    public List<String> applyConfig(ServerConfig cfg) {
        boolean tradingWasEnabled = configuration.current().trading().enabled();
        List<String> problems = configuration.apply(cfg);
        logProblems(problems);
        this.config = cfg;
        jokes.reload();
        // A transcript book keeps the limits it was opened with; apply the reloaded bounds to the live books.
        transcripts.applyLimits(transcripts.now());
        if (tradingWasEnabled && !configuration.current().trading().enabled()) {
            tradeSessionGuard.closeAll("trading disabled by server config");
            sessions.invalidateTradingAuthorities("trading disabled by server config");
        }
        syncCompanionNames(cfg);
        ServerSettings applied = configuration.current();
        for (CompanionEntity companion : CompanionManager.get(server).all()) {
            companion.executionCoordinator().applySettings(applied);
        }
        sessions.reload(cfg);
        fileLog.update(cfg.logging.toSettings());
        sessions.debug().update(cfg.logging.toSettings());
        return problems;
    }

    /**
     * The roster name wins on every body; the configured default only reaches an identity the roster has no name for.
     *
     * <p>Task 2 made the roster the authority for an address: one name per owner, never shared, drawn or chosen per
     * companion. Keying this on the owner's profile alone treated every sibling the owner had not renamed through the
     * menu as unnamed and collapsed them onto one configured name, which then matched no address and made every
     * spoken name ambiguous. Re-applying the roster name also heals a body left behind by an apply that already did.
     */
    private void syncCompanionNames(ServerConfig cfg) {
        dev.friendai.foundation.companion.CompanionRoster roster =
                CompanionManager.get(server).roster().roster();
        for (CompanionEntity companion : CompanionManager.get(server).all()) {
            UUID owner = companion.ownerUuid();
            if (owner == null) continue;
            String rosterName = companion
                    .companionId()
                    .flatMap(roster::entry)
                    .map(dev.friendai.foundation.companion.CompanionRoster.Entry::name)
                    .filter(name -> !name.isBlank())
                    .orElse(null);
            if (rosterName != null) {
                companion.applyName(rosterName);
            } else if (profiles.profile(owner).name() == null) {
                companion.applyName(cfg.companion.name);
            }
        }
    }

    private static void logProblems(List<String> problems) {
        problems.forEach(p -> FriendaiMod.LOGGER.warn("Config: {}", p));
    }

    /** One redacted final-flush diagnostic when any owner store left a revision unsaved during shutdown. */
    void logFinalStoreHealth() {
        StringBuilder unsaved = new StringBuilder();
        for (dev.friendai.debug.StoreHealth.Entry entry : dev.friendai.debug.StoreHealth.snapshot(storeStatuses())) {
            if (!entry.unhealthy() && !entry.dirty()) continue;
            if (!unsaved.isEmpty()) unsaved.append("; ");
            unsaved.append(entry.line());
        }
        if (!unsaved.isEmpty()) {
            FriendaiMod.LOGGER.warn("Owner store final flush left unsaved records: {}", unsaved);
        }
    }

    /** One index line when this runtime closes, so a world deleted afterwards still leaves a trace. */
    void logWorldClose() {
        dev.friendai.debug.LogWorldIndex.append(
                logGameRoot,
                config.logging.toSettings(),
                "world.close",
                logWorld,
                logWorldPath,
                logBoot,
                modVersion("friendai"),
                modVersion("minecraft"),
                System.currentTimeMillis());
    }

    private static String modVersion(String id) {
        return FabricLoader.getInstance()
                .getModContainer(id)
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse("unknown");
    }
}
