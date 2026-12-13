package dev.friendai.server.agent.perception;

import dev.friendai.agent.autonomy.FreeTimeService;
import dev.friendai.perception.resource.ResourceCandidates;
import dev.friendai.server.configuration.ServerSettings;
import java.util.Objects;

/** Runtime services required to build a perception snapshot, passed by the server adapter. */
public record PerceptionContext(
        ResourceCandidates resources, ServerSettings settings, FreeTimeService freeTime, TeammateSource teammates) {
    public PerceptionContext {
        Objects.requireNonNull(resources);
        Objects.requireNonNull(settings);
        Objects.requireNonNull(freeTime);
        teammates = teammates == null ? TeammateSource.managers() : teammates;
    }

    /** A context with the owner's loaded siblings read through the world companion index. */
    public PerceptionContext(ResourceCandidates resources, ServerSettings settings, FreeTimeService freeTime) {
        this(resources, settings, freeTime, TeammateSource.managers());
    }
}
