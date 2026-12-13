package dev.friendai.agent.plan;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Decides whether an order points at something the planner cannot resolve from what it is given.
 *
 * <p>A follow-up such as "build the second version there" is meaningful only against the conversation it continues,
 * a remembered place or fact, or what the player is pointing at. When the line carries one of a closed set of
 * reference phrases and no matching evidence exists, planning it would invent a target: this policy names the turn as
 * needing a question instead. It is a refusal, never a heuristic guess.
 *
 * <p>A reference is classified before it is judged. A <em>location</em> reference ("there", "same place", "там")
 * needs a known place in the companion's current dimension. An <em>ordinal</em> reference ("the second", "the other
 * one", "второй") needs explicit earlier alternatives: a choice conjunction or an ordinal anchor in the delivered
 * dialogue. A <em>demonstrative</em> reference ("that design", "that version") needs the discussed noun to have come
 * up. A merely nonempty dialogue, a place in another dimension or an aim that hit nothing proves none of these, so
 * unrelated chatter cannot settle a reference. Every reference the line contains must be grounded; a line with both a
 * place and an ordinal needs both kinds of evidence.
 *
 * <p>English and Russian phrases are matched case-insensitively as whole words; the list is deliberately short so
 * that an unusual phrasing costs a plan, never a wrong one.
 */
public final class PlanReferencePolicy {

    /** What kind of thing the line's reference points at, and how it has to be grounded. */
    public enum ReferenceKind {
        NONE,
        /** A place: "there", "over there", "same place", "там", "там же". */
        LOCATION,
        /** An item in a set: "the second", "the last one", "the other one", "второй". */
        ORDINAL,
        /** A named kind of thing: "that design", "that version", "тот же проект". */
        DEMONSTRATIVE
    }

    private static final List<String> DEMONSTRATIVE_REFERENCES =
            List.of("that design", "that version", "this design", "this version", "тот же проект");

    private static final List<String> LOCATION_REFERENCES = List.of(
            "over there", "there", "same place", "same spot", "that place", "that spot", "там же", "там", "то место");

    private static final List<String> ORDINAL_REFERENCES = List.of(
            "the second",
            "the third",
            "the last one",
            "the previous",
            "the other one",
            "that one",
            "второй",
            "вторую",
            "третий",
            "третью",
            "прошлый",
            "предыдущий",
            "тот же");

    /** Every reference phrase, longest first, so a phrase is never shredded by one of its own words. */
    private static final List<String> ALL_REFERENCES = allReferences();

    /** Conjunctions that present two candidates the owner can choose between. */
    private static final List<String> CHOICE_MARKERS = List.of("or", "или");

    /** Words that prove an ordered set was already under discussion. */
    private static final List<String> ORDINAL_ANCHORS = List.of(
            "first",
            "second",
            "third",
            "fourth",
            "fifth",
            "last",
            "previous",
            "other",
            "next",
            "former",
            "latter",
            "первый",
            "первая",
            "первое",
            "второй",
            "вторая",
            "второе",
            "третий",
            "третья",
            "третье",
            "четвертый",
            "четвертая",
            "последний",
            "последняя",
            "предыдущий",
            "другой",
            "другая",
            "следующий");

    /** Nouns a demonstrative phrase can point back to. */
    private static final List<String> DISCUSSED_NOUNS = List.of(
            "design", "version", "project", "option", "plan", "layout", "style", "variant", "дизайн", "версия",
            "проект", "вариант", "план", "макет", "стиль");

    private PlanReferencePolicy() {}

    /**
     * Whether this line must be questioned before it is planned.
     *
     * @param playerText what the player said in the turn
     * @param dialogue delivered lines of the current conversation, joined
     * @param rememberedMatch a durable memory retrieval matched this line
     * @param matchingPlace a known place exists in the companion's current dimension
     * @param pointedTarget the player aimed at a real target in the companion's current dimension
     */
    public static boolean unresolved(
            String playerText, String dialogue, boolean rememberedMatch, boolean matchingPlace, boolean pointedTarget) {
        List<ReferenceKind> kinds = kinds(playerText);
        if (kinds.isEmpty()) return false;
        // A matching memory or a real aim is direct evidence for any reference the line carries.
        boolean global = rememberedMatch || pointedTarget;
        for (ReferenceKind kind : kinds) {
            boolean grounded = global
                    || switch (kind) {
                        case LOCATION -> matchingPlace;
                        case DEMONSTRATIVE -> dialogueDiscussesNoun(dialogue);
                        case ORDINAL -> dialogueOffersAlternative(dialogue);
                        case NONE -> true;
                    };
            if (!grounded) return true;
        }
        return false;
    }

    /** The first kind of reference this line carries, or {@link ReferenceKind#NONE}. */
    public static ReferenceKind kind(String playerText) {
        List<ReferenceKind> kinds = kinds(playerText);
        return kinds.isEmpty() ? ReferenceKind.NONE : kinds.get(0);
    }

    /** Every kind of reference this line carries, in classification order. */
    public static List<ReferenceKind> kinds(String playerText) {
        String text = normalized(playerText);
        if (text.isBlank()) return List.of();
        List<ReferenceKind> found = new ArrayList<>(2);
        // Remove a matched category before looking for the next, so "тот же проект" is one demonstrative
        // reference rather than a demonstrative plus the ordinal "тот же".
        text = collect(text, DEMONSTRATIVE_REFERENCES, ReferenceKind.DEMONSTRATIVE, found);
        text = collect(text, ORDINAL_REFERENCES, ReferenceKind.ORDINAL, found);
        collect(text, LOCATION_REFERENCES, ReferenceKind.LOCATION, found);
        return List.copyOf(found);
    }

    /** Whether the line contains one of the closed reference phrases as whole words. */
    public static boolean hasReference(String playerText) {
        return kind(playerText) != ReferenceKind.NONE;
    }

    private static String collect(
            String paddedText, List<String> phrases, ReferenceKind kind, List<ReferenceKind> found) {
        if (!containsAny(paddedText, phrases)) return paddedText;
        found.add(kind);
        return strip(paddedText, phrases);
    }

    /**
     * Whether delivered dialogue already offers a set the ordinal can index into. The reference phrases are removed
     * first, so the line that is being questioned cannot ground itself by repeating its own words.
     */
    private static boolean dialogueOffersAlternative(String dialogue) {
        String text = stripReferences(normalized(dialogue));
        return containsAny(text, CHOICE_MARKERS) || containsAny(text, ORDINAL_ANCHORS);
    }

    /** Whether the dialogue has already named the kind of thing a demonstrative refers to. */
    private static boolean dialogueDiscussesNoun(String dialogue) {
        return containsAny(stripReferences(normalized(dialogue)), DISCUSSED_NOUNS);
    }

    private static String normalized(String text) {
        if (text == null || text.isBlank()) return "";
        String folded = text.toLowerCase(Locale.ROOT).replace('ё', 'е');
        return (" " + folded.replaceAll("[^\\p{L}\\p{N}]+", " ").strip() + " ").replaceAll("\\s+", " ");
    }

    private static String stripReferences(String paddedText) {
        return strip(paddedText, ALL_REFERENCES);
    }

    private static String strip(String paddedText, List<String> phrases) {
        String text = paddedText;
        for (String phrase : phrases) {
            text = text.replace(" " + phrase + " ", " ");
        }
        return (" " + text.strip() + " ").replaceAll("\\s+", " ");
    }

    private static boolean containsAny(String paddedText, List<String> phrases) {
        for (String phrase : phrases) {
            if (paddedText.contains(" " + phrase + " ")) return true;
        }
        return false;
    }

    private static List<String> allReferences() {
        List<String> all = new ArrayList<>();
        all.addAll(DEMONSTRATIVE_REFERENCES);
        all.addAll(LOCATION_REFERENCES);
        all.addAll(ORDINAL_REFERENCES);
        all.sort(Comparator.comparingInt(String::length).reversed());
        return List.copyOf(all);
    }
}
