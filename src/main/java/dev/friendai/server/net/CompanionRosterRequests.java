package dev.friendai.server.net;

import dev.friendai.entity.CompanionControlResult;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.companion.CompanionRoster;
import dev.friendai.server.agent.CompanionSessions;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;

/**
 * Server-side resolution for the future roster controls: one bounded membership page and one exact target per named
 * action.
 *
 * <p>Every helper runs on the server thread and derives the owner from the caller's session, never from the request
 * body. A missing, foreign or retired target returns that action's typed refusal; none of them ever falls back to the
 * owner's primary. Only {@link #page} and the roster-only rename work without a live body, while call, dismiss, stop
 * and teleport revalidate the loaded body they act on.
 *
 * <p>Wiring the new control operations is one switch arm per operation, each calling the helper named beside it:
 * {@code ControlRequest.Roster} -> {@link #page}, {@code ControlRequest.CallNamed} -> {@link #call}, {@code
 * ControlRequest.DismissNamed} -> {@link #dismiss}, {@code ControlRequest.RenameNamed} -> {@link #rename}, {@code
 * ControlRequest.StopNamed} -> {@link #stop}, {@code ControlRequest.TeleportNamed} -> {@link #teleport}. A create
 * needs no helper because it has no target and uses {@link CompanionManager#create} directly.
 */
public final class CompanionRosterRequests {
    /** The most entries one roster page carries; the client restarts paging when the membership revision changes. */
    public static final int MAX_PAGE_ENTRIES = 32;

    public static final String STATUS_IDLE = "idle";
    public static final String STATUS_WORKING = "working";
    public static final String STATUS_PAUSED = "paused";
    public static final String STATUS_UNAVAILABLE = "unavailable";

    private static final long REVISION_OFFSET = 0xcbf29ce484222325L;
    private static final long REVISION_PRIME = 0x100000001b3L;

    private CompanionRosterRequests() {}

    /**
     * One roster row as a page carries it: identity, address, presence, a short status and the stable creation order
     * the wire page needs for its cursor, never task text.
     */
    public record RosterEntry(
            CompanionId id, String name, boolean present, String status, long creationOrder, boolean leader) {}

    /**
     * One bounded page in stable creation order plus the membership revision it was read at. A page whose revision
     * differs from the one a client holds restarts pagination; the selected identity stays selected when it is still
     * among the entries.
     */
    public record RosterPage(
            long revision,
            List<RosterEntry> entries,
            Optional<CompanionId> next,
            boolean hasMore,
            int counted,
            int limit) {}

    /**
     * Builds the caller's next roster page, at most {@link #MAX_PAGE_ENTRIES} entries, strictly after {@code after}.
     * A cursor that is not one of the owner's entries yields an empty page rather than another owner's rows.
     */
    public static RosterPage page(CompanionManager manager, UUID owner, Optional<CompanionId> after) {
        Objects.requireNonNull(manager, "manager");
        Objects.requireNonNull(owner, "owner");
        CompanionRoster roster = manager.roster().roster();
        CompanionRoster.Page slice = roster.page(owner, after == null ? Optional.empty() : after, MAX_PAGE_ENTRIES);
        Optional<CompanionId> leader = roster.primaryId(owner);
        List<RosterEntry> entries = new ArrayList<>(slice.entries().size());
        for (CompanionRoster.Entry entry : slice.entries()) {
            Optional<CompanionEntity> body = manager.findById(entry.id());
            entries.add(new RosterEntry(
                    entry.id(),
                    entry.name(),
                    body.isPresent(),
                    statusOf(body.orElse(null)),
                    entry.creationOrder(),
                    leader.filter(entry.id()::equals).isPresent()));
        }
        return new RosterPage(
                revisionOf(roster, owner),
                List.copyOf(entries),
                slice.next(),
                slice.hasMore(),
                manager.countedFor(owner),
                manager.limitPerOwner());
    }

    /**
     * The membership entry a control action may target for this owner, or empty for a missing, foreign or retired
     * identity. Reserved and published slots both resolve here; a reserved one has no body yet.
     */
    public static Optional<CompanionRoster.Entry> resolve(CompanionManager manager, UUID owner, CompanionId target) {
        Objects.requireNonNull(manager, "manager");
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(target, "target");
        CompanionRoster roster = manager.roster().roster();
        return roster.entry(target).filter(entry -> entry.owner().equals(owner)).filter(entry -> roster.live(target));
    }

    /**
     * The body a connection's menu describes and acts on: the selected companion when it is one of this owner's live
     * roster entries — even while its body is unloaded, so its tab shows an honest empty panel instead of a sibling's
     * data — otherwise the owner's primary. A legacy client never selects anything and keeps the primary, so the menu
     * behaves exactly as it did before the strip existed.
     */
    public static Optional<CompanionEntity> menuBody(CompanionManager manager, UUID owner, CompanionId selectedOrNull) {
        Objects.requireNonNull(manager, "manager");
        Objects.requireNonNull(owner, "owner");
        if (selectedOrNull != null && resolve(manager, owner, selectedOrNull).isPresent()) {
            // A live entry with no loaded body is the owner's own companion that is away; only a missing, foreign or
            // retired identity falls through to the primary.
            return manager.findById(selectedOrNull);
        }
        return manager.find(owner);
    }

    /**
     * Resolves the mutation target without substituting a sibling when an explicit menu selection is gone.
     * With no selection, legacy controls still address the primary.
     */
    public static Optional<CompanionEntity> menuActionBody(
            CompanionManager manager, UUID owner, CompanionId selectedOrNull) {
        return selectedOrNull == null
                ? manager.find(owner)
                : resolve(manager, owner, selectedOrNull).flatMap(entry -> manager.findById(entry.id()));
    }

    /** Calls the selected companion on foot or restores it; a body-less target keeps its typed pending outcome. */
    public static CompanionControlResult call(CompanionManager manager, UUID owner, CompanionId target) {
        Objects.requireNonNull(target, "target");
        if (resolve(manager, owner, target).isEmpty()) {
            return new CompanionControlResult.Missing(target);
        }
        return manager.call(owner, target);
    }

    /** Dismisses the selected companion; a missing identity never substitutes a sibling. */
    public static CompanionControlResult dismiss(CompanionManager manager, UUID owner, CompanionId target) {
        Objects.requireNonNull(target, "target");
        if (resolve(manager, owner, target).isEmpty()) {
            return new CompanionControlResult.Missing(target);
        }
        return manager.dismissTarget(owner, target);
    }

    /** Renames the selected identity; a live body is not required because the roster holds the address. */
    public static CompanionControlResult rename(CompanionManager manager, UUID owner, CompanionId target, String name) {
        Objects.requireNonNull(target, "target");
        if (resolve(manager, owner, target).isEmpty()) {
            return new CompanionControlResult.Missing(target);
        }
        return manager.rename(owner, target, name);
    }

    /** Stops the selected companion's work; only a loaded body can be stopped. */
    public static CompanionControlResult stop(
            CompanionSessions sessions, CompanionManager manager, UUID owner, CompanionId target) {
        Objects.requireNonNull(target, "target");
        if (resolve(manager, owner, target).isEmpty()) {
            return new CompanionControlResult.Missing(target);
        }
        Optional<CompanionEntity> body = manager.findById(target);
        if (body.isEmpty()) {
            return new CompanionControlResult.Unavailable(target, "not-loaded");
        }
        sessions.stopOne(body.get(), "stopped from menu");
        return new CompanionControlResult.Ok(target);
    }

    /** Moves the selected loaded body to its owner; never moves a sibling or a body of another owner. */
    public static CompanionControlResult teleport(CompanionManager manager, ServerPlayer owner, CompanionId target) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(target, "target");
        if (resolve(manager, owner.getUUID(), target).isEmpty()) {
            return new CompanionControlResult.Missing(target);
        }
        if (manager.findById(target).isEmpty()) {
            return new CompanionControlResult.Unavailable(target, "not-loaded");
        }
        return manager.teleportTo(owner, target)
                ? new CompanionControlResult.Ok(target)
                : new CompanionControlResult.Unavailable(target, "not-moved");
    }

    /** The short status a page shows; task descriptions and progress stay out of the roster payload. */
    private static String statusOf(CompanionEntity body) {
        if (body == null) {
            return STATUS_UNAVAILABLE;
        }
        var coordinator = body.executionCoordinator();
        if (coordinator.suspended() || coordinator.manualPause()) {
            return STATUS_PAUSED;
        }
        return coordinator.hasWork() ? STATUS_WORKING : STATUS_IDLE;
    }

    /**
     * A deterministic fingerprint of the owner's live membership: identity, creation order and lifecycle state. It is
     * computed per request, never per tick, and survives a restart, so a client can tell a refreshed page from a
     * changed roster.
     */
    private static long revisionOf(CompanionRoster roster, UUID owner) {
        long revision = REVISION_OFFSET;
        // Leadership is part of the membership a page shows: a page fetched after a promotion made by a command, a
        // tool or speech reflects it, and the menu's own button additionally reloads the page at once.
        Optional<CompanionId> leader = roster.primaryId(owner);
        if (leader.isPresent()) {
            revision = mix(revision, leader.get().value().getMostSignificantBits());
            revision = mix(revision, leader.get().value().getLeastSignificantBits());
        }
        for (CompanionRoster.Entry entry : roster.all()) {
            if (!entry.owner().equals(owner) || entry.state() == CompanionRoster.State.RETIRED) {
                continue;
            }
            revision = mix(revision, entry.id().value().getMostSignificantBits());
            revision = mix(revision, entry.id().value().getLeastSignificantBits());
            revision = mix(revision, entry.creationOrder());
            revision = mix(revision, entry.state().ordinal());
        }
        // The wire can only carry a non-negative revision, and the mixing above is signed; the sign bit is not part
        // of the fingerprint a client compares.
        return revision & Long.MAX_VALUE;
    }

    private static long mix(long revision, long value) {
        return (revision ^ value) * REVISION_PRIME;
    }
}
