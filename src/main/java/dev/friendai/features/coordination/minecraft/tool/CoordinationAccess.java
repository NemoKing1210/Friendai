package dev.friendai.features.coordination.minecraft.tool;

import dev.friendai.agent.coordination.HandoffEntry;
import dev.friendai.agent.coordination.HandoffRequest;
import dev.friendai.agent.coordination.HelpRequest;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.ToolResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * What the coordination tools act on: the server-owned help and handoff books, the companion of an owner, the plan
 * repair channel and the online owners those requests name. The tools never reach into the server runtime; the live
 * implementation is a server adapter, and the default one refuses every call.
 */
public interface CoordinationAccess {
    /** An owner who is online right now, named the way the model named them. */
    record OnlineOwner(UUID owner, String name) {}

    /** No books and no runtime: every call reports that nothing is open. */
    CoordinationAccess UNAVAILABLE = new CoordinationAccess() {
        @Override
        public boolean available() {
            return false;
        }

        @Override
        public Optional<OnlineOwner> onlineOwner(String name) {
            return Optional.empty();
        }

        @Override
        public boolean requestHelp(HelpRequest request) {
            return false;
        }

        @Override
        public Optional<HelpRequest> acceptHelp(UUID fromOwner, UUID toOwner, long now) {
            return Optional.empty();
        }

        @Override
        public boolean declineHelp(UUID fromOwner, UUID toOwner) {
            return false;
        }

        @Override
        public boolean offerHandoff(HandoffRequest request) {
            return false;
        }

        @Override
        public ToolResult acceptHandoff(UUID fromOwner, UUID toOwner, long now) {
            return ToolResult.error("there is no open handoff from that owner");
        }

        @Override
        public Optional<CompanionEntity> companion(UUID owner) {
            return Optional.empty();
        }

        @Override
        public ToolResult setLeader(CompanionEntity body, String name) {
            return ToolResult.error("the server runtime is not available");
        }

        @Override
        public ToolResult tellTeammate(
                CompanionEntity sender, String targetName, String message, boolean expectsReply) {
            return ToolResult.error("the server runtime is not available");
        }

        @Override
        public ToolResult assignTask(
                CompanionEntity sender, String targetName, String tool, String argumentsJson, String message) {
            return ToolResult.error("the server runtime is not available");
        }

        @Override
        public ToolResult orderFollow(CompanionEntity sender, String targetName, String message) {
            return ToolResult.error("the server runtime is not available");
        }

        @Override
        public ToolResult shareItems(CompanionEntity sender, String targetName, String item, int count) {
            return ToolResult.error("the server runtime is not available");
        }

        @Override
        public ToolResult teamStatus(CompanionEntity sender) {
            return ToolResult.error("the server runtime is not available");
        }

        @Override
        public boolean requestReplan(CompanionEntity companion, long planId, String reason) {
            return false;
        }
    };

    /** Whether the live books exist on this server; false makes every tool report an unavailable runtime. */
    boolean available();

    Optional<OnlineOwner> onlineOwner(String name);

    boolean requestHelp(HelpRequest request);

    Optional<HelpRequest> acceptHelp(UUID fromOwner, UUID toOwner, long now);

    boolean declineHelp(UUID fromOwner, UUID toOwner);

    boolean offerHandoff(HandoffRequest request);

    ToolResult acceptHandoff(UUID fromOwner, UUID toOwner, long now);

    Optional<CompanionEntity> companion(UUID owner);

    /**
     * Makes one of the speaking companion's owner's companions the leader. A blank name means the speaking companion;
     * an unknown name or a companion that cannot lead is a typed error.
     *
     * @return the new leader's name
     */
    ToolResult setLeader(CompanionEntity body, String name);

    /** Sends one short crew message to one live sibling of the same owner. */
    ToolResult tellTeammate(CompanionEntity sender, String targetName, String message, boolean expectsReply);

    /** The leader hands one plannable task to a live sibling; the inner call runs through that body's own queue. */
    ToolResult assignTask(CompanionEntity sender, String targetName, String tool, String argumentsJson, String message);

    /** As the owner's leader, tells one named teammate or every in-earshot teammate to follow the leader. */
    default ToolResult orderFollow(CompanionEntity sender, String targetName, String message) {
        return ToolResult.error("the server runtime is not available");
    }

    /** Starts a physical handoff of the giver's own carried items to a live sibling. */
    ToolResult shareItems(CompanionEntity sender, String targetName, String item, int count);

    /** Starts a physical handoff of one concrete bundle to a live sibling. */
    default ToolResult shareItems(CompanionEntity sender, String targetName, List<HandoffEntry> entries) {
        if (entries != null && entries.size() == 1) {
            HandoffEntry entry = entries.getFirst();
            return shareItems(sender, targetName, entry.item(), entry.count());
        }
        return ToolResult.error("the server runtime is not available");
    }

    /** Arranges a same-owner two-way swap as one bounded flow. */
    default ToolResult swapItems(
            CompanionEntity first, String targetName, List<HandoffEntry> give, List<HandoffEntry> want) {
        return ToolResult.error("the server runtime is not available");
    }

    /** Arranges a relay: receive from a named donor, then deliver to the owner or another teammate. */
    default ToolResult relayItems(
            CompanionEntity courier, String donorName, List<HandoffEntry> entries, String destinationName) {
        return ToolResult.error("the server runtime is not available");
    }

    /** Collects the exact leftover drops recorded for this receiver's recent handoffs. */
    default ToolResult collectLeftovers(CompanionEntity receiver) {
        return ToolResult.error("the server runtime is not available");
    }

    /**
     * The owner's leader commissions one shared objective: independent or prerequisite-linked branches, each handed to a
     * live teammate through that teammate's ordinary queue, with stock reserved up front. One branch entry is
     * {@code {role, description, worker, tool, arguments, prerequisites?: [index,...], requested?: id}}.
     */
    default ToolResult startSharedObjective(CompanionEntity sender, String objective, String branchesJson) {
        return ToolResult.error("the server runtime is not available");
    }

    /** Asks a named teammate to hand over carried surplus to the speaking companion through the normal handoff path. */
    default ToolResult requestTeamItem(CompanionEntity requester, String targetName, String item, int count) {
        return ToolResult.error("the server runtime is not available");
    }

    /** Asks a named teammate to hand over one concrete bundle through the normal handoff path. */
    default ToolResult requestTeamItem(CompanionEntity requester, String targetName, List<HandoffEntry> entries) {
        if (entries != null && entries.size() == 1) {
            HandoffEntry entry = entries.getFirst();
            return requestTeamItem(requester, targetName, entry.item(), entry.count());
        }
        return ToolResult.error("the server runtime is not available");
    }

    /** The roster plus the active or most recent team plan, as the model reads it. */
    ToolResult teamStatus(CompanionEntity sender);

    /** Posts a repair request for one queued plan to its owner's brain. */
    /** Requests a replan for one plan on the speaking companion; true only when that body accepted the event. */
    boolean requestReplan(CompanionEntity companion, long planId, String reason);
}
