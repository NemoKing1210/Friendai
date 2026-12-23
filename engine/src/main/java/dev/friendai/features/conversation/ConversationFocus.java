package dev.friendai.features.conversation;

import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.conversation.Audience;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Bounded transient conversational focus: who the speaker was last talking to, per input channel.
 *
 * <p>Pure state and policy. One entry is kept per authenticated speaker and audience with the logical companion
 * identity or the snapshot of the speaker's own eligible crew, the dimension it was opened in, an inactivity expiry
 * and a bounded in-flight window for a reply that has not arrived yet. An accepted turn refreshes it, an addressed
 * reply refreshes it and closes the pending window, and other speech or a refusal never touches it. The caller
 * rechecks every stored recipient against the live world before using it.
 */
public final class ConversationFocus {
    /** Inactivity after which a conversation focus expires, in server ticks (20 seconds). */
    public static final int DEFAULT_TTL_TICKS = 400;

    /** The longest a reply may be in flight and still keep its focus, in server ticks (60 seconds). */
    public static final int DEFAULT_IN_FLIGHT_TICKS = 1200;

    public static final int MAX_FOCUSES = 64;
    public static final int MAX_CREW = 16;

    /** One speaker and channel; typed public chat and private push-to-talk never share a focus. */
    public record Key(UUID speaker, Audience audience) {
        public Key {
            if (speaker == null) throw new IllegalArgumentException("speaker");
            if (audience == null) throw new IllegalArgumentException("audience");
        }
    }

    /** Who the speaker was talking to: one companion or an in-earshot crew snapshot. */
    public sealed interface Target permits Individual, Crew {}

    public record Individual(CompanionId companion) implements Target {
        public Individual {
            if (companion == null) throw new IllegalArgumentException("companion");
        }
    }

    public record Crew(List<CompanionId> companions) implements Target {
        public Crew {
            if (companions == null) throw new IllegalArgumentException("companions");
            LinkedHashSet<CompanionId> distinct = new LinkedHashSet<>();
            for (CompanionId id : companions) {
                if (id != null && distinct.size() < MAX_CREW) distinct.add(id);
            }
            companions = List.copyOf(distinct);
        }
    }

    public record Entry(Target target, String dimension, long expiresAtTick, long pendingUntilTick) {
        public Entry {
            if (target == null) throw new IllegalArgumentException("target");
            dimension = dimension == null ? "" : dimension;
        }

        public boolean alive(long now) {
            return now <= Math.max(expiresAtTick, pendingUntilTick);
        }

        public boolean pending(long now) {
            return now <= pendingUntilTick;
        }
    }

    public enum Status {
        /** No focus exists for this speaker and channel. */
        NONE,
        /** A focus existed and its inactivity or in-flight window ran out; it was dropped. */
        EXPIRED,
        /** The speaker changed dimension; the focus was invalidated. */
        DIMENSION_CHANGED,
        /** The focused recipient is gone, out of hearing or no longer authorised; the entry is kept until expiry. */
        RECIPIENT_GONE,
        /** The focus still names at least one live, authorised, in-hearing recipient. */
        VALID
    }

    /** Result of rechecking a focus against the live world. */
    public record Check(Status status, boolean crew, List<CompanionId> live) {
        public Check {
            status = status == null ? Status.NONE : status;
            live = live == null ? List.of() : List.copyOf(live);
        }

        public boolean valid() {
            return status == Status.VALID && !live.isEmpty();
        }
    }

    private static final Check NONE_CHECK = new Check(Status.NONE, false, List.of());

    private final Map<Key, Entry> focuses = new LinkedHashMap<>();
    private final int ttlTicks;
    private final int inFlightTicks;

    public ConversationFocus() {
        this(DEFAULT_TTL_TICKS, DEFAULT_IN_FLIGHT_TICKS);
    }

    public ConversationFocus(int ttlTicks, int inFlightTicks) {
        if (ttlTicks <= 0) throw new IllegalArgumentException("ttl must be positive");
        if (inFlightTicks <= 0) throw new IllegalArgumentException("in-flight must be positive");
        this.ttlTicks = ttlTicks;
        this.inFlightTicks = inFlightTicks;
    }

    /** Opens or replaces the focus with one companion, starting a bounded in-flight window. */
    public synchronized void openIndividual(Key key, CompanionId companion, String dimension, long now) {
        put(key, new Entry(new Individual(companion), dimension, now + ttlTicks, now + inFlightTicks));
    }

    /** Opens or replaces the focus with a crew snapshot, starting a bounded in-flight window. */
    public synchronized void openCrew(Key key, List<CompanionId> companions, String dimension, long now) {
        if (companions == null || companions.isEmpty()) return;
        put(key, new Entry(new Crew(companions), dimension, now + ttlTicks, now + inFlightTicks));
    }

    /**
     * Refreshes a focus after an accepted turn to the same target (an unnamed continuation), keeping the turn's
     * in-flight window. Returns false when the target no longer matches the stored focus.
     */
    public synchronized boolean refresh(Key key, Target target, String dimension, long now) {
        Entry entry = focuses.get(key);
        if (entry == null || !entry.alive(now)) return false;
        if (!entry.dimension().equals(dimension == null ? "" : dimension)) return false;
        if (!sameTarget(entry.target(), target)) return false;
        put(key, new Entry(target, entry.dimension(), now + ttlTicks, now + inFlightTicks));
        return true;
    }

    /** Refreshes the focus an addressed reply belongs to and closes the pending window. */
    public synchronized boolean recordReply(CompanionId from, Key key, long now) {
        if (from == null || key == null) return false;
        Entry entry = focuses.get(key);
        if (entry == null || !entry.alive(now) || !contains(entry.target(), from)) return false;
        focuses.put(key, new Entry(entry.target(), entry.dimension(), now + ttlTicks, 0L));
        return true;
    }

    /**
     * Rechecks the focus for {@code key} against the live candidates and prunes dead crew members.
     *
     * <p>An expired entry or one from another dimension is removed. A crew entry whose remaining live members are
     * fewer is narrowed to them so a member who left is not kept in the conversation; when none remain or an
     * individual is gone, the entry stays (until expiry) so a following short reply cannot silently fall through to
     * another companion.
     */
    public synchronized Check check(
            Key key,
            List<CompanionPicker.Candidate> candidates,
            double hearingRadius,
            boolean guestsEnabled,
            String senderDimension,
            long now) {
        Entry entry = focuses.get(key);
        if (entry == null) return NONE_CHECK;
        boolean crew = entry.target() instanceof Crew;
        if (!entry.alive(now)) {
            focuses.remove(key);
            return new Check(Status.EXPIRED, crew, List.of());
        }
        String dimension = senderDimension == null ? "" : senderDimension;
        if (!entry.dimension().equals(dimension)) {
            focuses.remove(key);
            return new Check(Status.DIMENSION_CHANGED, crew, List.of());
        }
        List<CompanionPicker.Candidate> list = candidates == null ? List.of() : candidates;
        if (entry.target() instanceof Individual one) {
            Optional<CompanionPicker.Candidate> found = list.stream()
                    .filter(candidate -> candidate.id().equals(one.companion()))
                    .filter(candidate -> eligible(candidate, key.speaker(), hearingRadius, guestsEnabled))
                    .findFirst();
            return found.isEmpty()
                    ? new Check(Status.RECIPIENT_GONE, false, List.of())
                    : new Check(Status.VALID, false, List.of(one.companion()));
        }
        Crew stored = (Crew) entry.target();
        List<CompanionId> live = new ArrayList<>();
        for (CompanionId id : stored.companions()) {
            boolean present = list.stream()
                    .filter(candidate -> candidate.id().equals(id))
                    .anyMatch(candidate -> candidate.owner().equals(key.speaker())
                            && candidate.sameDimension()
                            && candidate.distance() <= hearingRadius);
            if (present) live.add(id);
        }
        if (live.isEmpty()) {
            return new Check(Status.RECIPIENT_GONE, true, List.of());
        }
        if (live.size() != stored.companions().size()) {
            focuses.put(
                    key, new Entry(new Crew(live), entry.dimension(), entry.expiresAtTick(), entry.pendingUntilTick()));
        }
        return new Check(Status.VALID, true, live);
    }

    private static boolean eligible(
            CompanionPicker.Candidate candidate, UUID speaker, double hearingRadius, boolean guestsEnabled) {
        if (!candidate.sameDimension() || candidate.distance() > hearingRadius) return false;
        return candidate.owner().equals(speaker) || (guestsEnabled && candidate.ownerOnline());
    }

    private static boolean contains(Target target, CompanionId id) {
        return switch (target) {
            case Individual one -> one.companion().equals(id);
            case Crew crew -> crew.companions().contains(id);
        };
    }

    private static boolean sameTarget(Target stored, Target requested) {
        if (stored instanceof Individual a && requested instanceof Individual b) {
            return a.companion().equals(b.companion());
        }
        if (stored instanceof Crew a && requested instanceof Crew b) {
            return a.companions().containsAll(b.companions()) && b.companions().containsAll(a.companions());
        }
        return false;
    }

    private void put(Key key, Entry entry) {
        focuses.remove(key);
        focuses.put(key, entry);
        while (focuses.size() > MAX_FOCUSES) {
            Iterator<Key> iterator = focuses.keySet().iterator();
            if (!iterator.hasNext()) break;
            iterator.next();
            iterator.remove();
        }
    }

    /** Drops every expired or over-bounded entry; bounded work for one tick. */
    public synchronized void prune(long now) {
        focuses.entrySet().removeIf(entry -> !entry.getValue().alive(now));
    }

    public synchronized Optional<Entry> peek(Key key) {
        return Optional.ofNullable(focuses.get(key));
    }

    public synchronized boolean has(Key key) {
        return focuses.containsKey(key);
    }

    public synchronized void clear(Key key) {
        focuses.remove(key);
    }

    public synchronized void clearSpeaker(UUID speaker) {
        if (speaker == null) return;
        focuses.keySet().removeIf(key -> key.speaker().equals(speaker));
    }

    public synchronized void clearAll() {
        focuses.clear();
    }

    public synchronized int size() {
        return focuses.size();
    }
}
