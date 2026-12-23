package dev.friendai.features.conversation;

import dev.friendai.foundation.companion.CompanionId;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Decides which companion hears a message. Pure: the caller supplies identity, positions, dimensions and owner
 * presence. Order from the design: a companion the line names explicitly, then the sender's own companion within
 * hearing, then the nearest other companion within hearing whose owner is online. A companion that cannot hear the
 * sender never answers, and an explicit name that matches two candidates is reported as ambiguous instead of
 * silently picking one.
 */
public final class CompanionPicker {
    private CompanionPicker() {}

    /** Why a pick ended the way it did, so a caller can say something specific instead of guessing. */
    public enum Reason {
        /** One companion was chosen. */
        PICKED,
        /** Nobody could hear the sender. */
        NO_MATCH,
        /** An explicit name matched more than one candidate; the caller must ask which one was meant. */
        AMBIGUOUS,
        /** The only candidates were out of range, in another dimension or behind an offline owner. */
        UNAVAILABLE
    }

    /**
     * One loaded companion, seen from the sender's point of view.
     *
     * @param id the logical identity the message must be delivered to, never the body UUID
     * @param name the companion's addressable name, compared case-insensitively against an explicit name
     */
    public record Candidate(
            CompanionId id, UUID owner, String name, boolean sameDimension, double distance, boolean ownerOnline) {}

    /** One answer: the companion to talk to, plus why the pick ended that way. */
    public record Pick(Optional<CompanionId> id, Reason reason) {
        public Pick {
            id = id == null ? Optional.empty() : id;
        }

        static Pick of(CompanionId id) {
            return new Pick(Optional.of(id), Reason.PICKED);
        }

        static Pick none(Reason reason) {
            return new Pick(Optional.empty(), reason);
        }

        public boolean picked() {
            return reason == Reason.PICKED && id.isPresent();
        }
    }

    public static Optional<UUID> pick(
            UUID sender, List<Candidate> companions, double hearingRadius, boolean guestsEnabled) {
        return pick(sender, companions, hearingRadius, guestsEnabled, null)
                .id()
                .flatMap(id -> companions.stream()
                        .filter(candidate -> candidate.id().equals(id))
                        .map(Candidate::owner)
                        .findFirst());
    }

    /**
     * Picks the companion a line reaches.
     *
     * <p>An explicit name is matched first and wins over proximity: a line that names a companion must never be
     * answered by a nearer one. A name that two candidates share is ambiguous and is never resolved by guessing.
     * Without a name the order is the sender's own companion within hearing, then the nearest other companion whose
     * owner is online.
     */
    public static Pick pick(
            UUID sender,
            List<Candidate> companions,
            double hearingRadius,
            boolean guestsEnabled,
            String addressedName) {
        return pick(sender, companions, hearingRadius, guestsEnabled, addressedName, null);
    }

    /**
     * Picks the companion a line reaches, including the one the speaker is looking at.
     *
     * <p>An explicit name still wins. Without one, a watched companion that can hear the speaker and is allowed to
     * answer (the speaker's own, or another owner's with guests enabled and that owner online) is addressed directly:
     * looking at a body is how a player talks to it without saying its name. Everything else keeps the old order.
     */
    public static Pick pick(
            UUID sender,
            List<Candidate> companions,
            double hearingRadius,
            boolean guestsEnabled,
            String addressedName,
            CompanionId watched) {
        if (addressedName != null && !addressedName.isBlank()) {
            String wanted = normalize(addressedName);
            List<Candidate> named = companions.stream()
                    .filter(candidate -> normalize(candidate.name()).equals(wanted))
                    .toList();
            if (named.isEmpty()) {
                return Pick.none(Reason.NO_MATCH);
            }
            // The hearing and guest gates come first: a namesake that cannot hear the sender is no candidate, so a
            // unique reachable match is answered even when another namesake stands far away.
            List<Candidate> eligible = named.stream()
                    .filter(candidate -> candidate.sameDimension() && candidate.distance() <= hearingRadius)
                    .filter(candidate -> guestsEnabled || candidate.owner().equals(sender))
                    .toList();
            if (eligible.size() > 1) {
                return Pick.none(Reason.AMBIGUOUS);
            }
            return eligible.isEmpty()
                    ? Pick.none(Reason.UNAVAILABLE)
                    : Pick.of(eligible.getFirst().id());
        }
        if (inHearing(sender, companions, hearingRadius, guestsEnabled, watched)) {
            return Pick.of(watched);
        }
        Optional<Candidate> own = companions.stream()
                .filter(c -> c.owner().equals(sender))
                .filter(Candidate::sameDimension)
                .filter(c -> c.distance() <= hearingRadius)
                .min(Comparator.comparingDouble(Candidate::distance).thenComparing(Candidate::id));
        if (own.isPresent()) {
            return Pick.of(own.get().id());
        }
        if (guestsEnabled) {
            Optional<Candidate> nearest = companions.stream()
                    .filter(c -> !c.owner().equals(sender))
                    .filter(Candidate::sameDimension)
                    .filter(Candidate::ownerOnline)
                    .filter(c -> c.distance() <= hearingRadius)
                    .min(Comparator.comparingDouble(Candidate::distance)
                            .thenComparing(Candidate::owner)
                            .thenComparing(Candidate::id));
            if (nearest.isPresent()) {
                return Pick.of(nearest.get().id());
            }
        }
        return Pick.none(Reason.NO_MATCH);
    }

    static boolean inHearing(
            UUID speaker, List<Candidate> companions, double hearingRadius, boolean guestsEnabled, CompanionId id) {
        return id != null
                && companions.stream()
                        .anyMatch(candidate -> candidate.id().equals(id)
                                && candidate.sameDimension()
                                && candidate.distance() <= hearingRadius
                                && (candidate.owner().equals(speaker) || (guestsEnabled && candidate.ownerOnline())));
    }

    /** Names are compared the way chat and commands address them. */
    private static String normalize(String name) {
        return name == null ? "" : name.strip().toLowerCase(java.util.Locale.ROOT);
    }
}
