package dev.friendai.server.agent.chat;

import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.features.conversation.CompanionPicker;
import dev.friendai.features.conversation.ConversationFocus;
import dev.friendai.features.conversation.ConversationFocus.Key;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;

/**
 * Server-side adapter for {@link ConversationFocus}: one bounded focus per speaker and channel, the live-world
 * recheck, and bounded sequential group rounds for questions that ask each member for an answer.
 *
 * <p>Server thread only. The service stores no persistence and no second turn loop: group replies are ordinary
 * {@code PlayerSaid} events delivered to one body at a time, so existing turn delivery and speech playback stay in
 * charge of the conversation.
 */
public final class ConversationFocusService {
    /** The most companions one per-member question invites in one round. */
    public static final int MAX_RESPONDERS_PER_ROUND = 3;

    /** How long one invited member may take before the round moves on, in server ticks (10 seconds). */
    public static final int RESPONDER_TIMEOUT_TICKS = 200;

    private static final class GroupRound {
        final List<CompanionId> responders;
        final String text;
        final BrainEvent.Source source;
        int current;
        long deadlineTick;

        GroupRound(
                List<CompanionId> responders, String text, BrainEvent.Source source, int current, long deadlineTick) {
            this.responders = responders;
            this.text = text;
            this.source = source;
            this.current = current;
            this.deadlineTick = deadlineTick;
        }

        CompanionId currentResponder() {
            return responders.get(current);
        }
    }

    private final ConversationFocus focus = new ConversationFocus();
    private final Map<Key, GroupRound> rounds = new LinkedHashMap<>();

    private static Key key(ServerPlayer speaker, Audience audience) {
        return new Key(speaker.getUUID(), audience);
    }

    private static long now(ServerRuntime runtime) {
        return runtime.server().getTickCount();
    }

    private static String dimension(ServerPlayer speaker) {
        return speaker.level().dimension().identifier().toString();
    }

    /** Records an accepted explicit or open-conversation turn to one companion and starts its in-flight window. */
    public void acceptedIndividual(ServerRuntime runtime, ServerPlayer speaker, Audience audience, CompanionId target) {
        Key key = key(speaker, audience);
        long now = now(runtime);
        String dimension = dimension(speaker);
        if (!focus.refresh(key, new ConversationFocus.Individual(target), dimension, now)) {
            focus.openIndividual(key, target, dimension, now);
        }
        rounds.remove(key);
    }

    /** Records an accepted crew turn with the in-earshot crew snapshot and starts its in-flight window. */
    public void acceptedCrew(
            ServerRuntime runtime, ServerPlayer speaker, Audience audience, List<CompanionRouting.Candidate> crew) {
        Key key = key(speaker, audience);
        List<CompanionId> ids =
                crew.stream().map(CompanionRouting.Candidate::id).toList();
        if (ids.isEmpty()) return;
        focus.openCrew(key, ids, dimension(speaker), now(runtime));
        rounds.remove(key);
    }

    /** Starts a bounded sequential round: one responder now, the next after its reply or the timeout. */
    public void startEachRound(
            ServerRuntime runtime,
            ServerPlayer speaker,
            Audience audience,
            List<CompanionId> responders,
            String text,
            BrainEvent.Source source) {
        if (responders == null || responders.isEmpty()) return;
        List<CompanionId> capped =
                List.copyOf(responders.subList(0, Math.min(responders.size(), MAX_RESPONDERS_PER_ROUND)));
        Key key = key(speaker, audience);
        long now = now(runtime);
        GroupRound round = new GroupRound(capped, text, source, 0, now + RESPONDER_TIMEOUT_TICKS);
        rounds.remove(key);
        rounds.put(key, round);
        while (rounds.size() > ConversationFocus.MAX_FOCUSES) {
            var iterator = rounds.keySet().iterator();
            if (!iterator.hasNext()) break;
            iterator.next();
            iterator.remove();
        }
        post(runtime, speaker, audience, round.currentResponder(), text, source);
    }

    /**
     * Observes a delivered reply: refreshes the matching focus and, when the reply belongs to the current member of
     * a sequential round, delivers the question to the next member.
     */
    public void onReply(ServerRuntime runtime, CompanionId from, UUID speaker, Audience audience) {
        if (from == null || speaker == null || audience == null) return;
        Key key = new Key(speaker, audience);
        long now = now(runtime);
        focus.recordReply(from, key, now);
        GroupRound round = rounds.get(key);
        if (round != null && round.currentResponder().equals(from)) {
            advance(runtime, key, round, now);
        }
    }

    /** Drops expired focus and rounds whose current responder did not answer in time. */
    public void tick(ServerRuntime runtime) {
        long now = now(runtime);
        focus.prune(now);
        if (rounds.isEmpty()) return;
        List<Key> due = new ArrayList<>();
        for (Map.Entry<Key, GroupRound> entry : rounds.entrySet()) {
            if (now > entry.getValue().deadlineTick) due.add(entry.getKey());
        }
        for (Key key : due) {
            GroupRound round = rounds.get(key);
            if (round == null) continue;
            advance(runtime, key, round, now);
        }
        rounds.keySet().removeIf(key -> !focus.has(key));
    }

    private void advance(ServerRuntime runtime, Key key, GroupRound round, long now) {
        int next = round.current + 1;
        if (next >= round.responders.size()) {
            rounds.remove(key);
            return;
        }
        round.current = next;
        round.deadlineTick = now + RESPONDER_TIMEOUT_TICKS;
        ServerPlayer speaker = runtime.server().getPlayerList().getPlayer(key.speaker());
        if (speaker == null) {
            rounds.remove(key);
            return;
        }
        touch(runtime, key, speaker, now);
        post(runtime, speaker, key.audience(), round.currentResponder(), round.text, round.source);
    }

    private void touch(ServerRuntime runtime, Key key, ServerPlayer speaker, long now) {
        Optional<ConversationFocus.Entry> entry = focus.peek(key);
        if (entry.isEmpty()) return;
        focus.refresh(key, entry.get().target(), dimension(speaker), now);
    }

    private static void post(
            ServerRuntime runtime,
            ServerPlayer speaker,
            Audience audience,
            CompanionId target,
            String text,
            BrainEvent.Source source) {
        CompanionRouting.deliverConversation(runtime, speaker, speaker.getUUID(), target, text, source, audience);
    }

    /** The live-world recheck of the focus for one speaker and channel; prunes expired entries. */
    public ConversationFocus.Check check(ServerRuntime runtime, ServerPlayer speaker, Audience audience) {
        var cfg = runtime.config();
        return check(runtime, speaker, audience, cfg.chat.hearingRadius, cfg.chat.guestsEnabled);
    }

    private ConversationFocus.Check check(
            ServerRuntime runtime,
            ServerPlayer speaker,
            Audience audience,
            double hearingRadius,
            boolean guestsEnabled) {
        List<CompanionPicker.Candidate> pure = CompanionRouting.candidates(runtime, speaker).stream()
                .map(CompanionRouting.Candidate::pure)
                .toList();
        return focus.check(
                key(speaker, audience), pure, hearingRadius, guestsEnabled, dimension(speaker), now(runtime));
    }

    /** The crew ordered for a group answer: leader first when it hears the line, then the nearest members. */
    public List<CompanionRouting.Candidate> orderedCrew(
            ServerRuntime runtime, ServerPlayer speaker, List<CompanionRouting.Candidate> crew) {
        if (crew == null || crew.isEmpty()) return List.of();
        CompanionId leader = runtime.companions()
                .roster()
                .roster()
                .primaryId(speaker.getUUID())
                .orElse(null);
        List<CompanionRouting.Candidate> ordered = new ArrayList<>(crew.size());
        if (leader != null) {
            for (CompanionRouting.Candidate candidate : crew) {
                if (candidate.id().equals(leader)) {
                    ordered.add(candidate);
                    break;
                }
            }
        }
        for (CompanionRouting.Candidate candidate : crew) {
            if (!ordered.contains(candidate)) ordered.add(candidate);
        }
        return ordered;
    }

    /** Drops every focus and round of a player who left the server. */
    public void onOwnerLeft(UUID speaker) {
        focus.clearSpeaker(speaker);
        if (speaker != null) rounds.keySet().removeIf(key -> key.speaker().equals(speaker));
    }

    /** Whether this speaker and channel currently hold any focus; for diagnostics and tests. */
    public boolean hasFocus(UUID speaker, Audience audience) {
        return focus.has(new Key(speaker, audience));
    }

    /** Whether a per-member round is still waiting to deliver its next responder. */
    public boolean roundActive(UUID speaker, Audience audience) {
        return rounds.containsKey(new Key(speaker, audience));
    }

    public void clearAll() {
        focus.clearAll();
        rounds.clear();
    }

    public void close() {
        clearAll();
    }
}
