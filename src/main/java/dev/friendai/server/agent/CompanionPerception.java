package dev.friendai.server.agent;

import dev.friendai.agent.perception.CrewText;
import dev.friendai.agent.turn.PerceptionSource;
import dev.friendai.agent.turn.UtteranceReferent;
import dev.friendai.entity.CompanionCarryData;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.tool.Caller;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.companion.CompanionRoster;
import dev.friendai.server.agent.chat.CompanionSpeaker;
import dev.friendai.server.agent.perception.PerceptionBuilder;
import dev.friendai.server.agent.perception.PerceptionContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** The brain's view of one companion's world, including where the speaker stands and looks. */
public final class CompanionPerception implements PerceptionSource {
    private final CompanionEntity companion;
    private final Supplier<PerceptionContext> context;
    /** The id-guarded items the live goal or order still needs; empty when there is no goal or none is item-shaped. */
    private java.util.function.Function<UUID, java.util.Set<String>> goalItems = owner -> java.util.Set.of();

    public CompanionPerception(CompanionEntity companion, Supplier<PerceptionContext> context) {
        this.companion = companion;
        this.context = context;
    }

    /** Supplies the items the current goal or order needs, so a rare one stays in the inventory line. */
    public CompanionPerception withGoalItems(java.util.function.Function<UUID, java.util.Set<String>> goalItems) {
        this.goalItems = goalItems == null ? owner -> java.util.Set.of() : goalItems;
        return this;
    }

    private java.util.Set<String> goalItemsFor(UUID principal) {
        UUID owner = companion.ownerUuid();
        if (owner == null) return java.util.Set.of();
        try {
            return goalItems.apply(owner);
        } catch (RuntimeException ignored) {
            return java.util.Set.of();
        }
    }

    @Override
    public String describe() {
        return withCrew(withLastDeath(
                PerceptionBuilder.brief(companion, null, context.get()).toPromptText()));
    }

    @Override
    public String describe(Caller caller) {
        UUID principal = caller == null ? null : caller.uuid();
        return withCrew(withLastDeath(PerceptionBuilder.brief(
                        companion, principal, context.get(), java.util.Optional.empty(), goalItemsFor(principal))
                .toPromptText()));
    }

    @Override
    public String describe(Caller caller, Optional<UtteranceReferent> referent) {
        UUID principal = caller == null ? null : caller.uuid();
        return withCrew(withLastDeath(
                PerceptionBuilder.brief(companion, principal, context.get(), referent, goalItemsFor(principal))
                        .toPromptText()));
    }

    /**
     * One factual line about the owner's crew: whether this companion leads it, who does, and the other companions.
     * It reads the roster only, never a sibling's work or conversation, and is bounded by {@link CrewText}.
     */
    private String withCrew(String perception) {
        var server = companion.level().getServer();
        var owner = companion.ownerUuid();
        CompanionId self = companion.companionId().orElse(null);
        if (server == null || owner == null || self == null) {
            return perception;
        }
        CompanionManager manager = CompanionManager.get(server);
        CompanionRoster roster = manager.roster().roster();
        CompanionId leader = roster.primaryId(owner).orElse(null);
        String leaderName = leader == null
                ? ""
                : roster.entry(leader).map(CompanionRoster.Entry::name).orElse("");
        List<String> others = new ArrayList<>();
        for (CompanionRoster.Entry entry : roster.all()) {
            if (entry.owner().equals(owner)
                    && entry.state() != CompanionRoster.State.RETIRED
                    && !entry.id().equals(self)) {
                others.add(entry.name());
            }
        }
        String teamSummary = "";
        String crewWork = "";
        String crewStock = "";
        String baseAgenda = "";
        String strengths = "";
        List<String> idleNearby = new ArrayList<>();
        try {
            var runtime = dev.friendai.server.runtime.ServerRuntimeRegistry.find(server)
                    .orElse(null);
            if (runtime != null) {
                if (self.equals(leader)) {
                    teamSummary = runtime.coordination().teamSummary(owner);
                    int hearing = runtime.config().chat.hearingRadius;
                    for (CompanionEntity body : manager.loadedForOwner(owner)) {
                        if (body == companion
                                || !body.isAlive()
                                || body.isRemoved()
                                || body.level() != companion.level()
                                || body.getTarget() != null) {
                            continue;
                        }
                        CompanionId otherId = body.companionId().orElse(null);
                        if (otherId == null
                                || otherId.equals(self)
                                || !CompanionSpeaker.canHearTeammate(companion, body, hearing)) {
                            continue;
                        }
                        var runner = body.executionCoordinator();
                        if (!runner.hasWork()
                                && !runner.paused()
                                && !runner.suspended()
                                && runner.holdReason().isEmpty()
                                && runner.queue().jobs().isEmpty()
                                && runner.queue().plans().isEmpty()) {
                            idleNearby.add(body.getName().getString());
                        }
                    }
                }
                crewWork = runtime.coordination().crewWorkSummary(owner, self);
                crewStock = runtime.coordination().crewStockSummary(owner, self);
                if (self.equals(leader)) baseAgenda = runtime.coordination().baseAgendaSummary(owner);
                strengths = dev.friendai.agent.coordination.WorkExperience.strengths(
                        runtime.memory().book(owner).companionExperience(self));
            }
        } catch (RuntimeException unavailable) {
            teamSummary = "";
            crewWork = "";
            crewStock = "";
            baseAgenda = "";
            strengths = "";
            idleNearby = new ArrayList<>();
        }
        String crew = CrewText.line(self.equals(leader), leaderName, others, teamSummary, idleNearby);
        if (!crewWork.isBlank()) {
            crew = crew + " " + crewWork;
        }
        if (!crewStock.isBlank()) {
            crew = crew + " " + crewStock;
        }
        if (!baseAgenda.isBlank()) {
            crew = crew + " " + baseAgenda;
        }
        if (!strengths.isBlank()) {
            crew = crew + " " + strengths;
        }
        return perception + "\n" + crew;
    }

    /** The one fact the model must be able to answer "what happened?" with, bounded to a single sentence. */
    private String withLastDeath(String perception) {
        var server = companion.level().getServer();
        var owner = companion.ownerUuid();
        if (server == null || owner == null) {
            return perception;
        }
        String death = CompanionCarryData.get(server).lastDeathLine(owner);
        return death.isEmpty() ? perception : perception + "\n" + death;
    }
}
