package dev.friendai.server.runtime;

import dev.friendai.entity.CompanionManager;
import dev.friendai.server.net.SkillsViewStream;
import dev.friendai.server.trading.TraderRefreshService;
import java.util.Map;
import net.minecraft.server.MinecraftServer;

/** Preserves the existing END_SERVER_TICK order and each service's own cadence. */
public final class ServerTickPipeline {

    private final MinecraftServer server;
    private final ServerServiceGraph services;
    private final TraderRefreshService traderRefresh;
    private final OwnerRecordFlush ownerRecordFlush;
    /** Bounded synchronous stage timings; enabled only while this pipeline ticks and reset every reporting window. */
    private final dev.friendai.foundation.diagnostics.TickStageTimer stageTimer =
            new dev.friendai.foundation.diagnostics.TickStageTimer(System::nanoTime);

    private static final int REPORT_INTERVAL_TICKS = 400;
    /** The periodic stores checked one per tick so their snapshot captures never share a tick. */
    private static final int PERIODIC_STORE_COUNT = 8;

    private int flushRotation;

    ServerTickPipeline(MinecraftServer server, ServerServiceGraph services, TraderRefreshService traderRefresh) {
        this.server = server;
        this.services = services;
        this.traderRefresh = traderRefresh;
        this.ownerRecordFlush = new OwnerRecordFlush(
                services.profileStore(),
                services.goalStore(),
                services.freeTimeStore(),
                services.objectiveStore(),
                services.socialMemoryStore(),
                services.terrainStore(),
                services.routines(),
                services::storeStatuses);
    }

    public void tick(ServerRuntime runtime) {
        long tickStarted = stageTimer.begin();
        long mark = tickStarted;
        long gameTime = server.overworld().getGameTime();
        services.barterDropTracker().expire(gameTime);
        services.tradeSessionGuard().tick(gameTime);
        stageTimer.end("barter_trade", mark);

        mark = stageTimer.begin();
        traderRefresh.tick();
        stageTimer.end("traders", mark);

        mark = stageTimer.begin();
        services.observations().tick(server, gameTime);
        dev.friendai.features.acquisition.minecraft.search.DropIndex.prime(server.overworld(), 4_000_000L);
        stageTimer.end("observations", mark);

        mark = stageTimer.begin();
        services.sessions().tick(stageTimer);
        stageTimer.end("sessions", mark);

        mark = stageTimer.begin();
        runtime.socialDirector().tick(runtime);
        services.caveTrails().tick(server);
        stageTimer.end("social", mark);

        mark = stageTimer.begin();
        services.terrainSampler().tick(runtime);
        services.chunkLoader().tick();
        stageTimer.end("terrain_chunks", mark);

        mark = stageTimer.begin();
        dev.friendai.server.construction.BuildSiteBoardService.tick(runtime);
        dev.friendai.server.construction.BuildCatalogueService.tick(runtime);
        dev.friendai.server.construction.BasePreviewService.tick(runtime);
        stageTimer.end("build_boards", mark);

        mark = stageTimer.begin();
        CompanionManager.get(server).tick();
        runtime.coordination().tickTeams();
        stageTimer.end("companions_teams", mark);

        mark = stageTimer.begin();
        services.tick(System.currentTimeMillis());
        stageTimer.end("services", mark);

        mark = stageTimer.begin();
        services.transcripts().maintain(System.currentTimeMillis());
        dev.friendai.infrastructure.persistence.OwnerFileStore.beginCaptureTick();
        flushNextDueStore(services);
        ownerRecordFlush.tick();
        stageTimer.end("persistence", mark);

        mark = stageTimer.begin();
        runtime.debugStream().tick(runtime);
        runtime.memoryViewStream().tick(runtime);
        SkillsViewStream.tick(runtime);
        runtime.placeViewStream().tick(runtime);
        runtime.recoveryViewStream().tick(runtime);
        runtime.movementDebugStream().tick(runtime);
        runtime.actionDebugStream().tick(runtime);
        stageTimer.end("debug_views", mark);
        stageTimer.tick(tickStarted);

        if (server.getTickCount() % REPORT_INTERVAL_TICKS == 0) {
            var window = stageTimer.drain();
            var search = runtime.searchBudget().snapshot();
            var work = runtime.planningBudget().snapshot();
            runtime.searchBudget().reset();
            runtime.planningBudget().reset();
            if (window.ticks() > 0) {
                var debug = runtime.sessions().debug();
                Map<String, String> facts = stageTimer.facts(window);
                debug.pipeline()
                        .emit(new dev.friendai.foundation.diagnostics.LogRecord(
                                0L,
                                0L,
                                dev.friendai.foundation.diagnostics.LogLevel.DEBUG,
                                dev.friendai.foundation.diagnostics.LogCategory.SERVER,
                                null,
                                dev.friendai.foundation.diagnostics.LogEvents.SERVER_TICK_COST,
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
                                "friendai pipeline timing: " + window.ticks() + " ticks, worst stage "
                                        + window.worstStage() + " " + (window.worstStageNanos() / 1_000_000L)
                                        + " ms",
                                facts,
                                null));
                debug.pipeline()
                        .emit(new dev.friendai.foundation.diagnostics.LogRecord(
                                0L,
                                0L,
                                dev.friendai.foundation.diagnostics.LogLevel.DEBUG,
                                dev.friendai.foundation.diagnostics.LogCategory.SERVER,
                                null,
                                dev.friendai.foundation.diagnostics.LogEvents.BUDGET_SNAPSHOT,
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
                                "friendai shared budget: search callers=" + search.callers() + " exhausted="
                                        + search.exhaustedGrants() + ", planning callers=" + work.callers()
                                        + " exhausted=" + work.exhaustedGrants(),
                                budgetFacts(search, work),
                                null));
            }
        }
    }

    /** Checks one periodic store per tick; each keeps its five-second debounce, delayed by at most five ticks. */
    private void flushNextDueStore(ServerServiceGraph services) {
        switch (Math.floorMod(flushRotation++, PERIODIC_STORE_COUNT)) {
            case 0 -> services.memory().flushIfDue();
            case 1 -> services.transcripts().flushIfDue();
            case 2 -> services.knowledge().flushIfDue();
            case 3 -> services.places().flushIfDue();
            case 4 -> services.placed().flushIfDue();
            case 6 -> services.petBondStore().flushIfDue();
            case 7 -> services.horseBondStore().flushIfDue();
            default -> services.trading().flushIfDue();
        }
    }

    /** Bounded facts for the shared search and planning ledgers; units and wall time stay distinct. */
    private static Map<String, String> budgetFacts(
            dev.friendai.foundation.spatial.TickSearchBudget.Snapshot search,
            dev.friendai.foundation.spatial.TickWorkBudget.Snapshot work) {
        Map<String, String> facts = new java.util.LinkedHashMap<>();
        facts.put("searchCallers", Integer.toString(search.callers()));
        facts.put("searchGrantedMs", Long.toString(search.grantedNanos() / 1_000_000L));
        facts.put("searchSpentMs", Long.toString(search.spentNanos() / 1_000_000L));
        facts.put("searchRemainingMs", Long.toString(search.remainingNanos() / 1_000_000L));
        facts.put("searchMinimum", Integer.toString(search.minimumGrants()));
        facts.put("searchExhausted", Integer.toString(search.exhaustedGrants()));
        facts.put("searchOverrunMs", Long.toString(search.overrunNanos() / 1_000_000L));
        if (!search.mostDeferredActor().isEmpty()) {
            facts.put("searchDeferredActor", search.mostDeferredActor());
            facts.put("searchDeferredCount", Integer.toString(search.mostDeferredCount()));
        }
        facts.put("workCallers", Integer.toString(work.callers()));
        facts.put("workGranted", Integer.toString(work.grantedUnits()));
        facts.put("workSpent", Integer.toString(work.spentUnits()));
        facts.put("workRemaining", Integer.toString(work.remainingUnits()));
        facts.put("workMinimum", Integer.toString(work.minimumGrants()));
        facts.put("workExhausted", Integer.toString(work.exhaustedGrants()));
        facts.put("workOverrun", Integer.toString(work.overrunUnits()));
        if (!work.mostDeferredActor().isEmpty()) {
            facts.put("workDeferredActor", work.mostDeferredActor());
            facts.put("workDeferredCount", Integer.toString(work.mostDeferredCount()));
        }
        return facts;
    }
}
