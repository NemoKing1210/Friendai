package dev.friendai.features.conversation;

import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Pure precedence for one player line. An explicit address wins. A reply can continue the prior conversation or
 * answer a pending question; when addressing a fresh line, a reachable companion under the crosshair can take over.
 *
 * <p>A lost recipient blocks an unaddressed confirmation. Fresh conversation can open with a reachable companion
 * even when a previous recipient went out of range.
 */
public final class ConversationPolicy {
    public enum Route {
        EXPLICIT_INDIVIDUAL,
        CREW,
        FOCUS_INDIVIDUAL,
        FOCUS_CREW,
        PENDING_QUESTION,
        WATCHED,
        NEAREST,
        CLARIFY_GROUP,
        CLARIFY_FOCUS,
        NONE
    }

    public record Decision(Route route, List<CompanionId> targets, CompanionPicker.Reason reason) {
        public Decision {
            route = route == null ? Route.NONE : route;
            targets = targets == null ? List.of() : List.copyOf(targets);
            reason = reason == null ? CompanionPicker.Reason.NO_MATCH : reason;
        }

        public boolean found() {
            return !targets.isEmpty();
        }

        static Decision of(Route route, List<CompanionId> targets) {
            return new Decision(route, targets, CompanionPicker.Reason.PICKED);
        }

        static Decision none(CompanionPicker.Reason reason) {
            return new Decision(Route.NONE, List.of(), reason);
        }
    }

    private ConversationPolicy() {}

    /**
     * Chooses who hears one line.
     *
     * @param explicitName a non-blank explicit companion name, or blank when the line named nobody
     * @param crewAddressed whether the pure order grammar recognized a clear crew address
     * @param crewClarify whether the grammar flagged an ambiguous group address
     * @param focus the live recheck of the stored focus for this speaker and audience
     * @param shortReply whether the line is short enough to answer a pending question
     * @param confirmation whether the line starts with a yes/no answer
     * @param pendingQuestionHolders companions that still hold an open question for this speaker and channel
     * @param watched the companion the crosshair is on, or null
     */
    public static Decision decide(
            UUID speaker,
            List<CompanionPicker.Candidate> candidates,
            double hearingRadius,
            boolean guestsEnabled,
            String explicitName,
            boolean crewAddressed,
            boolean crewClarify,
            ConversationFocus.Check focus,
            boolean shortReply,
            boolean confirmation,
            List<CompanionId> pendingQuestionHolders,
            CompanionId watched) {
        List<CompanionPicker.Candidate> list = candidates == null ? List.of() : candidates;
        if (explicitName != null && !explicitName.isBlank()) {
            CompanionPicker.Pick pick =
                    CompanionPicker.pick(speaker, list, hearingRadius, guestsEnabled, explicitName, null);
            return pick.picked()
                    ? Decision.of(Route.EXPLICIT_INDIVIDUAL, List.of(pick.id().orElseThrow()))
                    : Decision.none(pick.reason());
        }
        if (crewClarify) {
            return new Decision(Route.CLARIFY_GROUP, List.of(), CompanionPicker.Reason.NO_MATCH);
        }
        if (crewAddressed) {
            List<CompanionId> crew = ownCrewInHearing(list, speaker, hearingRadius);
            return crew.isEmpty() ? Decision.none(CompanionPicker.Reason.NO_MATCH) : Decision.of(Route.CREW, crew);
        }
        ConversationFocus.Check checked =
                focus == null ? new ConversationFocus.Check(ConversationFocus.Status.NONE, false, List.of()) : focus;
        List<CompanionId> pending = shortReply && pendingQuestionHolders != null ? pendingQuestionHolders : List.of();
        boolean looking = CompanionPicker.inHearing(speaker, list, hearingRadius, guestsEnabled, watched);
        if (checked.valid()) {
            boolean answering = confirmation || checked.live().stream().anyMatch(pending::contains);
            if (looking && !answering && !checked.live().contains(watched)) {
                return Decision.of(Route.WATCHED, List.of(watched));
            }
            return Decision.of(checked.crew() ? Route.FOCUS_CREW : Route.FOCUS_INDIVIDUAL, checked.live());
        }
        boolean lost = checked.status() == ConversationFocus.Status.RECIPIENT_GONE
                || checked.status() == ConversationFocus.Status.DIMENSION_CHANGED;
        if (lost && (confirmation || !pending.isEmpty())) {
            return new Decision(Route.CLARIFY_FOCUS, List.of(), CompanionPicker.Reason.NO_MATCH);
        }
        if (!pending.isEmpty()) {
            List<CompanionId> holders = new ArrayList<>();
            for (CompanionId id : pending) {
                if (CompanionPicker.inHearing(speaker, list, hearingRadius, guestsEnabled, id)) holders.add(id);
            }
            if (holders.size() != pending.size() || holders.size() > 1) {
                return new Decision(Route.CLARIFY_FOCUS, List.of(), CompanionPicker.Reason.AMBIGUOUS);
            }
            if (holders.size() == 1) {
                return Decision.of(Route.PENDING_QUESTION, holders);
            }
        }
        if (looking) return Decision.of(Route.WATCHED, List.of(watched));
        CompanionPicker.Pick pick = CompanionPicker.pick(speaker, list, hearingRadius, guestsEnabled, null);
        if (pick.picked()) {
            return Decision.of(Route.NEAREST, List.of(pick.id().orElseThrow()));
        }
        return Decision.none(pick.reason());
    }

    /** The speaker's own loaded bodies that can hear the line now, nearest first. */
    public static List<CompanionId> ownCrewInHearing(
            List<CompanionPicker.Candidate> candidates, UUID speaker, double hearingRadius) {
        if (candidates == null) return List.of();
        return candidates.stream()
                .filter(candidate -> candidate.owner().equals(speaker))
                .filter(candidate -> candidate.sameDimension() && candidate.distance() <= hearingRadius)
                .sorted(Comparator.comparingDouble(CompanionPicker.Candidate::distance)
                        .thenComparing(c -> c.id().toString()))
                .map(CompanionPicker.Candidate::id)
                .toList();
    }
}
