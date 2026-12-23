package dev.friendai.features.conversation;

import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Pure precedence for one player line: explicit individual name, explicit crew address, valid focus, pending
 * question holder, then open-conversation rules (crosshair, nearest).
 *
 * <p>An invalid focus is never silently bypassed: a gone recipient or a changed dimension asks who should answer
 * instead of picking another body. Expiry, by contrast, means the conversation ended, so the next line opens a new
 * one unless a pending question still names its original companion.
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
        switch (checked.status()) {
            case VALID -> {
                if (checked.valid()) {
                    return Decision.of(checked.crew() ? Route.FOCUS_CREW : Route.FOCUS_INDIVIDUAL, checked.live());
                }
            }
            case RECIPIENT_GONE, DIMENSION_CHANGED -> {
                return new Decision(Route.CLARIFY_FOCUS, List.of(), CompanionPicker.Reason.NO_MATCH);
            }
            case EXPIRED, NONE -> {}
        }
        if (shortReply && pendingQuestionHolders != null && !pendingQuestionHolders.isEmpty()) {
            List<CompanionId> holders = new ArrayList<>();
            boolean anyUnavailable = false;
            for (CompanionId id : pendingQuestionHolders) {
                Optional<CompanionPicker.Candidate> candidate = list.stream()
                        .filter(c -> c.id().equals(id))
                        .filter(c -> c.sameDimension() && c.distance() <= hearingRadius)
                        .filter(c -> c.owner().equals(speaker) || (guestsEnabled && c.ownerOnline()))
                        .findFirst();
                if (candidate.isPresent()) holders.add(id);
                else anyUnavailable = true;
            }
            if (anyUnavailable || holders.size() > 1) {
                return new Decision(Route.CLARIFY_FOCUS, List.of(), CompanionPicker.Reason.AMBIGUOUS);
            }
            if (holders.size() == 1) {
                return Decision.of(Route.PENDING_QUESTION, holders);
            }
        }
        CompanionPicker.Pick pick = CompanionPicker.pick(speaker, list, hearingRadius, guestsEnabled, null, watched);
        if (pick.picked()) {
            CompanionId id = pick.id().orElseThrow();
            boolean watchedPicked = watched != null
                    && watched.equals(id)
                    && list.stream()
                            .filter(candidate -> candidate.id().equals(watched))
                            .anyMatch(candidate -> candidate.sameDimension()
                                    && candidate.distance() <= hearingRadius
                                    && (candidate.owner().equals(speaker)
                                            || (guestsEnabled && candidate.ownerOnline())));
            return Decision.of(watchedPicked ? Route.WATCHED : Route.NEAREST, List.of(id));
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
