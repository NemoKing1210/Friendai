package dev.friendai.agent.turn;

import dev.friendai.foundation.conversation.Audience;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Bounded pending questions the companion asked, each bound to what it is missing.
 *
 * <p>A question is not just text: it is a request for one or more slots of an intent (a design to pick, a target to
 * name, a yes/no approval of a shown plan). That binding is what lets a short reply resolve the right question and
 * what stops an ambiguous answer from approving work nobody asked about. A question survives an unrelated status
 * update or an independent command; only a resolution, an explicit supersession, the expiry or the owner's own stop
 * clears it. Owner, audience and expiry keep it from leaking across conversations.
 *
 * <p>The typed state is additive: a caller that supplies only the question text keeps the exact old behaviour, and a
 * question recorded without slots matches any short answer.
 */
public final class PendingClarifications {
    public static final int MAX_QUESTIONS_PER_PRINCIPAL = 4;
    public static final int MAX_PRINCIPALS = 32;
    public static final int MAX_SLOTS = 4;
    public static final long DEFAULT_TTL_MS = 10 * 60_000L;
    private static final int MAX_QUESTION_CHARS = 400;
    private static final int MAX_SLOT_CHARS = 80;
    private static final int MAX_SHORT_ANSWER_CHARS = 80;
    /** A reply longer than this is a new order, not an answer, and never resolves a slot-bound question. */
    private static final int MAX_SLOT_ANSWER_CHARS = 120;

    /** What a pending question is waiting for, so an unrelated "yes" cannot approve another intent. */
    public enum Kind {
        /** Pick one of a small set of options: a design, a colour, one of two targets. */
        CHOICE,
        /** Name the missing thing: which chest, which tree, which companion. */
        TARGET,
        /** Approve or refuse a specific proposed action, plan or trade. */
        APPROVAL,
        /** The companion's own small talk; an unrelated work line is not an answer to it. */
        SOCIAL
    }

    /** One slot a question asks about, with the accepted answers it knows. */
    public record Slot(String name, List<String> options) {
        public Slot {
            if (name == null || name.isBlank()) throw new IllegalArgumentException("a slot needs a name");
            options = options == null ? List.of() : List.copyOf(options);
        }

        public Slot(String name) {
            this(name, List.of());
        }
    }

    /** The question with its typed intent; a plain question has no slots and no intent id. */
    public record Open(Kind kind, String question, String intentId, List<Slot> slots, Audience audience, long at) {
        public Open {
            kind = kind == null ? Kind.CHOICE : kind;
            question = question == null ? "" : question;
            intentId = intentId == null ? "" : intentId.strip();
            slots = slots == null ? List.of() : slots.stream().limit(MAX_SLOTS).toList();
            if (audience == null) throw new IllegalArgumentException("a question needs an audience");
        }
    }

    /** The clarification context one player line resolves, and which question it closed. */
    public record Resolution(String question, Kind kind, String intentId, boolean ambiguous) {
        public Resolution {
            question = question == null ? "" : question;
            kind = kind == null ? Kind.CHOICE : kind;
            intentId = intentId == null ? "" : intentId;
        }
    }

    private final Map<UUID, List<Open>> open = new LinkedHashMap<>();
    private final long ttlMs;

    public PendingClarifications() {
        this(DEFAULT_TTL_MS);
    }

    public PendingClarifications(long ttlMs) {
        if (ttlMs <= 0) throw new IllegalArgumentException("ttl must be positive");
        this.ttlMs = ttlMs;
    }

    /** Remembers one untyped assistant question: the long-standing simple form. */
    public synchronized void remember(UUID principal, Audience audience, String question, long now) {
        remember(principal, audience, Kind.CHOICE, question, "", List.of(), now);
    }

    /** Remembers one typed question for its owner and audience, dropping expired or duplicate entries. */
    public synchronized void remember(
            UUID principal,
            Audience audience,
            Kind kind,
            String question,
            String intentId,
            List<Slot> slots,
            long now) {
        if (principal == null || audience == null || question == null || question.isBlank()) return;
        String stripped = question.strip();
        String bounded = stripped.length() > MAX_QUESTION_CHARS ? stripped.substring(0, MAX_QUESTION_CHARS) : stripped;
        Open entry = new Open(kind, bounded, intentId, slots, audience, now);
        List<Open> list = open.computeIfAbsent(principal, ignored -> new ArrayList<>());
        list.removeIf(item -> now < item.at() || now - item.at() > ttlMs);
        list.removeIf(
                item -> item.audience().equals(audience) && item.question().equals(bounded));
        if (list.size() >= MAX_QUESTIONS_PER_PRINCIPAL) list.remove(0);
        list.add(entry);
        while (open.size() > MAX_PRINCIPALS)
            open.remove(open.keySet().iterator().next());
    }

    /**
     * The clarification context for one player line. Only a line that reads as an answer resolves a question:
     * another question, a long new order or a clearly unrelated command leaves every question open. A question
     * whose slot options the answer names is resolved even when other questions are open, so "birch" closes "oak or
     * birch?" while an unrelated status line leaves it alone.
     */
    /** Whether a line is short enough to be read as an answer to an open question rather than a new order. */
    public static boolean isShortReply(String text) {
        if (text == null) return false;
        String answer = text.strip();
        return !answer.isEmpty() && answer.length() <= MAX_SHORT_ANSWER_CHARS;
    }

    /** Whether this line could answer one of the unexpired questions on its input channel. */
    public synchronized boolean canAnswer(UUID principal, Audience audience, String text, long now) {
        if (!isShortReply(text) || text.stripTrailing().endsWith("?")) return false;
        if (OrderCorrection.isCorrection(text)) return false;
        List<Open> list = open.get(principal);
        return list != null
                && list.stream()
                        .anyMatch(entry -> entry.audience().equals(audience)
                                && now >= entry.at()
                                && now - entry.at() <= ttlMs
                                && (untyped(entry) || namesOption(entry, text)));
    }

    private static boolean untyped(Open entry) {
        return entry.slots().isEmpty() && entry.intentId().isEmpty();
    }

    public synchronized Optional<String> takeContext(BrainEvent.PlayerSaid said, long now) {
        return resolve(said, now).map(PendingClarifications::contextLine);
    }

    /** The same decision with its typed result, for a caller that needs the intent and the ambiguity. */
    public synchronized Optional<Resolution> resolve(BrainEvent.PlayerSaid said, long now) {
        Objects.requireNonNull(said, "said");
        List<Open> list = open.get(said.playerUuid());
        if (list == null) return Optional.empty();
        list.removeIf(entry -> now < entry.at() || now - entry.at() > ttlMs);
        List<Open> audienceList = new ArrayList<>();
        for (Open entry : list) {
            if (entry.audience().equals(said.audience())) audienceList.add(entry);
        }
        if (audienceList.isEmpty()) {
            if (list.isEmpty()) open.remove(said.playerUuid());
            return Optional.empty();
        }
        String answer = said.text() == null ? "" : said.text().strip();
        if (!isShortReply(answer) || answer.endsWith("?") || OrderCorrection.isCorrection(answer)) {
            // A long line is a new order; it neither answers a question nor clears one.
            return Optional.empty();
        }
        Open matched = bestMatch(audienceList, answer);
        if (matched == null) {
            // A short line that names no option of any typed question is not an answer to it: leave them open. An
            // untyped question is the exception, since it has no option to check the answer against.
            List<Open> untyped = new ArrayList<>();
            for (Open entry : audienceList) {
                if (untyped(entry)) untyped.add(entry);
            }
            if (untyped.isEmpty()) return Optional.empty();
            // Several untyped questions stay open and are presented together, so the model names which one is meant.
            list.removeAll(untyped);
            for (Open entry : untyped) {
                dropSocialCopies(list, entry.question());
            }
            if (list.isEmpty()) open.remove(said.playerUuid());
            if (untyped.size() == 1) {
                return Optional.of(new Resolution(
                        untyped.getFirst().question(), untyped.getFirst().kind(), "", false));
            }
            String joined = untyped.stream().map(Open::question).collect(java.util.stream.Collectors.joining(" | "));
            return Optional.of(new Resolution("multiple open questions: " + joined, Kind.CHOICE, "", false));
        }
        // A choice is resolved only when the answer actually names one of its options; an ambiguous one-word answer
        // ("yes") to a choice question stays open rather than picking an option by accident.
        boolean ambiguous =
                matched.kind() == Kind.CHOICE && !matched.slots().isEmpty() && !namesOption(matched, answer);
        if (ambiguous) return Optional.of(new Resolution(matched.question(), matched.kind(), matched.intentId(), true));
        if (matched.kind() == Kind.SOCIAL) {
            // An unprompted owner-facing question is bound to both the public chat and private voice channels of
            // its owner; answering it in one channel closes the copy in the other instead of leaving a stale route.
            dropSocialCopies(list, matched.question());
        } else {
            list.remove(matched);
        }
        if (list.isEmpty()) open.remove(said.playerUuid());
        return Optional.of(new Resolution(matched.question(), matched.kind(), matched.intentId(), false));
    }

    /**
     * The typed question whose own option the answer names, or null when it names none. Only an option match settles a
     * typed question; a slot-less question has nothing to check the answer against and is handled by the caller.
     */
    private static Open bestMatch(List<Open> candidates, String answer) {
        Open option = null;
        for (Open entry : candidates) {
            if (namesOption(entry, answer)) option = entry;
        }
        return option;
    }

    /** Whether the answer names one of the question's options, case- and punctuation-insensitively. */
    public static boolean namesOption(Open question, String answer) {
        String normalized = normalize(answer);
        if (normalized.isEmpty()) return false;
        Set<String> words = new LinkedHashSet<>(List.of(normalized.split(" ")));
        for (Slot slot : question.slots()) {
            for (String option : slot.options()) {
                String candidate = normalize(option);
                if (candidate.isEmpty()) continue;
                if (normalized.equals(candidate)) return true;
                for (String word : candidate.split(" ")) {
                    if (word.length() >= 3 && words.contains(word)) return true;
                }
            }
        }
        return false;
    }

    private static String normalize(String text) {
        return text == null
                ? ""
                : text.toLowerCase(Locale.ROOT)
                        .replaceAll("[^\\p{L}\\p{N}]+", " ")
                        .strip();
    }

    /** The prompt line for a resolved question; it keeps the old wording for the ordinary case. */
    private static String contextLine(Resolution resolution) {
        if (resolution.ambiguous()) {
            return resolution.question() + " (the reply named no offered option; ask which one is meant)";
        }
        return resolution.question();
    }

    /**
     * Clears the untyped questions for one principal and audience once a non-question reply settles the exchange.
     * A typed question is never cleared here: an unrelated status update or a companion line must not erase a
     * decision the owner still owes, so typed questions end only on resolution, expiry, an explicit replacement or
     * {@link #clearAll}.
     */
    public synchronized void clear(UUID principal, Audience audience) {
        if (principal == null || audience == null) return;
        List<Open> list = open.get(principal);
        if (list == null) return;
        list.removeIf(entry -> entry.audience().equals(audience) && untyped(entry));
        if (list.isEmpty()) open.remove(principal);
    }

    /** Drops every audience copy of one social question once it was answered in any channel. */
    private static void dropSocialCopies(List<Open> list, String question) {
        list.removeIf(entry -> entry.kind() == Kind.SOCIAL && entry.question().equals(question));
    }

    /** Clears the companion's own small-talk questions of one owner, leaving work decisions untouched. */
    public synchronized void clearSocial(UUID principal) {
        if (principal == null) return;
        List<Open> list = open.get(principal);
        if (list == null) return;
        list.removeIf(entry -> entry.kind() == Kind.SOCIAL);
        if (list.isEmpty()) open.remove(principal);
    }

    /** Clears every social question in this store, for a stop, dismissal or conversation reset. */
    public synchronized void clearSocialAll() {
        for (var iterator = open.entrySet().iterator(); iterator.hasNext(); ) {
            var entry = iterator.next();
            entry.getValue().removeIf(open -> open.kind() == Kind.SOCIAL);
            if (entry.getValue().isEmpty()) iterator.remove();
        }
    }

    /** Drops one question by its intent id, for an explicit supersession. */
    public synchronized boolean supersede(UUID principal, String intentId) {
        if (principal == null || intentId == null || intentId.isBlank()) return false;
        List<Open> list = open.get(principal);
        if (list == null) return false;
        boolean removed = list.removeIf(entry -> intentId.equals(entry.intentId()));
        if (list.isEmpty()) open.remove(principal);
        return removed;
    }

    /** Every open question for one principal and audience, oldest first; for diagnostics and the prompt. */
    public synchronized List<Open> open(UUID principal, Audience audience) {
        List<Open> list = open.get(principal);
        if (list == null) return List.of();
        List<Open> result = new ArrayList<>();
        for (Open entry : list) {
            if (audience == null || entry.audience().equals(audience)) result.add(entry);
        }
        return List.copyOf(result);
    }

    public synchronized void clearAll() {
        open.clear();
    }
}
