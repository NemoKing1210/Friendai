package dev.friendai.features.memory;

import dev.friendai.execution.tool.Caller;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Renders the memory block of the system prompt for one caller. What a caller sees is what the model may
 * reveal, so a guest only ever sees facts about themselves.
 */
public final class MemoryPromptRenderer {
    private static final String HEADER = "Memory (ids in brackets; forget takes the id):";

    /** Default character cap for the full block when a caller does not supply the configured one. */
    public static final int DEFAULT_MAX_CHARS = 2_000;
    /** The block a book with nothing readable renders; a caller that needs "is there any memory?" checks this. */
    public static final String NOTHING_REMEMBERED = "Memory: nothing remembered yet.";

    /**
     * What a retrieval-enabled prompt says when the index answered and no fact reached the relevance floor. It is a
     * different statement from {@link #NOTHING_REMEMBERED}: the book may be full, it just has nothing on this line.
     */
    public static final String NOTHING_RELEVANT = "Memory: nothing relevant to this line.";

    private MemoryPromptRenderer() {}

    public static String render(MemoryBook book, UUID owner, Caller caller) {
        return render(book, owner, caller, MemoryLimits.DEFAULTS, 100, text -> text);
    }

    /**
     * Renders the memory block with a fullness line, so the model sees a full book before an exception tells it.
     * Facts are redacted on read: an old fact may predate redaction on write.
     */
    public static String render(
            MemoryBook book,
            UUID owner,
            Caller caller,
            MemoryLimits limits,
            int compactAtPercent,
            java.util.function.UnaryOperator<String> redactor) {
        return render(book, owner, caller, limits, compactAtPercent, DEFAULT_MAX_CHARS, redactor);
    }

    /**
     * The same full block with rows kept only while the whole block fits {@code maxChars}; rows are dropped from the
     * end of the last section first, so a full book cannot crowd rules or the speaker line out of the prompt. A
     * non-positive cap means no character bound.
     */
    public static String render(
            MemoryBook book,
            UUID owner,
            Caller caller,
            MemoryLimits limits,
            int compactAtPercent,
            int maxChars,
            java.util.function.UnaryOperator<String> redactor) {
        String ownerLabel = ownerName(book, owner);
        List<Fact> visible = MemoryAudit.visible(book, owner, caller);
        java.util.function.UnaryOperator<String> clean = redactor == null ? text -> text : redactor;
        List<Section> sections = new ArrayList<>();
        switch (caller.access()) {
            case OWNER -> {
                addVisibleSection(sections, visible, Subject.player(owner), book, owner, owner, ownerLabel, clean);
                addVisibleSection(sections, visible, Subject.WORLD, book, owner, null, ownerLabel, clean);
                addIndex(sections, book, owner);
            }
            case TRUSTED -> {
                addVisibleSection(sections, visible, Subject.WORLD, book, owner, null, ownerLabel, clean);
                addVisibleSection(
                        sections,
                        visible,
                        Subject.player(caller.uuid()),
                        book,
                        owner,
                        caller.uuid(),
                        ownerLabel,
                        clean);
            }
            case GUEST ->
                addVisibleSection(
                        sections,
                        visible,
                        Subject.player(caller.uuid()),
                        book,
                        owner,
                        caller.uuid(),
                        ownerLabel,
                        clean);
        }
        if (sections.isEmpty()) {
            return NOTHING_REMEMBERED;
        }
        String counts = MemoryAudit.counts(book, owner, caller, limits, compactAtPercent);
        int budget = maxChars > 0 ? maxChars : Integer.MAX_VALUE;
        int total = renderLength(counts, sections);
        while (total > budget) {
            int last = lastSectionWithRows(sections);
            if (last < 0) return "";
            Section section = sections.get(last);
            if (section.rows.size() == 1) {
                total -= sectionLength(section) + 1;
                sections.remove(last);
            } else {
                String row = section.rows.remove(section.rows.size() - 1);
                total -= row.length() + 1;
            }
        }
        if (sections.isEmpty()) return "";
        return HEADER + "\n" + counts + "\n" + renderSections(sections);
    }

    private static final class Section {
        final String header;
        final List<String> rows;

        Section(String header, List<String> rows) {
            this.header = header;
            this.rows = rows;
        }
    }

    private static int renderLength(String counts, List<Section> sections) {
        int total = HEADER.length() + 1 + counts.length();
        for (Section section : sections) {
            total += 1 + sectionLength(section);
        }
        return total;
    }

    private static int sectionLength(Section section) {
        int length = section.header != null ? section.header.length() + 1 : 0;
        for (int i = 0; i < section.rows.size(); i++) {
            if (i > 0) length++;
            length += section.rows.get(i).length();
        }
        return length;
    }

    private static String renderSections(List<Section> sections) {
        StringBuilder out = new StringBuilder();
        for (Section section : sections) {
            if (out.length() > 0) out.append('\n');
            if (section.header != null) out.append(section.header).append('\n');
            out.append(String.join("\n", section.rows));
        }
        return out.toString();
    }

    private static int lastSectionWithRows(List<Section> sections) {
        for (int i = sections.size() - 1; i >= 0; i--) {
            if (!sections.get(i).rows.isEmpty()) return i;
        }
        return -1;
    }

    /**
     * Renders only the facts a retrieval selected, with the same header and fullness line as the full block, so a
     * selected block reads like a memory block while never carrying a fact this caller may not see or one the
     * current message did not select. The heading names the backend honestly: it matches words, not meaning.
     *
     * @param facts the selected facts, in the order they must be rendered; empty means "nothing to render"
     */
    public static String renderSelection(
            MemoryBook book,
            UUID owner,
            Caller caller,
            MemoryLimits limits,
            int compactAtPercent,
            List<Fact> facts,
            java.util.function.UnaryOperator<String> redactor) {
        return renderSelection(book, owner, caller, limits, compactAtPercent, facts, Integer.MAX_VALUE, redactor);
    }

    /**
     * Renders the selected facts under a whole-row character budget. A selection names facts about several subjects
     * out of order, so each row says which subject it is about; labels, ids and the author suffix count toward
     * {@code maxChars}. The lowest-ranked rows are dropped whole — a row is never cut — and the best-ranked row is
     * kept even when it alone is longer than the budget, because a block with no rows cannot answer the message.
     *
     * @param maxChars the row budget, or a non-positive value for no budget
     */
    public static String renderSelection(
            MemoryBook book,
            UUID owner,
            Caller caller,
            MemoryLimits limits,
            int compactAtPercent,
            List<Fact> facts,
            int maxChars,
            java.util.function.UnaryOperator<String> redactor) {
        if (book == null || owner == null || caller == null || facts == null || facts.isEmpty()) {
            return "";
        }
        java.util.function.UnaryOperator<String> clean = redactor == null ? text -> text : redactor;
        int budget = maxChars > 0 ? maxChars : Integer.MAX_VALUE;
        String body = "";
        for (int count = facts.size(); count > 0; count--) {
            body = renderSelected(facts.subList(0, count), book, owner, clean);
            if (body.length() <= budget || count == 1) {
                break;
            }
        }
        if (body.isBlank()) {
            return "";
        }
        MemoryLimits effective = limits == null ? MemoryLimits.DEFAULTS : limits;
        return HEADER + "\n"
                + MemoryAudit.counts(book, owner, caller, effective, compactAtPercent)
                + "\nClosest remembered facts to what was just said (word match, not meaning):\n"
                + body;
    }

    private static void addVisibleSection(
            List<Section> sections,
            List<Fact> visible,
            Subject subject,
            MemoryBook book,
            UUID owner,
            UUID player,
            String ownerLabel,
            java.util.function.UnaryOperator<String> redactor) {
        if (subject == null) {
            return;
        }
        List<Fact> facts = new ArrayList<>();
        for (Fact fact : visible) {
            if (subject.equals(fact.subject())) {
                facts.add(fact);
            }
        }
        if (facts.isEmpty()) {
            return;
        }
        if (subject instanceof Subject.World) {
            sections.add(new Section("World:", renderFacts(facts, owner, redactor)));
            return;
        }
        if (player == null) {
            return;
        }
        String label = player.equals(owner) ? ownerLabel : playerName(book, player);
        sections.add(new Section(
                "About " + label + " (" + role(book, owner, player) + "):", renderFacts(facts, owner, redactor)));
    }

    private static void addIndex(List<Section> sections, MemoryBook book, UUID owner) {
        Map<UUID, Integer> counts = new LinkedHashMap<>();
        for (Fact fact : book.activeFacts()) {
            if (fact.subject() instanceof Subject.Player player
                    && !player.uuid().equals(owner)) {
                counts.merge(player.uuid(), 1, Integer::sum);
            }
        }
        if (counts.isEmpty()) {
            return;
        }
        List<String> entries = new ArrayList<>();
        List<UUID> sorted = new ArrayList<>(counts.keySet());
        sorted.sort(Comparator.comparing(uuid -> playerName(book, uuid), String.CASE_INSENSITIVE_ORDER));
        for (UUID uuid : sorted) {
            int count = counts.get(uuid);
            entries.add(playerName(book, uuid) + " (" + count + (count == 1 ? " fact" : " facts") + ")");
        }
        sections.add(new Section(null, List.of("Also known: " + String.join(", ", entries) + "; use recall.")));
    }

    private static List<String> renderFacts(
            List<Fact> facts, UUID owner, java.util.function.UnaryOperator<String> redactor) {
        List<String> rows = new ArrayList<>(facts.size());
        for (Fact fact : facts) {
            rows.add(row(fact, owner, null, redactor));
        }
        return rows;
    }

    /**
     * Selected rows carry their subject because a selection mixes facts about the owner, other players and the world
     * in rank order; the author suffix is a different fact and stays separate.
     */
    private static String renderSelected(
            List<Fact> facts, MemoryBook book, UUID owner, java.util.function.UnaryOperator<String> redactor) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < facts.size(); i++) {
            Fact fact = facts.get(i);
            if (i > 0) {
                text.append('\n');
            }
            text.append(row(fact, owner, subjectLabel(book, owner, fact.subject()), redactor));
        }
        return text.toString();
    }

    private static String row(
            Fact fact, UUID owner, String subject, java.util.function.UnaryOperator<String> redactor) {
        StringBuilder text = new StringBuilder(" [")
                .append(fact.id())
                .append("] ")
                .append(fact.category().name());
        if (subject != null) {
            text.append(" (about ").append(subject).append(')');
        }
        text.append(": ").append(redactor.apply(fact.text()));
        if (!Objects.equals(fact.authorUuid(), owner)
                && fact.authorName() != null
                && !fact.authorName().isBlank()) {
            text.append(" (from ").append(fact.authorName()).append(")");
        }
        return text.toString();
    }

    private static String subjectLabel(MemoryBook book, UUID owner, Subject subject) {
        if (subject instanceof Subject.Player player) {
            return player.uuid().equals(owner) ? ownerName(book, owner) : playerName(book, player.uuid());
        }
        return "World";
    }

    private static String ownerName(MemoryBook book, UUID owner) {
        String name = book.player(owner).map(PlayerRecord::lastName).orElse(null);
        return name == null || name.isBlank() ? "your owner" : name;
    }

    private static String playerName(MemoryBook book, UUID player) {
        String name = book.player(player).map(PlayerRecord::lastName).orElse(null);
        return name == null || name.isBlank() ? "unknown player" : name;
    }

    private static String role(MemoryBook book, UUID owner, UUID player) {
        if (player.equals(owner)) {
            return "owner";
        }
        return book.isTrusted(player) ? "trusted" : "guest";
    }
}
