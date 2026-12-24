package dev.friendai.presentation.companion;

import dev.friendai.features.cartography.view.TerrainMapView;
import dev.friendai.features.instructions.SkillView;
import dev.friendai.features.memory.MemoryView;
import dev.friendai.features.places.PlaceView;
import dev.friendai.features.survival.OwnerDeathView;
import dev.friendai.features.trading.TradeView;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.session.ClientSessionId;
import dev.friendai.protocol.build.BuildCatalogueView;
import dev.friendai.protocol.control.MenuNoticeView;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Immutable server views accumulated for one connection, with presentation selections owned alongside them. */
public final class CompanionViewState {
    public static final long STALE_AFTER_MS = 3_000;

    private final ClientSessionId sessionId;
    private final LogBuffer log = new LogBuffer(500);
    private final MemoryTabModel memoryTabModel = new MemoryTabModel();
    private final PlacesTabModel placesTabModel = new PlacesTabModel();
    private final RosterTabModel rosterTabModel = new RosterTabModel();
    private final TeamPlanTabModel teamPlanTabModel = new TeamPlanTabModel();
    private final BuildTabModel buildTabModel = new BuildTabModel();

    private boolean active = true;
    private CompanionSnapshot snapshot;
    private CompanionId expectedCompanion;
    private CompanionId shownCompanion;
    private long selectionRequest;
    private boolean verifySnapshotTarget;
    private long selectionStartedAt;
    private boolean rosterRefreshNeeded;
    private boolean rosterRefreshAsked;
    private long receivedAt;
    private String prompt = "";
    private MemoryView memoryView;
    private PlaceView placeView;
    private OwnerDeathView ownerDeathView;
    private TradeView tradeView;
    private SkillView skillsView;
    private SkillView skillsResponse;
    private TerrainMapView terrainMap = TerrainMapView.EMPTY;
    /** The last menu answer, until the row it concerns changes or the menu closes. */
    private MenuNoticeView menuNotice;

    public CompanionViewState(ClientSessionId sessionId) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
    }

    /** True only while this state is live and the response belongs to its connection. */
    public boolean accepts(ClientSessionId responseSession) {
        return active && sessionId.equals(responseSession);
    }

    /** The compact map is a separate control frame; a stale connection never replaces it. */
    public boolean onTerrainMap(ClientSessionId source, TerrainMapView map) {
        if (!accepts(source)) return false;
        terrainMap = map == null ? TerrainMapView.EMPTY : map;
        return true;
    }

    /**
     * One answer to a menu action, shown until the next answer replaces it or the menu closes. It belongs to the
     * connection that asked, so a notice from another server or a previous session is dropped.
     */
    public boolean onMenuNotice(ClientSessionId source, MenuNoticeView notice) {
        if (!accepts(source) || notice == null) return false;
        menuNotice = notice;
        return true;
    }

    public Optional<MenuNoticeView> menuNotice() {
        return Optional.ofNullable(menuNotice);
    }

    /** Forgets the shown answer once the action that produced it is over, such as a retry that ran. */
    public void clearMenuNotice() {
        menuNotice = null;
    }

    public TerrainMapView terrainMap() {
        return terrainMap;
    }

    /**
     * Hides the previous snapshot until a response identifies the selected tab. Older servers provide no
     * per-selection metadata, so their next snapshot is accepted as before.
     */
    public void beginCompanionSelection(CompanionId target, long requestId, boolean verifyTarget, long nowMillis) {
        expectedCompanion = Objects.requireNonNull(target, "target");
        selectionRequest = requestId;
        verifySnapshotTarget = verifyTarget;
        selectionStartedAt = nowMillis;
        rosterRefreshNeeded = false;
        rosterRefreshAsked = false;
        snapshot = null;
        receivedAt = 0;
        prompt = "";
    }

    public boolean companionSelectionPending() {
        return expectedCompanion != null && snapshot == null;
    }

    /** Requests one fresh roster when the server could not show the chosen identity. */
    public boolean takeRosterRefreshNeeded() {
        boolean needed = rosterRefreshNeeded;
        rosterRefreshNeeded = false;
        return needed;
    }

    public boolean onSnapshot(ClientSessionId source, CompanionSnapshot received, long receivedAtMillis) {
        return onSnapshot(source, received, null, 0, receivedAtMillis);
    }

    public boolean onSnapshot(
            ClientSessionId source,
            CompanionSnapshot received,
            UUID companionId,
            long selectionRequestId,
            long receivedAtMillis) {
        if (!accepts(source)) return false;
        Objects.requireNonNull(received, "received");
        if (verifySnapshotTarget
                && (selectionRequestId != selectionRequest
                        || !expectedCompanion.value().equals(companionId))) {
            // A frame sent before the switch can be queued while the new selection is on its way. The selection
            // request also distinguishes an A → B → A sequence, whose oldest frame can have the correct UUID.
            if (!rosterRefreshAsked
                    && (selectionRequestId == selectionRequest
                            || receivedAtMillis - selectionStartedAt > STALE_AFTER_MS)) {
                rosterRefreshNeeded = true;
                rosterRefreshAsked = true;
            }
            if (selectionRequestId == selectionRequest) {
                snapshot = null;
                receivedAt = 0;
            }
            return false;
        }
        rosterRefreshNeeded = false;
        rosterRefreshAsked = false;
        if (received.operator()) {
            log.append(received.newLog());
        } else {
            log.clear();
            prompt = "";
        }
        snapshot = received;
        if (companionId != null) shownCompanion = new CompanionId(companionId);
        receivedAt = receivedAtMillis;
        return true;
    }

    public boolean onPrompt(ClientSessionId source, String received) {
        return onPrompt(source, received, Long.MAX_VALUE);
    }

    public boolean onPrompt(ClientSessionId source, String received, long requestId) {
        if (!accepts(source) || requestId <= selectionRequest || (snapshot != null && !snapshot.operator())) {
            return false;
        }
        prompt = received == null ? "" : received;
        return true;
    }

    public boolean onMemoryView(ClientSessionId source, MemoryView received) {
        if (!accepts(source)) return false;
        memoryView = Objects.requireNonNull(received, "received");
        memoryTabModel.onView(received);
        return true;
    }

    public boolean onPlaceView(ClientSessionId source, PlaceView received) {
        if (!accepts(source)) return false;
        placeView = Objects.requireNonNull(received, "received");
        placesTabModel.onView(received);
        return true;
    }

    /** Owner-only recovery view of the connection's own death places. */
    public boolean onOwnerDeathView(ClientSessionId source, OwnerDeathView received) {
        if (!accepts(source)) return false;
        ownerDeathView = Objects.requireNonNull(received, "received");
        return true;
    }

    public boolean onTradeView(ClientSessionId source, TradeView received) {
        if (!accepts(source)) return false;
        tradeView = Objects.requireNonNull(received, "received");
        return true;
    }

    public boolean onBuildCatalogueView(ClientSessionId source, BuildCatalogueView received) {
        if (!accepts(source) || received == null) return false;
        buildTabModel.onView(received);
        return true;
    }

    public BuildTabModel buildTabModel() {
        return buildTabModel;
    }

    /** Records the latest correlated response and keeps stale/error data from replacing the last good skill view. */
    public boolean onSkillsView(ClientSessionId source, SkillView received) {
        if (!accepts(source)) return false;
        SkillView view = Objects.requireNonNull(received, "received");
        if (view.responseId() > 0 && (skillsResponse == null || view.responseId() >= skillsResponse.responseId())) {
            skillsResponse = view;
        }
        if (!view.ok()) return true;
        if (skillsView != null) {
            if (view.responseId() > 0 && skillsView.responseId() > 0 && view.responseId() < skillsView.responseId())
                return true;
            if (view.revision() < skillsView.revision()) return true;
        }
        if (skillsView != null && view.detail() != null && view.rows().isEmpty() && view.page() == skillsView.page()) {
            view = new SkillView(
                    view.enabled(),
                    view.revision(),
                    view.page(),
                    view.total(),
                    skillsView.rows(),
                    view.detail(),
                    view.description(),
                    view.ownerProfile(),
                    view.statusKey(),
                    view.ok(),
                    view.exportText(),
                    view.responseId());
        }
        skillsView = view;
        return true;
    }

    public Optional<CompanionSnapshot> snapshot() {
        return Optional.ofNullable(snapshot);
    }

    /** The companion whose snapshot the menu currently shows, when the peer identified it. */
    public Optional<CompanionId> shownCompanionId() {
        if (shownCompanion != null) return Optional.of(shownCompanion);
        return Optional.ofNullable(expectedCompanion);
    }

    public String prompt() {
        return prompt;
    }

    public Optional<MemoryView> memoryView() {
        return Optional.ofNullable(memoryView);
    }

    public Optional<PlaceView> placeView() {
        return Optional.ofNullable(placeView);
    }

    public Optional<OwnerDeathView> ownerDeathView() {
        return Optional.ofNullable(ownerDeathView);
    }

    public Optional<TradeView> tradeView() {
        return Optional.ofNullable(tradeView);
    }

    public Optional<SkillView> skillsView() {
        return Optional.ofNullable(skillsView);
    }

    public Optional<SkillView> skillsResponse() {
        return Optional.ofNullable(skillsResponse);
    }

    public LogBuffer log() {
        return log;
    }

    public MemoryTabModel memoryTabModel() {
        return memoryTabModel;
    }

    public PlacesTabModel placesTabModel() {
        return placesTabModel;
    }

    public RosterTabModel rosterTabModel() {
        return rosterTabModel;
    }

    public TeamPlanTabModel teamPlanTabModel() {
        return teamPlanTabModel;
    }

    /** True when no current-session snapshot has arrived recently. */
    public boolean isStale(long nowMillis) {
        return snapshot == null || nowMillis - receivedAt > STALE_AFTER_MS;
    }

    public boolean isStale() {
        return isStale(System.currentTimeMillis());
    }

    /** Clears all view, log and tab selection state while keeping this connection active. */
    public void reset() {
        expectedCompanion = null;
        shownCompanion = null;
        selectionRequest = 0;
        verifySnapshotTarget = false;
        selectionStartedAt = 0;
        rosterRefreshNeeded = false;
        rosterRefreshAsked = false;
        snapshot = null;
        receivedAt = 0;
        prompt = "";
        memoryView = null;
        placeView = null;
        ownerDeathView = null;
        tradeView = null;
        skillsView = null;
        skillsResponse = null;
        menuNotice = null;
        log.clear();
        memoryTabModel.reset();
        placesTabModel.reset();
        rosterTabModel.reset();
        teamPlanTabModel.reset();
        buildTabModel.reset();
    }

    /** Closes this connection's state and makes every later callback fail {@link #accepts(ClientSessionId)}. */
    public void close() {
        if (!active) return;
        active = false;
        reset();
    }
}
