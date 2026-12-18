package dev.friendai.agent.turn;

import dev.friendai.foundation.conversation.Audience;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Bounded pending questions asked by the companion. A short reply can refer to an earlier question even after an
 * unrelated event or turn; owner, audience and expiry keep it from leaking across conversations.
 */
public final class PendingClarifications {
    public static final int MAX_QUESTIONS_PER_PRINCIPAL = 4;
    public static final int MAX_PRINCIPALS = 32;
    public static final long DEFAULT_TTL_MS = 10 * 60_000L;
    private static final int MAX_QUESTION_CHARS = 400;
    private static final int MAX_SHORT_ANSWER_CHARS = 80;

    private record Open(Audience audience, String question, long at) {}

    private final Map<UUID, List<Open>> open = new LinkedHashMap<>();
    private final long ttlMs;

    public PendingClarifications() {
        this(DEFAULT_TTL_MS);
    }

    public PendingClarifications(long ttlMs) {
        if (ttlMs <= 0) throw new IllegalArgumentException("ttl must be positive");
        this.ttlMs = ttlMs;
    }

    /** Remembers one assistant question for its owner and audience, dropping expired or duplicate entries. */
    public synchronized void remember(UUID principal, Audience audience, String question, long now) {
        if (principal == null || audience == null || question == null || question.isBlank()) return;
        String stripped = question.strip();
        String bounded = stripped.length() > MAX_QUESTION_CHARS ? stripped.substring(0, MAX_QUESTION_CHARS) : stripped;
        List<Open> list = open.computeIfAbsent(principal, ignored -> new ArrayList<>());
        list.removeIf(entry -> now < entry.at() || now - entry.at() > ttlMs);
        list.removeIf(
                entry -> entry.audience().equals(audience) && entry.question().equals(bounded));
        if (list.size() >= MAX_QUESTIONS_PER_PRINCIPAL) list.remove(0);
        list.add(new Open(audience, bounded, now));
        while (open.size() > MAX_PRINCIPALS)
            open.remove(open.keySet().iterator().next());
    }

    /**
     * The clarification context for one player line, consumed once. A long new order clears matching questions instead
     * of attaching them; a different owner or audience never sees them.
     */
    public synchronized Optional<String> takeContext(BrainEvent.PlayerSaid said, long now) {
        Objects.requireNonNull(said, "said");
        List<Open> list = open.get(said.playerUuid());
        if (list == null) return Optional.empty();
        list.removeIf(entry -> now < entry.at() || now - entry.at() > ttlMs);
        List<String> matching = new ArrayList<>();
        List<Open> matched = new ArrayList<>();
        for (Open entry : list) {
            if (entry.audience().equals(said.audience())) {
                matching.add(entry.question());
                matched.add(entry);
            }
        }
        if (matched.isEmpty()) {
            if (list.isEmpty()) open.remove(said.playerUuid());
            return Optional.empty();
        }
        list.removeAll(matched);
        if (list.isEmpty()) open.remove(said.playerUuid());
        String answer = said.text() == null ? "" : said.text().strip();
        if (answer.length() > MAX_SHORT_ANSWER_CHARS) return Optional.empty();
        if (matching.size() == 1) return Optional.of(matching.get(0));
        return Optional.of("multiple open questions: " + String.join(" | ", matching));
    }

    /** Clears the questions for one principal and audience once a non-question reply settles the exchange. */
    public synchronized void clear(UUID principal, Audience audience) {
        if (principal == null || audience == null) return;
        List<Open> list = open.get(principal);
        if (list == null) return;
        list.removeIf(entry -> entry.audience().equals(audience));
        if (list.isEmpty()) open.remove(principal);
    }

    public synchronized void clearAll() {
        open.clear();
    }
}
