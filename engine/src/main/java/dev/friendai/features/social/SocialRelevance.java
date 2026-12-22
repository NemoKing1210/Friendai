package dev.friendai.features.social;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Whether an owner's line in the answer window actually engages the subject the companion raised.
 *
 * <p>A taste is learned from a real reaction. A work order that happens to arrive while a question waits ("stop
 * chatting and mine coal") is not a yes to the question, and a direct request to drop the subject ("I don't want to
 * talk about that") is a refusal, not silence. This class gives the answer window those two decisions from the text
 * alone, without reading meaning through a model: a topic-engagement word, a shared content word with the question, or
 * a short affirmative counts as an answer; an explicit refusal counts as a rejection; everything else is neither.
 *
 * <p>Pure and bounded: it tokenizes the same way retrieval does, and it never changes what the companion may say.
 */
public final class SocialRelevance {
    /** How one owner line relates to the raised subject. */
    public enum Response {
        /** The owner engaged the subject (affirmative or a shared word). */
        ENGAGED,
        /** The owner asked to drop the subject or rejected it. */
        REJECTED,
        /** The line was an unrelated order or remark; it teaches nothing about the subject. */
        UNRELATED
    }

    /** The function words a question is made of, so they do not count as a shared subject word. */
    private static final Set<String> FUNCTION_WORDS = Set.of(
            "what", "would", "you", "like", "to", "next", "shall", "i", "we", "the", "a", "an", "is", "are", "do",
            "does", "tell", "me", "about", "some", "your", "my", "and", "or", "for", "of", "in", "on", "at", "it",
            "this", "that", "with", "what's", "how", "why", "when", "where", "who", "can", "could", "will", "not");

    /** Whole phrases that refuse the subject explicitly, matched before tokenization so function words can't hide them. */
    private static final List<String> REFUSAL_PHRASES = List.of(
            "dont want to talk",
            "do not want to talk",
            "dont want",
            "do not want",
            "not interested",
            "no thanks",
            "no thank you",
            "drop it",
            "drop the subject",
            "change the subject",
            "stop talking about",
            "forget it",
            "leave me alone",
            "не хочу",
            "не надо",
            "не хочу об этом",
            "не хочу говорить",
            "хватит об этом",
            "смени тему",
            "отстань",
            "перестань");

    /** Words that answer a question without naming it. */
    private static final Set<String> AFFIRMATIVE = Set.of(
            "yes", "yeah", "yep", "sure", "ok", "okay", "fine", "gladly", "please", "да", "конечно", "хорошо", "ага",
            "угу", "ладно", "давай");

    /** Words that withdraw a subject or refuse it. */
    private static final Set<String> REFUSAL = Set.of(
            "no",
            "stop",
            "enough",
            "later",
            "quiet",
            "shush",
            "drop",
            "forget",
            "don't",
            "dont",
            "never",
            "нет",
            "хватит",
            "замолчи",
            "тихо",
            "потом",
            "перестань",
            "не",
            "не хочу",
            "не надо",
            "отстань");

    private SocialRelevance() {}

    /**
     * The relation of one owner line to the raised subject.
     *
     * @param ownerText what the owner said
     * @param subject the question the companion raised
     */
    public static Response response(String ownerText, String subject) {
        if (ownerText == null || ownerText.isBlank()) {
            return Response.UNRELATED;
        }
        String normalized = normalize(ownerText);
        boolean phraseRefusal = REFUSAL_PHRASES.stream().anyMatch(phrase -> hasPhrase(normalized, phrase));
        List<String> tokens = tokens(ownerText);
        Set<String> subjectWords = Set.copyOf(tokens(subject == null ? "" : subject));
        // A refusal counts only when it refers to the subject: "stop" alone in "stop chatting and mine coal" is a
        // work order, not a rejection of the joke. A refusal word plus a shared subject word, or a bare short refusal,
        // is the real thing.
        boolean refusal = false;
        boolean shared = false;
        boolean affirmative = false;
        for (String token : tokens) {
            if (REFUSAL.contains(token)) refusal = true;
            if (AFFIRMATIVE.contains(token)) affirmative = true;
            if (subjectWords.contains(token)) shared = true;
        }
        if (phraseRefusal || (refusal && (shared || tokens.size() <= 3))) {
            return Response.REJECTED;
        }
        if (affirmative || shared) {
            return Response.ENGAGED;
        }
        // No shared word, no affirmative: an unrelated order or remark is not engagement.
        return Response.UNRELATED;
    }

    /** Whether the line visibly names the subject, which a taste should follow even outside the window. */
    public static boolean mentions(String ownerText, String subject) {
        if (ownerText == null || subject == null) return false;
        Set<String> subjectWords = Set.copyOf(tokens(subject));
        if (subjectWords.isEmpty()) return false;
        for (String token : tokens(ownerText)) {
            if (subjectWords.contains(token)) return true;
        }
        return false;
    }

    private static String normalize(String text) {
        return text == null
                ? ""
                : text.toLowerCase(Locale.ROOT)
                        .replace("'", "")
                        .replace("\u2019", "")
                        .concat(" ")
                        .replaceAll("\\s+", " ")
                        .strip();
    }

    private static boolean hasPhrase(String normalizedText, String phrase) {
        int from = 0;
        while (true) {
            int at = normalizedText.indexOf(phrase, from);
            if (at < 0) return false;
            int end = at + phrase.length();
            boolean startsWord = at == 0 || !Character.isLetterOrDigit(normalizedText.charAt(at - 1));
            boolean endsWord = end >= normalizedText.length() || !Character.isLetterOrDigit(normalizedText.charAt(end));
            if (startsWord && endsWord) return true;
            from = at + 1;
        }
    }

    private static List<String> tokens(String text) {
        if (text == null || text.isBlank()) return List.of();
        List<String> tokens = new java.util.ArrayList<>();
        String foldedApostrophes =
                text.toLowerCase(Locale.ROOT).replace("'", "").replace("\u2019", "");
        for (String raw : foldedApostrophes.split("[^\\p{L}\\p{N}]+")) {
            String folded = TokenFold.of(raw);
            if (raw.length() >= 2 && !FUNCTION_WORDS.contains(folded)) tokens.add(folded);
        }
        return tokens;
    }

    /** A minimal fold shared with the retrieval tokenizer's intent: strip a trailing plural, nothing more. */
    private static final class TokenFold {
        private static String of(String word) {
            if (word.length() > 4 && word.endsWith("s") && !word.endsWith("ss")) {
                return word.substring(0, word.length() - 1);
            }
            return word;
        }
    }
}
