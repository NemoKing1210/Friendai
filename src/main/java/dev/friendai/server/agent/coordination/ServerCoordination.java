package dev.friendai.server.agent.coordination;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.FriendaiMod;
import dev.friendai.agent.autonomy.Shift;
import dev.friendai.agent.autonomy.ShiftPolicy;
import dev.friendai.agent.autonomy.WorkConflict;
import dev.friendai.agent.chat.TeamWorkload;
import dev.friendai.agent.coordination.AssignmentReadiness;
import dev.friendai.agent.coordination.CompanionClaim;
import dev.friendai.agent.coordination.HandoffBook;
import dev.friendai.agent.coordination.HandoffBundle;
import dev.friendai.agent.coordination.HandoffEntry;
import dev.friendai.agent.coordination.HandoffRelay;
import dev.friendai.agent.coordination.HandoffRequest;
import dev.friendai.agent.coordination.HandoffRun;
import dev.friendai.agent.coordination.HandoffSwap;
import dev.friendai.agent.coordination.HelpRequest;
import dev.friendai.agent.coordination.HelpRequestBook;
import dev.friendai.agent.coordination.LeaderPlanSplit;
import dev.friendai.agent.coordination.ObjectiveSave;
import dev.friendai.agent.coordination.SiblingClaims;
import dev.friendai.agent.coordination.TeamAssignment;
import dev.friendai.agent.coordination.TeamLogEvents;
import dev.friendai.agent.coordination.TeammateConversations;
import dev.friendai.agent.coordination.WorkExperience;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.companion.view.TeamPlanView;
import dev.friendai.features.conversation.AudienceOrigin;
import dev.friendai.features.coordination.minecraft.task.HandoffCollectTask;
import dev.friendai.features.coordination.minecraft.task.HandoffGiveOwnerTask;
import dev.friendai.features.coordination.minecraft.task.HandoffReceiveTask;
import dev.friendai.features.coordination.minecraft.task.HandoffThrowTask;
import dev.friendai.features.coordination.minecraft.tool.HandoffEntries;
import dev.friendai.features.coordination.minecraft.tool.HandoffValidation;
import dev.friendai.features.mining.minecraft.mining.TreeFinder;
import dev.friendai.features.mining.minecraft.tool.GatheringTools;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.companion.CompanionRoster;
import dev.friendai.foundation.diagnostics.LogCategory;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.foundation.diagnostics.LogLevel;
import dev.friendai.foundation.diagnostics.LogRecord;
import dev.friendai.server.agent.chat.CompanionSpeaker;
import dev.friendai.server.creative.CreativeModeService;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.block.BlockMatcher;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * Server-thread facade over derived claims and bounded coordination requests, including owner consent and transfer.
 */
public final class ServerCoordination {
    private final ServerRuntime runtime;
    private final HelpRequestBook requests = new HelpRequestBook();
    private final HandoffBook handoffs = new HandoffBook();
    /** Recent physical handoff runs per receiver, kept in memory only for exact leftover follow-up collection. */
    private final Map<UUID, List<HandoffRun>> recentHandoffs = new LinkedHashMap<>();
    /** Same-owner two-way swaps in flight, keyed by the first companion identity. */
    private final Map<CompanionId, SwapRun> swaps = new LinkedHashMap<>();
    /** Relays receiving from a donor and delivering to the owner or another teammate, keyed by the courier. */
    private final Map<CompanionId, RelayRun> relays = new LinkedHashMap<>();

    private static final int RECENT_HANDOFFS_PER_RECEIVER = 8;
    private static final long LEFTOVER_TTL_TICKS = 12_000;
    /** Bounded multi-turn teammate exchanges, one bounded register per owner. */
    private final Map<UUID, TeammateConversations> teammateConversations = new LinkedHashMap<>();

    public ServerCoordination(ServerRuntime runtime) {
        this.runtime = java.util.Objects.requireNonNull(runtime);
    }

    /** A live job of another owner that repeats this candidate's tool and target, if any. */
    public Optional<CompanionClaim> duplicate(UUID owner, Job candidate) {
        if (owner == null || candidate == null) return Optional.empty();
        for (CompanionEntity companion : runtime.companions().all()) {
            UUID other = companion.ownerUuid();
            if (other == null || other.equals(owner)) {
                continue;
            }
            Optional<CompanionClaim> claim = CompanionClaim.duplicate(
                    other, companion.executionCoordinator().queue().jobs(), candidate);
            if (claim.isPresent()) {
                return claim;
            }
        }
        return Optional.empty();
    }

    /** Live target claims of loaded siblings of one companion, derived each call and never persisted. */
    public java.util.List<SiblingClaims.Claim> siblingClaims(CompanionEntity self) {
        if (self == null || self.ownerUuid() == null) return java.util.List.of();
        java.util.List<SiblingClaims.Claim> claims = new java.util.ArrayList<>();
        for (CompanionEntity sibling : runtime.companions().loadedForOwner(self.ownerUuid())) {
            if (sibling == self || !sibling.isAlive()) continue;
            for (var job : sibling.executionCoordinator().queue().jobs()) {
                if (claims.size() >= 64) break;
                if (JobQueue.terminal(job)) continue;
                String target = WorkConflict.target(job.args());
                if (!target.isBlank()) {
                    claims.add(new SiblingClaims.Claim(sibling.getUUID(), job.tool(), target));
                }
            }
        }
        return java.util.List.copyOf(claims);
    }

    /** Block positions currently named by loaded siblings' active task targets, bounded for cheap per-tick reads. */
    public java.util.Set<net.minecraft.core.BlockPos> claimedBlockPositions(CompanionEntity self) {
        if (self == null || self.ownerUuid() == null) return java.util.Set.of();
        java.util.Set<net.minecraft.core.BlockPos> positions = new java.util.HashSet<>();
        for (CompanionEntity sibling : runtime.companions().loadedForOwner(self.ownerUuid())) {
            if (sibling == self || !sibling.isAlive()) continue;
            sibling.executionCoordinator().current().ifPresent(task -> {
                for (var target : task.debugTargets()) {
                    if (positions.size() >= 64) break;
                    positions.add(new net.minecraft.core.BlockPos(target.x(), target.y(), target.z()));
                }
            });
            // A placed station leased by a working sibling is reserved for that batch until its grace ends, so
            // another worker neither mines nor rebuilds it while the owner of the batch still expects to use it.
            long now = sibling.level().getGameTime();
            for (var lease : sibling.stationLease().snapshot()) {
                if (lease.deadline() > now && positions.size() < 64) {
                    positions.add(net.minecraft.core.BlockPos.of(lease.posKey()));
                }
            }
        }
        return java.util.Set.copyOf(positions);
    }

    /** Targets of one tool already claimed by a loaded sibling of {@code self}. */
    public java.util.Set<String> claimedTargets(CompanionEntity self, String tool) {
        return SiblingClaims.claimedTargets(siblingClaims(self), self == null ? null : self.getUUID(), tool);
    }

    public boolean requestHelp(HelpRequest request) {
        long now = clock();
        requests.expire(now);
        if (request == null || request.expired(now) || !requests.request(request)) {
            return false;
        }
        send(request.toOwner(), helpNotice(request, now));
        return true;
    }

    public Optional<HelpRequest> acceptHelp(UUID fromOwner, UUID toOwner, long now) {
        return requests.accept(fromOwner, toOwner, now);
    }

    public boolean declineHelp(UUID fromOwner, UUID toOwner) {
        return requests.open(fromOwner, toOwner, clock()).isPresent() && requests.decline(fromOwner, toOwner);
    }

    public List<HelpRequest> openFor(UUID toOwner, long now) {
        return requests.openFor(toOwner, now);
    }

    public int expire(long now) {
        return requests.expire(now) + handoffs.expire(now);
    }

    public boolean offerHandoff(HandoffRequest request) {
        long now = clock();
        handoffs.expire(now);
        if (request == null || request.expired(now) || !handoffs.offer(request)) {
            return false;
        }
        send(request.toOwner(), handoffNotice(request, now));
        return true;
    }

    public ToolResult acceptHandoff(UUID fromOwner, UUID toOwner, long now) {
        HandoffRequest offer = handoffs.open(fromOwner, toOwner, now).orElse(null);
        if (offer == null) return ToolResult.error("there is no open handoff from that owner");
        if (player(fromOwner) == null || player(toOwner) == null) {
            return ToolResult.error("both owners must be online");
        }
        CompanionEntity source = runtime.companions().find(fromOwner).orElse(null);
        CompanionEntity target = runtime.companions().find(toOwner).orElse(null);
        String refusal = HandoffValidation.refusal(offer, source, target, true);
        if (refusal != null) return ToolResult.error(refusal);
        String busy = busyReason(source, target);
        if (busy != null) return ToolResult.error(busy);
        // A creative giving companion only throws for its own online operator owner; the check runs before the offer
        // is consumed, so a refusal leaves the handoff open for a later acceptance instead of eating it.
        if (!CreativeModeService.mayStartWorldChangingTask(source, fromOwner)) {
            return ToolResult.error(
                    "Creative mode is active; only its online operator owner can request world-changing tasks.");
        }
        // The offer is consumed when the physical attempt starts, so a second acceptance cannot start it twice; the
        // attempt itself commits the world effect and never replays what a stop, retry or reload ended.
        handoffs.take(fromOwner, toOwner, now);
        HandoffRun run = new HandoffRun(offer, source.getUUID(), target.getUUID());
        emitTeam(TeamLogEvents.handoff(
                fromOwner,
                source.getUUID(),
                target.getUUID(),
                sessionOf(fromOwner),
                "",
                "accepted",
                offer.item(),
                offer.count(),
                ""));
        startHandoff(source, target, run);
        var message = Component.translatable("friendai.coordination.handoff_started", offer.count(), offer.item());
        send(fromOwner, message);
        send(toOwner, message);
        return ToolResult.ok("the giving companion is walking over with " + offer.count() + " " + offer.item());
    }

    public ToolResult shareItems(CompanionEntity sender, String targetName, String item, int count) {
        if (count < 1 || count > HandoffRequest.MAX_COUNT) {
            return ToolResult.error("count must be 1.." + HandoffRequest.MAX_COUNT);
        }
        return shareItems(sender, targetName, HandoffBundle.single(item, count));
    }

    public ToolResult shareItems(CompanionEntity sender, String targetName, List<HandoffEntry> rawEntries) {
        UUID owner = sender == null ? null : sender.ownerUuid();
        CompanionId id = sender == null ? null : sender.companionId().orElse(null);
        if (owner == null || !isLiveBody(sender, id)) {
            return ToolResult.error("the giving companion is not available");
        }
        CompanionRoster.Entry target = runtime.companions()
                .roster()
                .roster()
                .findByName(owner, targetName)
                .orElse(null);
        if (target == null) {
            return ToolResult.error("no companion of the owner is called " + safeName(targetName));
        }
        CompanionEntity recipient = runtime.companions().findById(target.id()).orElse(null);
        if (recipient == null || !recipient.isAlive() || recipient.isRemoved()) {
            return ToolResult.error(target.name() + " is not loaded right now");
        }
        return shareBetween(sender, recipient, rawEntries);
    }

    /**
     * A worker asks a named same-owner teammate for carried surplus. The request policy refuses reserved stock,
     * full bags, busy bodies, an offline owner or unauthorised access with a concrete reason; an accepted request
     * reserves the donor's own stack and starts the ordinary physical handoff, never moving items by itself.
     */
    public ToolResult requestTeamItem(CompanionEntity requester, String targetName, String item, int count) {
        if (count < 1 || count > HandoffRequest.MAX_COUNT) {
            return ToolResult.error("count must be 1.." + HandoffRequest.MAX_COUNT);
        }
        return requestTeamItem(requester, targetName, HandoffBundle.single(item, count));
    }

    public ToolResult requestTeamItem(CompanionEntity requester, String targetName, List<HandoffEntry> rawEntries) {
        UUID owner = requester == null ? null : requester.ownerUuid();
        if (owner == null || !isLiveBody(requester, requester.companionId().orElse(null))) {
            return ToolResult.error("the requesting companion is not available");
        }
        CompanionRoster.Entry entry = runtime.companions()
                .roster()
                .roster()
                .findByName(owner, targetName == null ? "" : targetName.strip())
                .orElse(null);
        if (entry == null) {
            return ToolResult.error("no companion of the owner is called " + safeName(targetName));
        }
        CompanionEntity donor = runtime.companions().findById(entry.id()).orElse(null);
        if (donor == null
                || donor == requester
                || !donor.isAlive()
                || donor.isRemoved()
                || !owner.equals(donor.ownerUuid())) {
            return ToolResult.error("that teammate is not available");
        }
        if (donor.level() != requester.level()) {
            return ToolResult.error("the companions are in different dimensions");
        }
        var server = requester.level().getServer();
        boolean ownerOnline = server != null && server.getPlayerList().getPlayer(owner) != null;
        // Validate every read-only fact before interrupting the donor: a malformed item, missing stock, full
        // receiver, offline owner or missing permission must never cancel the donor's current work.
        HandoffEntries.Parsed resolved = HandoffEntries.resolveForDonor(donor, rawEntries);
        if (!resolved.ok()) return ToolResult.error(resolved.error());
        List<HandoffEntry> entries = resolved.entries();
        boolean freeEnough = true;
        for (HandoffEntry line : entries) {
            ItemMatcher matcher = ItemMatcher.parse(line.item()).orElse(null);
            if (matcher == null || matcher.label().startsWith("#")) {
                return ToolResult.error("unknown item or tag: " + line.item());
            }
            int held = InventoryOps.count(donor.inventory(), matcher);
            int reserved = reservedForTransfer(donor, matcher.label());
            if (Math.max(0, held - reserved) < line.count()) freeEnough = false;
        }
        // The donor's own active task and queued plan may need this item; handing it away would break that work.
        boolean room = HandoffValidation.hasRoom(requester.inventory(), donor.inventory(), entries);
        boolean requesterBusy = !canShareNow(requester);
        boolean allowed = CreativeModeService.mayStartWorldChangingTask(donor, owner)
                && CreativeModeService.mayStartWorldChangingTask(requester, owner);
        boolean preemptable =
                !ownerOnline || !allowed || requesterBusy || !freeEnough || !room ? false : canPreemptForShare(donor);
        boolean donorBusy = !canShareNow(donor);
        if (donorBusy && preemptable) {
            preemptAutonomousWork(donor, owner);
            donorBusy = !canShareNow(donor);
            if (!donorBusy) {
                // Preemption releases an autonomous plan; recheck mutable stock and capacity before admission.
                freeEnough = true;
                for (HandoffEntry line : entries) {
                    ItemMatcher matcher = ItemMatcher.parse(line.item()).orElse(null);
                    if (matcher == null) continue;
                    int held = InventoryOps.count(donor.inventory(), matcher);
                    int reserved = reservedForTransfer(donor, matcher.label());
                    if (Math.max(0, held - reserved) < line.count()) freeEnough = false;
                }
                room = HandoffValidation.hasRoom(requester.inventory(), donor.inventory(), entries);
            }
        }
        var decision = dev.friendai.agent.coordination.TeamResourceRequest.Decision.ACCEPT;
        if (!ownerOnline) {
            decision = dev.friendai.agent.coordination.TeamResourceRequest.Decision.REFUSE_OWNER_OFFLINE;
        } else if (!allowed) {
            decision = dev.friendai.agent.coordination.TeamResourceRequest.Decision.REFUSE_NOT_ALLOWED;
        } else if (donorBusy) {
            decision = dev.friendai.agent.coordination.TeamResourceRequest.Decision.REFUSE_DONOR_BUSY;
        } else if (requesterBusy) {
            decision = dev.friendai.agent.coordination.TeamResourceRequest.Decision.REFUSE_RECEIVER_BUSY;
        } else if (!freeEnough) {
            decision = dev.friendai.agent.coordination.TeamResourceRequest.Decision.REFUSE_RESERVED;
        } else if (!room) {
            decision = dev.friendai.agent.coordination.TeamResourceRequest.Decision.REFUSE_NO_ROOM;
        }
        String label = HandoffBundle.summary(entries);
        emitTeam(TeamLogEvents.handoff(
                owner,
                donor.getUUID(),
                requester.getUUID(),
                sessionOf(owner),
                "",
                decision == dev.friendai.agent.coordination.TeamResourceRequest.Decision.ACCEPT
                        ? "requested"
                        : "refused",
                label,
                HandoffBundle.total(entries),
                decision.name().toLowerCase(java.util.Locale.ROOT)));
        if (decision != dev.friendai.agent.coordination.TeamResourceRequest.Decision.ACCEPT) {
            if (decision == dev.friendai.agent.coordination.TeamResourceRequest.Decision.REFUSE_DONOR_BUSY) {
                return ToolResult.error(
                        "request refused: donor_busy: " + donor.getName().getString() + " is busy with "
                                + blockingWork(donor) + "; retry after it finishes");
            }
            if (decision == dev.friendai.agent.coordination.TeamResourceRequest.Decision.REFUSE_RECEIVER_BUSY) {
                return ToolResult.error(
                        "request refused: receiver_busy: " + requester.getName().getString() + " is busy with "
                                + blockingWork(requester) + "; retry after it finishes");
            }
            return ToolResult.error("request refused: "
                    + decision.name().toLowerCase(java.util.Locale.ROOT).replace("refuse_", ""));
        }
        startHandoff(donor, requester, HandoffRun.forTeammates(owner, entries, donor.getUUID(), requester.getUUID()));
        return ToolResult.ok("asked " + donor.getName().getString() + " for " + HandoffBundle.total(entries) + " "
                + label + "; pickup has not happened yet");
    }

    /** Admits two physical tasks for an authorized same-owner share, without changing either bag. */
    private ToolResult shareBetween(CompanionEntity source, CompanionEntity target, List<HandoffEntry> rawEntries) {
        return shareBetween(source, target, rawEntries, null);
    }

    private ToolResult shareBetween(
            CompanionEntity source, CompanionEntity target, List<HandoffEntry> rawEntries, HandoffRun[] started) {
        UUID owner = source.ownerUuid();
        if (target == null
                || source == target
                || owner == null
                || !owner.equals(target.ownerUuid())
                || !source.isAlive()
                || source.isRemoved()
                || !target.isAlive()
                || target.isRemoved()) {
            return ToolResult.error("the giver and recipient must be two live companions of the same owner");
        }
        if (source.level() != target.level()) {
            return ToolResult.error("the companions are in different dimensions");
        }
        var server = source.level().getServer();
        if (server == null || server.getPlayerList().getPlayer(owner) == null) {
            return ToolResult.error("the owner must be online to authorize sharing");
        }
        if (!canShareNow(source) || !canShareNow(target)) {
            preemptAutonomousWork(source, owner);
            preemptAutonomousWork(target, owner);
        }
        if (!canShareNow(source) || !canShareNow(target)) {
            return ToolResult.error("both companions must be free to share without interrupting their current work");
        }
        if (!CreativeModeService.mayStartWorldChangingTask(source, owner)
                || !CreativeModeService.mayStartWorldChangingTask(target, owner)) {
            return ToolResult.error("only the online operator owner can share items with a creative companion");
        }
        HandoffEntries.Parsed resolved = HandoffEntries.resolveForDonor(source, rawEntries);
        if (!resolved.ok()) return ToolResult.error(resolved.error());
        List<HandoffEntry> entries = resolved.entries();
        for (HandoffEntry line : entries) {
            ItemMatcher matcher = ItemMatcher.parse(line.item()).orElse(null);
            if (matcher == null || matcher.label().startsWith("#")) {
                return ToolResult.error("unknown item or tag: " + line.item());
            }
            int held = InventoryOps.count(source.inventory(), matcher);
            if (held < line.count()) {
                return ToolResult.error("the giving companion is carrying only " + held + " " + matcher.label());
            }
            int reserved = reservedForTransfer(source, matcher.label());
            if (held - reserved < line.count()) {
                return ToolResult.error("the giving companion has only " + Math.max(0, held - reserved) + " free "
                        + matcher.label() + "; the rest is reserved for its current work");
            }
        }
        if (!HandoffValidation.hasRoom(target, source, entries)) {
            return ToolResult.error("the receiving companion has no room for that quantity");
        }

        emitTeam(TeamLogEvents.handoff(
                owner,
                source.getUUID(),
                target.getUUID(),
                sessionOf(owner),
                "",
                "accepted",
                HandoffBundle.summary(entries),
                HandoffBundle.total(entries),
                ""));
        HandoffRun run = HandoffRun.forTeammates(owner, entries, source.getUUID(), target.getUUID());
        if (started != null) started[0] = run;
        startHandoff(source, target, run);
        return ToolResult.ok("walking over to share " + HandoffBundle.total(entries) + " "
                + HandoffBundle.summary(entries) + " with " + target.getName().getString()
                + "; pickup has not happened yet");
    }

    /**
     * Arranges a same-owner two-way swap as one bounded flow. Both directions are validated before either body moves;
     * a refusal changes no bag, and an accepted swap runs the two physical directions through the same throw and
     * receive pair.
     */
    public ToolResult swapItems(
            CompanionEntity first, String targetName, List<HandoffEntry> rawGive, List<HandoffEntry> rawWant) {
        UUID owner = first == null ? null : first.ownerUuid();
        CompanionId firstId = first == null ? null : first.companionId().orElse(null);
        if (owner == null || !isLiveBody(first, firstId)) {
            return ToolResult.error("the swapping companion is not available");
        }
        if (rawGive == null || rawGive.isEmpty() || rawWant == null || rawWant.isEmpty()) {
            return ToolResult.error("a swap needs what you give and what you want");
        }
        CompanionRoster.Entry entry = runtime.companions()
                .roster()
                .roster()
                .findByName(owner, targetName == null ? "" : targetName.strip())
                .orElse(null);
        if (entry == null) return ToolResult.error("no companion of the owner is called " + safeName(targetName));
        CompanionEntity second = runtime.companions().findById(entry.id()).orElse(null);
        if (second == null
                || second == first
                || !second.isAlive()
                || second.isRemoved()
                || !owner.equals(second.ownerUuid())) {
            return ToolResult.error("that teammate is not available");
        }
        if (first.level() != second.level()) {
            return ToolResult.error("the companions are in different dimensions");
        }
        var server = first.level().getServer();
        boolean ownerOnline = server != null && server.getPlayerList().getPlayer(owner) != null;
        if (!canShareNow(first) || !canShareNow(second)) {
            preemptAutonomousWork(first, owner);
            preemptAutonomousWork(second, owner);
        }
        HandoffEntries.Parsed giveParsed = HandoffEntries.resolveForDonor(first, rawGive);
        if (!giveParsed.ok()) return ToolResult.error(giveParsed.error());
        HandoffEntries.Parsed wantParsed = HandoffEntries.resolveForDonor(second, rawWant);
        if (!wantParsed.ok()) return ToolResult.error(wantParsed.error());
        List<HandoffEntry> give = giveParsed.entries();
        List<HandoffEntry> want = wantParsed.entries();
        HandoffSwap.Request request = new HandoffSwap.Request(firstId, entry.id(), give, want);
        boolean firstHasGive = true;
        boolean firstFreeGive = true;
        boolean secondHasWant = true;
        boolean secondFreeWant = true;
        Map<String, Integer> firstHeld = new LinkedHashMap<>();
        Map<String, Integer> firstReserved = new LinkedHashMap<>();
        Map<String, Integer> secondHeld = new LinkedHashMap<>();
        Map<String, Integer> secondReserved = new LinkedHashMap<>();
        for (HandoffEntry line : give) {
            int held = HandoffEntries.held(first, line.item());
            int reserved = reservedForTransfer(first, line.item());
            firstHeld.put(line.item(), held);
            firstReserved.put(line.item(), reserved);
            if (held < line.count()) firstHasGive = false;
            if (Math.max(0, held - reserved) < line.count()) firstFreeGive = false;
        }
        for (HandoffEntry line : want) {
            int held = HandoffEntries.held(second, line.item());
            int reserved = reservedForTransfer(second, line.item());
            secondHeld.put(line.item(), held);
            secondReserved.put(line.item(), reserved);
            if (held < line.count()) secondHasWant = false;
            if (Math.max(0, held - reserved) < line.count()) secondFreeWant = false;
        }
        boolean authorized = CreativeModeService.mayStartWorldChangingTask(first, owner)
                && CreativeModeService.mayStartWorldChangingTask(second, owner);
        boolean firstRoom = HandoffValidation.firstSwapRoom(first, give, second, want);
        boolean secondRoom = HandoffValidation.secondSwapRoom(first, give, second, want);
        var decision = HandoffSwap.decide(
                request,
                new HandoffSwap.Facts(
                        ownerOnline,
                        authorized,
                        !canShareNow(first),
                        !canShareNow(second),
                        firstHasGive,
                        secondHasWant,
                        firstFreeGive,
                        secondFreeWant,
                        firstRoom,
                        secondRoom,
                        first.isAlive(),
                        second.isAlive()));
        emitTeam(TeamLogEvents.handoff(
                owner,
                first.getUUID(),
                second.getUUID(),
                sessionOf(owner),
                "",
                decision == HandoffSwap.Decision.ACCEPT ? "swap_accepted" : "swap_refused",
                HandoffBundle.summary(give) + " for " + HandoffBundle.summary(want),
                HandoffBundle.total(give) + HandoffBundle.total(want),
                decision.name().toLowerCase(java.util.Locale.ROOT)));
        if (decision != HandoffSwap.Decision.ACCEPT) {
            return ToolResult.error(swapRefusal(
                    decision, first, second, give, want, firstHeld, firstReserved, secondHeld, secondReserved));
        }
        if (swaps.containsKey(firstId)
                || swaps.containsKey(entry.id())
                || activeSwapBody(first.getUUID(), second.getUUID())) {
            return ToolResult.error("one of the companions is already swapping items");
        }
        // Either body may need to give its outgoing bundle before it has room for the incoming one. Pick a safe
        // sequential order when at least one direction can receive first; a swap that needs both sides to empty
        // first is refused before any body moves.
        boolean forwardRoom = HandoffValidation.hasRoom(second, first, give);
        boolean reverseRoom = HandoffValidation.hasRoom(first, second, want);
        if (!forwardRoom && !reverseRoom) {
            return ToolResult.error(
                    "both companions' bags are too full to start the swap before giving the outgoing items");
        }
        boolean reversed = !forwardRoom;
        HandoffRun firstRun = HandoffRun.forTeammates(owner, give, first.getUUID(), second.getUUID());
        HandoffRun secondRun = HandoffRun.forTeammates(owner, want, second.getUUID(), first.getUUID());
        SwapRun swap = reversed
                ? new SwapRun(
                        owner,
                        firstId,
                        entry.id(),
                        firstRun,
                        secondRun,
                        entry.id(),
                        firstId,
                        firstId,
                        entry.id(),
                        clock())
                : new SwapRun(
                        owner,
                        firstId,
                        entry.id(),
                        firstRun,
                        secondRun,
                        firstId,
                        entry.id(),
                        entry.id(),
                        firstId,
                        clock());
        swaps.put(firstId, swap);
        startHandoff(reversed ? second : first, reversed ? first : second, reversed ? secondRun : firstRun);
        return ToolResult.ok("swapping " + HandoffBundle.total(give) + " " + HandoffBundle.summary(give) + " for "
                + HandoffBundle.total(want) + " " + HandoffBundle.summary(want) + " with "
                + second.getName().getString() + "; pickup has not happened yet");
    }

    private String swapRefusal(
            HandoffSwap.Decision decision,
            CompanionEntity first,
            CompanionEntity second,
            List<HandoffEntry> give,
            List<HandoffEntry> want,
            Map<String, Integer> firstHeld,
            Map<String, Integer> firstReserved,
            Map<String, Integer> secondHeld,
            Map<String, Integer> secondReserved) {
        return switch (decision) {
            case REFUSE_OWNER_OFFLINE -> "the owner must be online to authorize a swap";
            case REFUSE_NOT_ALLOWED -> "only the online operator owner can swap items with a creative companion";
            case REFUSE_FIRST_BUSY ->
                first.getName().getString() + " is busy with " + blockingWork(first) + "; retry after it finishes";
            case REFUSE_SECOND_BUSY ->
                second.getName().getString() + " is busy with " + blockingWork(second) + "; retry after it finishes";
            case REFUSE_FIRST_STOCK -> HandoffBundle.stockRefusal(give, firstHeld, java.util.Map.of());
            case REFUSE_SECOND_STOCK -> HandoffBundle.stockRefusal(want, secondHeld, java.util.Map.of());
            case REFUSE_FIRST_FREE -> HandoffBundle.stockRefusal(give, firstHeld, firstReserved);
            case REFUSE_SECOND_FREE -> HandoffBundle.stockRefusal(want, secondHeld, secondReserved);
            case REFUSE_FIRST_ROOM -> first.getName().getString() + " has no room for the swapped items";
            case REFUSE_SECOND_ROOM -> second.getName().getString() + " has no room for the swapped items";
            case REFUSE_PICKUP -> "both companions must be able to pick up the swapped items";
            default -> "the swap cannot start";
        };
    }

    private boolean activeSwapBody(UUID firstBody, UUID secondBody) {
        for (SwapRun swap : swaps.values()) {
            CompanionEntity first = runtime.companions().findById(swap.firstId).orElse(null);
            CompanionEntity second =
                    runtime.companions().findById(swap.secondId).orElse(null);
            if (first != null
                    && (first.getUUID().equals(firstBody) || first.getUUID().equals(secondBody))) return true;
            if (second != null
                    && (second.getUUID().equals(firstBody) || second.getUUID().equals(secondBody))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Arranges a relay: the speaking companion receives an exact bundle from a named donor teammate and delivers only
     * the verified received amount to the owner (blank destination) or another named teammate. Every blocker is
     * checked before the donor is asked; the phase transitions follow the existing handoff runs.
     */
    public ToolResult relayItems(
            CompanionEntity courier, String donorName, List<HandoffEntry> rawEntries, String destinationName) {
        UUID owner = courier == null ? null : courier.ownerUuid();
        CompanionId courierId = courier == null ? null : courier.companionId().orElse(null);
        if (owner == null || !isLiveBody(courier, courierId)) {
            return ToolResult.error("the relaying companion is not available");
        }
        if (rawEntries == null || rawEntries.isEmpty()) return ToolResult.error("at least one item is required");
        CompanionRoster.Entry donorEntry = runtime.companions()
                .roster()
                .roster()
                .findByName(owner, donorName == null ? "" : donorName.strip())
                .orElse(null);
        if (donorEntry == null) {
            return ToolResult.error(
                    "relay refused: donor_missing: no companion of the owner is called " + safeName(donorName));
        }
        CompanionEntity donor = runtime.companions().findById(donorEntry.id()).orElse(null);
        if (donor == null
                || donor == courier
                || !donor.isAlive()
                || donor.isRemoved()
                || !owner.equals(donor.ownerUuid())) {
            return ToolResult.error("relay refused: donor_missing: that teammate is not available");
        }
        if (donor.level() != courier.level()) {
            return ToolResult.error("relay refused: wrong_dimension: the companions are in different dimensions");
        }
        String destinationText = destinationName == null ? "" : destinationName.strip();
        boolean toOwner = destinationText.isEmpty()
                || destinationText.equalsIgnoreCase("owner")
                || destinationText.equalsIgnoreCase("me")
                || destinationText.equalsIgnoreCase("my owner");
        CompanionRoster.Entry destinationEntry = null;
        if (!toOwner) {
            destinationEntry = runtime.companions()
                    .roster()
                    .roster()
                    .findByName(owner, destinationText)
                    .orElse(null);
            if (destinationEntry == null) {
                return ToolResult.error("relay refused: destination_missing: no companion of the owner is called "
                        + safeName(destinationText));
            }
        }
        CompanionEntity destination = null;
        if (destinationEntry != null) {
            destination = runtime.companions().findById(destinationEntry.id()).orElse(null);
            if (destination == null
                    || destination == courier
                    || destination == donor
                    || !destination.isAlive()
                    || destination.isRemoved()
                    || !owner.equals(destination.ownerUuid())) {
                return ToolResult.error(
                        "relay refused: destination_missing: that destination companion is not available");
            }
            if (destination.level() != courier.level()) {
                return ToolResult.error("relay refused: wrong_dimension: the destination is in another dimension");
            }
        }
        var server = courier.level().getServer();
        boolean ownerOnline = server != null && server.getPlayerList().getPlayer(owner) != null;
        if (!ownerOnline) return ToolResult.error("relay refused: owner_offline: the owner must be online");
        var ownerPlayer = server == null ? null : server.getPlayerList().getPlayer(owner);
        if (toOwner && (ownerPlayer == null || ownerPlayer.level() != courier.level())) {
            return ToolResult.error("relay refused: destination_unavailable: the owner must be in this dimension");
        }
        if (!canShareNow(donor) || !canShareNow(courier) || (destination != null && !canShareNow(destination))) {
            preemptAutonomousWork(donor, owner);
            preemptAutonomousWork(courier, owner);
            if (destination != null) preemptAutonomousWork(destination, owner);
        }
        if (!canShareNow(donor)) {
            return ToolResult.error(
                    "relay refused: donor_busy: " + donor.getName().getString() + " is busy with " + blockingWork(donor)
                            + "; retry after it finishes");
        }
        if (!canShareNow(courier)) {
            return ToolResult.error(
                    "relay refused: courier_busy: " + courier.getName().getString() + " is busy with "
                            + blockingWork(courier) + "; retry after it finishes");
        }
        if (destination != null && !canShareNow(destination)) {
            return ToolResult.error(
                    "relay refused: destination_busy: " + destination.getName().getString() + " is busy with "
                            + blockingWork(destination) + "; retry after it finishes");
        }
        if (!CreativeModeService.mayStartWorldChangingTask(donor, owner)
                || !CreativeModeService.mayStartWorldChangingTask(courier, owner)
                || (destination != null && !CreativeModeService.mayStartWorldChangingTask(destination, owner))) {
            return ToolResult.error("relay refused: creative_mode: only the online operator owner can relay items "
                    + "with a creative companion");
        }
        if (relays.containsKey(courierId) || activeRelayBody(donor.getUUID(), courier.getUUID(), destination)) {
            return ToolResult.error("relay refused: already_relaying: one of the companions is already relaying items");
        }
        HandoffEntries.Parsed resolved = HandoffEntries.resolveForDonor(donor, rawEntries);
        if (!resolved.ok()) return ToolResult.error("relay refused: donor_short: " + resolved.error());
        List<HandoffEntry> entries = resolved.entries();
        Map<String, Integer> held = new LinkedHashMap<>();
        Map<String, Integer> reserved = new LinkedHashMap<>();
        for (HandoffEntry line : entries) {
            int have = HandoffEntries.held(donor, line.item());
            int keep = reservedForTransfer(donor, line.item());
            held.put(line.item(), have);
            reserved.put(line.item(), keep);
            if (have < line.count()) {
                return ToolResult.error("relay refused: donor_short: "
                        + donor.getName().getString() + " is carrying only " + have + " " + line.item());
            }
            if (Math.max(0, have - keep) < line.count()) {
                return ToolResult.error(
                        "relay refused: donor_reserved: " + donor.getName().getString()
                                + " has only " + Math.max(0, have - keep) + " free " + line.item()
                                + "; the rest is reserved for its current work");
            }
        }
        if (!HandoffValidation.hasRoom(courier.inventory(), donor.inventory(), entries)) {
            return ToolResult.error("relay refused: receiver_no_room: "
                    + courier.getName().getString() + " has no room for the relayed items");
        }
        CompanionId destinationId =
                destination == null ? null : destination.companionId().orElse(null);
        if (destination != null && !HandoffValidation.hasRoom(destination.inventory(), donor.inventory(), entries)) {
            return ToolResult.error("relay refused: destination_no_room: "
                    + destination.getName().getString() + " has no room for the relayed items");
        }
        HandoffRelay relay = new HandoffRelay(
                owner,
                courierId.value(),
                donor.companionId().orElseThrow().value(),
                destinationId == null ? null : destinationId.value(),
                entries);
        HandoffRun receiveRun = HandoffRun.forTeammates(owner, entries, donor.getUUID(), courier.getUUID());
        relays.put(courierId, new RelayRun(relay, donorEntry.id(), courierId, destinationId, receiveRun, clock()));
        emitTeam(TeamLogEvents.handoff(
                owner,
                donor.getUUID(),
                courier.getUUID(),
                sessionOf(owner),
                "",
                "relay_requested",
                HandoffBundle.summary(entries),
                HandoffBundle.total(entries),
                destination == null ? "owner" : destination.getName().getString()));
        startHandoff(donor, courier, receiveRun);
        return ToolResult.ok("asked " + donor.getName().getString() + " for " + HandoffBundle.total(entries) + " "
                + HandoffBundle.summary(entries) + " to relay to "
                + (destination == null ? "the owner" : destination.getName().getString())
                + "; pickup has not happened yet");
    }

    private boolean activeRelayBody(UUID donorBody, UUID courierBody, @Nullable CompanionEntity destination) {
        for (RelayRun relay : relays.values()) {
            CompanionEntity donor = runtime.companions().findById(relay.donorId).orElse(null);
            CompanionEntity courier =
                    runtime.companions().findById(relay.courierId).orElse(null);
            CompanionEntity target = relay.destinationId == null
                    ? null
                    : runtime.companions().findById(relay.destinationId).orElse(null);
            if (matchesBody(donor, donorBody) || matchesBody(donor, courierBody)) return true;
            if (matchesBody(courier, donorBody) || matchesBody(courier, courierBody)) return true;
            if (destination != null
                    && (matchesBody(target, destination.getUUID())
                            || matchesBody(donor, destination.getUUID())
                            || matchesBody(courier, destination.getUUID()))) return true;
        }
        return false;
    }

    private static boolean matchesBody(@Nullable CompanionEntity body, UUID id) {
        return body != null && body.getUUID().equals(id);
    }

    /** Starts one bounded collection task over the exact leftover drops of recent handoffs to this receiver. */
    public ToolResult collectLeftovers(CompanionEntity receiver) {
        UUID owner = receiver == null ? null : receiver.ownerUuid();
        CompanionId id = receiver == null ? null : receiver.companionId().orElse(null);
        if (owner == null || !isLiveBody(receiver, id)) {
            return ToolResult.error("the companion is not available");
        }
        var server = receiver.level().getServer();
        if (server == null || server.getPlayerList().getPlayer(owner) == null) {
            return ToolResult.error("the owner must be online to collect handoff leftovers");
        }
        List<HandoffRun> runs = recentHandoffs.getOrDefault(receiver.getUUID(), List.of()).stream()
                .filter(run -> !run.leftovers().isEmpty())
                .toList();
        if (runs.isEmpty()) return ToolResult.error("there are no recorded leftover drops to collect");
        if (!canShareNow(receiver)) preemptAutonomousWork(receiver, owner);
        if (!canShareNow(receiver)) {
            return ToolResult.error(
                    "the collecting companion is busy with " + blockingWork(receiver) + "; retry after it finishes");
        }
        if (!CreativeModeService.mayStartWorldChangingTask(receiver, owner)) {
            return ToolResult.error("only the online operator owner can collect leftovers for a creative companion");
        }
        int leftTotal = 0;
        int leftDrops = 0;
        for (HandoffRun run : runs) {
            for (HandoffRun.Leftover leftover : run.leftovers()) {
                leftTotal += leftover.count();
                leftDrops++;
            }
        }
        receiver.executionCoordinator()
                .start(
                        new HandoffCollectTask(runs),
                        "handoff_collect",
                        new Caller(owner, "", AccessLevel.OWNER),
                        true,
                        ExecutionCoordinator.ORIGIN_COMMAND);
        emitTeam(TeamLogEvents.handoff(
                owner,
                receiver.getUUID(),
                null,
                sessionOf(owner),
                "",
                "leftover_collect",
                "leftovers",
                leftTotal,
                "drops=" + leftDrops));
        return ToolResult.ok("collecting " + leftTotal + " recorded leftover items from " + leftDrops + " drops");
    }

    /**
     * How many of this item the donor's active task and remaining plan have set aside. The matcher is always one
     * exact item here (tags are resolved before admission), so its label is the id the reserve is keyed by.
     */
    private int reservedForTransfer(CompanionEntity donor, String item) {
        int own = HandoffValidation.reservedFor(donor, item);
        if (donor == null || donor.ownerUuid() == null) return own;
        CompanionId id = donor.companionId().orElse(null);
        if (id == null) return own;
        int crew = crewReservations
                .reservedBySource(
                        donor.ownerUuid(), id.toString(), runtime.server().getTickCount())
                .getOrDefault(item, 0);
        return own + crew;
    }

    private int donorReservedFor(CompanionEntity donor, ItemMatcher matcher) {
        return reservedForTransfer(donor, matcher.label());
    }

    /**
     * A short description of the work that keeps a body from a handoff or assignment, naming the running task or the
     * active plan so a refusal can say what to wait for or clear.
     */
    static String blockingWork(CompanionEntity body) {
        ExecutionCoordinator runner = body.executionCoordinator();
        String tool = runner.currentToolName();
        if (!tool.isBlank()) return "task " + tool;
        var queue = runner.queue();
        for (var plan : queue.plans()) {
            var status = queue.planStatus(plan.id());
            if (status == dev.friendai.execution.queue.PlanStatus.ACTIVE
                    || status == dev.friendai.execution.queue.PlanStatus.NEEDS_DECISION) {
                String goal = plan.goal() == null ? "" : plan.goal().strip();
                return "plan #" + plan.id() + (goal.isBlank() ? "" : " (\"" + goal + "\")");
            }
        }
        for (var job : queue.jobs()) {
            if (!dev.friendai.execution.queue.JobQueue.terminal(job)) return "queued job " + job.tool();
        }
        if (runner.paused()) return "the owner's pause";
        if (runner.suspended()) return "the owner's presence rule";
        if (runner.stoppedByOrder()) return "the owner's stop order";
        if (!runner.holdReason().isEmpty()) return "a hold";
        return "another task";
    }

    /** Shared dispatch after either two-owner acceptance or same-owner instruction has been validated. */
    private void startHandoff(CompanionEntity source, CompanionEntity target, HandoffRun run) {
        rememberHandoff(run);
        source.executionCoordinator()
                .start(
                        new HandoffThrowTask(run, target),
                        "handoff_throw",
                        new Caller(run.fromOwner(), "", AccessLevel.OWNER),
                        true,
                        ExecutionCoordinator.ORIGIN_COMMAND);
        target.executionCoordinator()
                .start(
                        new HandoffReceiveTask(run),
                        "handoff_receive",
                        null,
                        false,
                        ExecutionCoordinator.ORIGIN_COMMAND);
    }

    /** Keeps the run only while its drops may still matter for a follow-up collection; bounded per receiver. */
    private void rememberHandoff(HandoffRun run) {
        List<HandoffRun> runs = recentHandoffs.computeIfAbsent(run.targetId(), ignored -> new ArrayList<>());
        runs.add(run);
        while (runs.size() > RECENT_HANDOFFS_PER_RECEIVER) runs.remove(0);
    }

    /** Drops bounded, expired runs so the leftover register cannot grow without limit. */
    private void pruneRecentHandoffs(long now) {
        var iterator = recentHandoffs.entrySet().iterator();
        while (iterator.hasNext()) {
            List<HandoffRun> runs = iterator.next().getValue();
            runs.removeIf(run -> run.settled()
                    && (run.leftovers().isEmpty()
                            || run.settledTick() > 0 && now - run.settledTick() > LEFTOVER_TTL_TICKS));
            if (runs.isEmpty()) iterator.remove();
        }
    }

    /**
     * An owner's own share order frees a companion's free-time shift and its autonomous plan for the handover, the
     * same way any owner command replaces idle work. Safety shifts and every owner-ordered plan or job are kept, so
     * a body still busy with the owner's other work is refused by {@link #canShareNow} afterwards.
     */
    private void preemptAutonomousWork(CompanionEntity body, UUID owner) {
        CompanionId id = body.companionId().orElse(null);
        if (id == null) return;
        var freeTime = runtime.sessions().freeTime();
        Shift shift = freeTime.state(owner).shiftFor(id);
        if (shift != null && ShiftPolicy.cancelsRunningShift(shift.need())) return;
        if (shift != null) {
            freeTime.stop(
                    owner,
                    id,
                    "the owner asked to share items",
                    dev.friendai.agent.autonomy.ShiftStopWhen.WORK_CONFLICTS);
        }
        body.executionCoordinator().cancelAutonomousPlans("the owner asked to share items");
    }

    /** Only an unpaused, unstoppable free-time hold can be released by preemption; owner state is never overridden. */
    private static boolean canPreemptForShare(CompanionEntity body) {
        ExecutionCoordinator runner = body.executionCoordinator();
        return !runner.paused()
                && !runner.suspended()
                && !runner.stoppedByOrder()
                && runner.holdReason().isEmpty();
    }

    private static boolean canShareNow(CompanionEntity body) {
        ExecutionCoordinator runner = body.executionCoordinator();
        return !runner.paused()
                && !runner.suspended()
                && !runner.stoppedByOrder()
                && runner.holdReason().isEmpty()
                && !runner.readyWorkAhead()
                && runner.queue().plans().stream()
                        .noneMatch(plan ->
                                runner.queue().planStatus(plan.id()) == dev.friendai.execution.queue.PlanStatus.ACTIVE);
    }

    /**
     * Why neither body may begin the physical attempt now, or {@code null} when both may. Only a body the owner has
     * paused, held or suspended is refused: an accepted handoff is the owner's order and takes the body exactly as any
     * other direct task does, replacing an idle follow or freezing queued work until it is done.
     */
    private @Nullable String busyReason(CompanionEntity source, CompanionEntity target) {
        for (CompanionEntity body : List.of(source, target)) {
            ExecutionCoordinator runner = body.executionCoordinator();
            if (runner.suspended() || runner.paused() || !runner.holdReason().isEmpty()) {
                return "both companions must be free to act";
            }
        }
        return null;
    }

    public boolean declineHandoff(UUID fromOwner, UUID toOwner) {
        return handoffs.open(fromOwner, toOwner, clock()).isPresent() && handoffs.decline(fromOwner, toOwner);
    }

    public List<HandoffRequest> openHandoffsFor(UUID toOwner, long now) {
        return handoffs.openFor(toOwner, now);
    }

    public int openHandoffCount() {
        return handoffs.size();
    }

    public int openCount() {
        return requests.size();
    }

    /** One shared per-tick allowance for crew orders, and the runs still waiting for it or for receipts. */
    private final TeamDispatch teamDispatch = new TeamDispatch();

    private final Map<UUID, TeamRun> teamRuns = new LinkedHashMap<>();
    private final Map<UUID, TeamResult> lastTeamResults = new LinkedHashMap<>();

    /** One complementary multi-worker objective; branches use the existing goal/task queues and verified receipts. */
    public record ObjectiveBranch(
            dev.friendai.agent.coordination.TeamObjective.Role role,
            String description,
            String workerName,
            String tool,
            JsonObject args,
            int prerequisite,
            int requested,
            java.util.List<Integer> prerequisites) {
        public ObjectiveBranch {
            if (role == null || tool == null || tool.isBlank()) {
                throw new IllegalArgumentException("an objective branch needs a role and a task tool");
            }
            description = description == null ? "" : description;
            workerName = workerName == null ? "" : workerName.strip();
            args = args == null ? new JsonObject() : args.deepCopy();
            prerequisite = prerequisite;
            requested = Math.max(0, requested);
            java.util.List<Integer> joins = new java.util.ArrayList<>();
            if (prerequisites != null) joins.addAll(prerequisites);
            if (joins.isEmpty() && prerequisite >= 0) joins.add(prerequisite);
            prerequisites = joins.isEmpty() ? java.util.List.of() : java.util.List.copyOf(joins);
        }

        /** The single-predecessor shape, kept for callers and fixtures written before joins. */
        public ObjectiveBranch(
                dev.friendai.agent.coordination.TeamObjective.Role role,
                String description,
                String workerName,
                String tool,
                JsonObject args,
                int prerequisite,
                int requested) {
            this(role, description, workerName, tool, args, prerequisite, requested, java.util.List.of());
        }
    }

    private record ObjectiveHandoff(
            UUID branchId, CompanionId giver, CompanionId receiver, HandoffRun run, int requested) {}

    private static final class ObjectiveRun {
        private final dev.friendai.agent.coordination.TeamObjective board;
        private final List<ObjectiveBranch> branches;
        private final Map<Integer, UUID> branchIds = new LinkedHashMap<>();
        private final Map<JobKey, Integer> jobs = new LinkedHashMap<>();
        private final Map<Integer, Integer> retries = new LinkedHashMap<>();
        private final Map<Integer, ObjectiveHandoff> handoffs = new LinkedHashMap<>();
        private final String team;
        private final boolean autonomous;

        private ObjectiveRun(
                dev.friendai.agent.coordination.TeamObjective board,
                List<ObjectiveBranch> branches,
                String team,
                boolean autonomous) {
            this.board = board;
            this.branches = branches;
            this.team = team;
            this.autonomous = autonomous;
        }
    }

    private static final String OBJECTIVE_WORKER_UNAVAILABLE = "no eligible worker available";
    /** Bounded reissues of one partially completed branch before it settles with a visible blocker. */
    private static final int MAX_OBJECTIVE_BRANCH_RETRIES = 4;

    private long autonomousObjectiveRetryBucket = Long.MIN_VALUE;

    private final Map<UUID, ObjectiveRun> sharedObjectives = new LinkedHashMap<>();
    /** Owners whose saved objective record has been consulted once since this runtime started. */
    private final Set<UUID> objectiveOwnersLoaded = new HashSet<>();
    /** Owners whose companion loaded and whose saved objective still needs one restore pass. */
    private final Set<UUID> pendingObjectiveRestores = new LinkedHashSet<>();
    /** Last payload written per owner, so an unchanged retry does not bump the store revision. */
    private final Map<UUID, String> savedObjectivePayloads = new LinkedHashMap<>();
    /** Owners whose most recent shared objective finished completely, so a later one is admitted and a query is true. */
    private final Set<UUID> completedObjectives = new HashSet<>();
    /** Bounded, expiring claims on crew stock, so two simultaneous orders cannot promise the same items twice. */
    private final dev.friendai.agent.coordination.CrewReservations crewReservations =
            new dev.friendai.agent.coordination.CrewReservations();
    /** A bounded record of each owner's latest crew handoff, scoped to its recipient and input channel. */
    private final Map<UUID, ForwardedOrder> forwardedOrders = new LinkedHashMap<>();

    private record ForwardedOrder(String text, CompanionId target, BrainEvent.Source source, long tick) {}

    private static final int TEAM_TARGET_LIMIT = TeamAssignment.MAX_WORKERS * TeamAssignment.MAX_TARGETS_PER_WORKER;
    private static final long TEAM_PENDING_TICKS = 200;
    private static final long TEAM_RUN_TICKS = 24_000;
    private static final int MAX_TEAM_RESULTS = 8;
    private static final int TEAM_MESSAGES_PER_WINDOW = 6;
    private static final long TEAM_MESSAGE_WINDOW_TICKS = 1_200;
    private static final int MAX_STATUS_ROWS = 8;

    private final Map<UUID, MessageWindow> teamMessageWindows = new LinkedHashMap<>();
    /** One bounded reply the named worker still owes the leader who assigned it work. */
    private final Map<CompanionId, PendingAssignmentReply> pendingAssignmentReplies = new LinkedHashMap<>();

    private record MessageWindow(long startedTick, int used) {}

    private record PendingAssignmentReply(CompanionId leader, long jobId, long expiresAtTick, boolean endGuidanceSent) {
        PendingAssignmentReply withEndGuidance() {
            return new PendingAssignmentReply(leader, jobId, expiresAtTick, true);
        }
    }

    private enum AssignmentReplyStatus {
        ACTIVE,
        COMPLETED,
        FAILED,
        CANCELLED,
        UNKNOWN
    }

    /**
     * Starts one divisible crew order from the body that answered it. The split is decided once, from the owner's own
     * position and the owner's companion roster; the jobs are dispensed through the shared per-tick admission and
     * land in each worker's ordinary queue. Nothing here is a second queue or a persisted team store.
     */
    public boolean startCrewOrder(ServerPlayer sender, List<CompanionEntity> crew) {
        return startCrewOrder(sender, crew, new TeamWorkload.Parsed(TeamAssignment.Workload.TREE_FELLING, "", 0));
    }

    public boolean startCrewOrder(ServerPlayer sender, List<CompanionEntity> crew, TeamWorkload.Parsed order) {
        if (sender == null || crew == null || crew.isEmpty() || order == null) {
            return false;
        }
        UUID owner = sender.getUUID();
        if (teamRuns.containsKey(owner)) {
            send(owner, Component.translatable("friendai.team.busy"));
            return false;
        }
        if (!(sender.level() instanceof ServerLevel level)) {
            send(owner, Component.translatable("friendai.team.failed"));
            return false;
        }
        CrewPlan plan = planCrewOrder(sender, level, crew, order);
        if (plan == null) {
            return false;
        }
        CompanionEntity speaker = speakerOf(owner, crew);
        TeamRun run = new TeamRun(
                owner,
                clock(),
                false,
                teamToken(),
                speaker == null ? null : speaker.companionId().orElse(null),
                plan.order().workload());
        run.order = plan.order();
        run.types.putAll(plan.types());
        run.unassignedTargets.addAll(plan.decision().unassigned());
        for (TeamAssignment.Assignment assignment : plan.decision().assignments()) {
            run.pending.add(new PendingAssignment(
                    assignment, plan.types().getOrDefault(assignment.target().key(), "")));
        }
        teamRuns.put(owner, run);
        emitTeam(TeamLogEvents.objective(
                owner,
                speaker == null ? null : speaker.getUUID(),
                sessionOf(owner),
                run.team,
                "crew",
                plan.order().workload().name().toLowerCase(java.util.Locale.ROOT),
                plan.targets().size(),
                crew.size()));
        if (speaker != null) {
            String workload = plan.order()
                    .workload()
                    .name()
                    .toLowerCase(java.util.Locale.ROOT)
                    .replace('_', ' ');
            runtime.sessions()
                    .post(
                            run.owner,
                            speaker.companionId().orElse(null),
                            new BrainEvent.TeamNotice(
                                    BrainEvent.TeamNotice.Kind.CREW_ORDER_STARTED,
                                    workload,
                                    "targets: " + plan.targets().size() + "; companions: " + crew.size()));
        }
        return true;
    }

    /**
     * Hands an authenticated owner's non-divisible crew order to the coordinator (the leader, or the nearest crew
     * body) through the ordinary owner-line event with the original owner identity and scope. Peer relay, a guest
     * line or a repeated copy of the same owner text inside the dedupe window starts nothing. Returns true when the
     * order was accepted or is a duplicate of one accepted just now.
     */
    public boolean forwardOwnerOrder(
            ServerPlayer sender, List<CompanionEntity> crew, String order, BrainEvent.Source source) {
        if (sender == null || crew == null || crew.isEmpty() || order == null || order.isBlank()) return false;
        UUID owner = sender.getUUID();
        long now = clock();
        CompanionEntity coordinator = speakerOf(owner, crew);
        if (coordinator == null) coordinator = crew.getFirst();
        CompanionId target = coordinator.companionId().orElse(null);
        if (target == null) return false;
        ForwardedOrder previous = forwardedOrders.get(owner);
        if (previous != null
                && previous.text().equals(order)
                && previous.target().equals(target)
                && previous.source() == source
                && now - previous.tick() < 100) {
            return true;
        }
        forwardedOrders.put(owner, new ForwardedOrder(order, target, source, now));
        while (forwardedOrders.size() > 8) {
            var iterator = forwardedOrders.keySet().iterator();
            if (!iterator.hasNext()) break;
            iterator.next();
            iterator.remove();
        }
        emitTeam(TeamLogEvents.objective(
                owner,
                coordinator.getUUID(),
                sessionOf(owner),
                "forward-" + owner,
                "handoff",
                "owner-order",
                crew.size(),
                crew.size()));
        runtime.sessions()
                .post(
                        owner,
                        target,
                        new BrainEvent.PlayerSaid(
                                owner,
                                sender.getName().getString(),
                                order,
                                source,
                                AudienceOrigin.of(source == BrainEvent.Source.VOICE)));
        return true;
    }

    /** The one decision, or null after a typed refusal has been sent. */
    private CrewPlan planCrewOrder(
            ServerPlayer sender, ServerLevel level, List<CompanionEntity> crew, TeamWorkload.Parsed order) {
        int radius = Math.max(4, Math.min(64, runtime.config().tasks.treeSearchRadius));
        List<TeamAssignment.WorkTarget> targets = new ArrayList<>();
        Map<String, String> types = new LinkedHashMap<>();
        if (order.workload() == TeamAssignment.Workload.BLOCK_MINING) {
            collectMiningTargets(sender, level, order, radius, targets, types);
        } else {
            collectTreeTargets(sender, level, radius, targets, types);
        }
        if (targets.isEmpty()) {
            send(sender.getUUID(), Component.translatable("friendai.team.no_target"));
            return null;
        }
        List<TeamAssignment.WorkerFacts> workers = workerFacts(sender, level, crew);
        if (workers.isEmpty()) {
            send(sender.getUUID(), Component.translatable("friendai.team.no_workers"));
            return null;
        }
        TeamAssignment.Decision decision = TeamAssignment.allocate(
                new TeamAssignment.TeamOrder(order.workload(), order.quantity()), workers, targets);
        if (decision.kind() == TeamAssignment.Decision.Kind.BLOCKED
                || decision.assignments().isEmpty()) {
            send(
                    sender.getUUID(),
                    Component.translatable(
                            "no-target".equals(decision.reason())
                                    ? "friendai.team.no_target"
                                    : "friendai.team.no_workers"));
            return null;
        }
        return new CrewPlan(
                decision,
                Map.copyOf(types),
                new TeamAssignment.TeamOrder(order.workload(), order.quantity()),
                List.copyOf(targets));
    }

    private static void collectTreeTargets(
            ServerPlayer sender,
            ServerLevel level,
            int radius,
            List<TeamAssignment.WorkTarget> targets,
            Map<String, String> types) {
        List<TreeFinder.TreeInfo> trees =
                TreeFinder.find(level, sender.blockPosition(), radius, null, TEAM_TARGET_LIMIT, true);
        for (TreeFinder.TreeInfo tree : trees) {
            BlockPos base = tree.base();
            BlockState state = level.getBlockState(base);
            if (!state.is(net.minecraft.tags.BlockTags.LOGS)) {
                continue;
            }
            List<TeamAssignment.Cell> logs = new ArrayList<>(tree.logs().size());
            for (BlockPos log : tree.logs()) {
                logs.add(new TeamAssignment.Cell(log.getX(), log.getY(), log.getZ()));
            }
            TeamAssignment.WorkTarget target = new TeamAssignment.WorkTarget(
                    level.dimension().identifier().toString(),
                    new TeamAssignment.Cell(base.getX(), base.getY(), base.getZ()),
                    logs);
            if (targets.contains(target)) {
                continue;
            }
            targets.add(target);
            types.put(
                    target.key(),
                    BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
        }
    }

    /**
     * Exact single-block targets of the named block type around the owner, nearest first and capped by the order's
     * quantity (or the team target limit). Each target is its own footprint, so no two workers ever receive the same
     * block and every assigned job sets vein:false to keep the reservation exact.
     */
    private static void collectMiningTargets(
            ServerPlayer sender,
            ServerLevel level,
            TeamWorkload.Parsed order,
            int radius,
            List<TeamAssignment.WorkTarget> targets,
            Map<String, String> types) {
        BlockMatcher matcher = BlockMatcher.parseTarget(order.target()).orElse(null);
        if (matcher == null) return;
        int scan = Math.max(4, Math.min(16, radius));
        BlockPos center = sender.blockPosition();
        List<BlockPos> found = new ArrayList<>();
        for (int dx = -scan; dx <= scan; dx++) {
            for (int dy = -scan; dy <= scan; dy++) {
                for (int dz = -scan; dz <= scan; dz++) {
                    BlockPos pos = center.offset(dx, dy, dz);
                    if (!level.hasChunkAt(pos)) continue;
                    if (matcher.test(level.getBlockState(pos))) {
                        found.add(pos.immutable());
                    }
                }
            }
        }
        found.sort(java.util.Comparator.comparingDouble(pos -> pos.distSqr(center)));
        int limit = order.quantity() > 0 ? Math.min(TEAM_TARGET_LIMIT, order.quantity()) : TEAM_TARGET_LIMIT;
        for (BlockPos pos : found) {
            if (targets.size() >= limit) break;
            TeamAssignment.Cell cell = new TeamAssignment.Cell(pos.getX(), pos.getY(), pos.getZ());
            TeamAssignment.WorkTarget target =
                    new TeamAssignment.WorkTarget(level.dimension().identifier().toString(), cell, List.of(cell));
            if (targets.contains(target)) continue;
            targets.add(target);
            types.put(
                    target.key(),
                    BuiltInRegistries.BLOCK
                            .getKey(level.getBlockState(pos).getBlock())
                            .toString());
        }
    }

    /** Durable tool tier carried by one body for a tool tag: 0 none, 1 wood, 2 stone, 3 iron, 4 diamond, 5 netherite. */
    private static int toolTier(CompanionEntity body, net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) {
        int best = 0;
        List<net.minecraft.world.item.ItemStack> stacks = new ArrayList<>();
        stacks.add(body.getMainHandItem());
        stacks.add(body.getOffhandItem());
        for (int slot = 0; slot < body.inventory().getContainerSize(); slot++) {
            stacks.add(body.inventory().getItem(slot));
        }
        for (var stack : stacks) {
            if (stack == null || stack.isEmpty() || !stack.is(tag)) continue;
            String path = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
            int tier = path.startsWith("netherite_")
                    ? 5
                    : path.startsWith("diamond_")
                            ? 4
                            : path.startsWith("iron_")
                                    ? 3
                                    : path.startsWith("stone_")
                                            ? 2
                                            : path.startsWith("golden_") || path.startsWith("wooden_") ? 1 : 2;
            best = Math.max(best, tier);
        }
        return best;
    }

    private List<TeamAssignment.WorkerFacts> workerFacts(
            ServerPlayer sender, ServerLevel level, List<CompanionEntity> crew) {
        List<TeamAssignment.WorkerFacts> facts = new ArrayList<>();
        for (CompanionEntity body : crew) {
            if (body == null || body.isRemoved() || !body.isAlive() || body.level() != level) {
                continue;
            }
            CompanionId id = body.companionId().orElse(null);
            if (id == null) {
                continue;
            }
            ExecutionCoordinator runner = body.executionCoordinator();
            List<TeamAssignment.WorkTarget> claims = new ArrayList<>();
            for (Job job : runner.queue().jobs()) {
                if (JobQueue.terminal(job)) {
                    continue;
                }
                TeamAssignment.WorkTarget claim = TeamAssignment.targetOf(job);
                if (claim != null) {
                    claims.add(claim);
                }
            }
            long creationOrder = runtime.companions()
                    .roster()
                    .roster()
                    .entry(id)
                    .map(dev.friendai.foundation.companion.CompanionRoster.Entry::creationOrder)
                    .orElse(Long.MAX_VALUE);
            facts.add(new TeamAssignment.WorkerFacts(
                    id,
                    true,
                    runner.paused() || runner.suspended(),
                    runner.hasWork(),
                    body.distanceTo(sender),
                    creationOrder,
                    claims,
                    toolTier(body, net.minecraft.tags.ItemTags.PICKAXES),
                    toolTier(body, net.minecraft.tags.ItemTags.AXES),
                    body.getMaxHealth() <= 0 ? 0 : Math.round(body.getHealth() * 100f / body.getMaxHealth()),
                    body.hunger().food(),
                    (int) runner.queue().jobs().stream()
                            .filter(job -> !JobQueue.terminal(job))
                            .count(),
                    experienceOf(ownerOf(sender), id),
                    new TeamAssignment.Cell(
                            body.blockPosition().getX(),
                            body.blockPosition().getY(),
                            body.blockPosition().getZ())));
        }
        return facts;
    }

    private static UUID ownerOf(ServerPlayer sender) {
        return sender == null ? null : sender.getUUID();
    }

    private Map<String, Integer> experienceOf(UUID owner, CompanionId companion) {
        if (owner == null || companion == null) return Map.of();
        return runtime.memory().book(owner).companionExperience(companion).persisted();
    }

    /** The leader when it is in the crew, otherwise the nearest body; it only acknowledges, it is not forced into work. */
    private CompanionEntity speakerOf(UUID owner, List<CompanionEntity> crew) {
        CompanionId leader =
                runtime.companions().roster().roster().primaryId(owner).orElse(null);
        if (leader != null) {
            for (CompanionEntity body : crew) {
                if (body.companionId().filter(leader::equals).isPresent()) {
                    return body;
                }
            }
        }
        return crew.isEmpty() ? null : crew.getFirst();
    }

    /**
     * One short message from a companion to one live sibling of the same owner. It is crew talk: it never grants
     * authority, and the per-owner window keeps two companions from answering each other forever.
     */
    public ToolResult tellTeammate(CompanionEntity sender, String targetName, String message, boolean expectsReply) {
        if (sender == null || sender.ownerUuid() == null) {
            return ToolResult.error("that companion has no owner");
        }
        UUID owner = sender.ownerUuid();
        CompanionId from = sender.companionId().orElse(null);
        if (!isLiveBody(sender, from)) {
            return ToolResult.error("the speaking companion is not available");
        }
        CompanionRoster roster = runtime.companions().roster().roster();
        CompanionRoster.Entry target = roster.findByName(owner, targetName).orElse(null);
        if (target == null) {
            return ToolResult.error("no companion of the owner is called " + safeName(targetName));
        }
        if (target.id().equals(from)) {
            return ToolResult.error("that is this companion");
        }
        CompanionEntity listener = runtime.companions().findById(target.id()).orElse(null);
        int hearing = runtime.config().chat.hearingRadius;
        if (listener == null || !CompanionSpeaker.canHearTeammate(sender, listener, hearing)) {
            return ToolResult.error(target.name() + " is out of earshot");
        }
        String text = message == null ? "" : message.strip();
        if (text.isEmpty()) {
            return ToolResult.error("a teammate message must be 1-" + BrainEvent.TeammateSaid.MAX_TEXT + " characters");
        }
        String fitted = dev.friendai.agent.coordination.TeammateText.fit(text, BrainEvent.TeammateSaid.MAX_TEXT);
        boolean shortened = !fitted.equals(text);
        text = fitted;
        var brain = runtime.sessions().brainOf(from);
        var question = brain.flatMap(value -> value.activeTeammateQuestion());
        var opening = brain.flatMap(value -> value.activeTeammateOpening());
        if (question.isPresent() && !target.id().equals(question.get().senderId())) {
            return ToolResult.error("answer the teammate who asked with expects_reply false");
        }
        if (opening.isPresent() && !target.id().equals(opening.get().targetId())) {
            return ToolResult.error("speak to the selected teammate");
        }
        PendingAssignmentReply reply = question.isEmpty() ? assignmentReplyFor(from, target.id()) : null;
        AssignmentReplyStatus replyStatus =
                reply == null ? AssignmentReplyStatus.ACTIVE : assignmentReplyStatus(sender, reply.jobId());
        boolean endedCorrection = question.isEmpty()
                && reply != null
                && replyStatus != AssignmentReplyStatus.ACTIVE
                && reply.endGuidanceSent()
                && !expectsReply;
        if (reply != null && replyStatus != AssignmentReplyStatus.ACTIVE && !endedCorrection) {
            // The model's acceptance was composed before the job failed, finished or moved. Refuse the stale promise
            // and hand the authoritative state back as a fact so the model can correct itself in its next step; the
            // following factual line is then accepted once instead of hitting the same refusal.
            pendingAssignmentReplies.computeIfPresent(
                    from, (worker, pending) -> pending.jobId() == reply.jobId() ? pending.withEndGuidance() : pending);
            String state = switch (replyStatus) {
                case COMPLETED -> "already done";
                case CANCELLED -> "stopped before it could start";
                case FAILED, UNKNOWN -> "not finished or its state is unclear";
                default -> "not running";
            };
            String leaderName = reply.leader() == null ? "your leader" : nameOf(reply.leader());
            return ToolResult.error(
                    "the assigned task is " + state + ". Tell " + leaderName
                            + " in one short line what actually happened, with expects_reply=false; do not promise to start it.");
        }
        text = dev.friendai.agent.coordination.TeammateAddress.address(
                runtime.sessions().redactor().apply(text), target.name());
        boolean assignmentReply =
                question.isEmpty() && reply != null && (replyStatus == AssignmentReplyStatus.ACTIVE || endedCorrection);
        if (question.isEmpty() && !assignmentReply && !allowTeamMessage(owner)) {
            return ToolResult.error("too many teammate messages right now; wait a moment");
        }
        TeammateConversations.Decision exchange =
                conversations(owner).send(from, target.id(), nameOf(from), text, expectsReply, clock());
        if (!exchange.allowed()) {
            if (question.isEmpty() && !assignmentReply) refundTeamMessage(owner);
            return ToolResult.error(exchange.error());
        }
        if (question.isEmpty() && assignmentReply) consumeAssignmentReply(from, target.id());
        CompanionSpeaker.teammateLine(sender, listener, text, hearing);
        runtime.sessions()
                .post(
                        owner,
                        target.id(),
                        new BrainEvent.TeammateSaid(
                                from,
                                nameOf(from),
                                text,
                                clock(),
                                exchange.expectsReply(),
                                exchange.priorLines(),
                                // The line answers a question this companion was asked, so the asker surfaces it as
                                // grounded context on its next turn and its plan can target the named place.
                                question.isPresent()));
        return ToolResult.ok("told " + target.name()
                + (shortened ? " (message shortened to " + BrainEvent.TeammateSaid.MAX_TEXT + " characters)" : ""));
    }

    private TeammateConversations conversations(UUID owner) {
        if (teammateConversations.size() > 64 && !teammateConversations.containsKey(owner)) {
            var oldest = teammateConversations.keySet().iterator();
            oldest.next();
            oldest.remove();
        }
        return teammateConversations.computeIfAbsent(owner, ignored -> new TeammateConversations());
    }

    /** The owner spoke or gave an urgent instruction: open teammate exchanges stop before anything else runs. */
    public void interruptConversations(UUID owner) {
        TeammateConversations exchanges = teammateConversations.get(owner);
        if (exchanges != null) {
            exchanges.clear();
        }
    }

    private boolean isLiveBody(CompanionEntity body, CompanionId id) {
        return id != null
                && body.isAlive()
                && !body.isRemoved()
                && runtime.companions().findById(id).orElse(null) == body;
    }

    /**
     * Divides a simple owner-delivery acquisition plan between the owner's leader and idle companions in the same
     * dimension before the leader's plan enters its queue. Each idle teammate receives an ordinary plan of its own (its
     * share plus the owner hand-over), while the leader keeps its own share and retained stock. Any unsupported shape,
     * busy leader or missing idle teammate returns the plan unchanged.
     */
    public PlanDefinition splitLeaderPlan(CompanionEntity leader, Caller caller, PlanDefinition plan) {
        if (leader == null || caller == null || plan == null) return plan;
        UUID owner = leader.ownerUuid();
        if (owner == null || !owner.equals(caller.uuid()) || caller.access() != AccessLevel.OWNER) {
            return plan;
        }
        CompanionId leaderId = leader.companionId().orElse(null);
        if (leaderId == null || !isLiveBody(leader, leaderId)) return plan;
        CompanionRoster roster = runtime.companions().roster().roster();
        if (!leaderId.equals(roster.primaryId(owner).orElse(null))) return plan;
        if (teamRuns.containsKey(owner)) return plan;
        if (runtime.server().getPlayerList().getPlayer(owner) == null) return plan;

        List<QueuedStep> origin = new ArrayList<>();
        List<LeaderPlanSplit.Step> steps = new ArrayList<>();
        for (PlanNode node : plan.nodes()) {
            if (!(node instanceof PlanNode.Action action)) return plan;
            QueuedStep step = action.step();
            if (!step.guards().isEmpty() || !step.afterSteps().isEmpty()) return plan;
            if (step.principal() != null && !step.principal().equals(owner)) return plan;
            steps.add(new LeaderPlanSplit.Step(steps.size(), step.tool(), step.args()));
            origin.add(step);
        }
        if (steps.isEmpty()) return plan;

        List<IdleTeammate> teammates = new ArrayList<>();
        for (CompanionEntity body : runtime.companions().loadedForOwner(owner)) {
            if (body == leader
                    || !body.isAlive()
                    || body.isRemoved()
                    || body.level() != leader.level()
                    || body.getTarget() != null) {
                continue;
            }
            CompanionId id = body.companionId().orElse(null);
            if (id == null) continue;
            ExecutionCoordinator runner = body.executionCoordinator();
            if (runner.paused()
                    || runner.suspended()
                    || runner.stoppedByOrder()
                    || !runner.holdReason().isEmpty()
                    || runner.hasWork()
                    || !runner.queue().jobs().isEmpty()
                    || !runner.queue().plans().isEmpty()) {
                continue;
            }
            long creation =
                    roster.entry(id).map(CompanionRoster.Entry::creationOrder).orElse(Long.MAX_VALUE);
            teammates.add(new IdleTeammate(body, id, body.distanceToSqr(leader), creation));
        }
        teammates.sort(
                java.util.Comparator.comparingDouble(IdleTeammate::distance).thenComparingLong(IdleTeammate::creation));
        int maxWorkers = Math.min(teammates.size(), TeamAssignment.MAX_WORKERS - 1);
        if (maxWorkers < 1) return plan;
        LeaderPlanSplit.Result split = LeaderPlanSplit.split(steps, maxWorkers);
        if (!split.split() || split.workerSlices().size() > teammates.size()) return plan;
        if (leader.executionCoordinator().queue().planCount() + 1
                        > leader.executionCoordinator().queue().limits().maxPlans()
                || leader.executionCoordinator().queue().jobCount()
                                + split.leaderSteps().size()
                        > leader.executionCoordinator().queue().limits().maxJobs()) {
            return plan;
        }

        String team = teamToken();
        List<QueuedTeammateSlice> queued = new ArrayList<>();
        try {
            for (int i = 0; i < split.workerSlices().size(); i++) {
                LeaderPlanSplit.WorkerSlice slice = split.workerSlices().get(i);
                IdleTeammate target = teammates.get(i);
                JsonArray sliceSteps = new JsonArray();
                for (LeaderPlanSplit.WorkerStep workerStep : slice.steps()) {
                    QueuedStep from = origin.get(workerStep.originIndex());
                    JsonObject stepJson = new JsonObject();
                    stepJson.addProperty("tool", from.tool());
                    stepJson.addProperty("args", workerStep.args().toString());
                    sliceSteps.add(stepJson);
                }
                long planId = runtime.sessions().queueCrewSlice(target.body(), caller, sliceSteps);
                List<Job> jobs = target.body().executionCoordinator().queue().jobsOfPlan(planId);
                if (jobs.isEmpty()) throw new IllegalStateException("the teammate slice queued no jobs");
                queued.add(new QueuedTeammateSlice(target, planId, List.copyOf(jobs)));
            }
        } catch (RuntimeException failed) {
            for (QueuedTeammateSlice done : queued) {
                done.target().body().executionCoordinator().cancelPlan(done.planId(), "leader split cancelled");
            }
            return plan;
        }

        TeamRun run = new TeamRun(owner, clock(), true, team, leaderId, TeamAssignment.Workload.UNSUPPORTED);
        for (QueuedTeammateSlice slice : queued) {
            CompanionEntity worker = slice.target().body();
            for (Job job : slice.jobs()) {
                worker.executionCoordinator().queue().tagTeam(job.id(), team);
                JobKey key = new JobKey(slice.target().id(), job.id());
                TeamAssignment.AssignmentRef ref = new TeamAssignment.AssignmentRef(
                        UUID.randomUUID(), slice.target().id(), job.id());
                run.refs.put(key, ref);
                run.delegatedCalls.put(key, new DelegatedCall(job.tool(), job.args()));
                run.slicePlans.put(key, slice.planId());
                emitTeam(TeamLogEvents.assignment(
                        owner,
                        worker.getUUID(),
                        sessionOf(owner),
                        team,
                        "admitted",
                        ref.assignmentId(),
                        slice.target().id(),
                        job.id(),
                        "delegated:" + job.tool(),
                        "",
                        0,
                        0));
            }
        }
        teamRuns.put(owner, run);
        emitTeam(TeamLogEvents.objective(
                owner,
                leader.getUUID(),
                sessionOf(owner),
                team,
                "leader-split",
                "acquisition",
                split.workerSlices().size(),
                1 + queued.size()));

        List<PlanNode> leaderNodes = new ArrayList<>();
        for (LeaderPlanSplit.LeaderStep leaderStep : split.leaderSteps()) {
            QueuedStep from = origin.get(leaderStep.originIndex());
            QueuedStep updated = new QueuedStep(
                    from.tool(),
                    leaderStep.args(),
                    from.priority(),
                    from.guards(),
                    from.onUnmet(),
                    from.onFailure(),
                    from.maxAttempts(),
                    from.afterSteps(),
                    from.principal(),
                    from.creativeSensitive());
            leaderNodes.add(new PlanNode.Action(updated));
        }
        if (leaderNodes.isEmpty()) {
            teamDispatch.cancel(owner);
            teamRuns.remove(owner);
            for (QueuedTeammateSlice slice : queued) {
                slice.target().body().executionCoordinator().cancelPlan(slice.planId(), "leader split cancelled");
            }
            return plan;
        }
        return new PlanDefinition(leaderNodes);
    }

    /**
     * The owner's actual leader tells one named teammate, or every in-earshot same-owner teammate, to follow it. The
     * order runs through the target's ordinary follow tool with the owner's authority, and a refusal names the missing
     * companion, hearing or authority without changing any task.
     */
    public ToolResult orderFollow(CompanionEntity sender, String targetName, String message) {
        if (sender == null || sender.ownerUuid() == null) {
            return ToolResult.error("that companion has no owner");
        }
        UUID owner = sender.ownerUuid();
        CompanionId leader = sender.companionId().orElse(null);
        if (!isLiveBody(sender, leader)) {
            return ToolResult.error("the ordering companion is not available");
        }
        CompanionRoster roster = runtime.companions().roster().roster();
        if (!leader.equals(roster.primaryId(owner).orElse(null))) {
            return ToolResult.error("only the owner's leader can tell teammates to follow it");
        }
        int hearing = runtime.config().chat.hearingRadius;
        List<CompanionEntity> targets = new ArrayList<>();
        String named = targetName == null ? "" : targetName.strip();
        if (named.isEmpty()) {
            for (CompanionEntity sibling : runtime.companions().all()) {
                CompanionId siblingId = sibling.companionId().orElse(null);
                if (sibling == sender
                        || !owner.equals(sibling.ownerUuid())
                        || !isLiveBody(sibling, siblingId)
                        || !CompanionSpeaker.canHearTeammate(sender, sibling, hearing)) {
                    continue;
                }
                targets.add(sibling);
            }
            if (targets.isEmpty()) {
                return ToolResult.error("no teammate is in earshot");
            }
        } else {
            CompanionRoster.Entry entry = roster.findByName(owner, named).orElse(null);
            if (entry == null) {
                return ToolResult.error("no companion of the owner is called " + safeName(named));
            }
            if (entry.id().equals(leader)) {
                return ToolResult.error("that is the leader; pick a teammate");
            }
            CompanionEntity body = runtime.companions().findById(entry.id()).orElse(null);
            if (body == null || !CompanionSpeaker.canHearTeammate(sender, body, hearing)) {
                return ToolResult.error(entry.name() + " is out of earshot");
            }
            targets.add(body);
        }
        String spoken = message == null ? "" : message.strip();
        if (dev.friendai.agent.coordination.TeammateText.length(spoken) > BrainEvent.TeammateSaid.MAX_TEXT) {
            return ToolResult.error("keep the spoken order under " + BrainEvent.TeammateSaid.MAX_TEXT + " characters");
        }
        String leaderName = roster.entry(leader)
                .map(CompanionRoster.Entry::name)
                .filter(value -> !value.isBlank())
                .orElse(nameOf(leader));
        JsonObject args = new JsonObject();
        args.addProperty("name", "leader");
        ToolCall call = new ToolCall("lead-follow-" + UUID.randomUUID(), "follow_player", args, args.toString(), null);
        int ordered = 0;
        for (CompanionEntity target : targets) {
            ToolResult result = runtime.sessions().runOwnerOrder(target, call, nameOf(leader));
            if (result.error()) {
                continue;
            }
            ordered++;
            if (!spoken.isEmpty()) {
                CompanionSpeaker.teammateLine(sender, target, spoken, hearing);
            }
        }
        if (ordered == 0) {
            return ToolResult.error("no teammate could start following you");
        }
        return ToolResult.ok(
                ordered == 1
                        ? targets.getFirst().getName().getString() + " will follow you"
                        : ordered + " teammates will follow you");
    }

    /**
     * The leader hands one plannable task to one live sibling. The inner call runs through the target's own tool
     * registry and queue with the owner as principal; the returned job is grouped into the owner's in-memory team plan.
     * A refused call changes nothing.
     */
    public ToolResult assignTask(
            CompanionEntity sender, String targetName, String tool, String argumentsJson, String message) {
        if (sender == null || sender.ownerUuid() == null) {
            return ToolResult.error("that companion has no owner");
        }
        UUID owner = sender.ownerUuid();
        CompanionId leader = sender.companionId().orElse(null);
        if (!isLiveBody(sender, leader)) {
            return ToolResult.error("the assigning companion is not available");
        }
        CompanionRoster roster = runtime.companions().roster().roster();
        if (!leader.equals(roster.primaryId(owner).orElse(null))) {
            return ToolResult.error("only the owner's leader can assign work to a teammate");
        }
        CompanionRoster.Entry target = roster.findByName(owner, targetName).orElse(null);
        if (target == null) {
            return ToolResult.error("no companion of the owner is called " + safeName(targetName));
        }
        if (target.id().equals(leader)) {
            return ToolResult.error("assigning work to yourself is a direct order; call the tool yourself");
        }
        CompanionEntity worker = runtime.companions().findById(target.id()).orElse(null);
        if (worker == null || !worker.isAlive() || worker.isRemoved()) {
            return ToolResult.error(target.name() + " is not here right now");
        }
        if (worker.level() != sender.level()) {
            return ToolResult.error(target.name() + " is in another dimension right now");
        }
        int hearing = runtime.config().chat.hearingRadius;
        String spokenOrder = message == null ? "" : message.strip();
        if (dev.friendai.agent.coordination.TeammateText.length(spokenOrder) > BrainEvent.TeammateSaid.MAX_TEXT) {
            return ToolResult.error(
                    "keep the spoken assignment under " + BrainEvent.TeammateSaid.MAX_TEXT + " characters");
        }
        String name = tool == null ? "" : tool.strip();
        if (!runtime.sessions().assignableTool(name)) {
            return ToolResult.error(
                    "that tool does not start queued work; use a task tool such as go_to or mine_blocks");
        }
        JsonObject args;
        try {
            JsonElement parsed =
                    JsonParser.parseString(argumentsJson == null || argumentsJson.isBlank() ? "{}" : argumentsJson);
            if (!parsed.isJsonObject()) {
                return ToolResult.error("arguments must be a JSON object");
            }
            args = parsed.getAsJsonObject();
        } catch (RuntimeException malformed) {
            return ToolResult.error("arguments must be a JSON object");
        }
        AssignmentReadiness.Result readiness = readiness(worker, name, args);
        if (!readiness.isReady()) {
            if (readiness.status() == AssignmentReadiness.Status.BUSY) {
                // The leader's assignment is owner-authorized work: it preempts an autonomous free-time plan or
                // shift first, and only names what still blocks the worker after that.
                preemptAutonomousWork(worker, owner);
                readiness = readiness(worker, name, args);
            }
        }
        if (!readiness.isReady()) {
            if (readiness.status() == AssignmentReadiness.Status.BUSY) {
                return ToolResult.error(
                        target.name() + " is busy with " + blockingWork(worker) + "; retry after it finishes");
            }
            String prefix = switch (readiness.status()) {
                case MISSING_PREREQUISITE -> "is not ready for that work: ";
                case BUSY -> "is busy: ";
                case REFUSED, READY -> "cannot take that work: ";
            };
            return ToolResult.error(target.name() + " " + prefix + readiness.reason());
        }
        TeamRun run = teamRuns.get(owner);
        if (run != null && !run.delegated) {
            return ToolResult.error("the crew is already working on an order");
        }
        boolean created = false;
        if (run == null) {
            run = new TeamRun(owner, clock(), true, teamToken(), leader, TeamAssignment.Workload.TREE_FELLING);
            teamRuns.put(owner, run);
            created = true;
        }
        Set<Long> before = new HashSet<>();
        for (Job job : worker.executionCoordinator().queue().jobs()) {
            before.add(job.id());
        }
        // The worker's job is admitted now but must not activate until its order line was spoken and its
        // AssignmentGiven turn was posted; release clears the hold so the next coordinator tick may start it.
        worker.executionCoordinator().beginAnnouncement();
        try {
            ToolCall call = new ToolCall("team-" + java.util.UUID.randomUUID(), name, args, args.toString(), null);
            ToolResult result =
                    runtime.sessions().runTool(worker, call, new Caller(owner, playerName(owner), AccessLevel.OWNER));
            if (result.error()) {
                if (created && run.refs.isEmpty()) {
                    teamDispatch.cancel(owner);
                    teamRuns.remove(owner);
                }
                return result;
            }
            Job job = newJob(worker, before, name);
            if (job == null) {
                if (created && run.refs.isEmpty()) {
                    teamDispatch.cancel(owner);
                    teamRuns.remove(owner);
                }
                return ToolResult.error("that tool did not queue a job");
            }
            // A task which failed admission was never admitted as team work.
            if (JobQueue.terminal(job)) {
                if (created) {
                    teamDispatch.cancel(owner);
                    teamRuns.remove(owner);
                }
                return ToolResult.error(job.result());
            }
            worker.executionCoordinator().queue().tagTeam(job.id(), run.team);
            JobKey assignedKey = new JobKey(target.id(), job.id());
            TeamAssignment.AssignmentRef assignedRef =
                    new TeamAssignment.AssignmentRef(UUID.randomUUID(), target.id(), job.id());
            run.refs.put(assignedKey, assignedRef);
            run.delegatedCalls.put(assignedKey, new DelegatedCall(name, args.deepCopy()));
            emitTeam(TeamLogEvents.assignment(
                    owner,
                    worker.getUUID(),
                    sessionOf(owner),
                    run.team,
                    "admitted",
                    assignedRef.assignmentId(),
                    target.id(),
                    job.id(),
                    "delegated:" + name,
                    "",
                    0,
                    0));
            run.types.put("", "");
            String summary = spokenOrder.isEmpty()
                    ? "a queued task"
                    : dev.friendai.agent.coordination.TeammateAddress.address(
                            runtime.sessions().redactor().apply(spokenOrder), target.name());
            if (!spokenOrder.isEmpty()) {
                CompanionSpeaker.teammateLine(sender, worker, summary, hearing);
            }
            expectAssignmentReply(target.id(), leader, job.id());
            runtime.sessions()
                    .post(owner, target.id(), new BrainEvent.AssignmentGiven(leader, nameOf(leader), summary));
            emitTeam(TeamLogEvents.assignment(
                    owner,
                    worker.getUUID(),
                    sessionOf(owner),
                    run.team,
                    "announced",
                    assignedRef.assignmentId(),
                    target.id(),
                    job.id(),
                    "delegated:" + name,
                    "",
                    0,
                    0));
            return ToolResult.ok("assigned " + name + " to " + target.name());
        } finally {
            worker.executionCoordinator().releaseAnnouncement();
        }
    }

    /**
     * A worker whose assignment turn produced no model-authored line stays silent: its facts remain in the team log
     * and the job state, and no fixed acknowledgement is substituted for the model's own words.
     */
    public void assignmentReplyMissing(CompanionEntity worker, BrainEvent.AssignmentGiven assignment) {
        if (worker == null || assignment == null || worker.ownerUuid() == null) return;
        PendingAssignmentReply pending =
                worker.companionId().map(pendingAssignmentReplies::remove).orElse(null);
        AssignmentReplyStatus status =
                pending == null ? AssignmentReplyStatus.ACTIVE : assignmentReplyStatus(worker, pending.jobId());
        if (pending != null) {
            emitTeam(TeamLogEvents.assignment(
                    worker.ownerUuid(),
                    worker.getUUID(),
                    sessionOf(worker.ownerUuid()),
                    "unknown",
                    "reply_missing",
                    null,
                    worker.companionId().orElse(null),
                    pending.jobId(),
                    "",
                    "no model acknowledgement; job " + status.name().toLowerCase(java.util.Locale.ROOT),
                    0,
                    0));
        }
    }

    /** The authoritative state of the job a worker is about to acknowledge. */
    private AssignmentReplyStatus assignmentReplyStatus(CompanionEntity worker, long jobId) {
        if (worker == null || jobId <= 0) return AssignmentReplyStatus.ACTIVE;
        Job job = worker.executionCoordinator().queue().job(jobId).orElse(null);
        if (job == null) return AssignmentReplyStatus.UNKNOWN;
        return switch (job.state()) {
            case PENDING, RUNNING -> AssignmentReplyStatus.ACTIVE;
            case DONE -> AssignmentReplyStatus.COMPLETED;
            case CANCELLED -> AssignmentReplyStatus.CANCELLED;
            case FAILED, SKIPPED -> AssignmentReplyStatus.FAILED;
        };
    }

    /** A bounded, model-facing view of the owner's crew and the active or most recent team plan. */
    public String teamStatus(UUID owner) {
        StringBuilder text = new StringBuilder("Crew:");
        CompanionRoster roster = runtime.companions().roster().roster();
        CompanionId leader = roster.primaryId(owner).orElse(null);
        int rows = 0;
        for (CompanionRoster.Entry entry : roster.all()) {
            if (!entry.owner().equals(owner) || entry.state() == CompanionRoster.State.RETIRED) {
                continue;
            }
            if (rows++ == MAX_STATUS_ROWS) {
                text.append("\n- more companions not shown");
                break;
            }
            CompanionEntity body = runtime.companions().findById(entry.id()).orElse(null);
            String state = body == null
                    ? "away"
                    : body.executionCoordinator().paused()
                            ? "paused"
                            : body.executionCoordinator().hasWork() ? "working" : "idle";
            text.append("\n- ")
                    .append(entry.name())
                    .append(entry.id().equals(leader) ? " (leader)" : "")
                    .append(": ")
                    .append(state);
        }
        TeamRun run = teamRuns.get(owner);
        if (run == null) {
            List<PersistedTeamJob> saved = persistedTeamJobs(owner);
            if (!saved.isEmpty()) {
                text.append("\nSaved team plan:");
                for (PersistedTeamJob row : saved) {
                    text.append("\n- ")
                            .append(nameOf(row.worker()))
                            .append(": ")
                            .append(row.job().tool())
                            .append(" job #")
                            .append(row.job().id())
                            .append(' ')
                            .append(row.job().state().name().toLowerCase(java.util.Locale.ROOT));
                }
                return text.toString();
            }
            TeamResult last = lastTeamResults.get(owner);
            if (last == null) {
                return text.append("\nNo active team plan.").toString();
            }
            text.append("\nLast team plan: ").append(last.report().complete() ? "finished." : "some work remains.");
            appendOutcomes(text, last.outcomes(), MAX_STATUS_ROWS);
            return text.toString();
        }
        text.append(run.delegated ? "\nTeam plan (delegated): " : "\nTeam plan (crew order): ")
                .append(run.refs.size())
                .append(" running, ")
                .append(run.outcomes.stream()
                        .map(TeamAssignment.Outcome::ref)
                        .distinct()
                        .count())
                .append(" settled.");
        rows = 0;
        for (JobKey key : run.refs.keySet()) {
            if (rows++ == MAX_STATUS_ROWS) {
                return text.append("\n- more assignments not shown").toString();
            }
            text.append("\n- ")
                    .append(nameOf(key.worker()))
                    .append(": job #")
                    .append(key.jobId())
                    .append(" running");
        }
        appendOutcomes(text, run.outcomes, MAX_STATUS_ROWS - rows);
        return text.toString();
    }

    /**
     * Bounded reminder facts for blocked or unfinished assignments in the owner's active or most recent team plan,
     * so a goal reminder can name the teammate and item that still hold the goal open.
     */
    public List<String> teamBlockers(UUID owner) {
        if (owner == null) return List.of();
        List<String> lines = new ArrayList<>();
        for (TeamAssignment.Outcome outcome : teamOutcomes(owner)) {
            if (lines.size() >= MAX_STATUS_ROWS) break;
            String line = TeamAssignment.blockerLine(nameOf(outcome.ref().worker()), outcome);
            if (!line.isBlank()) {
                lines.add(line);
            }
        }
        return lines;
    }

    private void appendOutcomes(StringBuilder text, List<TeamAssignment.Outcome> outcomes, int limit) {
        for (TeamAssignment.Outcome outcome : outcomes) {
            if (limit-- <= 0) {
                text.append("\n- more results not shown");
                break;
            }
            text.append("\n- ").append(nameOf(outcome.ref().worker())).append(": ");
            if (outcome.evidence() == null) {
                text.append(outcome.blocked() ? "could not finish" : "finished");
            } else {
                text.append(outcome.verified())
                        .append('/')
                        .append(outcome.requested())
                        .append(' ')
                        .append(outcome.itemId())
                        .append(' ')
                        .append(outcome.evidence().label());
                if (outcome.blocked()) text.append(" (blocked)");
            }
            if (!outcome.blocker().isBlank()) text.append(" — ").append(outcome.blocker());
        }
    }

    /**
     * A leader's own stop, or a crew stop, closes the in-memory plan and cancels only the jobs it created. Returns
     * whether a plan was there; the caller owns the player-facing line.
     */
    public boolean stopTeamAssignments(UUID owner) {
        if (owner == null) {
            return false;
        }
        // A stopped run no longer re-asks, so its place in the shared rotation must not outlive it.
        teamDispatch.cancel(owner);
        boolean stopped = stopSharedObjective(owner);
        TeamRun run = teamRuns.remove(owner);
        if (run != null) {
            run.pending.clear();
            for (Map.Entry<JobKey, TeamAssignment.AssignmentRef> entry : run.refs.entrySet()) {
                CompanionEntity worker =
                        runtime.companions().findById(entry.getKey().worker()).orElse(null);
                if (worker != null) {
                    worker.executionCoordinator().cancelJob(entry.getKey().jobId(), Job.TEAM_STOPPED);
                    stopped = true;
                }
            }
        }
        // A reload has no in-memory run: the team token on the jobs is what still identifies the plan's work.
        for (CompanionEntity body : runtime.companions().all()) {
            if (!owner.equals(body.ownerUuid())) {
                continue;
            }
            for (Job job : body.executionCoordinator().queue().jobs()) {
                if (!job.team().isBlank() && owner.equals(job.principal()) && !JobQueue.terminal(job)) {
                    body.executionCoordinator().cancelJob(job.id(), Job.TEAM_STOPPED);
                    stopped = true;
                }
            }
        }
        return stopped;
    }

    /** Records the one reply a worker owes for an assignment; it expires if the worker never answers. */
    private void expectAssignmentReply(CompanionId worker, CompanionId leader, long jobId) {
        if (worker == null || leader == null) return;
        long now = clock();
        pendingAssignmentReplies.values().removeIf(reply -> reply.expiresAtTick() <= now);
        pendingAssignmentReplies.put(
                worker, new PendingAssignmentReply(leader, jobId, now + TEAM_MESSAGE_WINDOW_TICKS, false));
    }

    /** The pending reply this worker owes the assigning leader, without consuming it before delivery. */
    private PendingAssignmentReply assignmentReplyFor(CompanionId worker, CompanionId target) {
        PendingAssignmentReply pending = pendingAssignmentReplies.get(worker);
        if (pending == null) return null;
        if (pending.expiresAtTick() <= clock()) {
            pendingAssignmentReplies.remove(worker);
            return null;
        }
        return pending.leader().equals(target) ? pending : null;
    }

    /** Consumes the worker's one assignment reply when it answers the assigning leader, not for wider chatter. */
    private boolean consumeAssignmentReply(CompanionId worker, CompanionId target) {
        PendingAssignmentReply pending = pendingAssignmentReplies.get(worker);
        if (pending == null) return false;
        if (pending.expiresAtTick() <= clock()) {
            pendingAssignmentReplies.remove(worker);
            return false;
        }
        if (!pending.leader().equals(target)) return false;
        pendingAssignmentReplies.remove(worker);
        return true;
    }

    private boolean allowTeamMessage(UUID owner) {
        long now = clock();
        MessageWindow window = teamMessageWindows.get(owner);
        if (window == null || now - window.startedTick() >= TEAM_MESSAGE_WINDOW_TICKS) {
            window = new MessageWindow(now, 0);
        }
        if (window.used() >= TEAM_MESSAGES_PER_WINDOW) {
            teamMessageWindows.put(owner, window);
            return false;
        }
        teamMessageWindows.put(owner, new MessageWindow(window.startedTick(), window.used() + 1));
        return true;
    }

    /** Gives back the slot charged by {@link #allowTeamMessage} when the teammate exchange itself refuses the line. */
    private void refundTeamMessage(UUID owner) {
        MessageWindow window = teamMessageWindows.get(owner);
        if (window == null || window.used() <= 0) return;
        teamMessageWindows.put(owner, new MessageWindow(window.startedTick(), window.used() - 1));
    }

    /** A loaded body's non-terminal team-tagged jobs, for a plan that outlived the in-memory run. */
    private List<PersistedTeamJob> persistedTeamJobs(UUID owner) {
        List<PersistedTeamJob> rows = new ArrayList<>();
        for (CompanionEntity body : runtime.companions().all()) {
            if (!owner.equals(body.ownerUuid())) {
                continue;
            }
            CompanionId id = body.companionId().orElse(null);
            if (id == null) {
                continue;
            }
            for (Job job : body.executionCoordinator().queue().jobs()) {
                if (!job.team().isBlank() && owner.equals(job.principal()) && !JobQueue.terminal(job)) {
                    rows.add(new PersistedTeamJob(id, job));
                    if (rows.size() >= MAX_STATUS_ROWS) {
                        return rows;
                    }
                }
            }
        }
        return rows;
    }

    private static String teamToken() {
        return java.util.UUID.randomUUID().toString();
    }

    private String nameOf(CompanionId id) {
        if (id == null) {
            return "a companion";
        }
        return runtime.companions()
                .roster()
                .roster()
                .entry(id)
                .map(CompanionRoster.Entry::name)
                .orElse(id.value().toString());
    }

    /** Evaluates the target's readiness before any job is queued, so a refusal changes neither queue nor bag. */
    private static AssignmentReadiness.Result readiness(CompanionEntity worker, String tool, JsonObject args) {
        ExecutionCoordinator runner = worker.executionCoordinator();
        boolean requiresTool = false;
        boolean hasTool = true;
        if ("mine_blocks".equals(tool) && args != null) {
            boolean requireToolArg = !args.has("require_tool")
                    || args.get("require_tool").isJsonNull()
                    || args.get("require_tool").getAsBoolean();
            String blockId = args.has("block") && args.get("block").isJsonPrimitive()
                    ? args.get("block").getAsString()
                    : "";
            net.minecraft.resources.Identifier id = net.minecraft.resources.Identifier.tryParse(blockId);
            if (requireToolArg && id != null && BuiltInRegistries.BLOCK.containsKey(id)) {
                var state = BuiltInRegistries.BLOCK.getValue(id).defaultBlockState();
                requiresTool = state.requiresCorrectToolForDrops();
                hasTool = !requiresTool
                        || dev.friendai.world.block.MiningToolView.currentToolFor(worker, state)
                                .isPresent();
            }
        }
        boolean needsSpace = "obtain_item".equals(tool) || "obtain_items".equals(tool) || "craft_item".equals(tool);
        boolean hasSpace = !needsSpace || hasRoom(worker);
        return AssignmentReadiness.evaluate(new AssignmentReadiness.Facts(
                worker.isAlive() && !worker.isRemoved(),
                runner.stoppedByOrder(),
                runner.paused() || runner.suspended(),
                !runner.holdReason().isEmpty(),
                runner.hasWork(),
                requiresTool,
                hasTool,
                needsSpace,
                hasSpace));
    }

    private static boolean hasRoom(CompanionEntity worker) {
        var bag = worker.inventory();
        for (int slot = 0; slot < bag.getContainerSize(); slot++) {
            if (bag.getItem(slot).isEmpty()) return true;
        }
        return worker.getMainHandItem().isEmpty();
    }

    private static String safeName(String name) {
        return name == null || name.isBlank() ? "?" : name.strip();
    }

    /** A task tool that queued one new job in this call; never a settled row from before it. */
    private static Job newJob(CompanionEntity worker, Set<Long> before, String tool) {
        for (Job job : worker.executionCoordinator().queue().jobs()) {
            if (!before.contains(job.id()) && tool.equals(job.tool())) {
                return job;
            }
        }
        return null;
    }

    /** Whether a live team run still has targets waiting for a free worker and no wave is being dispatched. */
    public boolean hasOutstandingTeamWave(UUID owner) {
        if (owner == null) return false;
        TeamRun run = teamRuns.get(owner);
        return run != null && !run.unassignedTargets.isEmpty() && run.pending.isEmpty();
    }

    /**
     * Issues an outstanding wave immediately instead of waiting for the team tick's one-second wave interval. The
     * existing bounded dispatch queue still enforces the shared per-tick allowance and activation checks.
     */
    public boolean pumpTeamWave(UUID owner) {
        if (owner == null) return false;
        TeamRun run = teamRuns.get(owner);
        if (run == null || run.unassignedTargets.isEmpty() || !run.pending.isEmpty()) return false;
        issueNextWave(run, clock());
        return true;
    }

    /** One shared per-tick admission call per pending owner; each granted assignment starts on its worker's queue. */
    /**
     * Whether a second handoff leg may still take the body: an owner stop, pause, hold or newer direct work between
     * legs refuses the continuation instead of releasing the stop or replacing the newer order.
     */
    private static boolean continuationAllowed(CompanionEntity body) {
        if (body == null || !body.isAlive() || body.isRemoved()) return false;
        var runner = body.executionCoordinator();
        if (runner.stoppedByOrder()
                || runner.paused()
                || runner.suspended()
                || !runner.holdReason().isEmpty()) {
            return false;
        }
        return runner.current().isEmpty() || runner.currentIsDefaultActivity();
    }

    private static boolean bothContinuationsAllowed(CompanionEntity first, CompanionEntity second) {
        return continuationAllowed(first) && continuationAllowed(second);
    }

    /** Whether the body is still inside one of the physical handoff tasks rather than idle follow or other work. */
    private static boolean inHandoffTask(CompanionEntity body) {
        return body.executionCoordinator()
                .current()
                .map(task -> {
                    String type = task.type();
                    return "handoff_throw".equals(type)
                            || "handoff_receive".equals(type)
                            || "handoff_collect".equals(type)
                            || "handoff_give_owner".equals(type);
                })
                .orElse(false);
    }

    /** Gives blocked autonomous branches a bounded chance to pick up a sibling that became available. */
    private void retryAutonomousObjectives(long tick) {
        if (sharedObjectives.isEmpty()) return;
        long bucket = tick / 20L;
        if (bucket == autonomousObjectiveRetryBucket) return;
        autonomousObjectiveRetryBucket = bucket;
        for (UUID owner : new ArrayList<>(sharedObjectives.keySet())) {
            ObjectiveRun run = sharedObjectives.get(owner);
            if (run == null) continue;
            // Retry autonomous objectives on their cadence, and any objective whose branch was parked only because
            // its named worker was busy: freeing that body should resume the outstanding work without a new order.
            boolean waitingForWorker = run.board.branches().stream()
                    .anyMatch(branch -> branch.state() == dev.friendai.agent.coordination.TeamObjective.State.BLOCKED
                            && OBJECTIVE_WORKER_UNAVAILABLE.equals(branch.blocker()));
            if (run.autonomous || waitingForWorker) dispatchObjective(owner);
        }
    }

    /** Drives the second direction of each accepted two-way swap after the first receipt is verified. */
    private void tickSwaps(long tick) {
        if (swaps.isEmpty()) return;
        for (Map.Entry<CompanionId, SwapRun> entry : new ArrayList<>(swaps.entrySet())) {
            SwapRun swap = entry.getValue();
            CompanionEntity first = runtime.companions().findById(swap.firstId).orElse(null);
            CompanionEntity second =
                    runtime.companions().findById(swap.secondId).orElse(null);
            if (first == null || second == null || !first.isAlive() || !second.isAlive()) {
                if (swap.phaseTwoRun().pending()) swap.phaseTwoRun().abandon("a swapping companion is no longer there");
                emitTeam(TeamLogEvents.handoff(
                        swap.owner,
                        first == null ? null : first.getUUID(),
                        second == null ? null : second.getUUID(),
                        sessionOf(swap.owner),
                        "",
                        "swap_failed",
                        swap.firstRun.item() + " for " + swap.secondRun.item(),
                        swap.firstRun.count() + swap.secondRun.count(),
                        "a swapping companion is no longer there"));
                swaps.remove(entry.getKey());
                continue;
            }
            if (swap.phase == 1) {
                HandoffRun phaseOne = swap.phaseOneRun();
                HandoffRun phaseTwo = swap.phaseTwoRun();
                if (phaseOne.abandoned()) {
                    emitSwapOutcome(swap, first, second, "swap_failed", phaseOne.reason());
                    swaps.remove(entry.getKey());
                    continue;
                }
                if (!phaseOne.settled()) continue;
                if (!phaseOne.fullyReceived()) {
                    if (phaseTwo.pending()) phaseTwo.abandon("the first swap direction was not received");
                    emitSwapOutcome(swap, first, second, "swap_partial", "the first swap direction was not received");
                    swaps.remove(entry.getKey());
                    continue;
                }
                CompanionEntity giverOne =
                        runtime.companions().findById(swap.phaseOneGiverId).orElse(null);
                CompanionEntity receiverOne =
                        runtime.companions().findById(swap.phaseOneReceiverId).orElse(null);
                if (inHandoffTask(giverOne) || inHandoffTask(receiverOne)) continue;
                CompanionEntity giverTwo =
                        runtime.companions().findById(swap.phaseTwoGiverId).orElse(null);
                CompanionEntity receiverTwo =
                        runtime.companions().findById(swap.phaseTwoReceiverId).orElse(null);
                if (giverTwo == null || receiverTwo == null) {
                    phaseTwo.abandon("a swapping companion is no longer there");
                    emitSwapOutcome(swap, first, second, "swap_failed", phaseTwo.reason());
                    swaps.remove(entry.getKey());
                    continue;
                }
                Map<String, Integer> secondHeld = new LinkedHashMap<>();
                Map<String, Integer> secondReserved = new LinkedHashMap<>();
                for (HandoffEntry line : phaseTwo.entries()) {
                    secondHeld.put(line.item(), HandoffEntries.held(giverTwo, line.item()));
                    secondReserved.put(line.item(), reservedForTransfer(giverTwo, line.item()));
                }
                String refusal = HandoffBundle.stockRefusal(phaseTwo.entries(), secondHeld, secondReserved);
                if (refusal == null && !HandoffValidation.hasRoom(receiverTwo, giverTwo, phaseTwo.entries())) {
                    refusal = "the receiving companion has no room for the exact handoff";
                }
                if (refusal != null) {
                    phaseTwo.abandon(refusal);
                    emitSwapOutcome(swap, first, second, "swap_failed", refusal);
                    swaps.remove(entry.getKey());
                    continue;
                }
                if (!bothContinuationsAllowed(giverTwo, receiverTwo)) {
                    phaseTwo.abandon("the owner stopped or gave newer work before the second swap direction");
                    emitSwapOutcome(swap, first, second, "swap_partial", phaseTwo.reason());
                    swaps.remove(entry.getKey());
                    continue;
                }
                swap.phase = 2;
                startHandoff(giverTwo, receiverTwo, phaseTwo);
                continue;
            }
            HandoffRun phaseTwo = swap.phaseTwoRun();
            if (phaseTwo.abandoned()) {
                emitSwapOutcome(swap, first, second, "swap_failed", phaseTwo.reason());
                swaps.remove(entry.getKey());
                continue;
            }
            if (phaseTwo.settled()) {
                emitSwapOutcome(
                        swap,
                        first,
                        second,
                        phaseTwo.fullyReceived() ? "swap_completed" : "swap_partial",
                        phaseTwo.fullyReceived() ? "" : "the second swap direction was not fully received");
                swaps.remove(entry.getKey());
            }
        }
    }

    private void emitSwapOutcome(
            SwapRun swap, CompanionEntity first, CompanionEntity second, String phase, String reason) {
        emitTeam(TeamLogEvents.handoff(
                swap.owner,
                first.getUUID(),
                second.getUUID(),
                sessionOf(swap.owner),
                "",
                phase,
                swap.firstRun.item() + " for " + swap.secondRun.item(),
                swap.firstRun.count() + swap.secondRun.count(),
                reason == null ? "" : reason));
    }

    /** Drives relay phase transitions from the verified receipt to the destination delivery. */
    private void tickRelays(long tick) {
        if (relays.isEmpty()) return;
        for (Map.Entry<CompanionId, RelayRun> entry : new ArrayList<>(relays.entrySet())) {
            RelayRun run = entry.getValue();
            HandoffRelay relay = run.relay;
            CompanionEntity courier =
                    runtime.companions().findById(run.courierId).orElse(null);
            if (courier == null || !courier.isAlive() || courier.isRemoved()) {
                relay.markFailed("the courier is no longer there");
                emitRelayOutcome(run, "relay_failed", relay.reason());
                relays.remove(entry.getKey());
                continue;
            }
            if (run.phase == 1) {
                if (run.receiveRun.abandoned()) {
                    relay.markFailed(run.receiveRun.reason());
                    emitRelayOutcome(run, "relay_failed", relay.reason());
                    relays.remove(entry.getKey());
                    continue;
                }
                if (!run.receiveRun.settled()) continue;
                List<HandoffRelay.ReceiptLine> lines = new ArrayList<>();
                for (HandoffRun.Receipt receipt : run.receiveRun.receipts()) {
                    lines.add(new HandoffRelay.ReceiptLine(receipt.item(), receipt.received()));
                }
                if (!relay.onReceipt(lines)) {
                    emitRelayOutcome(run, "relay_failed", relay.reason());
                    relays.remove(entry.getKey());
                    continue;
                }
                run.phase = 2;
                emitRelayOutcome(run, "relay_received", "");
                continue;
            }
            if (run.phase == 2) {
                if (inHandoffTask(courier)) continue;
                List<HandoffEntry> deliver = relay.deliverableEntries();
                Map<String, Integer> held = new LinkedHashMap<>();
                Map<String, Integer> reserved = new LinkedHashMap<>();
                for (HandoffEntry line : deliver) {
                    held.put(line.item(), HandoffEntries.held(courier, line.item()));
                    reserved.put(line.item(), reservedForTransfer(courier, line.item()));
                }
                String stock = HandoffBundle.stockRefusal(deliver, held, reserved);
                if (stock != null) {
                    relay.markFailed("the courier no longer has the relayed items: " + stock);
                    emitRelayOutcome(run, "relay_failed", relay.reason());
                    relays.remove(entry.getKey());
                    continue;
                }
                if (relay.destinationIsOwner()) {
                    var ownerPlayer = runtime.server().getPlayerList().getPlayer(relay.owner());
                    if (ownerPlayer == null || ownerPlayer.level() != courier.level()) {
                        relay.markFailed("the owner is not available in this dimension");
                        emitRelayOutcome(run, "relay_failed", relay.reason());
                        relays.remove(entry.getKey());
                        continue;
                    }
                    if (!continuationAllowed(courier)) {
                        relay.markFailed("the owner stopped or gave newer work before the relay delivery");
                        emitRelayOutcome(run, "relay_failed", relay.reason());
                        relays.remove(entry.getKey());
                        continue;
                    }
                    run.phase = 3;
                    run.ownerDeliveryStarted = true;
                    run.ownerDeliveryTask = new HandoffGiveOwnerTask(deliver);
                    courier.executionCoordinator()
                            .start(
                                    run.ownerDeliveryTask,
                                    "handoff_give_owner",
                                    new Caller(relay.owner(), "", AccessLevel.OWNER),
                                    true,
                                    ExecutionCoordinator.ORIGIN_COMMAND);
                    emitRelayOutcome(run, "relay_delivering", "owner");
                    continue;
                }
                CompanionEntity destination =
                        runtime.companions().findById(run.destinationId).orElse(null);
                if (destination == null
                        || !destination.isAlive()
                        || destination.isRemoved()
                        || destination.level() != courier.level()) {
                    relay.markFailed("the destination companion is no longer there");
                    emitRelayOutcome(run, "relay_failed", relay.reason());
                    relays.remove(entry.getKey());
                    continue;
                }
                if (!canShareNow(destination)) preemptAutonomousWork(destination, relay.owner());
                if (!canShareNow(destination) || inHandoffTask(destination)) {
                    relay.markFailed("the destination is busy with " + blockingWork(destination));
                    emitRelayOutcome(run, "relay_failed", relay.reason());
                    relays.remove(entry.getKey());
                    continue;
                }
                if (!HandoffValidation.hasRoom(destination, courier, deliver)) {
                    relay.markFailed("the destination companion has no room for the relayed items");
                    emitRelayOutcome(run, "relay_failed", relay.reason());
                    relays.remove(entry.getKey());
                    continue;
                }
                if (!bothContinuationsAllowed(courier, destination)) {
                    relay.markFailed("the owner stopped or gave newer work before the relay delivery");
                    emitRelayOutcome(run, "relay_failed", relay.reason());
                    relays.remove(entry.getKey());
                    continue;
                }
                run.deliverRun =
                        HandoffRun.forTeammates(relay.owner(), deliver, courier.getUUID(), destination.getUUID());
                run.phase = 3;
                startHandoff(courier, destination, run.deliverRun);
                emitRelayOutcome(run, "relay_delivering", destination.getName().getString());
                continue;
            }
            if (run.phase == 3) {
                if (run.ownerDeliveryStarted) {
                    boolean stillRunning = courier.executionCoordinator()
                            .current()
                            .map(task -> task.type().equals("handoff_give_owner"))
                            .orElse(false);
                    if (stillRunning) continue;
                    if (run.ownerThrown == null) {
                        var task = run.ownerDeliveryTask;
                        Map<String, Integer> thrown = task == null ? Map.of() : task.thrownReceipt();
                        if (thrown.isEmpty()) {
                            relay.markFailed("the owner delivery did not throw any item");
                            emitRelayOutcome(run, "relay_failed", relay.reason());
                            relays.remove(entry.getKey());
                            continue;
                        }
                        run.ownerThrown = Map.copyOf(thrown);
                        run.ownerDropIds = task.droppedIds();
                        run.ownerThrowSettledTick = tick;
                        emitRelayOutcome(run, "relay_thrown", "owner");
                        continue;
                    }
                    boolean allRequestedThrown = true;
                    for (HandoffEntry line : relay.deliverableEntries()) {
                        if (run.ownerThrown.getOrDefault(line.item(), 0) < line.count()) {
                            allRequestedThrown = false;
                            break;
                        }
                    }
                    if (!allRequestedThrown) {
                        relay.markFailed("the owner throw was partial: " + receiptText(run.ownerThrown));
                        emitRelayOutcome(run, "relay_failed", relay.reason());
                        relays.remove(entry.getKey());
                        continue;
                    }
                    boolean anyDropLeft = run.ownerDropIds.stream()
                            .map(id -> courier.level().getEntity(id))
                            .anyMatch(entity -> entity instanceof net.minecraft.world.entity.item.ItemEntity item
                                    && item.isAlive()
                                    && !item.isRemoved());
                    if (!anyDropLeft) {
                        if (relay.markDelivered()) emitRelayOutcome(run, "relay_delivered", "owner");
                        relays.remove(entry.getKey());
                        continue;
                    }
                    if (tick - run.ownerThrowSettledTick >= 100) {
                        relay.markFailed("the owner picked up only part of the throw; drops remain on the ground: "
                                + receiptText(run.ownerThrown));
                        emitRelayOutcome(run, "relay_partial", relay.reason());
                        relays.remove(entry.getKey());
                    }
                    continue;
                }
                if (run.deliverRun != null) {
                    if (!run.deliverRun.abandoned() && !run.deliverRun.settled()) continue;
                    if (run.deliverRun.settled() && run.deliverRun.fullyReceived()) {
                        if (relay.markDelivered()) emitRelayOutcome(run, "relay_delivered", "companion");
                    } else {
                        relay.markFailed(
                                run.deliverRun.abandoned()
                                        ? run.deliverRun.reason()
                                        : "the destination did not pick up every relayed item");
                        emitRelayOutcome(run, "relay_failed", relay.reason());
                    }
                    relays.remove(entry.getKey());
                }
            }
        }
    }

    private static String receiptText(Map<String, Integer> receipt) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Integer> line : receipt.entrySet()) {
            if (line.getValue() == null || line.getValue() <= 0) continue;
            if (!out.isEmpty()) out.append(", ");
            out.append(line.getValue()).append(' ').append(line.getKey());
        }
        return out.toString();
    }

    private void emitRelayOutcome(RelayRun run, String phase, String reason) {
        int count = 0;
        String item = "";
        if (run.ownerThrown != null && !run.ownerThrown.isEmpty()) {
            item = receiptText(run.ownerThrown);
            count = run.ownerThrown.values().stream()
                    .mapToInt(Integer::intValue)
                    .sum();
        } else if (run.relay.state() == HandoffRelay.State.DELIVERING
                || run.relay.state() == HandoffRelay.State.DELIVERED) {
            item = HandoffBundle.summary(run.relay.deliverableEntries());
            count = HandoffBundle.total(run.relay.deliverableEntries());
        } else {
            item = HandoffBundle.summary(run.relay.requested());
            count = HandoffBundle.total(run.relay.requested());
        }
        emitTeam(TeamLogEvents.handoff(
                run.relay.owner(),
                null,
                null,
                sessionOf(run.relay.owner()),
                "",
                phase,
                item,
                count,
                reason == null ? "" : reason));
    }

    public void tickTeams() {
        restorePendingObjectives();
        renewObjectiveReservations();
        long tick = clock();
        pruneRecentHandoffs(tick);
        tickSwaps(tick);
        tickRelays(tick);
        tickObjectiveHandoffs();
        retryAutonomousObjectives(tick);
        if (teamRuns.isEmpty()) {
            return;
        }
        List<UUID> finished = new ArrayList<>();
        for (TeamRun run : teamRuns.values()) {
            if (!run.unassignedTargets.isEmpty() && run.pending.isEmpty() && tick - run.lastWaveTick >= 20) {
                issueNextWave(run, tick);
            }
            if (!run.pending.isEmpty()) {
                int grant = teamDispatch.admit(run.owner, run.pending.size(), tick);
                for (int i = 0; i < grant && !run.pending.isEmpty(); i++) {
                    enqueue(run, run.pending.removeFirst());
                }
            }
            if (!run.pending.isEmpty() && tick - run.startedTick >= TEAM_PENDING_TICKS) {
                run.blockedWithoutJob += run.pending.size();
                run.pending.clear();
                // The owner will not ask again for this batch: release its place so the next owner is served.
                teamDispatch.cancel(run.owner);
            }
            if (!run.refs.isEmpty() && tick - run.startedTick >= TEAM_RUN_TICKS) {
                List<Map.Entry<JobKey, TeamAssignment.AssignmentRef>> expired = new ArrayList<>(run.refs.entrySet());
                run.refs.clear();
                for (Map.Entry<JobKey, TeamAssignment.AssignmentRef> entry : expired) {
                    TeamAssignment.AssignmentRef ref = entry.getValue();
                    TeamAssignment.WorkTarget target = run.targets.remove(entry.getKey());
                    String item = target == null ? "" : run.types.getOrDefault(target.key(), "");
                    int requested =
                            target == null ? 0 : Math.max(1, target.footprint().size());
                    CompanionEntity worker =
                            runtime.companions().findById(ref.worker()).orElse(null);
                    if (worker != null) {
                        // Targeted cancellation only: unrelated jobs on the same body keep running.
                        worker.executionCoordinator().cancelJob(ref.localJobId(), Job.TEAM_STOPPED);
                    }
                    run.outcomes.add(new TeamAssignment.Outcome(
                            ref, item, requested, 0, true, null, "team run time limit reached"));
                }
                run.slicePlans.clear();
                run.recovering.clear();
            }
            if (run.pending.isEmpty() && run.refs.isEmpty()) {
                finished.add(run.owner);
            }
        }
        for (UUID owner : finished) {
            TeamRun run = teamRuns.remove(owner);
            if (run != null) {
                finish(run);
            }
        }
    }

    private boolean enqueue(TeamRun run, PendingAssignment pending) {
        TeamAssignment.Assignment assignment = pending.assignment();
        CompanionEntity worker =
                runtime.companions().findById(assignment.worker()).orElse(null);
        if (worker == null || worker.isRemoved() || !worker.isAlive()) {
            return refuseAssignment(run, assignment, "worker_unavailable");
        }
        ExecutionCoordinator runner = worker.executionCoordinator();
        boolean alreadyUsed = run.used.contains(assignment.worker());
        if (runner.paused() || runner.suspended() || (!alreadyUsed && runner.hasWork())) {
            return refuseAssignment(run, assignment, "worker_busy");
        }
        String dimension = assignment.target().dimension();
        if (!dimension.isBlank()
                && !worker.level().dimension().identifier().toString().equals(dimension)) {
            return refuseAssignment(run, assignment, "wrong_dimension");
        }
        TeamAssignment.Cell base = assignment.target().base();
        BlockPos basePos = new BlockPos(base.x(), base.y(), base.z());
        String toolName;
        JsonObject args;
        if (run.workload == TeamAssignment.Workload.BLOCK_MINING) {
            toolName = TeamAssignment.Workload.BLOCK_MINING.tool();
            args = GatheringTools.assignedMineArgs(dimension, basePos, pending.type());
        } else {
            List<BlockPos> logs =
                    new ArrayList<>(assignment.target().footprint().size());
            for (TeamAssignment.Cell cell : assignment.target().footprint()) {
                logs.add(new BlockPos(cell.x(), cell.y(), cell.z()));
            }
            toolName = TeamAssignment.Workload.TREE_FELLING.tool();
            args = GatheringTools.assignedFellArgs(dimension, basePos, logs, pending.type());
        }
        ToolCall call = new ToolCall("team-" + assignment.assignmentId(), toolName, args, args.toString(), null);
        ToolResult started = runtime.sessions()
                .runTool(worker, call, new Caller(run.owner, playerName(run.owner), AccessLevel.OWNER));
        if (started.error()) {
            return refuseAssignment(run, assignment, "tool_rejected");
        }
        long jobId = findJob(worker, assignment.target());
        if (jobId < 1) {
            return refuseAssignment(run, assignment, "job_not_queued");
        }
        run.used.add(assignment.worker());
        worker.executionCoordinator().queue().tagTeam(jobId, run.team);
        JobKey key = new JobKey(assignment.worker(), jobId);
        TeamAssignment.AssignmentRef ref = assignment.withJob(jobId);
        run.refs.put(key, ref);
        run.targets.put(key, assignment.target());
        run.types.putIfAbsent(assignment.target().key(), pending.type());
        emitTeam(TeamLogEvents.assignment(
                run.owner,
                worker.getUUID(),
                sessionOf(run.owner),
                run.team,
                "admitted",
                ref.assignmentId(),
                assignment.worker(),
                jobId,
                assignment.target().key(),
                "",
                1,
                run.unassignedTargets.size()));
        announceAssignment(run, worker, assignment.worker(), jobId);
        return true;
    }

    private boolean refuseAssignment(TeamRun run, TeamAssignment.Assignment assignment, String reason) {
        run.blockedWithoutJob++;
        emitTeam(TeamLogEvents.assignment(
                run.owner,
                null,
                sessionOf(run.owner),
                run.team,
                "refused",
                assignment.assignmentId(),
                assignment.worker(),
                0L,
                assignment.target().key(),
                reason,
                1,
                0));
        return false;
    }

    /**
     * One spoken handover per worker of a crew order: the leader asks the named teammate to take the share and that
     * teammate answers. Bounded by the run's worker set, so a worker given several trees is asked only once.
     */
    private void announceAssignment(TeamRun run, CompanionEntity worker, CompanionId workerId, long jobId) {
        if (run.delegated || run.speaker == null || run.speaker.equals(workerId)) return;
        CompanionEntity speaker = runtime.companions().findById(run.speaker).orElse(null);
        if (speaker == null || speaker.isRemoved() || !speaker.isAlive()) return;
        if (!run.announced.add(workerId)) return;
        TeamAssignment.AssignmentRef ref = run.refs.values().stream()
                .filter(candidate -> candidate.worker().equals(workerId) && candidate.localJobId() == jobId)
                .findFirst()
                .orElse(null);
        emitTeam(TeamLogEvents.assignment(
                run.owner,
                worker.getUUID(),
                sessionOf(run.owner),
                run.team,
                "requested",
                ref == null ? null : ref.assignmentId(),
                workerId,
                jobId,
                "",
                "",
                0,
                0));
        runtime.sessions()
                .post(
                        run.owner,
                        run.speaker,
                        new BrainEvent.TeamNotice(
                                BrainEvent.TeamNotice.Kind.ASSIGNMENT_REQUESTED,
                                nameOf(workerId),
                                "their share of the crew order"));
        expectAssignmentReply(workerId, run.speaker, jobId);
        runtime.sessions()
                .post(
                        run.owner,
                        workerId,
                        new BrainEvent.AssignmentGiven(
                                run.speaker, nameOf(run.speaker), "your share of the crew order"));
    }

    /** A job this run created, never a settled row with the same footprint from an earlier order. */
    private static long findJob(CompanionEntity worker, TeamAssignment.WorkTarget target) {
        for (Job job : worker.executionCoordinator().queue().jobs()) {
            if (!JobQueue.terminal(job) && target.equals(TeamAssignment.targetOf(job))) {
                return job.id();
            }
        }
        return -1;
    }

    /**
     * Records one worker's job and returns whether the team owns its outcome. The task sink can then keep the job in
     * history without opening a second owner-facing turn for it.
     */
    public boolean onTeamJobFinished(
            UUID owner,
            CompanionId worker,
            long jobId,
            TaskDisposition disposition,
            Optional<TaskWorkResult> workResult) {
        if (owner == null || worker == null) return false;
        ensureObjectiveLoaded(owner);
        TeamRun run = teamRuns.get(owner);
        JobKey key = new JobKey(worker, jobId);
        // A shared objective and a crew order can run together for one owner. Route the receipt by the run that
        // actually owns this worker/job pair: the objective settles its own branch even while a TeamRun exists, and
        // a crew job absent from the objective's map falls through to the crew run below.
        if (settleSharedObjective(owner, worker, jobId, disposition, workResult)) {
            return true;
        }
        TeamAssignment.AssignmentRef ref = run == null ? null : run.refs.remove(key);
        if (ref == null) {
            return disposition == TaskDisposition.SUCCESS && belongsToSavedTeam(owner, worker, jobId);
        }
        Long slicePlan = run.slicePlans.remove(key);
        if (disposition == TaskDisposition.SUCCESS && run.delegated) {
            mirrorDeliveries(run, worker);
        }
        List<TeamAssignment.Outcome> settled =
                TeamAssignment.settled(ref, disposition, workResult.orElse(null), !run.delegated);
        for (TeamAssignment.Outcome outcome : settled) {
            emitTeam(TeamLogEvents.outcome(
                    run.owner,
                    runtime.companions()
                            .findById(worker)
                            .map(CompanionEntity::getUUID)
                            .orElse(null),
                    sessionOf(run.owner),
                    run.team,
                    outcome.ref().assignmentId(),
                    worker,
                    jobId,
                    disposition == null ? "" : disposition.name().toLowerCase(java.util.Locale.ROOT),
                    outcome.requested(),
                    outcome.verified(),
                    outcome.remaining(),
                    outcome.blocked(),
                    outcome.itemId()));
        }
        List<TeamAssignment.Outcome> recoveredFrom = run.recovering.remove(key);
        if (recoveredFrom != null) {
            settled = combineRecovered(recoveredFrom, settled);
        }
        run.outcomes.addAll(settled);
        creditTeamDeed(run, settled);
        creditExperience(run.owner, worker, jobId, disposition, settled);
        boolean unfinished = settled.stream().anyMatch(outcome -> outcome.blocked() || !outcome.complete());
        if (unfinished && slicePlan != null) {
            // A slice is one indivisible worker share (obtain, then hand over). Replaying one failed job on a sibling
            // would leave the delivery behind, so the remaining slice steps are stopped and the slice's outcomes stay
            // visibly blocked instead of holding the team plan open forever.
            abandonSlice(run, worker, slicePlan);
        } else if (unfinished && recover(run, key, settled)) {
            return true;
        }
        if (unfinished) {
            if (run.delegated) {
                runtime.companions().findById(worker).ifPresent(CompanionEntity::clearAutoRegroup);
            }
        } else {
            maybeAutoRegroupAfterDelegation(run, worker, disposition, settled);
        }
        if (!run.unassignedTargets.isEmpty() && run.pending.isEmpty()) {
            issueNextWave(run, clock());
        }
        if (run.pending.isEmpty() && run.refs.isEmpty()) {
            teamRuns.remove(owner);
            finish(run);
        }
        return true;
    }

    /**
     * After a delegated assignment succeeds, a worker without an explicit owner choice regroups with the assigning
     * leader while idle. The leader must still hold that role, the worker must be free to follow, and an explicit
     * target or a possible follow cycle keeps the worker's own choice.
     */
    private void maybeAutoRegroupAfterDelegation(
            TeamRun run, CompanionId worker, TaskDisposition disposition, List<TeamAssignment.Outcome> settled) {
        if (run == null
                || !run.delegated
                || run.speaker == null
                || worker == null
                || worker.equals(run.speaker)
                || disposition != TaskDisposition.SUCCESS) {
            return;
        }
        CompanionEntity body = runtime.companions().findById(worker).orElse(null);
        if (body == null || !body.isAlive() || body.isRemoved()) return;
        boolean allComplete = settled.stream().noneMatch(outcome -> outcome.blocked() || !outcome.complete());
        if (!allComplete) {
            body.clearAutoRegroup();
            return;
        }
        if (body.explicitFollowTarget().isPresent()) return;
        ExecutionCoordinator runner = body.executionCoordinator();
        if (runner.stoppedByOrder()
                || runner.paused()
                || runner.suspended()
                || !runner.holdReason().isEmpty()) {
            return;
        }
        CompanionId leader =
                runtime.companions().roster().roster().primaryId(run.owner).orElse(null);
        if (!run.speaker.equals(leader)) return;
        if (dev.friendai.features.navigation.minecraft.FollowTargets.createsCycle(
                runtime, run.owner, worker, dev.friendai.agent.chat.FollowTargetSetting.named(run.speaker))) {
            return;
        }
        body.setAutoRegroupLeader(run.speaker);
    }

    /** Stops the other jobs of one failed slice and records their refs as blocked outcomes. */
    private void abandonSlice(TeamRun run, CompanionId workerId, long planId) {
        List<JobKey> remaining = new ArrayList<>();
        for (var entry : run.slicePlans.entrySet()) {
            if (entry.getKey().worker().equals(workerId) && entry.getValue() == planId) {
                remaining.add(entry.getKey());
            }
        }
        CompanionEntity worker = runtime.companions().findById(workerId).orElse(null);
        for (JobKey key : remaining) {
            TeamAssignment.AssignmentRef ref = run.refs.remove(key);
            run.slicePlans.remove(key);
            run.delegatedCalls.remove(key);
            if (ref == null) continue;
            if (worker != null) {
                worker.executionCoordinator().cancelJob(key.jobId(), "teammate slice stopped after a failed step");
            }
            TeamAssignment.Outcome blocked = new TeamAssignment.Outcome(ref, "", 0, 0, true);
            run.outcomes.add(blocked);
            emitTeam(TeamLogEvents.outcome(
                    run.owner,
                    worker == null ? null : worker.getUUID(),
                    sessionOf(run.owner),
                    run.team,
                    ref.assignmentId(),
                    workerId,
                    key.jobId(),
                    "cancelled",
                    0,
                    0,
                    0,
                    true,
                    ""));
        }
    }

    /**
     * A delegated worker's real owner hand-over is also the leader's delivery evidence: the same drop entity proves
     * the owner received the item, whatever body carried it there. Existing drop ids are never copied twice, and the
     * entry keeps its original tick so goal criteria still compare it against their own start.
     */
    private void mirrorDeliveries(TeamRun run, CompanionId workerId) {
        if (run == null || run.speaker == null || workerId == null) return;
        CompanionEntity leader = runtime.companions().findById(run.speaker).orElse(null);
        CompanionEntity worker = runtime.companions().findById(workerId).orElse(null);
        if (leader == null || worker == null || leader == worker) return;
        Set<UUID> known = new HashSet<>();
        for (var entry : leader.delivered().entries()) {
            known.add(entry.drop());
        }
        for (var entry : worker.delivered().entries()) {
            if (known.add(entry.drop())) {
                leader.recordDelivery(entry);
            }
        }
    }

    /**
     * A verified team assignment is one shared deed between the leader who handed it out and the worker whose receipt
     * proved it; its assignment identity makes a replay or duplicate report credit nothing and only that pair moves.
     */
    private void creditTeamDeed(TeamRun run, List<TeamAssignment.Outcome> settled) {
        if (run.speaker == null || settled == null) return;
        int day = (int) (runtime.server().overworld().getGameTime() / 24_000L);
        for (TeamAssignment.Outcome outcome : settled) {
            if (outcome.evidence() == null
                    || outcome.verified() <= 0
                    || outcome.ref().worker().equals(run.speaker)) {
                continue;
            }
            runtime.socialDirector()
                    .creditTeammateDeed(
                            run.owner,
                            run.speaker,
                            outcome.ref().worker(),
                            "team:" + outcome.ref().assignmentId(),
                            "shared team work",
                            2,
                            day);
        }
    }

    private void creditExperience(
            UUID owner,
            CompanionId worker,
            long jobId,
            TaskDisposition disposition,
            List<TeamAssignment.Outcome> outcomes) {
        if (owner == null || worker == null || disposition != TaskDisposition.SUCCESS) return;
        int verified = outcomes == null
                ? 0
                : outcomes.stream().mapToInt(TeamAssignment.Outcome::verified).sum();
        if (verified <= 0) return;
        String tool = runtime.companions()
                .findById(worker)
                .flatMap(body -> body.executionCoordinator().queue().job(jobId))
                .map(Job::tool)
                .orElse("");
        if (WorkExperience.categoryOf(tool) == null) return;
        var book = runtime.memory().book(owner);
        book.setCompanionExperience(worker, WorkExperience.credit(book.companionExperience(worker), tool, verified));
    }

    private static List<TeamAssignment.Outcome> combineRecovered(
            List<TeamAssignment.Outcome> earlier, List<TeamAssignment.Outcome> retry) {
        if (earlier == null || earlier.isEmpty()) return retry;
        if (retry == null || retry.isEmpty()) return earlier;
        List<TeamAssignment.Outcome> combined = new ArrayList<>();
        int size = Math.max(earlier.size(), retry.size());
        for (int i = 0; i < size; i++) {
            TeamAssignment.Outcome before = i < earlier.size() ? earlier.get(i) : earlier.getLast();
            TeamAssignment.Outcome after = i < retry.size() ? retry.get(i) : retry.getLast();
            combined.addAll(TeamAssignment.merged(before, after));
        }
        return combined;
    }

    /** Bounded recovery after a terminal failure: reassign the unfinished remainder to an eligible sibling. */
    private boolean recover(TeamRun run, JobKey failedKey, List<TeamAssignment.Outcome> failedOutcomes) {
        if (run.recoveries >= TeamAssignment.MAX_RECOVERY_ATTEMPTS) return false;
        TeamAssignment.Outcome failed = failedOutcomes.getFirst();
        CompanionId failedWorker = failedKey.worker();
        if (run.delegated) {
            DelegatedCall call = run.delegatedCalls.remove(failedKey);
            if (call == null) return false;
            String failureText = failed.blocker();
            if (persistentBlocker(failureText)) {
                // Replaying the same call against the same world cannot clear a site, method or prerequisite blocker.
                // Only a genuinely changed, viable method may try once more; otherwise the unresolved branch stays
                // explicitly blocked with its original reason.
                DelegatedCall changed = changedMethod(call, failureText);
                if (changed == null) return false;
                call = changed;
            }
            CompanionEntity alternative = recoveryWorker(run.owner, failedWorker, null);
            if (alternative == null) return false;
            run.recoveries++;
            List<TeamAssignment.Outcome> original = new ArrayList<>(failedOutcomes);
            ToolCall retryCall = new ToolCall(
                    "team-retry-" + UUID.randomUUID(),
                    call.tool(),
                    call.arguments(),
                    call.arguments().toString(),
                    null);
            ToolResult result = runtime.sessions()
                    .runTool(alternative, retryCall, new Caller(run.owner, playerName(run.owner), AccessLevel.OWNER));
            if (result.error()) return false;
            Job retried = null;
            for (Job job : alternative.executionCoordinator().queue().jobs()) {
                if (!JobQueue.terminal(job) && job.tool().equals(call.tool())) {
                    retried = job;
                    break;
                }
            }
            if (retried == null) return false;
            alternative.executionCoordinator().queue().tagTeam(retried.id(), run.team);
            JobKey retryKey = new JobKey(failedKey.worker(), retried.id());
            // The assistant identity stays the retried worker's own id.
            CompanionId altId = alternative.companionId().orElseThrow();
            retryKey = new JobKey(altId, retried.id());
            run.refs.put(retryKey, new TeamAssignment.AssignmentRef(UUID.randomUUID(), altId, retried.id()));
            run.delegatedCalls.put(retryKey, call);
            run.recovering.put(retryKey, original);
            run.outcomes.removeAll(original);
            return true;
        }
        if (persistentBlocker(failed.blocker())) {
            // The target itself is unchanged, so another worker running the same reserved footprint would repeat
            // the same failure. Keep the measured remainder and blocker visible to the leader.
            return false;
        }
        TeamAssignment.WorkTarget target = run.targets.remove(failedKey);
        if (target == null) return false;
        List<TeamAssignment.WorkerFacts> facts = recoveryFacts(run.owner);
        TeamAssignment.Report partial = TeamAssignment.summarize(failedOutcomes);
        TeamAssignment.RecoveryChoice choice =
                TeamAssignment.recovery(partial, 1, facts, failedWorker, false, run.recoveries);
        if (choice.kind() != TeamAssignment.Recovery.REASSIGN && choice.kind() != TeamAssignment.Recovery.RETRY) {
            return false;
        }
        CompanionId nextWorker = choice.worker();
        if (nextWorker == null) return false;
        run.recoveries++;
        run.outcomes.removeAll(failedOutcomes);
        TeamAssignment.WorkTarget retryTarget = target;
        if (failedOutcomes.size() == 1 && failedOutcomes.getFirst().requested() > 0) {
            // For an exact single-block mining target the remaining quantity is one block; tree targets keep their
            // footprint so the task skips logs already cut.
            retryTarget = target;
        }
        TeamAssignment.Assignment assignment =
                new TeamAssignment.Assignment(UUID.randomUUID(), nextWorker, retryTarget);
        run.pending.add(new PendingAssignment(assignment, run.types.getOrDefault(target.key(), "")));
        return true;
    }

    /** True when the diagnosis names a world/site/method obstacle another body cannot fix by replaying the call. */
    private static boolean persistentBlocker(String failureText) {
        if (failureText == null || failureText.isBlank()) return false;
        var diagnosis = new dev.friendai.agent.recover.RecoveryAdvisor().diagnose("", failureText, Set.of());
        return switch (diagnosis.kind()) {
            case UNREACHABLE, RESOURCE_NOT_FOUND, PREREQUISITE, FORBIDDEN, NO_SOURCE, EXPLORE_DISABLED -> true;
            default -> false;
        };
    }

    /** The one bounded changed-method repair for a delegated call; null when no safe change exists. */
    private static DelegatedCall changedMethod(DelegatedCall call, String failureText) {
        if (call == null) return null;
        if ("build_structure".equals(call.tool())
                && call.arguments().has("clear_site")
                && !call.arguments().get("clear_site").getAsBoolean()) {
            JsonObject changed = call.arguments().deepCopy();
            changed.addProperty("clear_site", true);
            return new DelegatedCall(call.tool(), changed);
        }
        return null;
    }

    private CompanionEntity recoveryWorker(UUID owner, CompanionId failedWorker, TeamAssignment.WorkTarget target) {
        CompanionEntity fallback = null;
        for (CompanionEntity body : runtime.companions().loadedForOwner(owner)) {
            if (!body.isAlive() || body.isRemoved()) continue;
            CompanionId id = body.companionId().orElse(null);
            if (id == null) continue;
            ExecutionCoordinator runner = body.executionCoordinator();
            if (runner.paused() || runner.suspended() || body.getTarget() != null) continue;
            if (target != null) {
                boolean holds = runner.queue().jobs().stream()
                        .anyMatch(job -> !JobQueue.terminal(job) && target.equals(TeamAssignment.targetOf(job)));
                if (holds) continue;
            }
            if (!id.equals(failedWorker) && !runner.hasWork()) {
                return body;
            }
            if (fallback == null && !runner.hasWork()) fallback = body;
        }
        return fallback;
    }

    private List<TeamAssignment.WorkerFacts> recoveryFacts(UUID owner) {
        return currentFacts(owner);
    }

    /**
     * Issues the next bounded wave of a crew order from the targets the first allocation left waiting. A free
     * eligible worker receives the next disjoint share; targets no free worker can take stay explicitly outstanding.
     */
    private void issueNextWave(TeamRun run, long tick) {
        if (run.unassignedTargets.isEmpty() || run.order == null) return;
        run.lastWaveTick = tick;
        List<TeamAssignment.WorkerFacts> facts = currentFacts(run.owner);
        TeamAssignment.Decision decision = TeamAssignment.allocate(run.order, facts, run.unassignedTargets);
        if (decision.assignments().isEmpty()) return;
        for (TeamAssignment.Assignment assignment : decision.assignments()) {
            run.pending.add(new PendingAssignment(
                    assignment, run.types.getOrDefault(assignment.target().key(), "")));
        }
        run.unassignedTargets.clear();
        run.unassignedTargets.addAll(decision.unassigned());
    }

    private List<TeamAssignment.WorkerFacts> currentFacts(UUID owner) {
        List<TeamAssignment.WorkerFacts> facts = new ArrayList<>();
        ServerPlayer player = runtime.server().getPlayerList().getPlayer(owner);
        CompanionRoster roster = runtime.companions().roster().roster();
        for (CompanionEntity body : runtime.companions().loadedForOwner(owner)) {
            CompanionId id = body.companionId().orElse(null);
            if (id == null) continue;
            ExecutionCoordinator runner = body.executionCoordinator();
            List<TeamAssignment.WorkTarget> claims = new ArrayList<>();
            int active = 0;
            for (Job job : runner.queue().jobs()) {
                if (JobQueue.terminal(job)) continue;
                active++;
                TeamAssignment.WorkTarget claim = TeamAssignment.targetOf(job);
                if (claim != null) claims.add(claim);
            }
            long creationOrder = roster.entry(id)
                    .map(dev.friendai.foundation.companion.CompanionRoster.Entry::creationOrder)
                    .orElse(Long.MAX_VALUE);
            facts.add(new TeamAssignment.WorkerFacts(
                    id,
                    body.isAlive() && !body.isRemoved(),
                    runner.paused() || runner.suspended(),
                    runner.hasWork(),
                    player == null ? 0 : body.distanceTo(player),
                    creationOrder,
                    claims,
                    toolTier(body, net.minecraft.tags.ItemTags.PICKAXES),
                    toolTier(body, net.minecraft.tags.ItemTags.AXES),
                    body.getMaxHealth() <= 0 ? 0 : Math.round(body.getHealth() * 100f / body.getMaxHealth()),
                    body.hunger().food(),
                    active,
                    experienceOf(owner, id),
                    new TeamAssignment.Cell(
                            body.blockPosition().getX(),
                            body.blockPosition().getY(),
                            body.blockPosition().getZ())));
        }
        return facts;
    }

    /** Whether this body's plan is one slice of an active or just-finished delegated team plan. */
    public boolean isTeamPlan(UUID owner, CompanionId worker, long planId) {
        if (owner == null || worker == null || planId <= 0) return false;
        return runtime.companions()
                .findById(worker)
                .filter(body -> owner.equals(body.ownerUuid()))
                .map(body -> body.executionCoordinator().queue().jobsOfPlan(planId).stream()
                        .anyMatch(job -> !job.team().isBlank() && owner.equals(job.principal())))
                .orElse(false);
    }

    private boolean belongsToSavedTeam(UUID owner, CompanionId worker, long jobId) {
        return runtime.companions()
                .findById(worker)
                .filter(body -> owner.equals(body.ownerUuid()))
                .flatMap(body -> body.executionCoordinator().queue().job(jobId))
                .filter(job -> owner.equals(job.principal()))
                .map(job -> !job.team().isBlank())
                .orElse(false);
    }

    /**
     * Stops one active crew order. Pending assignments are dropped and only the run's own jobs are cancelled with the
     * persisted team-stop marker; an unrelated direct job on the same body is not named and keeps running.
     */
    public boolean stopCrewOrder(UUID owner) {
        if (!stopTeamAssignments(owner)) {
            return false;
        }
        send(owner, Component.translatable("friendai.team.stopped"));
        return true;
    }

    /**
     * The owner's active or most recent crew plan as a bounded menu view, derived from the in-memory run and its
     * receipts. It never includes another owner's work, job ids, tool text or diagnostics, and never persists a copy.
     */
    public TeamPlanView teamPlan(UUID owner) {
        if (owner == null) return TeamPlanView.EMPTY;
        ensureObjectiveLoaded(owner);
        TeamRun run = teamRuns.get(owner);
        TeamResult last = run == null ? lastTeamResults.get(owner) : null;
        if (run == null && last == null) {
            ObjectiveRun objective = sharedObjectives.get(owner);
            if (objective != null) return objectivePlanView(objective);
            List<PersistedTeamJob> saved = persistedTeamJobs(owner);
            if (saved.isEmpty()) return TeamPlanView.EMPTY;
            List<TeamPlanView.Row> rows = new ArrayList<>();
            Set<CompanionId> workers = new HashSet<>();
            for (PersistedTeamJob row : saved) {
                if (rows.size() >= MAX_STATUS_ROWS) break;
                workers.add(row.worker());
                rows.add(new TeamPlanView.Row(
                        nameOf(row.worker()),
                        row.job().tool(),
                        1,
                        0,
                        false,
                        "",
                        row.job().state().name().toLowerCase(java.util.Locale.ROOT)));
            }
            return new TeamPlanView(true, true, false, workers.size(), saved.size(), 0, saved.size(), 0, rows);
        }
        boolean active = run != null;
        TeamAssignment.Report report = run != null ? reportOf(run) : last.report();
        List<TeamAssignment.Outcome> outcomes = run != null ? List.copyOf(run.outcomes) : last.outcomes();
        List<TeamPlanView.Row> rows = new ArrayList<>();
        Set<CompanionId> workerIds = new HashSet<>();
        for (TeamAssignment.Outcome outcome : outcomes) {
            if (rows.size() >= MAX_STATUS_ROWS) break;
            workerIds.add(outcome.ref().worker());
            String state = outcome.blocked() ? "blocked" : outcome.complete() ? "done" : "partial";
            rows.add(new TeamPlanView.Row(
                    nameOf(outcome.ref().worker()),
                    outcome.itemId(),
                    outcome.requested(),
                    outcome.verified(),
                    outcome.blocked(),
                    outcome.evidence() == null ? "" : outcome.evidence().label(),
                    state));
        }
        if (run != null) {
            for (TeamAssignment.AssignmentRef ref : run.refs.values()) {
                if (rows.size() >= MAX_STATUS_ROWS) break;
                workerIds.add(ref.worker());
                rows.add(new TeamPlanView.Row(nameOf(ref.worker()), "", 0, 0, false, "", "running"));
            }
            for (PendingAssignment pending : run.pending) {
                if (rows.size() >= MAX_STATUS_ROWS) break;
                workerIds.add(pending.assignment().worker());
                rows.add(new TeamPlanView.Row(nameOf(pending.assignment().worker()), "", 0, 0, false, "", "queued"));
            }
        }
        int workers = active ? Math.max(report.workers(), workerIds.size()) : report.workers();
        return new TeamPlanView(
                true,
                active,
                !active && report.complete(),
                workers,
                report.requested(),
                report.verified(),
                report.remaining(),
                report.blocked(),
                rows);
    }

    /**
     * A bounded, model-facing summary of the owner's active or most recent team plan: overall verified/requested and
     * remaining counts plus one row per worker, capped at {@link #MAX_STATUS_ROWS}. Empty when the owner never had a
     * team plan. It carries no job ids or tool text, so it can be shown to the leader without leaking machinery.
     */
    public String teamSummary(UUID owner) {
        if (owner == null) return "";
        ensureObjectiveLoaded(owner);
        TeamRun run = teamRuns.get(owner);
        if (run == null && lastTeamResults.get(owner) == null) {
            ObjectiveRun objective = sharedObjectives.get(owner);
            if (objective != null) return objectiveSummary(objective);
        }
        TeamAssignment.Report report;
        List<TeamAssignment.Outcome> outcomes;
        boolean active;
        if (run != null) {
            report = reportOf(run);
            outcomes = List.copyOf(run.outcomes);
            active = true;
        } else {
            TeamResult result = lastTeamResults.get(owner);
            if (result == null) {
                List<PersistedTeamJob> saved = persistedTeamJobs(owner);
                if (saved.isEmpty()) return "";
                StringBuilder restored = new StringBuilder("Active team plan restored from saved jobs: ");
                restored.append(saved.size()).append(" running");
                int shown = 0;
                for (PersistedTeamJob row : saved) {
                    if (shown++ >= MAX_STATUS_ROWS) break;
                    restored.append("; ")
                            .append(nameOf(row.worker()))
                            .append(' ')
                            .append(row.job().tool());
                }
                return restored.length() <= 500 ? restored.toString() : restored.substring(0, 499) + ".";
            }
            report = result.report();
            outcomes = result.outcomes();
            active = false;
        }
        Set<CompanionId> activeWorkers = new LinkedHashSet<>();
        if (run != null) {
            for (JobKey key : run.refs.keySet()) {
                activeWorkers.add(key.worker());
            }
        }
        int workerCount = Math.max(report.workers(), activeWorkers.size());
        StringBuilder text = new StringBuilder();
        text.append(active ? "Active team plan" : "Last team plan")
                .append(": ")
                .append(active ? "in progress" : report.complete() ? "finished" : "some work remains")
                .append("; ")
                .append(workerCount)
                .append(" worker(s), ")
                .append(report.verified())
                .append('/')
                .append(report.requested())
                .append(" verified, ")
                .append(report.remaining())
                .append(" remaining, ")
                .append(report.blocked())
                .append(" blocked.");
        Map<CompanionId, int[]> rows = new LinkedHashMap<>();
        for (TeamAssignment.Outcome outcome : outcomes) {
            int[] counts = rows.computeIfAbsent(outcome.ref().worker(), ignored -> new int[3]);
            counts[0] += outcome.requested();
            counts[1] += outcome.verified();
            if (outcome.blocked()) counts[2]++;
        }
        int shown = 0;
        for (var entry : rows.entrySet()) {
            if (shown++ == MAX_STATUS_ROWS) break;
            int[] counts = entry.getValue();
            text.append(' ')
                    .append(nameOf(entry.getKey()))
                    .append(' ')
                    .append(counts[1])
                    .append('/')
                    .append(counts[0])
                    .append(counts[0] == counts[1] && counts[2] == 0 ? " ok" : counts[2] > 0 ? " blocked" : " partial")
                    .append(';');
        }
        for (CompanionId worker : activeWorkers) {
            if (rows.containsKey(worker)) continue;
            if (shown++ == MAX_STATUS_ROWS) break;
            text.append(' ').append(nameOf(worker)).append(" working;");
        }
        return text.toString().strip();
    }

    /**
     * One bounded work fact for a crew member, derived from the active team run only: its own job state, the verified
     * and remaining work and how many siblings are counting on it. No private task text, owner dialogue or job id.
     */
    public String crewWorkSummary(UUID owner, CompanionId self) {
        TeamRun run = owner == null ? null : teamRuns.get(owner);
        if (run == null || self == null) return "";
        TeamAssignment.Report report = reportOf(run);
        String own = "idle";
        for (var entry : run.refs.entrySet()) {
            if (entry.getKey().worker().equals(self)) {
                DelegatedCall call = run.delegatedCalls.get(entry.getKey());
                own = "working on "
                        + (call != null
                                ? call.tool().replace('_', ' ')
                                : run.workload.tool().replace('_', ' '));
                break;
            }
        }
        if ("idle".equals(own)) {
            for (PendingAssignment pending : run.pending) {
                if (pending.assignment().worker().equals(self)) {
                    own = "queued for " + run.workload.tool().replace('_', ' ');
                    break;
                }
            }
        }
        if ("idle".equals(own)) {
            for (TeamAssignment.Outcome outcome : run.outcomes) {
                if (outcome.ref().worker().equals(self)) {
                    own = outcome.blocked() ? "blocked" : outcome.complete() ? "done" : "partly done";
                    break;
                }
            }
        }
        long others = run.refs.keySet().stream()
                .map(JobKey::worker)
                .filter(worker -> !worker.equals(self))
                .distinct()
                .count();
        String line = "Crew work: active team plan, " + report.verified() + "/" + report.requested() + " verified, "
                + report.remaining() + " remaining, " + report.blocked() + " blocked; you: " + own
                + "; other workers active: " + others + ".";
        return line.length() <= 300 ? line : line.substring(0, 299) + ".";
    }

    /**
     * Bounded, factual stock view for this companion's planner: what loaded siblings carry and what shared storage
     * genuinely remembers, without making a sibling's bag the observer's own inventory. Delivered quantities still
     * require the normal transfer path; exited reservations are never advertised as free.
     */
    public String crewStockSummary(UUID owner, CompanionId self) {
        if (owner == null) return "";
        long now = runtime.server().getTickCount();
        var snapshot = crewStockSnapshot(owner, now);
        var bodies = snapshot.bodies();
        var observed = snapshot.storageObserved();
        if (bodies.isEmpty() && observed.isEmpty()) return "";
        StringBuilder text = new StringBuilder("Crew stock (distinct bags; not yet delivered):");
        int lines = 0;
        for (var body : bodies) {
            if (body.carried().isEmpty()) continue;
            if (lines++ >= 4) break;
            text.append(' ').append(nameOf(body.id())).append(" carries ");
            List<String> entries = body.carried().entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                    .limit(4)
                    .map(entry -> entry.getValue() + " " + entry.getKey())
                    .toList();
            text.append(String.join(", ", entries)).append(';');
        }
        if (!observed.isEmpty()) {
            text.append(" observed shared storage holds ");
            List<String> entries = observed.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                    .limit(6)
                    .map(entry -> entry.getValue() + " " + entry.getKey())
                    .toList();
            text.append(String.join(", ", entries)).append(" (verified by inspection, not yet withdrawn);");
        }
        return text.length() <= 500 ? text.toString() : text.substring(0, 499) + ".";
    }

    /** The live crew stock view with each source's existing reservations subtracted from its availability. */
    private dev.friendai.agent.coordination.CrewStock.Snapshot crewStockSnapshot(UUID owner, long now) {
        java.util.List<dev.friendai.agent.coordination.CrewStock.BodyStock> bodies = new ArrayList<>();
        Map<String, Integer> observed = new LinkedHashMap<>();
        java.util.Set<String> seenContainers = new java.util.HashSet<>();
        for (CompanionEntity body : runtime.companions().loadedForOwner(owner)) {
            CompanionId id = body.companionId().orElse(null);
            if (id == null) continue;
            Map<String, Integer> carried = new LinkedHashMap<>();
            for (int slot = 0; slot < body.inventory().getContainerSize(); slot++) {
                var stack = body.inventory().getItem(slot);
                if (stack == null || stack.isEmpty()) continue;
                carried.merge(
                        BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), Integer::sum);
            }
            for (var stack : List.of(body.getMainHandItem(), body.getOffhandItem())) {
                if (stack != null && !stack.isEmpty()) {
                    carried.merge(
                            BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), Integer::sum);
                }
            }
            bodies.add(new dev.friendai.agent.coordination.CrewStock.BodyStock(
                    id, carried, crewReservations.reservedBySource(owner, id.toString(), now)));
            try {
                for (var record : runtime.storage().records(body)) {
                    if (body.level().getGameTime() - record.lastSeenTick() > 2_400L) continue;
                    String key = record.key().dimension() + "@" + record.key().x() + ","
                            + record.key().y() + "," + record.key().z();
                    if (!seenContainers.add(key)) continue;
                    record.counts().forEach((item, count) -> observed.merge(item, count, Integer::sum));
                }
            } catch (RuntimeException unavailable) {
                // Remembered storage is optional context; a damaged book never hides carried facts.
            }
        }
        return new dev.friendai.agent.coordination.CrewStock.Snapshot(
                bodies, observed, crewReservations.reservedBySource(owner, "storage", now));
    }

    /**
     * Admits one shared objective whose branches are independent or prerequisite-linked normal tasks. Each branch is
     * handed to one eligible worker through that worker's ordinary queue; a dependent branch is admitted only after
     * its prerequisite branch has verified evidence, and a failed branch keeps the causal blocked remainder.
     */
    public boolean startSharedObjective(ServerPlayer sender, String objective, List<ObjectiveBranch> branches) {
        return startSharedObjectiveError(sender, objective, branches).isEmpty();
    }

    /**
     * Starts a shared objective and returns why it could not be started, or an empty string on success, so the
     * tool's refusal names the concrete malformed branch or running objective instead of a generic sentence.
     */
    private String startSharedObjectiveError(ServerPlayer sender, String objective, List<ObjectiveBranch> branches) {
        if (sender == null) return "the owner is not available";
        return startSharedObjectiveCore(sender.getUUID(), sender.getName().getString(), objective, branches, false);
    }

    /** Starts an objective for authorized autonomous free time; only available companions are given branches. */
    public ToolResult startAutonomousObjective(UUID owner, String objective, List<ObjectiveBranch> branches) {
        if (owner == null) return ToolResult.error("the owner is not available");
        var config = runtime.config();
        if (!config.freeTime.enabled) return ToolResult.error("free time is disabled");
        if (!config.freeTime.allowBuilding
                && branches != null
                && branches.stream().anyMatch(branch -> branch != null && isBuildTool(branch.tool()))) {
            return ToolResult.error("autonomous building is switched off");
        }
        if (runtime.companions().loadedForOwner(owner).stream()
                .noneMatch(ServerCoordination::eligibleObjectiveWorker)) {
            return ToolResult.error("no available companion for an autonomous objective");
        }
        String refusal = startSharedObjectiveCore(owner, playerName(owner), objective, branches, true);
        if (!refusal.isEmpty()) return ToolResult.error(refusal);
        return ToolResult.ok("commissioned a shared objective with " + branches.size() + " branch(es): " + objective);
    }

    private static boolean isBuildTool(String tool) {
        if (tool == null) return false;
        return switch (tool) {
            case "place_block", "clear_area", "light_area" -> true;
            default -> tool.startsWith("build");
        };
    }

    private String startSharedObjectiveCore(
            UUID owner, String callerName, String objective, List<ObjectiveBranch> branches, boolean autonomous) {
        if (branches == null || branches.isEmpty() || branches.size() > 8) {
            return "a shared objective needs 1 to 8 branches";
        }
        ensureObjectiveLoaded(owner);
        if (sharedObjectives.containsKey(owner)) {
            return "a shared objective is already running for this owner; stop it before starting another";
        }
        for (int i = 0; i < branches.size(); i++) {
            ObjectiveBranch spec = branches.get(i);
            if (!spec.prerequisites().isEmpty()) {
                java.util.Set<Integer> seen = new java.util.HashSet<>();
                for (int join : spec.prerequisites()) {
                    if (join < 0 || join >= i) {
                        return "branch " + i + " lists prerequisite index " + join
                                + ", which must name an earlier branch (0.." + Math.max(0, i - 1) + ")";
                    }
                    if (!seen.add(join)) {
                        return "branch " + i + " repeats prerequisite index " + join;
                    }
                }
            } else if (spec.prerequisite() >= 0 && spec.prerequisite() >= i) {
                return "branch " + i + " lists prerequisite index " + spec.prerequisite()
                        + ", which must name an earlier branch (0.." + Math.max(0, i - 1) + ")";
            }
        }
        var board = new dev.friendai.agent.coordination.TeamObjective(owner, objective);
        var run = new ObjectiveRun(board, List.copyOf(branches), teamToken(), autonomous);
        for (int i = 0; i < branches.size(); i++) {
            ObjectiveBranch spec = branches.get(i);
            UUID prerequisite = null;
            java.util.List<UUID> joins = new java.util.ArrayList<>();
            for (int join : spec.prerequisites()) {
                UUID resolved = run.branchIds.get(join);
                if (resolved == null) return "branch " + i + " lists an unknown prerequisite branch " + join;
                if (joins.contains(resolved)) return "branch " + i + " repeats prerequisite index " + join;
                joins.add(resolved);
            }
            if (spec.prerequisites().isEmpty() && spec.prerequisite() >= 0) {
                prerequisite = run.branchIds.get(spec.prerequisite());
            } else if (!joins.isEmpty()) {
                prerequisite = joins.getFirst();
            }
            try {
                int requested = spec.requested() > 0
                        ? spec.requested()
                        : dev.friendai.execution.BranchEvidence.requestedCount(spec.args());
                var branch = board.add(spec.role(), spec.description(), prerequisite, requested, joins);
                run.branchIds.put(i, branch.id());
            } catch (IllegalArgumentException invalid) {
                return "branch " + i + " is malformed: " + invalid.getMessage();
            }
        }
        sharedObjectives.put(owner, run);
        completedObjectives.remove(owner);
        // Every quantity a branch asks for is claimed from real stock up front, so a second order sees the remainder.
        reserveObjective(owner, run, null);
        emitTeam(TeamLogEvents.objective(
                owner, null, sessionOf(owner), run.team, "shared", objective, branches.size(), 0));
        saveObjective(owner, run);
        dispatchObjective(owner);
        return "";
    }

    /**
     * The leader tool's entry to {@link #startSharedObjective}: only a live leader of the owner may commission one, the
     * branches arrive as JSON and are validated (roles, tools, prerequisite indexes) before any board is stored, and a
     * malformed or unauthorized call changes nothing.
     */
    public ToolResult startSharedObjectiveFromTool(CompanionEntity sender, String objective, String branchesJson) {
        if (sender == null || sender.ownerUuid() == null) return ToolResult.error("that companion has no owner");
        UUID owner = sender.ownerUuid();
        CompanionId leader = sender.companionId().orElse(null);
        if (!isLiveBody(sender, leader)) return ToolResult.error("the assigning companion is not available");
        CompanionRoster roster = runtime.companions().roster().roster();
        if (!leader.equals(roster.primaryId(owner).orElse(null))) {
            return ToolResult.error("only the owner's leader can commission a shared objective");
        }
        String text = objective == null ? "" : objective.strip();
        if (text.isEmpty() || text.length() > 200) return ToolResult.error("the objective must be one short sentence");
        ServerPlayer player = runtime.server().getPlayerList().getPlayer(owner);
        if (player == null) return ToolResult.error("the owner is not online");
        List<ObjectiveBranch> branches;
        try {
            branches = parseObjectiveBranches(owner, branchesJson);
        } catch (IllegalArgumentException malformed) {
            return ToolResult.error(malformed.getMessage());
        }
        String refusal = startSharedObjectiveError(player, text, branches);
        if (!refusal.isEmpty()) {
            return ToolResult.error("that objective could not be started: " + refusal);
        }
        return ToolResult.ok("commissioned a shared objective with " + branches.size() + " branch(es): " + text);
    }

    /** Parses and validates the tool's branch JSON into objective branches; a bad field is a typed refusal. */
    private List<ObjectiveBranch> parseObjectiveBranches(UUID owner, String branchesJson) {
        com.google.gson.JsonArray array;
        try {
            var parsed = com.google.gson.JsonParser.parseString(branchesJson == null ? "" : branchesJson);
            if (!parsed.isJsonArray()) throw new IllegalArgumentException("branches must be a JSON array");
            array = parsed.getAsJsonArray();
        } catch (RuntimeException bad) {
            throw new IllegalArgumentException("branches must be a JSON array");
        }
        if (array.isEmpty() || array.size() > 8) {
            throw new IllegalArgumentException("a shared objective needs 1 to 8 branches");
        }
        List<ObjectiveBranch> out = new java.util.ArrayList<>();
        for (var entry : array) {
            if (!entry.isJsonObject()) throw new IllegalArgumentException("each branch must be a JSON object");
            var row = entry.getAsJsonObject();
            var roleName = row.get("role");
            dev.friendai.agent.coordination.TeamObjective.Role role;
            try {
                role = dev.friendai.agent.coordination.TeamObjective.Role.valueOf(
                        roleName == null ? "" : roleName.getAsString().toUpperCase(java.util.Locale.ROOT));
            } catch (RuntimeException bad) {
                throw new IllegalArgumentException(
                        "a branch role must be one of GATHER, CRAFT, DELIVER, BUILD, PROTECT");
            }
            String tool = row.has("tool") ? row.get("tool").getAsString().strip() : "";
            if (tool.isEmpty() || !runtime.sessions().assignableTool(tool)) {
                throw new IllegalArgumentException("a branch needs a queueable task tool");
            }
            String workerName =
                    row.has("worker") ? row.get("worker").getAsString().strip() : "";
            if (!workerName.isEmpty()
                    && runtime.companions()
                            .roster()
                            .roster()
                            .findByName(owner, workerName)
                            .isEmpty()) {
                throw new IllegalArgumentException("a branch names a teammate of another owner");
            }
            com.google.gson.JsonObject args;
            var argsElement = row.get("arguments");
            if (argsElement == null || argsElement.isJsonNull()) {
                args = new com.google.gson.JsonObject();
            } else if (argsElement.isJsonObject()) {
                args = argsElement.getAsJsonObject().deepCopy();
            } else if (argsElement.isJsonPrimitive()
                    && argsElement.getAsJsonPrimitive().isString()) {
                // The tool passes arguments as a JSON-encoded string, matching assign_task; a nested object is also
                // accepted for a caller that builds the array directly.
                try {
                    var parsedArgs = com.google.gson.JsonParser.parseString(argsElement.getAsString());
                    if (!parsedArgs.isJsonObject()) throw new IllegalArgumentException("not an object");
                    args = parsedArgs.getAsJsonObject();
                } catch (RuntimeException bad) {
                    throw new IllegalArgumentException("a branch's arguments must be a JSON object");
                }
            } else {
                throw new IllegalArgumentException("a branch's arguments must be a JSON object");
            }
            int prerequisite = row.has("prerequisite") ? row.get("prerequisite").getAsInt() : -1;
            int requested = row.has("requested") ? row.get("requested").getAsInt() : 0;
            java.util.List<Integer> joins = new java.util.ArrayList<>();
            if (row.has("prerequisites") && row.get("prerequisites").isJsonArray()) {
                for (var p : row.getAsJsonArray("prerequisites")) joins.add(p.getAsInt());
            }
            String description = row.has("description") ? row.get("description").getAsString() : "";
            out.add(new ObjectiveBranch(role, description, workerName, tool, args, prerequisite, requested, joins));
        }
        return List.copyOf(out);
    }

    /** Snapshot of the shared objective's branches for the leader menu and tests. */
    public List<dev.friendai.agent.coordination.TeamObjective.Branch> sharedObjectiveBranches(UUID owner) {
        ensureObjectiveLoaded(owner);
        ObjectiveRun run = owner == null ? null : sharedObjectives.get(owner);
        return run == null ? List.of() : run.board.branches();
    }

    public boolean sharedObjectiveComplete(UUID owner) {
        ensureObjectiveLoaded(owner);
        ObjectiveRun run = owner == null ? null : sharedObjectives.get(owner);
        return run != null ? run.board.complete() : owner != null && completedObjectives.contains(owner);
    }

    /** Whether any owner-ordered or autonomous shared objective is still running. */
    public boolean hasRunningSharedObjective(UUID owner) {
        ensureObjectiveLoaded(owner);
        return owner != null && sharedObjectives.containsKey(owner);
    }

    /** Stops only an autonomous shared objective, leaving an owner-commissioned one untouched. */
    public boolean stopAutonomousObjective(UUID owner) {
        ensureObjectiveLoaded(owner);
        ObjectiveRun run = owner == null ? null : sharedObjectives.get(owner);
        if (run == null || !run.autonomous) return false;
        return stopSharedObjective(owner);
    }

    /** Cancels every shared-objective branch and its jobs; owner stop remains terminal. */
    public boolean stopSharedObjective(UUID owner) {
        ensureObjectiveLoaded(owner);
        ObjectiveRun run = owner == null ? null : sharedObjectives.remove(owner);
        if (owner != null) completedObjectives.remove(owner);
        if (run == null) return false;
        clearObjective(owner);
        releaseObjectiveReservations(owner, run);
        for (ObjectiveHandoff handoff : run.handoffs.values()) {
            if (handoff == null) continue;
            handoff.run().abandon("the shared objective was stopped");
            stopObjectiveHandoffTask(handoff.giver());
            stopObjectiveHandoffTask(handoff.receiver());
        }
        run.handoffs.clear();
        run.board.stop();
        for (JobKey key : run.jobs.keySet()) {
            runtime.companions()
                    .findById(key.worker())
                    .ifPresent(worker -> worker.executionCoordinator().cancelJob(key.jobId(), Job.TEAM_STOPPED));
        }
        return true;
    }

    /** Stops a body's active physical handoff task after its run is abandoned, running its normal cleanup. */
    private void stopObjectiveHandoffTask(CompanionId id) {
        runtime.companions().findById(id).ifPresent(body -> {
            boolean handoff = body.executionCoordinator()
                    .current()
                    .map(task -> "handoff_throw".equals(task.type()) || "handoff_receive".equals(task.type()))
                    .orElse(false);
            if (handoff) body.executionCoordinator().stop("the shared objective was stopped");
        });
    }

    /** Re-dispatches a restored owner-ordered objective once its owner is online to supply authority. */
    public void onOwnerJoined(UUID owner) {
        if (owner == null) return;
        pendingObjectiveRestores.remove(owner);
        ensureObjectiveLoaded(owner);
        ObjectiveRun run = sharedObjectives.get(owner);
        if (run == null || run.autonomous) return;
        boolean active = run.board.branches().stream().anyMatch(branch -> !branch.terminal());
        if (active) dispatchObjective(owner);
    }

    /**
     * Claims each quantitative branch's requested items from the owner's real crew stock, so two simultaneous
     * objectives cannot commit the same stack twice. A branch whose item cannot be read or has no quantity claims
     * nothing; the claim expires on the reservation book's own clock if the branch never settles.
     */
    /**
     * The source bucket a branch's demand should be booked to: the body that carries the item, so the crew snapshot
     * reduces that body's free stock, or shared storage when the stock is only observed there. This keeps carried and
     * storage accounting distinct (a carried claim no longer falsely reduces container stock).
     */
    /**
     * Whether a branch itself claims the stock it names. A physical handover that carries the same item a prerequisite
     * already produced consumes that reservation instead of booking the same physical stack a second time; otherwise
     * the donor's own transfer would be refused as reserved for the objective that ordered it.
     */
    private static boolean branchOwnsReservation(ObjectiveRun run, int index, String item) {
        if (run == null || index < 0 || index >= run.branches.size()) return true;
        ObjectiveBranch spec = run.branches.get(index);
        if (spec == null || !isObjectiveHandoffTool(spec.tool())) return true;
        for (int prerequisite : spec.prerequisites()) {
            if (prerequisite < 0 || prerequisite >= run.branches.size()) continue;
            String produced = dev.friendai.execution.BranchEvidence.expectedItem(
                    run.branches.get(prerequisite).args());
            if (item.equalsIgnoreCase(produced)) return false;
        }
        return true;
    }

    private String objectiveSource(UUID owner, String item) {
        for (CompanionEntity body : runtime.companions().loadedForOwner(owner)) {
            CompanionId id = body.companionId().orElse(null);
            if (id == null) continue;
            int carried = 0;
            for (int slot = 0; slot < body.inventory().getContainerSize(); slot++) {
                var stack = body.inventory().getItem(slot);
                if (stack != null
                        && !stack.isEmpty()
                        && BuiltInRegistries.ITEM
                                .getKey(stack.getItem())
                                .toString()
                                .equals(item)) {
                    carried += stack.getCount();
                }
            }
            if (carried > 0) return id.toString();
        }
        return "storage";
    }

    /**
     * Keeps each open objective's stock claim alive: a long objective outlives the initial expiry, so without renewal
     * its claim would lapse and the same stock could be promised to another order mid-run. Renewal replaces the count
     * (not adds), so re-issuing a branch's demand never multiplies the claim.
     */
    /** Reservation scope of one objective branch, so a settled branch releases only its own remaining claim. */
    private static String objectiveScope(ObjectiveRun run, int index) {
        return "objective:" + run.team + ":" + index;
    }

    private void releaseObjectiveBranchReservation(UUID owner, ObjectiveRun run, int index) {
        crewReservations.releaseScope(owner, objectiveScope(run, index));
    }

    private void releaseObjectiveReservations(UUID owner, ObjectiveRun run) {
        crewReservations.releaseScope(owner, "objective:" + run.team);
        for (int index = 0; index < run.branches.size(); index++) {
            releaseObjectiveBranchReservation(owner, run, index);
        }
    }

    /**
     * Books one branch's remaining demand across the carriers and storage that actually hold it, using CrewStock's
     * single-allocation rule. Recomputing releases this branch's previous rows first, so a renewal never multiplies a
     * claim or hides its own stock; other branches' claims stay additive and reduce what this branch may allocate.
     */
    private void reserveObjectiveStock(
            UUID owner, ObjectiveRun run, int index, String item, int remaining, long now, long expiresAt) {
        String scope = objectiveScope(run, index);
        crewReservations.releaseScope(owner, scope);
        var snapshot = crewStockSnapshot(owner, now);
        var plan = dev.friendai.agent.coordination.CrewStock.plan(snapshot, Map.of(item, remaining));
        Map<String, Integer> claims = new LinkedHashMap<>();
        for (var allocation : plan.allocations()) {
            String source = allocation.worker() == null
                    ? "storage"
                    : allocation.worker().toString();
            claims.merge(source, allocation.count(), Integer::sum);
        }
        int missing = plan.missing().getOrDefault(item, 0);
        if (missing > 0) claims.merge(objectiveSource(owner, item), missing, Integer::sum);
        crewReservations.allocate(owner, scope, item, claims, now, expiresAt);
    }

    private void renewObjectiveReservations() {
        if (sharedObjectives.isEmpty()) return;
        long now = runtime.server().getTickCount();
        long expiresAt = now + OBJECTIVE_RESERVATION_TICKS;
        for (var entry : sharedObjectives.entrySet()) {
            UUID owner = entry.getKey();
            ObjectiveRun run = entry.getValue();
            for (int index = 0; index < run.branches.size(); index++) {
                var branch = run.branches.get(index);
                UUID branchId = run.branchIds.get(index);
                var current = branchId == null
                        ? null
                        : run.board.branches().stream()
                                .filter(row -> row.id().equals(branchId))
                                .findFirst()
                                .orElse(null);
                int remaining =
                        current == null ? branch.requested() : Math.max(0, current.requested() - current.verified());
                if (current != null && (current.terminal() || remaining <= 0)) {
                    releaseObjectiveBranchReservation(owner, run, index);
                    continue;
                }
                if (remaining <= 0) continue;
                String item = dev.friendai.execution.BranchEvidence.expectedItem(branch.args());
                if (item.isBlank() || !branchOwnsReservation(run, index, item)) continue;
                reserveObjectiveStock(owner, run, index, item, remaining, now, expiresAt);
            }
        }
    }

    private void reserveObjective(UUID owner, ObjectiveRun run, ServerPlayer sender) {
        if (owner == null || run == null) return;
        long now = runtime.server().getTickCount();
        long expiresAt = now + OBJECTIVE_RESERVATION_TICKS;
        for (int index = 0; index < run.branches.size(); index++) {
            var branch = run.branches.get(index);
            int remaining = branch.requested();
            UUID branchId = run.branchIds.get(index);
            if (branchId != null) {
                var current = run.board.branches().stream()
                        .filter(row -> row.id().equals(branchId))
                        .findFirst()
                        .orElse(null);
                if (current != null) {
                    remaining = Math.max(0, current.requested() - current.verified());
                    if (current.terminal()) remaining = 0;
                }
            }
            if (remaining <= 0) continue;
            String item = dev.friendai.execution.BranchEvidence.expectedItem(branch.args());
            if (item.isBlank() || !branchOwnsReservation(run, index, item)) continue;
            // Allocate the claim across the real stock carriers and storage so each body's free stock shrinks by
            // exactly what it promised; the ordinary handover path still performs the transfer.
            reserveObjectiveStock(owner, run, index, item, remaining, now, expiresAt);
        }
    }

    /** How long one objective's stock claim lives before the book drops it, if the objective never settles it. */
    private static final long OBJECTIVE_RESERVATION_TICKS = 20 * 60 * 20L;

    private void dispatchObjective(UUID owner) {
        ObjectiveRun run = sharedObjectives.get(owner);
        if (run == null) return;
        ServerPlayer sender = runtime.server().getPlayerList().getPlayer(owner);
        if (sender == null && !run.autonomous) return;
        String callerName = sender == null ? "" : sender.getName().getString();
        for (var branch : run.board.ready()) {
            if (run.autonomous
                    && branch.state() == dev.friendai.agent.coordination.TeamObjective.State.BLOCKED
                    && !OBJECTIVE_WORKER_UNAVAILABLE.equals(branch.blocker())) {
                continue;
            }
            int index = -1;
            for (var entry : run.branchIds.entrySet()) {
                if (entry.getValue().equals(branch.id())) {
                    index = entry.getKey();
                    break;
                }
            }
            if (index < 0 || index >= run.branches.size()) continue;
            ObjectiveBranch spec = run.branches.get(index);
            if (run.autonomous && isBuildTool(spec.tool()) && !runtime.config().freeTime.allowBuilding) {
                run.board.block(branch.id(), "autonomous building is switched off");
                continue;
            }
            if (run.autonomous && !objectiveTargetAllowed(owner, spec)) {
                run.board.block(branch.id(), "the autonomous target is outside the approved travel limits");
                continue;
            }
            CompanionEntity worker = run.autonomous
                    ? autonomousObjectiveWorker(owner, spec.workerName(), run, spec)
                    : objectiveWorker(owner, spec.workerName(), spec);
            if (worker == null) {
                boolean alreadyBlocked = branch.state() == dev.friendai.agent.coordination.TeamObjective.State.BLOCKED
                        && OBJECTIVE_WORKER_UNAVAILABLE.equals(branch.blocker());
                run.board.block(branch.id(), OBJECTIVE_WORKER_UNAVAILABLE);
                if (!alreadyBlocked) {
                    emitTeam(TeamLogEvents.assignment(
                            owner,
                            null,
                            sessionOf(owner),
                            run.team,
                            "refused",
                            branch.id(),
                            null,
                            0L,
                            spec.description(),
                            "no_eligible_worker",
                            spec.requested(),
                            0));
                }
                continue;
            }
            CompanionId workerId = worker.companionId().orElseThrow();
            if (isObjectiveHandoffTool(spec.tool())) {
                dispatchObjectiveHandoff(owner, run, index, branch, spec, worker, callerName);
                continue;
            }
            JsonObject callArgs = objectiveRemainingArgs(spec.args(), branch);
            ToolCall call = new ToolCall("objective-" + branch.id(), spec.tool(), callArgs, callArgs.toString(), null);
            ToolResult started =
                    runtime.sessions().runTool(worker, call, new Caller(owner, callerName, AccessLevel.OWNER));
            if (started.error()) {
                run.board.block(branch.id(), started.content());
                emitTeam(TeamLogEvents.assignment(
                        owner,
                        worker.getUUID(),
                        sessionOf(owner),
                        run.team,
                        "refused",
                        branch.id(),
                        workerId,
                        0L,
                        spec.description(),
                        "tool_rejected",
                        spec.requested(),
                        0));
                continue;
            }
            Job job = null;
            for (Job candidate : worker.executionCoordinator().queue().jobs()) {
                if (!JobQueue.terminal(candidate) && candidate.tool().equals(spec.tool())) {
                    job = candidate;
                }
            }
            if (job == null) {
                run.board.block(branch.id(), "the task did not queue a job");
                continue;
            }
            worker.executionCoordinator().queue().tagTeam(job.id(), run.team);
            var admitted = run.board.admit(branch.id(), workerId, job.id());
            run.jobs.put(new JobKey(workerId, job.id()), index);
            emitTeam(TeamLogEvents.assignment(
                    owner,
                    worker.getUUID(),
                    sessionOf(owner),
                    run.team,
                    "admitted",
                    admitted.id(),
                    workerId,
                    job.id(),
                    spec.description(),
                    "",
                    spec.requested(),
                    0));
        }
        saveObjective(owner, run);
    }

    private static boolean isObjectiveHandoffTool(String tool) {
        return "share_items".equals(tool);
    }

    /**
     * Starts the existing physical handover for a handover branch: the named giver walks over and throws the exact
     * items, the named receiver must actually pick them up, and the branch is admitted outside the local job queue so
     * only a full receipt advances its dependents.
     */
    private void dispatchObjectiveHandoff(
            UUID owner,
            ObjectiveRun run,
            int index,
            dev.friendai.agent.coordination.TeamObjective.Branch branch,
            ObjectiveBranch spec,
            CompanionEntity giver,
            String callerName) {
        JsonObject args = spec.args();
        String receiverName = args.has("name") && args.get("name").isJsonPrimitive()
                ? args.get("name").getAsString().strip()
                : "";
        var entry = runtime.companions()
                .roster()
                .roster()
                .findByName(owner, receiverName)
                .orElse(null);
        CompanionEntity receiver =
                entry == null ? null : runtime.companions().findById(entry.id()).orElse(null);
        String item = dev.friendai.execution.BranchEvidence.expectedItem(args);
        int requested =
                spec.requested() > 0 ? spec.requested() : dev.friendai.execution.BranchEvidence.requestedCount(args);
        String refusal = "";
        boolean waitingWorker = false;
        if (receiver == null
                || receiver == giver
                || !receiver.isAlive()
                || receiver.isRemoved()
                || !eligibleObjectiveWorker(receiver)) {
            refusal = OBJECTIVE_WORKER_UNAVAILABLE;
            waitingWorker = true;
        } else if (receiver.level() != giver.level()) {
            refusal = "the companions are in different dimensions";
        } else if (item.isBlank() || requested <= 0 || requested > HandoffEntry.MAX_COUNT) {
            refusal = "the handover needs a named item and a bounded quantity";
        }
        HandoffRun[] started = new HandoffRun[1];
        if (refusal.isEmpty()) {
            ToolResult result = shareBetween(giver, receiver, List.of(new HandoffEntry(item, requested)), started);
            if (result.error() || started[0] == null) refusal = result.content();
        }
        if (!refusal.isEmpty()) {
            run.board.block(branch.id(), refusal);
            emitTeam(TeamLogEvents.assignment(
                    owner,
                    giver.getUUID(),
                    sessionOf(owner),
                    run.team,
                    "refused",
                    branch.id(),
                    giver.companionId().orElse(null),
                    0L,
                    spec.description(),
                    waitingWorker ? "worker_unavailable" : "handover_refused",
                    requested,
                    0));
            return;
        }
        CompanionId giverId = giver.companionId().orElseThrow();
        CompanionId receiverId = receiver.companionId().orElseThrow();
        var admitted = run.board.admitExternal(branch.id(), giverId);
        if (admitted.state() != dev.friendai.agent.coordination.TeamObjective.State.ADMITTED) {
            run.board.block(branch.id(), "the handover could not be admitted");
            return;
        }
        run.handoffs.put(index, new ObjectiveHandoff(branch.id(), giverId, receiverId, started[0], requested));
        emitTeam(TeamLogEvents.assignment(
                owner,
                giver.getUUID(),
                sessionOf(owner),
                run.team,
                "admitted",
                admitted.id(),
                giverId,
                0L,
                spec.description(),
                "",
                requested,
                0));
    }

    /** Settles physical handover branches once their throw and pickup receipt has settled. */
    private void tickObjectiveHandoffs() {
        if (sharedObjectives.isEmpty()) return;
        for (UUID owner : new ArrayList<>(sharedObjectives.keySet())) {
            ObjectiveRun run = sharedObjectives.get(owner);
            if (run == null || run.handoffs.isEmpty()) continue;
            boolean changed = false;
            for (Integer index : new ArrayList<>(run.handoffs.keySet())) {
                ObjectiveHandoff handoff = run.handoffs.get(index);
                if (handoff == null || !handoff.run().settled()) continue;
                run.handoffs.remove(index);
                changed = true;
                var branch = run.board.branches().stream()
                        .filter(row -> row.id().equals(handoff.branchId()))
                        .findFirst()
                        .orElse(null);
                if (branch == null || branch.terminal()) continue;
                UUID giverUuid = runtime.companions()
                        .findById(handoff.giver())
                        .map(CompanionEntity::getUUID)
                        .orElse(null);
                if (handoff.run().fullyReceived()) {
                    run.board.verify(branch.id(), handoff.requested());
                    emitTeam(TeamLogEvents.outcome(
                            owner,
                            giverUuid,
                            sessionOf(owner),
                            run.team,
                            branch.id(),
                            handoff.giver(),
                            0L,
                            "success",
                            handoff.requested(),
                            handoff.requested(),
                            0,
                            false));
                } else {
                    String reason = "the handed-over items were not fully received";
                    run.board.cancel(branch.id(), reason);
                    settleDependentBranches(owner, run, branch.id(), reason);
                    emitTeam(TeamLogEvents.outcome(
                            owner,
                            giverUuid,
                            sessionOf(owner),
                            run.team,
                            branch.id(),
                            handoff.giver(),
                            0L,
                            "failed",
                            handoff.requested(),
                            branch.verified(),
                            Math.max(0, handoff.requested() - branch.verified()),
                            true));
                }
                releaseObjectiveBranchReservation(owner, run, index);
            }
            if (changed) {
                dispatchObjective(owner);
                finishObjectiveIfSettled(owner, run);
            }
        }
    }

    private static boolean isExplicitPlacementBranch(ObjectiveBranch spec) {
        if (spec == null || !"place_block".equals(spec.tool()) || spec.args() == null) return false;
        JsonObject args = spec.args();
        return args.has("block")
                && args.get("block").isJsonPrimitive()
                && args.get("block").getAsJsonPrimitive().isString()
                && numeric(args, "x")
                && numeric(args, "y")
                && numeric(args, "z");
    }

    private static boolean numeric(JsonObject args, String key) {
        return args.has(key)
                && args.get(key).isJsonPrimitive()
                && args.get(key).getAsJsonPrimitive().isNumber();
    }

    /**
     * Whether an explicit placement branch's target cell really holds the requested block inside an allowed site for
     * this autonomous worker. A task success alone never closes the branch when the block is missing or misplaced.
     */
    private boolean placementVerified(CompanionId worker, ObjectiveBranch spec) {
        CompanionEntity body = runtime.companions().findById(worker).orElse(null);
        if (body == null || !(body.level() instanceof ServerLevel level)) return false;
        JsonObject args = spec.args();
        BlockPos at = new BlockPos(
                args.get("x").getAsInt(),
                args.get("y").getAsInt(),
                args.get("z").getAsInt());
        String block = args.get("block").getAsString().strip().toLowerCase(java.util.Locale.ROOT);
        if (!level.hasChunkAt(at)) return false;
        String actual = BuiltInRegistries.BLOCK
                .getKey(level.getBlockState(at).getBlock())
                .toString();
        if (!actual.equals(block)) return false;
        UUID owner = body.ownerUuid();
        if (owner == null) return false;
        var policy = dev.friendai.agent.autonomy.AutonomyBounds.Policy.from(
                runtime.config().freeTime.toSettings());
        var places = runtime.placeService().book(body).all();
        var point = new dev.friendai.foundation.spatial.Pos(at.getX(), at.getY(), at.getZ());
        String dimension = level.dimension().identifier().toString();
        if (dev.friendai.agent.autonomy.AutonomyBounds.refusal(policy, places, dimension, point, "place_block")
                != null) {
            return false;
        }
        var blocked = dev.friendai.foundation.places.PlaceProtection.blocker(
                        places, dimension, point, "place_block", true)
                .orElse(null);
        return blocked == null || namedPlace(policy.buildPlaces(), blocked);
    }

    private static boolean namedPlace(List<String> names, dev.friendai.foundation.places.Place place) {
        if (names == null || names.isEmpty() || place == null) return false;
        String wanted = place.name().strip().toLowerCase(java.util.Locale.ROOT);
        if (names.contains(wanted)) return true;
        for (String alias : place.aliases()) {
            if (alias != null && names.contains(alias.strip().toLowerCase(java.util.Locale.ROOT))) return true;
        }
        return false;
    }

    /** Autonomous objective branches stay inside the owner's live approved travel limits before dispatch. */
    private boolean objectiveTargetAllowed(UUID owner, ObjectiveBranch spec) {
        if (spec == null || spec.args() == null) return true;
        var first = runtime.companions().loadedForOwner(owner);
        if (first.isEmpty()) return false;
        CompanionEntity body = first.getFirst();
        var config = runtime.config();
        var policy = dev.friendai.agent.autonomy.AutonomyBounds.Policy.from(config.freeTime.toSettings());
        if (policy.travelLimitBlocks() <= 0) return true;
        var places = runtime.placeService().book(body).all();
        String dimension = body.level().dimension().identifier().toString();
        var args = spec.args();
        if (args.has("x")
                && args.has("y")
                && args.has("z")
                && args.get("x").isJsonPrimitive()
                && args.get("y").isJsonPrimitive()
                && args.get("z").isJsonPrimitive()) {
            try {
                var at = new dev.friendai.foundation.spatial.Pos(
                        (int) Math.floor(args.get("x").getAsDouble()),
                        (int) Math.floor(args.get("y").getAsDouble()),
                        (int) Math.floor(args.get("z").getAsDouble()));
                if (dev.friendai.agent.autonomy.AutonomyBounds.travelRefusal(policy, places, dimension, at) != null) {
                    return false;
                }
            } catch (RuntimeException invalid) {
                return false;
            }
        }
        if (args.has("place") && args.get("place").isJsonPrimitive()) {
            String name = args.get("place").getAsString();
            for (var place : places) {
                if (place.name().equalsIgnoreCase(name)
                        || place.aliases().stream().anyMatch(a -> a.equalsIgnoreCase(name))) {
                    var at = new dev.friendai.foundation.spatial.Pos(
                            place.anchor().x(),
                            place.anchor().y(),
                            place.anchor().z());
                    if (dev.friendai.agent.autonomy.AutonomyBounds.travelRefusal(policy, places, dimension, at)
                            != null) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private CompanionEntity autonomousObjectiveWorker(
            UUID owner, String workerName, ObjectiveRun run, ObjectiveBranch spec) {
        // A stopped sibling is never restarted by an autonomous objective; only new owner work releases its stop.
        Set<CompanionId> busy = new HashSet<>();
        for (var branch : run.board.branches()) {
            if (branch.state() == dev.friendai.agent.coordination.TeamObjective.State.ADMITTED
                    && branch.worker() != null) {
                busy.add(branch.worker());
            }
        }
        if (workerName != null && !workerName.isBlank()) {
            var entry = runtime.companions()
                    .roster()
                    .roster()
                    .findByName(owner, workerName)
                    .orElse(null);
            if (entry == null || busy.contains(entry.id())) return null;
            CompanionEntity body = runtime.companions().findById(entry.id()).orElse(null);
            return eligibleObjectiveWorker(body) && !body.executionCoordinator().stoppedByOrder() ? body : null;
        }
        List<CompanionEntity> candidates = new ArrayList<>();
        for (CompanionEntity body : runtime.companions().loadedForOwner(owner)) {
            CompanionId id = body.companionId().orElse(null);
            if (id == null || busy.contains(id)) continue;
            if (eligibleObjectiveWorker(body) && !body.executionCoordinator().stoppedByOrder()) candidates.add(body);
        }
        return bestObjectiveWorker(owner, spec, candidates);
    }

    private CompanionEntity objectiveWorker(UUID owner, String workerName, ObjectiveBranch spec) {
        var roster = runtime.companions().roster().roster();
        if (workerName != null && !workerName.isBlank()) {
            var entry = roster.findByName(owner, workerName).orElse(null);
            if (entry == null) return null;
            CompanionEntity body = runtime.companions().findById(entry.id()).orElse(null);
            return eligibleObjectiveWorker(body) ? body : null;
        }
        List<CompanionEntity> candidates = new ArrayList<>();
        for (CompanionEntity body : runtime.companions().loadedForOwner(owner)) {
            if (eligibleObjectiveWorker(body)) candidates.add(body);
        }
        return bestObjectiveWorker(owner, spec, candidates);
    }

    /**
     * The eligible worker with the lowest expected completion and handover cost for one branch: distance to the
     * branch target, carried tool condition, demonstrated experience and roster order as a stable tie-break.
     */
    private CompanionEntity bestObjectiveWorker(UUID owner, ObjectiveBranch spec, List<CompanionEntity> candidates) {
        if (candidates.isEmpty()) return null;
        CompanionEntity best = null;
        double bestScore = Double.MAX_VALUE;
        for (CompanionEntity body : candidates) {
            double score = objectiveWorkerScore(owner, body, spec);
            if (best == null || score < bestScore - 1.0e-6) {
                best = body;
                bestScore = score;
            }
        }
        return best;
    }

    private double objectiveWorkerScore(UUID owner, CompanionEntity body, ObjectiveBranch spec) {
        double score = 0.0;
        if (spec != null) {
            net.minecraft.world.phys.Vec3 target = objectiveBranchTarget(body, spec);
            if (target != null) {
                score += Math.sqrt(body.distanceToSqr(target)) * 0.5;
            }
            String tool = spec.tool() == null ? "" : spec.tool().toLowerCase(java.util.Locale.ROOT);
            var category = WorkExperience.categoryOf(tool);
            if (category != null && body.companionId().isPresent()) {
                score -= runtime.memory()
                                .book(owner)
                                .companionExperience(body.companionId().get())
                                .level(category)
                        * 2.0;
            }
            score += objectiveToolPenalty(body, tool);
        }
        return score;
    }

    private net.minecraft.world.phys.Vec3 objectiveBranchTarget(CompanionEntity body, ObjectiveBranch spec) {
        if (spec == null || spec.args() == null) return null;
        var args = spec.args();
        if (args.has("x")
                && args.has("y")
                && args.has("z")
                && args.get("x").isJsonPrimitive()
                && args.get("y").isJsonPrimitive()
                && args.get("z").isJsonPrimitive()) {
            try {
                return new net.minecraft.world.phys.Vec3(
                        args.get("x").getAsDouble(),
                        args.get("y").getAsDouble(),
                        args.get("z").getAsDouble());
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        if (args.has("place") && args.get("place").isJsonPrimitive()) {
            String name = args.get("place").getAsString();
            for (var place : runtime.placeService().book(body).all()) {
                if (place.name().equalsIgnoreCase(name)
                        || place.aliases().stream().anyMatch(alias -> alias.equalsIgnoreCase(name))) {
                    return new net.minecraft.world.phys.Vec3(
                            place.anchor().x() + 0.5,
                            place.anchor().y(),
                            place.anchor().z() + 0.5);
                }
            }
        }
        return null;
    }

    private static double objectiveToolPenalty(CompanionEntity body, String tool) {
        net.minecraft.tags.TagKey<net.minecraft.world.item.Item> needed = null;
        if (tool.startsWith("mine") || tool.startsWith("dig") || tool.equals("excavate")) {
            needed = net.minecraft.tags.ItemTags.PICKAXES;
        } else if (tool.contains("fell")
                || tool.contains("wood")
                || tool.equals("chop_tree")
                || tool.equals("collect_wood")) {
            needed = net.minecraft.tags.ItemTags.AXES;
        } else if (tool.startsWith("attack") || tool.equals("defend") || tool.equals("protect")) {
            needed = net.minecraft.tags.ItemTags.SWORDS;
        } else if (tool.startsWith("farm") || tool.startsWith("till") || tool.startsWith("harvest")) {
            needed = net.minecraft.tags.ItemTags.HOES;
        }
        if (needed == null) return 0.0;
        double bestCondition = -1.0;
        net.minecraft.tags.TagKey<net.minecraft.world.item.Item> wanted = needed;
        for (int slot = 0; slot < body.inventory().getContainerSize(); slot++) {
            var stack = body.inventory().getItem(slot);
            if (stack.isEmpty() || !stack.is(wanted)) continue;
            double condition = !stack.isDamageableItem() || stack.getMaxDamage() <= 0
                    ? 1.0
                    : (stack.getMaxDamage() - stack.getDamageValue()) / (double) stack.getMaxDamage();
            bestCondition = Math.max(bestCondition, condition);
        }
        if (bestCondition < 0.0) return 5_000.0;
        if (bestCondition < 0.05) return 2_000.0;
        return (1.0 - bestCondition) * 40.0;
    }

    private static boolean eligibleObjectiveWorker(CompanionEntity body) {
        if (body == null || !body.isAlive() || body.isRemoved()) return false;
        ExecutionCoordinator runner = body.executionCoordinator();
        return !runner.paused() && !runner.suspended() && !runner.hasWork() && body.getTarget() == null;
    }

    /** Reserves the still-outstanding demand of one branch after partial verified progress. */
    private void reserveObjectiveBranch(UUID owner, ObjectiveRun run, int index, long now) {
        if (owner == null || run == null || index < 0 || index >= run.branches.size()) return;
        ObjectiveBranch branch = run.branches.get(index);
        UUID branchId = run.branchIds.get(index);
        int remaining = branch.requested();
        if (branchId != null) {
            remaining = run.board.branches().stream()
                    .filter(row -> row.id().equals(branchId))
                    .findFirst()
                    .map(row -> Math.max(0, row.requested() - row.verified()))
                    .orElse(remaining);
        }
        if (remaining <= 0) {
            releaseObjectiveBranchReservation(owner, run, index);
            return;
        }
        String item = dev.friendai.execution.BranchEvidence.expectedItem(branch.args());
        if (item.isBlank() || !branchOwnsReservation(run, index, item)) return;
        reserveObjectiveStock(owner, run, index, item, remaining, now, now + OBJECTIVE_RESERVATION_TICKS);
    }

    /** Releases claims and cancels every branch that depends on a failed or cancelled prerequisite. */
    private void settleDependentBranches(UUID owner, ObjectiveRun run, UUID prerequisiteId, String reason) {
        if (run == null || prerequisiteId == null) return;
        for (var dependent : run.board.settleDependents(prerequisiteId, reason)) {
            for (int index = 0; index < run.branches.size(); index++) {
                if (dependent.id().equals(run.branchIds.get(index))) {
                    releaseObjectiveBranchReservation(owner, run, index);
                    break;
                }
            }
        }
    }

    /**
     * Reduces a reissued branch's arguments to the quantity still outstanding, so a partial receipt never asks the
     * worker for the whole original demand again.
     */
    private static JsonObject objectiveRemainingArgs(
            JsonObject original, dev.friendai.agent.coordination.TeamObjective.Branch branch) {
        if (original == null) return new JsonObject();
        JsonObject args = original.deepCopy();
        if (branch == null || branch.requested() <= 0 || branch.verified() <= 0) return args;
        int remaining = Math.max(1, branch.requested() - branch.verified());
        if (args.has("count")
                && args.get("count").isJsonPrimitive()
                && args.get("count").getAsJsonPrimitive().isNumber()) {
            args.addProperty("count", remaining);
            return args;
        }
        if (args.has("items") && args.get("items").isJsonArray()) {
            int left = remaining;
            JsonArray items = args.getAsJsonArray("items");
            for (int i = 0; i < items.size(); i++) {
                if (!items.get(i).isJsonObject()) continue;
                JsonObject entry = items.get(i).getAsJsonObject();
                int want = entry.has("count")
                                && entry.get("count").isJsonPrimitive()
                                && entry.get("count").getAsJsonPrimitive().isNumber()
                        ? Math.max(0, entry.get("count").getAsInt())
                        : 1;
                int give = Math.min(want, left);
                entry.addProperty("count", give);
                left -= give;
                if (left <= 0) {
                    // Drop rows beyond the outstanding total.
                    JsonArray kept = new JsonArray();
                    for (int j = 0; j <= i; j++) {
                        JsonElement row = items.get(j);
                        if (row.isJsonObject()
                                && row.getAsJsonObject().get("count").getAsInt() <= 0) continue;
                        kept.add(row);
                    }
                    args.add("items", kept);
                    break;
                }
            }
        }
        return args;
    }

    private boolean settleSharedObjective(
            UUID owner,
            CompanionId worker,
            long jobId,
            TaskDisposition disposition,
            Optional<TaskWorkResult> workResult) {
        ObjectiveRun run = sharedObjectives.get(owner);
        if (run == null) return false;
        Integer index = run.jobs.remove(new JobKey(worker, jobId));
        if (index == null) return false;
        var branches = run.board.branches();
        var branch = branches.stream()
                .filter(row -> row.jobId() == jobId
                        && row.worker() != null
                        && row.worker().equals(worker))
                .findFirst()
                .orElse(null);
        if (branch == null) return true;
        ObjectiveBranch spec = run.branches.get(index);
        boolean success = disposition == TaskDisposition.SUCCESS;
        String blocker = "";
        if (success && isExplicitPlacementBranch(spec) && !placementVerified(worker, spec)) {
            success = false;
            blocker = "the placed block was not verified at the approved site";
        }
        if (success) {
            int requested = spec.requested();
            int already = branch.verified();
            int outstanding = requested > 0 ? Math.max(1, requested - already) : 0;
            // A finished branch is credited only for what its receipt proves: a zero or absent effect leaves it
            // incomplete, and a partial receipt credits exactly the measured amount.
            dev.friendai.execution.BranchEvidence.Evidence evidence = dev.friendai.execution.BranchEvidence.of(
                    run.branches.get(index).role(),
                    outstanding,
                    run.branches.get(index).tool(),
                    dev.friendai.execution.BranchEvidence.expectedItem(
                            run.branches.get(index).args()),
                    true,
                    workResult);
            if (evidence.advances() && evidence.verified() > 0) {
                int total = requested > 0 ? Math.min(requested, already + evidence.verified()) : evidence.verified();
                run.board.verify(branch.id(), total);
            } else if (evidence.advances()) {
                // A non-quantity branch has no count to hold; its confirmed effect is the branch's demand.
                run.board.verify(branch.id(), Math.max(1, already + 1));
            } else {
                String reason = evidence.note().isBlank() ? "no verified effect" : evidence.note();
                run.board.cancel(branch.id(), reason);
                releaseObjectiveBranchReservation(owner, run, index);
                settleDependentBranches(owner, run, branch.id(), reason);
            }
            emitSharedBranchEvidence(owner, run, branch, evidence, worker, jobId);
            java.util.UUID branchKey = branch.id();
            var updated = run.board.branches().stream()
                    .filter(row -> row.id().equals(branchKey))
                    .findFirst()
                    .orElse(branch);
            if (evidence.advances() && !updated.terminal()) {
                if (updated.verified() > 0 && updated.requested() > updated.verified()) {
                    int tries = run.retries.merge(index, 1, Integer::sum);
                    if (tries <= MAX_OBJECTIVE_BRANCH_RETRIES) {
                        // Only the outstanding remainder goes back to dispatch, with its claim reduced to match.
                        run.board.retryRemaining(branch.id());
                        reserveObjectiveBranch(owner, run, index, clock());
                    } else {
                        String reason = "incomplete after " + tries + " attempt(s): " + updated.verified() + "/"
                                + updated.requested();
                        run.board.cancel(branch.id(), reason);
                        releaseObjectiveBranchReservation(owner, run, index);
                        settleDependentBranches(owner, run, branch.id(), reason);
                    }
                } else {
                    releaseObjectiveBranchReservation(owner, run, index);
                }
            } else if (updated.terminal()) {
                releaseObjectiveBranchReservation(owner, run, index);
            }
            branch = updated;
        } else {
            if (blocker.isBlank()) {
                blocker = workResult
                        .map(TaskWorkResult::blocker)
                        .filter(text -> !text.isBlank())
                        .orElse("task failed");
            }
            run.board.cancel(branch.id(), blocker);
            releaseObjectiveBranchReservation(owner, run, index);
            settleDependentBranches(owner, run, branch.id(), blocker);
        }
        emitTeam(TeamLogEvents.outcome(
                owner,
                runtime.companions()
                        .findById(worker)
                        .map(CompanionEntity::getUUID)
                        .orElse(null),
                sessionOf(owner),
                run.team,
                branch.id(),
                worker,
                jobId,
                disposition == null ? "" : disposition.name().toLowerCase(java.util.Locale.ROOT),
                branch.requested(),
                branch.verified(),
                Math.max(0, branch.requested() - branch.verified()),
                !success));
        dispatchObjective(owner);
        finishObjectiveIfSettled(owner, run);
        return true;
    }

    /** Releases a shared objective and emits its terminal event once every branch is verified or cancelled. */
    private void finishObjectiveIfSettled(UUID owner, ObjectiveRun run) {
        if (run == null || !sharedObjectives.containsKey(owner)) return;
        var currentBranches = run.board.branches();
        if (!run.board.complete() && currentBranches.stream().anyMatch(row -> !row.terminal())) return;
        releaseObjectiveReservations(owner, run);
        clearObjective(owner);
        emitTeam(TeamLogEvents.objective(
                owner, null, sessionOf(owner), run.team, "shared", run.board.objective(), run.branches.size(), 0));
        sharedObjectives.remove(owner);
        if (run.board.complete()) {
            completedObjectives.add(owner);
        } else {
            completedObjectives.remove(owner);
        }
    }

    /**
     * Starts distinct scouting sectors for the owner's free companions: each gets an ordinary search task with a
     * different compass heading, sharing the owner's existing resource knowledge and coverage. Covered or claimed
     * sectors are skipped, so two scouts do not rescan the same ground.
     */
    public int startScoutAssignments(ServerPlayer sender, String resource, int rings) {
        if (sender == null || resource == null || resource.isBlank()) return 0;
        UUID owner = sender.getUUID();
        List<CompanionEntity> crew = new ArrayList<>();
        List<CompanionId> ids = new ArrayList<>();
        for (CompanionEntity body : runtime.companions().loadedForOwner(owner)) {
            CompanionId id = body.companionId().orElse(null);
            if (id != null && eligibleObjectiveWorker(body)) {
                crew.add(body);
                ids.add(id);
            }
        }
        var assignments = dev.friendai.agent.coordination.ScoutSectors.plan(ids, rings, Set.of(), Set.of());
        int started = 0;
        for (var assignment : assignments) {
            CompanionEntity body = crew.stream()
                    .filter(candidate -> candidate.companionId().orElse(null) != null
                            && candidate.companionId().orElse(null).equals(assignment.scout()))
                    .findFirst()
                    .orElse(null);
            if (body == null) continue;
            JsonObject args = new JsonObject();
            args.addProperty("resource", resource.strip());
            args.addProperty("strategy", "auto");
            args.addProperty("scope", "expedition");
            args.addProperty("heading", assignment.sector().direction().name().toLowerCase(java.util.Locale.ROOT));
            ToolCall call = new ToolCall("scout-" + UUID.randomUUID(), "search_resource", args, args.toString(), null);
            ToolResult result = runtime.sessions()
                    .runTool(body, call, new Caller(owner, sender.getName().getString(), AccessLevel.OWNER));
            if (!result.error()) started++;
        }
        return started;
    }

    /**
     * Grounded shared base agenda: reads the owner's house/farm/storage places, actual beds, light and stations near
     * the base, observed storage and the crew's food stock, then reports the next unmet shared milestone for the
     * leader and free-time planners.
     */
    public String baseAgendaSummary(UUID owner) {
        if (owner == null) return "";
        List<CompanionEntity> crew = runtime.companions().loadedForOwner(owner);
        if (crew.isEmpty()) return "Shared base: no loaded companion to inspect.";
        var facilitiesBase =
                dev.friendai.server.agent.DevelopmentFactsBuilder.probeFacilities(runtime.placeService(), crew, owner);
        if (facilitiesBase == null) {
            return "Shared base: base site is not loaded; facilities are unknown.";
        }
        int food = 0;
        for (CompanionEntity body : crew) {
            for (int slot = 0; slot < body.inventory().getContainerSize(); slot++) {
                var stack = body.inventory().getItem(slot);
                if (stack == null || stack.isEmpty()) continue;
                if (stack.is(net.minecraft.world.item.Items.BREAD)
                        || stack.is(net.minecraft.world.item.Items.COOKED_BEEF)
                        || stack.is(net.minecraft.world.item.Items.COOKED_PORKCHOP)
                        || stack.is(net.minecraft.world.item.Items.COOKED_CHICKEN)
                        || stack.is(net.minecraft.world.item.Items.COOKED_MUTTON)
                        || stack.is(net.minecraft.world.item.Items.BAKED_POTATO)
                        || stack.is(net.minecraft.world.item.Items.CARROT)
                        || stack.is(net.minecraft.world.item.Items.APPLE)) {
                    food += stack.getCount();
                }
            }
        }
        var facilities = new dev.friendai.agent.autonomy.BaseAgenda.Facilities(
                facilitiesBase.sheltered(),
                facilitiesBase.beds(),
                crew.size(),
                food,
                facilitiesBase.lightSources(),
                facilitiesBase.storageSlots(),
                facilitiesBase.craftingStations());
        var plan = dev.friendai.agent.autonomy.BaseAgenda.plan(facilities, crew.size());
        if (plan.complete()) return "Shared base: all core facilities are present.";
        var next = dev.friendai.agent.autonomy.BaseAgenda.next(plan);
        return next == null ? "Shared base: no next step." : "Shared base next: " + next.work() + ".";
    }

    /** The active or most recent crew report, for the menu and tests. */
    public Optional<TeamAssignment.Report> teamReport(UUID owner) {
        TeamRun run = owner == null ? null : teamRuns.get(owner);
        if (run != null) {
            return Optional.of(reportOf(run));
        }
        TeamResult result = owner == null ? null : lastTeamResults.get(owner);
        return result == null ? Optional.empty() : Optional.of(result.report());
    }

    /** The active or most recent per-assignment receipts, oldest first. */
    public List<TeamAssignment.Outcome> teamOutcomes(UUID owner) {
        TeamRun run = owner == null ? null : teamRuns.get(owner);
        if (run != null) {
            return List.copyOf(run.outcomes);
        }
        TeamResult result = owner == null ? null : lastTeamResults.get(owner);
        return result == null ? List.of() : result.outcomes();
    }

    private void finish(TeamRun run) {
        if (run.finished) return;
        run.finished = true;
        TeamAssignment.Report report = reportOf(run);
        int blocked = report.blocked();
        logTeamReport(run, report, blocked);
        remember(run.owner, new TeamResult(report, List.copyOf(run.outcomes)));
    }

    /** Records a finished crew or delegated order in the structured debug log and the game log, never in chat. */
    private void logTeamReport(TeamRun run, TeamAssignment.Report report, int blocked) {
        String kind = run.delegated ? "delegation" : "crew";
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("kind", kind);
        facts.put("team", run.team);
        facts.put("phase", "terminal");
        facts.put("workers", Integer.toString(report.workers()));
        facts.put("requested", Integer.toString(report.requested()));
        facts.put("verified", Integer.toString(report.verified()));
        facts.put("remaining", Integer.toString(report.remaining()));
        facts.put("blocked", Integer.toString(blocked));
        runtime.sessions()
                .debug()
                .pipeline()
                .emit(new LogRecord(
                        0L,
                        0L,
                        LogLevel.INFO,
                        LogCategory.TASK,
                        LogKind.TASK,
                        LogEvents.TEAM_REPORT,
                        run.owner,
                        null,
                        runtime.sessions().logSession(run.owner),
                        0L,
                        0L,
                        0L,
                        0L,
                        "",
                        0L,
                        -1L,
                        "team report (" + kind + "): "
                                + report.verified() + " of " + report.requested() + " verified, "
                                + report.remaining() + " remaining, " + blocked + " blocked",
                        facts,
                        null));
        FriendaiMod.LOGGER.info(
                "Team order finished for {} ({}): {} of {} verified, {} remaining, {} blocked, {} worker(s)",
                playerName(run.owner),
                kind,
                report.verified(),
                report.requested(),
                report.remaining(),
                blocked,
                report.workers());
    }

    /** The pure summary plus the assignments that could not be enqueued at all, which have no job receipt. */
    private static TeamAssignment.Report reportOf(TeamRun run) {
        TeamAssignment.Report report = TeamAssignment.summarize(run.outcomes);
        int waiting = run.unassignedTargets.size();
        if (run.blockedWithoutJob == 0 && waiting == 0) {
            return report;
        }
        return new TeamAssignment.Report(
                report.requested() + waiting,
                report.verified(),
                report.remaining() + waiting,
                report.workers(),
                report.blocked() + run.blockedWithoutJob);
    }

    private void remember(UUID owner, TeamResult result) {
        lastTeamResults.remove(owner);
        lastTeamResults.put(owner, result);
        while (lastTeamResults.size() > MAX_TEAM_RESULTS) {
            var iterator = lastTeamResults.keySet().iterator();
            if (!iterator.hasNext()) {
                break;
            }
            iterator.next();
            iterator.remove();
        }
    }

    private String playerName(UUID owner) {
        ServerPlayer player = runtime.server().getPlayerList().getPlayer(owner);
        return player == null ? "" : player.getName().getString();
    }

    private record PendingAssignment(TeamAssignment.Assignment assignment, String type) {}

    private record IdleTeammate(CompanionEntity body, CompanionId id, double distance, long creation) {}

    private record QueuedTeammateSlice(IdleTeammate target, long planId, List<Job> jobs) {}

    private record DelegatedCall(String tool, JsonObject arguments) {}

    private record JobKey(CompanionId worker, long jobId) {}

    private record CrewPlan(
            TeamAssignment.Decision decision,
            Map<String, String> types,
            TeamAssignment.TeamOrder order,
            List<TeamAssignment.WorkTarget> targets) {}

    private record TeamResult(TeamAssignment.Report report, List<TeamAssignment.Outcome> outcomes) {}

    /** Test hook: drops in-memory objective state so the next read restores it from the persisted record. */
    void forgetLoadedObjectiveForRestoreTest(UUID owner) {
        sharedObjectives.remove(owner);
        completedObjectives.remove(owner);
        objectiveOwnersLoaded.remove(owner);
        savedObjectivePayloads.remove(owner);
        if (owner != null && runtime.objectives() != null) pendingObjectiveRestores.add(owner);
    }

    /** Queues one owner's saved objective for the next team tick when a companion body loads. */
    public void onCompanionLoaded(UUID owner) {
        if (owner == null || objectiveOwnersLoaded.contains(owner)) return;
        pendingObjectiveRestores.add(owner);
    }

    private void restorePendingObjectives() {
        if (pendingObjectiveRestores.isEmpty()) return;
        for (UUID owner : new ArrayList<>(pendingObjectiveRestores)) {
            pendingObjectiveRestores.remove(owner);
            ensureObjectiveLoaded(owner);
        }
    }

    private void saveObjective(UUID owner, ObjectiveRun run) {
        if (owner == null || run == null || runtime.objectives() == null) return;
        if (sharedObjectives.get(owner) != run) return;
        ObjectiveSave.Objective objective = objectiveSave(run);
        String payload = ObjectiveSave.encode(objective);
        if (payload.equals(savedObjectivePayloads.get(owner))) return;
        try {
            runtime.objectives().save(owner, objective);
            savedObjectivePayloads.put(owner, payload);
        } catch (RuntimeException tooLargeOrInvalid) {
            FriendaiMod.LOGGER.warn("Could not persist shared objective for {}", owner, tooLargeOrInvalid);
        }
    }

    private void clearObjective(UUID owner) {
        if (owner == null || runtime.objectives() == null) return;
        savedObjectivePayloads.remove(owner);
        runtime.objectives().clear(owner);
    }

    private ObjectiveSave.Objective objectiveSave(ObjectiveRun run) {
        List<ObjectiveSave.Branch> rows = new ArrayList<>();
        for (int i = 0; i < run.branches.size(); i++) {
            ObjectiveBranch spec = run.branches.get(i);
            UUID id = run.branchIds.get(i);
            var branch = run.board.branches().stream()
                    .filter(row -> row.id().equals(id))
                    .findFirst()
                    .orElse(null);
            if (branch == null) continue;
            rows.add(new ObjectiveSave.Branch(
                    branch.id(),
                    branch.role(),
                    branch.description(),
                    spec.workerName(),
                    spec.tool(),
                    spec.args(),
                    spec.prerequisites(),
                    branch.requested(),
                    branch.verified(),
                    branch.state(),
                    branch.blocker(),
                    branch.worker(),
                    branch.jobId()));
        }
        return new ObjectiveSave.Objective(run.board.objective(), run.team, run.autonomous, rows, run.retries);
    }

    /**
     * Loads one owner's saved shared objective once per runtime, rebuilds its dependency board, reattaches restored
     * non-terminal jobs and reissues only work that was not verified before the restart.
     */
    private void ensureObjectiveLoaded(UUID owner) {
        if (owner == null || !objectiveOwnersLoaded.add(owner)) return;
        if (runtime.objectives() == null || sharedObjectives.containsKey(owner)) return;
        Optional<ObjectiveSave.Objective> saved = runtime.objectives().load(owner);
        if (saved.isEmpty()) return;
        ObjectiveRun run;
        try {
            run = restoreObjectiveRun(owner, saved.get());
        } catch (RuntimeException invalid) {
            clearObjective(owner);
            return;
        }
        sharedObjectives.put(owner, run);
        reconcileObjectiveRun(owner, run);
        reserveObjective(owner, run, null);
        boolean active = run.board.branches().stream().anyMatch(row -> !row.terminal());
        if (!active) {
            finishObjectiveIfSettled(owner, run);
            return;
        }
        saveObjective(owner, run);
        dispatchObjective(owner);
        finishObjectiveIfSettled(owner, run);
    }

    private ObjectiveRun restoreObjectiveRun(UUID owner, ObjectiveSave.Objective saved) {
        List<ObjectiveBranch> specs = new ArrayList<>();
        List<dev.friendai.agent.coordination.TeamObjective.Branch> branches = new ArrayList<>();
        Map<Integer, UUID> ids = new LinkedHashMap<>();
        for (int i = 0; i < saved.branches().size(); i++) {
            ObjectiveSave.Branch row = saved.branches().get(i);
            ids.put(i, row.id());
            List<UUID> prerequisiteIds = new ArrayList<>();
            for (int prerequisite : row.prerequisites()) {
                UUID resolved = ids.get(prerequisite);
                if (resolved == null) throw new IllegalArgumentException("unknown restored prerequisite");
                prerequisiteIds.add(resolved);
            }
            specs.add(new ObjectiveBranch(
                    row.role(),
                    row.description(),
                    row.workerName(),
                    row.tool(),
                    row.args(),
                    -1,
                    row.requested(),
                    row.prerequisites()));
            branches.add(new dev.friendai.agent.coordination.TeamObjective.Branch(
                    row.id(),
                    row.role(),
                    row.description(),
                    prerequisiteIds.isEmpty() ? null : prerequisiteIds.getFirst(),
                    row.worker(),
                    row.jobId(),
                    row.state(),
                    row.requested(),
                    row.verified(),
                    row.blocker(),
                    prerequisiteIds));
        }
        var board = dev.friendai.agent.coordination.TeamObjective.restore(owner, saved.objective(), branches);
        ObjectiveRun run = new ObjectiveRun(board, List.copyOf(specs), saved.team(), saved.autonomous());
        run.branchIds.putAll(ids);
        run.retries.putAll(saved.retries());
        return run;
    }

    /**
     * Reconciles one restored objective with the restored local queues: a live job is reattached once with its
     * worker attribution, an interrupted branch is reissued under the existing retry bound, and a direct handover
     * that cannot survive memory loss settles honestly so dependents do not wait forever.
     */
    private void reconcileObjectiveRun(UUID owner, ObjectiveRun run) {
        boolean changed = false;
        for (int i = 0; i < run.branches.size(); i++) {
            UUID id = run.branchIds.get(i);
            ObjectiveBranch spec = run.branches.get(i);
            var branch = run.board.branches().stream()
                    .filter(row -> row.id().equals(id))
                    .findFirst()
                    .orElse(null);
            if (branch == null || branch.state() != dev.friendai.agent.coordination.TeamObjective.State.ADMITTED)
                continue;
            if (branch.worker() == null) {
                if (requeueRestoredBranch(owner, run, i, branch, "the restored branch lost its worker")) changed = true;
                continue;
            }
            if (isObjectiveHandoffTool(spec.tool())) {
                String reason = "the handover was interrupted by a restart";
                run.board.cancel(id, reason);
                releaseObjectiveBranchReservation(owner, run, i);
                settleDependentBranches(owner, run, id, reason);
                changed = true;
                continue;
            }
            CompanionEntity body =
                    runtime.companions().findById(branch.worker()).orElse(null);
            Job job = body == null
                    ? null
                    : body.executionCoordinator().queue().job(branch.jobId()).orElse(null);
            if (job != null && !JobQueue.terminal(job)) {
                if (job.team().isBlank()) body.executionCoordinator().queue().tagTeam(job.id(), run.team);
                run.jobs.put(new JobKey(branch.worker(), job.id()), i);
                continue;
            }
            if (requeueRestoredBranch(owner, run, i, branch, "the restored job ended before its receipt settled")) {
                changed = true;
            }
        }
        if (changed) reserveObjective(owner, run, null);
    }

    private boolean requeueRestoredBranch(
            UUID owner,
            ObjectiveRun run,
            int index,
            dev.friendai.agent.coordination.TeamObjective.Branch branch,
            String cancelReason) {
        int tries = run.retries.merge(index, 1, Integer::sum);
        if (tries > MAX_OBJECTIVE_BRANCH_RETRIES) {
            run.board.cancel(branch.id(), cancelReason);
            releaseObjectiveBranchReservation(owner, run, index);
            settleDependentBranches(owner, run, branch.id(), cancelReason);
        } else {
            run.board.requeue(branch.id());
            releaseObjectiveBranchReservation(owner, run, index);
        }
        return true;
    }

    private TeamPlanView objectivePlanView(ObjectiveRun run) {
        List<TeamPlanView.Row> rows = new ArrayList<>();
        Set<CompanionId> workers = new HashSet<>();
        int requested = 0;
        int verified = 0;
        int blocked = 0;
        boolean active = false;
        for (int i = 0; i < run.branches.size(); i++) {
            UUID id = run.branchIds.get(i);
            ObjectiveBranch spec = run.branches.get(i);
            var branch = run.board.branches().stream()
                    .filter(row -> row.id().equals(id))
                    .findFirst()
                    .orElse(null);
            if (branch == null) continue;
            requested += branch.requested();
            verified += Math.min(branch.requested(), branch.verified());
            boolean isBlocked = branch.state() == dev.friendai.agent.coordination.TeamObjective.State.BLOCKED
                    || branch.state() == dev.friendai.agent.coordination.TeamObjective.State.CANCELLED;
            if (isBlocked) blocked++;
            if (!branch.terminal()) active = true;
            if (rows.size() >= MAX_STATUS_ROWS) continue;
            if (branch.worker() != null) workers.add(branch.worker());
            String state = switch (branch.state()) {
                case ADMITTED -> "running";
                case VERIFIED -> "done";
                case BLOCKED, CANCELLED -> "blocked";
                default -> "queued";
            };
            String evidence;
            if (branch.state() == dev.friendai.agent.coordination.TeamObjective.State.VERIFIED) {
                evidence = "verified";
            } else if (branch.state() == dev.friendai.agent.coordination.TeamObjective.State.PENDING
                    && waitingForPrerequisite(run, branch)) {
                evidence = "waiting_for_prerequisite";
            } else {
                evidence = boundedEvidence(branch.blocker());
            }
            String item = dev.friendai.execution.BranchEvidence.expectedItem(spec.args());
            if (item.isBlank()) item = branch.role().name().toLowerCase(java.util.Locale.ROOT);
            rows.add(new TeamPlanView.Row(
                    branch.worker() == null ? "unassigned" : nameOf(branch.worker()),
                    item,
                    branch.requested(),
                    branch.verified(),
                    isBlocked,
                    evidence,
                    state));
        }
        return new TeamPlanView(
                true,
                active,
                run.board.complete(),
                workers.size(),
                requested,
                verified,
                Math.max(0, requested - verified),
                blocked,
                rows);
    }

    private static boolean waitingForPrerequisite(
            ObjectiveRun run, dev.friendai.agent.coordination.TeamObjective.Branch branch) {
        for (UUID prerequisite : branch.joinPrerequisites()) {
            var source = run.board.branches().stream()
                    .filter(row -> row.id().equals(prerequisite))
                    .findFirst()
                    .orElse(null);
            if (source == null || source.state() != dev.friendai.agent.coordination.TeamObjective.State.VERIFIED) {
                return true;
            }
        }
        return false;
    }

    private static String boundedEvidence(String text) {
        if (text == null || text.isBlank()) return "";
        String clean = text.strip().replaceAll("\s+", " ");
        return clean.length() <= 32 ? clean : clean.substring(0, 32);
    }

    private String objectiveSummary(ObjectiveRun run) {
        StringBuilder text = new StringBuilder();
        text.append("\nShared objective: ")
                .append(run.board.objective())
                .append(run.board.complete() ? " (complete)" : " (active)");
        int rows = 0;
        for (int i = 0; i < run.branches.size() && rows < MAX_STATUS_ROWS; i++) {
            UUID id = run.branchIds.get(i);
            var branch = run.board.branches().stream()
                    .filter(row -> row.id().equals(id))
                    .findFirst()
                    .orElse(null);
            if (branch == null) continue;
            rows++;
            text.append("\n- ")
                    .append(branch.worker() == null ? "unassigned" : nameOf(branch.worker()))
                    .append(": ")
                    .append(branch.description())
                    .append(" ")
                    .append(branch.state().name().toLowerCase(java.util.Locale.ROOT));
            if (!branch.blocker().isBlank())
                text.append(" (").append(branch.blocker()).append(')');
        }
        return text.toString();
    }

    private record PersistedTeamJob(CompanionId worker, Job job) {}

    private static final class SwapRun {
        final UUID owner;
        final CompanionId firstId;
        final CompanionId secondId;
        final HandoffRun firstRun;
        final HandoffRun secondRun;
        final CompanionId phaseOneGiverId;
        final CompanionId phaseOneReceiverId;
        final CompanionId phaseTwoGiverId;
        final CompanionId phaseTwoReceiverId;
        int phase = 1;
        final long startedTick;

        SwapRun(
                UUID owner,
                CompanionId firstId,
                CompanionId secondId,
                HandoffRun firstRun,
                HandoffRun secondRun,
                CompanionId phaseOneGiverId,
                CompanionId phaseOneReceiverId,
                CompanionId phaseTwoGiverId,
                CompanionId phaseTwoReceiverId,
                long startedTick) {
            this.owner = owner;
            this.firstId = firstId;
            this.secondId = secondId;
            this.firstRun = firstRun;
            this.secondRun = secondRun;
            this.phaseOneGiverId = phaseOneGiverId;
            this.phaseOneReceiverId = phaseOneReceiverId;
            this.phaseTwoGiverId = phaseTwoGiverId;
            this.phaseTwoReceiverId = phaseTwoReceiverId;
            this.startedTick = startedTick;
        }

        HandoffRun phaseOneRun() {
            return phaseOneGiverId.equals(firstId) ? firstRun : secondRun;
        }

        HandoffRun phaseTwoRun() {
            return phaseTwoGiverId.equals(firstId) ? firstRun : secondRun;
        }
    }

    private static final class RelayRun {
        final HandoffRelay relay;
        final CompanionId donorId;
        final CompanionId courierId;
        final @Nullable CompanionId destinationId;
        final HandoffRun receiveRun;

        @Nullable
        HandoffRun deliverRun;

        int phase = 1;
        boolean ownerDeliveryStarted;

        @Nullable
        HandoffGiveOwnerTask ownerDeliveryTask;

        @Nullable
        Map<String, Integer> ownerThrown;

        List<java.util.UUID> ownerDropIds = List.of();
        long ownerThrowSettledTick;
        final long startedTick;

        RelayRun(
                HandoffRelay relay,
                CompanionId donorId,
                CompanionId courierId,
                @Nullable CompanionId destinationId,
                HandoffRun receiveRun,
                long startedTick) {
            this.relay = relay;
            this.donorId = donorId;
            this.courierId = courierId;
            this.destinationId = destinationId;
            this.receiveRun = receiveRun;
            this.startedTick = startedTick;
        }
    }

    private static final class TeamRun {
        private final UUID owner;
        private final long startedTick;
        private final boolean delegated;
        /** The bounded token carried by every job of this plan, so a reload still groups them. */
        private final String team;

        /** The body that hands out a crew order; null when the order began as a direct delegation. */
        private final CompanionId speaker;

        private final TeamAssignment.Workload workload;
        private TeamAssignment.TeamOrder order;
        private final List<TeamAssignment.WorkTarget> unassignedTargets = new ArrayList<>();
        private long lastWaveTick;

        private final Map<String, String> types = new LinkedHashMap<>();
        private final Map<JobKey, TeamAssignment.WorkTarget> targets = new LinkedHashMap<>();
        private final Map<JobKey, DelegatedCall> delegatedCalls = new LinkedHashMap<>();
        /** Delegated plan slices, keyed by job, so a failed slice stops its remaining jobs. */
        private final Map<JobKey, Long> slicePlans = new LinkedHashMap<>();

        private final Map<JobKey, List<TeamAssignment.Outcome>> recovering = new LinkedHashMap<>();
        private int recoveries;

        private final ArrayDeque<PendingAssignment> pending = new ArrayDeque<>();
        private final Map<JobKey, TeamAssignment.AssignmentRef> refs = new LinkedHashMap<>();
        private final List<TeamAssignment.Outcome> outcomes = new ArrayList<>();
        private final Set<CompanionId> used = new HashSet<>();
        private final Set<CompanionId> announced = new HashSet<>();
        private int blockedWithoutJob;
        private boolean finished;

        private TeamRun(
                UUID owner,
                long startedTick,
                boolean delegated,
                String team,
                CompanionId speaker,
                TeamAssignment.Workload workload) {
            this.owner = owner;
            this.startedTick = startedTick;
            this.delegated = delegated;
            this.team = team;
            this.speaker = speaker;
            this.workload = workload;
        }
    }

    public long clock() {
        return runtime.server().getTickCount();
    }

    private void emitTeam(LogRecord record) {
        runtime.sessions().debug().pipeline().emit(record);
    }

    /**
     * One bounded diagnostic for the evidence a finished shared-objective branch was credited from: the typed verdict,
     * the measured and requested amounts, and the item. It never carries a plan body or a provider message.
     */
    private void emitSharedBranchEvidence(
            UUID owner,
            ObjectiveRun run,
            dev.friendai.agent.coordination.TeamObjective.Branch branch,
            dev.friendai.execution.BranchEvidence.Evidence evidence,
            CompanionId worker,
            long jobId) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("role", run.branches.isEmpty() ? "" : String.valueOf(branch.role()));
        facts.put("verdict", evidence.verdict().name());
        facts.put("requested", Integer.toString(evidence.requested()));
        facts.put("verified", Integer.toString(evidence.verified()));
        facts.put("branch", branch.id().toString());
        if (!evidence.itemId().isBlank()) facts.put("item", evidence.itemId());
        if (!evidence.note().isBlank()) facts.put("note", evidence.note());
        emitTeam(new LogRecord(
                0L,
                0L,
                LogLevel.DEBUG,
                LogCategory.TASK,
                dev.friendai.foundation.diagnostics.LogKind.TASK,
                LogEvents.TEAM_OUTCOME,
                owner,
                runtime.companions()
                        .findById(worker)
                        .map(CompanionEntity::getUUID)
                        .orElse(null),
                sessionOf(owner),
                0L,
                0L,
                jobId,
                0L,
                "",
                0L,
                -1L,
                "objective branch evidence: " + evidence.verdict().name() + " " + evidence.verified() + "/"
                        + evidence.requested()
                        + (evidence.itemId().isBlank() ? "" : " " + evidence.itemId()),
                facts,
                null));
    }

    private String sessionOf(UUID owner) {
        return runtime.sessions().logSession(owner);
    }

    /** Resends only the executing player's current notices, for example after joining again. */
    public int showIncoming(ServerPlayer recipient) {
        UUID owner = recipient.getUUID();
        if (player(owner) != recipient) return 0;
        long now = clock();
        var help = requests.openFor(owner, now);
        var offers = handoffs.openFor(owner, now);
        help.forEach(request -> recipient.sendSystemMessage(helpNotice(request, now)));
        offers.forEach(offer -> recipient.sendSystemMessage(handoffNotice(offer, now)));
        int count = help.size() + offers.size();
        if (count == 0) recipient.sendSystemMessage(Component.translatable("friendai.coordination.none"));
        return count;
    }

    /** Resolves a chat action against the specific live request addressed to the executing player. */
    public boolean answer(ServerPlayer recipient, UUID id, boolean accept) {
        UUID owner = recipient.getUUID();
        if (player(owner) != recipient) return false;
        long now = clock();
        for (HelpRequest request : requests.openFor(owner, now)) {
            if (request.id().equals(id)) return answerHelp(recipient, request, accept, now);
        }
        for (HandoffRequest offer : handoffs.openFor(owner, now)) {
            if (offer.id().equals(id)) return answerHandoff(recipient, offer, accept, now);
        }
        recipient.sendSystemMessage(Component.translatable("friendai.coordination.unavailable"));
        return false;
    }

    private boolean answerHelp(ServerPlayer recipient, HelpRequest request, boolean accept, long now) {
        Component message;
        if (accept) {
            requests.accept(request.fromOwner(), request.toOwner(), now);
            message =
                    Component.translatable("friendai.coordination.help_accepted", recipient.getName(), request.help());
        } else {
            requests.decline(request.fromOwner(), request.toOwner());
            message = Component.translatable("friendai.coordination.help_declined", recipient.getName());
        }
        recipient.sendSystemMessage(message);
        send(request.fromOwner(), message);
        return true;
    }

    private boolean answerHandoff(ServerPlayer recipient, HandoffRequest offer, boolean accept, long now) {
        if (accept) {
            if (acceptHandoff(offer.fromOwner(), offer.toOwner(), now).error()) {
                recipient.sendSystemMessage(Component.translatable("friendai.coordination.handoff_blocked"));
                return false;
            }
            return true;
        }
        handoffs.decline(offer.fromOwner(), offer.toOwner());
        var message = Component.translatable("friendai.coordination.handoff_declined", recipient.getName());
        recipient.sendSystemMessage(message);
        send(offer.fromOwner(), message);
        return true;
    }

    private Component helpNotice(HelpRequest request, long now) {
        return withActions(
                Component.translatable(
                        "friendai.coordination.help",
                        name(request.fromOwner()),
                        request.help(),
                        secondsLeft(request.expiresAtTick(), now)),
                request.id());
    }

    private Component handoffNotice(HandoffRequest request, long now) {
        return withActions(
                Component.translatable(
                        "friendai.coordination.handoff",
                        name(request.fromOwner()),
                        request.count(),
                        request.item(),
                        request.dimension(),
                        request.x(),
                        request.y(),
                        request.z(),
                        secondsLeft(request.expiresAtTick(), now)),
                request.id());
    }

    private static long secondsLeft(long expiresAt, long now) {
        return Math.ceilDiv(expiresAt - now, 20);
    }

    private static Component withActions(MutableComponent message, UUID id) {
        return message.append(" ")
                .append(action("friendai.coordination.accept", "accept", id, ChatFormatting.GREEN))
                .append(" ")
                .append(action("friendai.coordination.decline", "decline", id, ChatFormatting.RED));
    }

    private static Component action(String key, String verb, UUID id, ChatFormatting color) {
        return Component.translatable(key)
                .withStyle(style -> style.withColor(color)
                        .withUnderlined(true)
                        .withClickEvent(new ClickEvent.RunCommand("/friendai coordination " + verb + " " + id)));
    }

    private Component name(UUID owner) {
        ServerPlayer player = player(owner);
        return player == null ? Component.literal(owner.toString()) : player.getName();
    }

    private void send(UUID owner, Component message) {
        ServerPlayer player = player(owner);
        if (player != null) player.sendSystemMessage(message);
    }

    private ServerPlayer player(UUID owner) {
        return runtime.server().getPlayerList().getPlayer(owner);
    }
}
