package dev.friendai.features.memory;

import dev.friendai.execution.tool.Caller;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

/**
 * The owner's standing agreements, kept in the prompt whatever the current line is about.
 *
 * <p>A `PROMISE` in the owner's book is an agreement that stays active until the owner withdraws it. Retrieval ranks
 * facts by the words of one message, so an unrelated order — "make me a pickaxe" — would never match "never spend
 * diamonds on tools" and the companion could break an agreement it never lost. This block is therefore rendered
 * before any retrieved facts, from the visible promises only, with stable ids, so the model can cite the exact
 * agreement and {@code forget} can revoke it.
 *
 * <p>Only the caller's own visible books are read, using the same {@link MemoryAudit#visible} filter as the rest of
 * the prompt: an owner sees the owner's and world promises, a trusted player never sees the owner's private ones, and
 * a guest sees none. The block is bounded by a fact count and a character cap, so a long-lived book cannot crowd the
 * rules, the current order or the tools out of the prompt.
 */
public final class StandingAgreements {
    /** The most agreements one prompt carries; older ones past the cap are named only by their count. */
    public static final int MAX_AGREEMENTS = 4;

    /** The most characters the whole block may occupy. */
    public static final int MAX_CHARS = 1_000;

    private StandingAgreements() {}

    /** One active agreement as the prompt shows it: its stable id, its subject and its redacted text. */
    public record Agreement(int id, Subject subject, String text) {}

    /**
     * The owner's active agreements this caller may see, newest first, bounded by count and characters. An agreement
     * whose text would exceed the remaining room is skipped rather than truncated, so no line reads as half an order.
     */
    public static List<Agreement> active(MemoryBook book, UUID owner, Caller caller, UnaryOperator<String> redactor) {
        if (book == null || owner == null || caller == null) return List.of();
        UnaryOperator<String> clean = redactor == null ? text -> text : redactor;
        List<Fact> visible = MemoryAudit.visible(book, owner, caller);
        List<Agreement> agreements = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Fact fact : visible) {
            if (fact.category() != Category.PROMISE) continue;
            // A standing agreement binds the companion on behalf of whoever the caller is: the owner's own promises
            // and world promises apply to everyone, a guest's or a trusted player's only to that player. Reading
            // MemoryAudit's owner-wide list here would leak one guest's instruction into the owner's prompt.
            if (!applies(fact, owner, caller)) continue;
            String text = clean.apply(fact.text() == null ? "" : fact.text().strip());
            if (text.isEmpty()) continue;
            // The same agreement restated is one line; the book may hold both a restatement and its original.
            if (!seen.add(text.toLowerCase(java.util.Locale.ROOT))) continue;
            agreements.add(new Agreement(fact.id(), fact.subject(), text));
        }
        // Newest first: an agreement the owner just made outranks one from long ago when the block is full. The
        // heading is part of the budget, so the whole rendered block never exceeds the cap.
        agreements.sort((left, right) -> Integer.compare(right.id(), left.id()));
        int used = HEADING.length();
        List<Agreement> kept = new ArrayList<>();
        for (Agreement agreement : agreements) {
            if (kept.size() >= MAX_AGREEMENTS) break;
            int cost = line(agreement).length() + 1;
            if (used + cost > MAX_CHARS) continue;
            kept.add(agreement);
            used += cost;
        }
        return List.copyOf(kept);
    }

    private static final String HEADING = "Standing agreements with the owner (active until the owner withdraws one "
            + "with forget; follow them even when this message is about something else):\n";

    /**
     * The prompt block for these agreements, or "" when the caller has none. The heading states the rule, so a model
     * never treats an agreement as advice it may ignore.
     */
    public static String render(List<Agreement> agreements) {
        if (agreements == null || agreements.isEmpty()) return "";
        StringBuilder out = new StringBuilder(HEADING);
        for (Agreement agreement : agreements) {
            out.append(line(agreement)).append('\n');
        }
        return out.toString();
    }

    /** The rendered block for one caller, or "" when it has nothing to carry. */
    public static String block(MemoryBook book, UUID owner, Caller caller, UnaryOperator<String> redactor) {
        return render(active(book, owner, caller, redactor));
    }

    /**
     * Whether one agreement binds the companion for this caller. A promise on the owner or the world applies to
     * everyone the companion serves; a promise on another player (a guest or a trusted player) applies only when that
     * player is the one asking, and is never a rule the owner must follow.
     */
    private static boolean applies(Fact fact, UUID owner, Caller caller) {
        Subject subject = fact.subject();
        if (subject == null) return false;
        if (subject instanceof Subject.Player player) {
            UUID playerId = player.uuid();
            if (playerId == null) return false;
            if (playerId.equals(owner)) return true;
            return caller.uuid() != null && playerId.equals(caller.uuid());
        }
        // A world promise is a fact about how the companion must behave everywhere, so it applies to every caller.
        return true;
    }

    private static String line(Agreement agreement) {
        return "- [" + agreement.id() + "] " + agreement.text();
    }
}
