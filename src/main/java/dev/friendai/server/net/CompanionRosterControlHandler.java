package dev.friendai.server.net;

import dev.friendai.entity.CompanionCreateResult;
import dev.friendai.features.companion.view.RosterPageView;
import dev.friendai.protocol.control.RosterPageProtocolCodec;
import java.util.ArrayList;
import java.util.List;

/**
 * The per-owner roster controls: creation and the paged roster view. Kept beside {@link CompanionRosterRequests},
 * which owns the membership and exact-target helpers; this class owns the two operations that need a connection and
 * a frame.
 */
public final class CompanionRosterControlHandler {
    private CompanionRosterControlHandler() {}

    /**
     * Answers a roster request with one bounded page on the caller's control family. The page is correlated by the
     * request id, so a late page from an earlier request cannot replace a newer one on the client.
     */
    public static void page(
            AuthenticatedRequestContext context, dev.friendai.protocol.control.ControlRequest.Roster request) {
        var runtime = context.runtime();
        CompanionRosterRequests.RosterPage page = CompanionRosterRequests.page(
                runtime.companions(), context.player().getUUID(), request.after());
        int limit = Math.min(request.limit(), CompanionRosterRequests.MAX_PAGE_ENTRIES);
        List<CompanionRosterRequests.RosterEntry> rows =
                page.entries().size() > limit ? page.entries().subList(0, limit) : page.entries();
        boolean hasMore = page.hasMore() || rows.size() < page.entries().size();
        // A page cut at the requested limit carries its own cursor, so a smaller client limit still pages.
        dev.friendai.foundation.companion.CompanionId next =
                rows.isEmpty() ? null : rows.getLast().id();
        RosterPageView view = new RosterPageView(
                page.revision(), toEntries(rows), hasMore ? next : null, hasMore, page.counted(), page.limit());
        try {
            runtime.protocolConnections()
                    .sendView(
                            context.player(),
                            dev.friendai.protocol.ProtocolFamily.CONTROL,
                            RosterPageProtocolCodec.encode(view, context.requestId()));
        } catch (dev.friendai.protocol.ProtocolDataException unencodable) {
            // A page the wire cannot carry would otherwise escape the scheduler with no answer at all; the tab
            // then waits on "loading" forever. An empty page with a zero revision is valid and tells the client
            // to retry rather than leaving it stuck.
            runtime.protocolConnections()
                    .sendView(
                            context.player(),
                            dev.friendai.protocol.ProtocolFamily.CONTROL,
                            RosterPageProtocolCodec.encode(
                                    new RosterPageView(0L, List.of(), null, false, page.counted(), page.limit()),
                                    context.requestId()));
        }
    }

    /** Creates a new companion and acknowledges the typed outcome to the owner. */
    public static void create(
            AuthenticatedRequestContext context, dev.friendai.protocol.control.ControlRequest.Create request) {
        CompanionCreateResult result = context.runtime().companions().create(context.player(), request.name());
        switch (result) {
            case CompanionCreateResult.Created created ->
                context.player()
                        .sendSystemMessage(net.minecraft.network.chat.Component.translatable(
                                "friendai.command.created",
                                dev.friendai.server.companion.CompanionNames.styled(created.name()),
                                net.minecraft.network.chat.Component.literal(Integer.toString(context.runtime()
                                        .companions()
                                        .countedFor(context.player().getUUID())))));
            case CompanionCreateResult.Refused refused ->
                context.player()
                        .sendSystemMessage(net.minecraft.network.chat.Component.translatable(
                                switch (refused.kind()) {
                                    case LIMIT -> "friendai.command.create.limit";
                                    case NAME_TAKEN -> "friendai.command.create.name_taken";
                                    case INVALID_NAME -> "friendai.command.create.invalid_name";
                                    case READ_ONLY, ID_EXISTS, UNAVAILABLE -> "friendai.command.create.unavailable";
                                }));
            case CompanionCreateResult.UnsafeSpawn unsafe ->
                context.player()
                        .sendSystemMessage(
                                net.minecraft.network.chat.Component.translatable("friendai.command.create.unsafe"));
            case CompanionCreateResult.InsertionFailed failed ->
                context.player()
                        .sendSystemMessage(
                                net.minecraft.network.chat.Component.translatable("friendai.command.create.failed"));
        }
    }

    private static List<RosterPageView.Entry> toEntries(List<CompanionRosterRequests.RosterEntry> rows) {
        List<RosterPageView.Entry> entries = new ArrayList<>(rows.size());
        for (CompanionRosterRequests.RosterEntry row : rows) {
            entries.add(new RosterPageView.Entry(
                    row.id(), row.name(), row.present(), row.status(), row.creationOrder(), row.leader()));
        }
        return entries;
    }
}
