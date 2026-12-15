package dev.friendai.client.ui;

import dev.friendai.client.FriendaiClient;
import dev.friendai.client.companion.session.CompanionClientSession;
import dev.friendai.features.companion.view.RosterPageView;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.presentation.companion.RosterTabModel;
import dev.friendai.protocol.ProtocolCapabilities;
import dev.friendai.protocol.control.ControlRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The paged roster the companion menu reads and writes: it turns the roster tab's requests into typed control
 * operations and reads the answered page from the connection's {@link RosterTabModel}.
 *
 * <p>Everything here is a thin adapter over existing pieces — {@code CompanionRequests} sends, the view state holds
 * the correlated page, and {@link RosterTabModel} owns the selection and paging rules. Keeping the adapter this
 * small means the awkward behaviour (a late page, a changed roster, a vanished selection) is tested in the pure model
 * rather than here.
 */
public final class ClientRosterSource implements RosterSource {
    /** The page limit the client asks for; the server caps it at its own bound regardless. */
    private static final int PAGE_LIMIT = RosterPageView.MAX_ENTRIES;

    private final CompanionClientSession session;

    public ClientRosterSource(CompanionClientSession session) {
        this.session = session;
    }

    private RosterTabModel model() {
        return session.viewState().rosterTabModel();
    }

    @Override
    public boolean supported() {
        return CompanionRequests.rosterSupported();
    }

    @Override
    public void requestPage(String afterIdOrNull) {
        if (!supported()) return;
        Optional<CompanionId> after = parse(afterIdOrNull);
        long requestId = CompanionRequests.send(new ControlRequest.Roster(after, PAGE_LIMIT));
        if (requestId < 0) {
            model().fail("friendai.roster.error");
            return;
        }
        model().beginRequest(requestId, afterIdOrNull == null);
    }

    @Override
    public List<RosterEntry> entries() {
        List<RosterEntry> rows = new ArrayList<>();
        for (RosterPageView.Entry entry : model().entries()) {
            rows.add(new RosterEntry(
                    entry.id().value().toString(), entry.name(), entry.present(), entry.status(), entry.leader()));
        }
        return rows;
    }

    @Override
    public String selectedId() {
        CompanionId id = model().selectedId();
        return id == null ? null : id.value().toString();
    }

    /**
     * Selects one entry and points the server's menu at it. The selection is local until the server answers the next
     * snapshot; sending it now is what makes the whole panel describe that companion instead of the primary.
     */
    @Override
    public void select(String id) {
        Optional<CompanionId> parsed = parse(id);
        parsed.ifPresent(target -> {
            if (model().entries().stream().noneMatch(entry -> entry.id().equals(target))) return;
            long requestId = CompanionRequests.send(new ControlRequest.SelectCompanion(target));
            if (requestId < 0) return;
            model().select(target);
            session.viewState()
                    .beginCompanionSelection(
                            target,
                            requestId,
                            FriendaiClient.runtime()
                                    .supportsCapability(session.id(), ProtocolCapabilities.SNAPSHOT_TARGET),
                            System.currentTimeMillis());
        });
    }

    @Override
    public boolean loading() {
        return model().loading();
    }

    @Override
    public boolean hasMore() {
        return model().hasMore();
    }

    @Override
    public Optional<String> errorKey() {
        return model().errorKey();
    }

    @Override
    public void call(String id) {
        parse(id).ifPresent(target -> CompanionRequests.send(new ControlRequest.Call(target)));
    }

    @Override
    public void teleport(String id) {
        parse(id).ifPresent(target -> CompanionRequests.send(new ControlRequest.TeleportNamed(target)));
    }

    @Override
    public void dismiss(String id) {
        parse(id).ifPresent(target -> CompanionRequests.send(new ControlRequest.DismissNamed(target)));
    }

    @Override
    public boolean canCreate() {
        return model().canCreate();
    }

    @Override
    public int[] occupancy() {
        return new int[] {model().counted(), model().limit()};
    }

    @Override
    public void create(String name) {
        CompanionRequests.send(new ControlRequest.Create(name));
    }

    @Override
    public boolean restartRequired() {
        return model().restartRequired();
    }

    @Override
    public void restartServed() {
        model().restartServed();
    }

    private static Optional<CompanionId> parse(String id) {
        if (id == null) return Optional.empty();
        try {
            return Optional.of(new CompanionId(java.util.UUID.fromString(id)));
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }
}
