package dev.friendai.server.agent.coordination;

import dev.friendai.agent.coordination.HandoffEntry;
import dev.friendai.agent.coordination.HandoffRequest;
import dev.friendai.agent.coordination.HelpRequest;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.coordination.minecraft.tool.CoordinationAccess;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.companion.CompanionRoster;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** The live coordination books of one server, as the coordination tools see them. */
public final class CoordinationToolAccess implements CoordinationAccess {
    private final MinecraftServer server;

    public CoordinationToolAccess(MinecraftServer server) {
        this.server = Objects.requireNonNull(server);
    }

    private Optional<ServerRuntime> runtime() {
        return ServerRuntimeRegistry.find(server);
    }

    @Override
    public boolean available() {
        return runtime().isPresent();
    }

    @Override
    public Optional<OnlineOwner> onlineOwner(String name) {
        if (name == null || name.isBlank()) return Optional.empty();
        ServerPlayer player = server.getPlayerList().getPlayerByName(name.strip());
        return player == null
                ? Optional.empty()
                : Optional.of(new OnlineOwner(player.getUUID(), player.getName().getString()));
    }

    @Override
    public boolean requestHelp(HelpRequest request) {
        return runtime()
                .map(runtime -> runtime.coordination().requestHelp(request))
                .orElse(false);
    }

    @Override
    public Optional<HelpRequest> acceptHelp(UUID fromOwner, UUID toOwner, long now) {
        return runtime().flatMap(runtime -> runtime.coordination().acceptHelp(fromOwner, toOwner, now));
    }

    @Override
    public boolean declineHelp(UUID fromOwner, UUID toOwner) {
        return runtime()
                .map(runtime -> runtime.coordination().declineHelp(fromOwner, toOwner))
                .orElse(false);
    }

    @Override
    public boolean offerHandoff(HandoffRequest request) {
        return runtime()
                .map(runtime -> runtime.coordination().offerHandoff(request))
                .orElse(false);
    }

    @Override
    public ToolResult acceptHandoff(UUID fromOwner, UUID toOwner, long now) {
        return runtime()
                .map(runtime -> runtime.coordination().acceptHandoff(fromOwner, toOwner, now))
                .orElseGet(() -> ToolResult.error("there is no open handoff from that owner"));
    }

    @Override
    public Optional<CompanionEntity> companion(UUID owner) {
        return runtime().flatMap(runtime -> runtime.companions().find(owner));
    }

    @Override
    public ToolResult setLeader(CompanionEntity body, String name) {
        if (body == null || body.ownerUuid() == null) return ToolResult.error("that companion has no owner");
        Optional<ServerRuntime> runtime = runtime();
        if (runtime.isEmpty()) return ToolResult.error("the server runtime is not available");
        CompanionManager manager = runtime.get().companions();
        CompanionId leader;
        if (name == null || name.isBlank()) {
            leader = body.companionId().orElse(null);
            if (leader == null) return ToolResult.error("this companion has no identity");
        } else {
            leader = manager.resolveName(body.ownerUuid(), name).orElse(null);
            if (leader == null) return ToolResult.error("no companion of the owner is called " + name.strip());
        }
        String shown = manager.roster()
                .roster()
                .entry(leader)
                .map(CompanionRoster.Entry::name)
                .orElse("");
        if (shown.isEmpty()) return ToolResult.error("that companion cannot lead right now");
        if (manager.roster().readOnly()) return ToolResult.error("the companion roster is read-only right now");
        manager.promote(body.ownerUuid(), leader);
        return ToolResult.ok(shown);
    }

    @Override
    public ToolResult tellTeammate(CompanionEntity sender, String targetName, String message, boolean expectsReply) {
        return runtime()
                .map(runtime -> runtime.coordination().tellTeammate(sender, targetName, message, expectsReply))
                .orElseGet(() -> ToolResult.error("the server runtime is not available"));
    }

    @Override
    public ToolResult assignTask(
            CompanionEntity sender, String targetName, String tool, String argumentsJson, String message) {
        return runtime()
                .map(runtime -> runtime.coordination().assignTask(sender, targetName, tool, argumentsJson, message))
                .orElseGet(() -> ToolResult.error("the server runtime is not available"));
    }

    @Override
    public ToolResult orderFollow(CompanionEntity sender, String targetName, String message) {
        return runtime()
                .map(runtime -> runtime.coordination().orderFollow(sender, targetName, message))
                .orElseGet(() -> ToolResult.error("the server runtime is not available"));
    }

    @Override
    public ToolResult startSharedObjective(CompanionEntity sender, String objective, String branchesJson) {
        return runtime()
                .map(runtime -> runtime.coordination().startSharedObjectiveFromTool(sender, objective, branchesJson))
                .orElseGet(() -> ToolResult.error("the server runtime is not available"));
    }

    @Override
    public ToolResult shareItems(CompanionEntity sender, String targetName, String item, int count) {
        return runtime()
                .map(runtime -> runtime.coordination().shareItems(sender, targetName, item, count))
                .orElseGet(() -> ToolResult.error("the server runtime is not available"));
    }

    @Override
    public ToolResult shareItems(CompanionEntity sender, String targetName, List<HandoffEntry> entries) {
        return runtime()
                .map(runtime -> runtime.coordination().shareItems(sender, targetName, entries))
                .orElseGet(() -> ToolResult.error("the server runtime is not available"));
    }

    @Override
    public ToolResult swapItems(
            CompanionEntity first, String targetName, List<HandoffEntry> give, List<HandoffEntry> want) {
        return runtime()
                .map(runtime -> runtime.coordination().swapItems(first, targetName, give, want))
                .orElseGet(() -> ToolResult.error("the server runtime is not available"));
    }

    @Override
    public ToolResult relayItems(
            CompanionEntity courier, String donorName, List<HandoffEntry> entries, String destinationName) {
        return runtime()
                .map(runtime -> runtime.coordination().relayItems(courier, donorName, entries, destinationName))
                .orElseGet(() -> ToolResult.error("the server runtime is not available"));
    }

    @Override
    public ToolResult collectLeftovers(CompanionEntity receiver) {
        return runtime()
                .map(runtime -> runtime.coordination().collectLeftovers(receiver))
                .orElseGet(() -> ToolResult.error("the server runtime is not available"));
    }

    @Override
    public ToolResult requestTeamItem(CompanionEntity requester, String targetName, String item, int count) {
        return runtime()
                .map(runtime -> runtime.coordination().requestTeamItem(requester, targetName, item, count))
                .orElseGet(() -> ToolResult.error("the server runtime is not available"));
    }

    @Override
    public ToolResult requestTeamItem(CompanionEntity requester, String targetName, List<HandoffEntry> entries) {
        return runtime()
                .map(runtime -> runtime.coordination().requestTeamItem(requester, targetName, entries))
                .orElseGet(() -> ToolResult.error("the server runtime is not available"));
    }

    @Override
    public ToolResult teamStatus(CompanionEntity sender) {
        if (sender == null || sender.ownerUuid() == null) {
            return ToolResult.error("that companion has no owner");
        }
        return runtime()
                .map(runtime -> ToolResult.ok(runtime.coordination().teamStatus(sender.ownerUuid())))
                .orElseGet(() -> ToolResult.error("the server runtime is not available"));
    }

    @Override
    public boolean requestReplan(CompanionEntity companion, long planId, String reason) {
        if (companion == null || companion.ownerUuid() == null) return false;
        CompanionId target = companion.companionId().orElse(null);
        if (target == null) return false;
        CompanionManager manager = CompanionManager.get(server);
        if (manager.findById(target).orElse(null) != companion) return false;
        if (companion.executionCoordinator().queue().plan(planId).isEmpty()) return false;
        boolean[] posted = {false};
        runtime().ifPresent(runtime -> {
            runtime.sessions().post(companion.ownerUuid(), target, new BrainEvent.Replan(planId, reason));
            posted[0] = true;
        });
        return posted[0];
    }
}
