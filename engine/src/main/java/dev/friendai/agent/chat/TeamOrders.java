package dev.friendai.agent.chat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Recognizes an order or conversation the owner addresses to the whole crew rather than to one companion.
 *
 * <p>A team order has to be explicit. "Come here" spoken to the nearest companion stays that companion's order; the
 * team forms below name more than one body in words \u2014 "everyone", "all of you", "team", "both of you" \u2014 and are the
 * only lines this grammar claims. What it returns is the order with the crew address removed, so the brain that
 * interprets it reads work and not a receiver list.
 *
 * <p>Natural group greetings and clear plural questions are recognized too, as conversation rather than work: a
 * greeting or status question never becomes an executable crew order. Ambiguous polite/plural forms, quoted crew
 * references and mentions are reported as clarification cases instead of being guessed.
 *
 * <p>Russian forms are written as unicode escapes so the repository stays English-only, the same way
 * {@code agent/intents_ru.json} carries its words.
 */
public final class TeamOrders {
    /** What a line addressed to the crew is, so routing never turns small talk into work. */
    public enum CrewSpeechKind {
        /** The line is not addressed to the crew. */
        NONE,
        /** A clear crew order; {@link CrewSpeech#content()} is the order without the address. */
        ORDER,
        /** A greeting, vocative or attention line to the crew. */
        GREETING,
        /** A clear status or small-talk question to the crew; one member answers. */
        SHARED_QUESTION,
        /** A question asking each member for an answer; members answer in turn. */
        EACH_QUESTION,
        /** A group address is possible but uncertain; ask one short clarification before any action. */
        CLARIFY
    }

    /** A classified crew line and the text the brain should read. */
    public record CrewSpeech(CrewSpeechKind kind, String content) {
        public static final CrewSpeech NONE = new CrewSpeech(CrewSpeechKind.NONE, "");

        public CrewSpeech {
            if (kind == null) kind = CrewSpeechKind.NONE;
            content = content == null ? "" : content;
        }

        public boolean addressed() {
            return kind != CrewSpeechKind.NONE;
        }
    }

    /** Words that address the whole crew; matched case-insensitively and only as whole words/phrases. */
    private static final Set<String> ADDRESSES = Set.of(
            "everyone",
            "everybody",
            "all of you",
            "both of you",
            "you all",
            "you both",
            "you two",
            "you guys",
            "you lot",
            "team",
            "crew",
            "guys",
            "\u0432\u0441\u0435",
            "\u0432\u0441\u0435 \u0432\u043c\u0435\u0441\u0442\u0435",
            "\u0432\u0441\u0435\u043c",
            "\u043e\u0431\u0435",
            "\u043e\u0431\u0430",
            "\u0432\u044b \u0432\u0441\u0435",
            "\u0432\u044b \u043e\u0431\u0430",
            "\u0432\u044b \u043e\u0431\u0435",
            "\u0432\u044b \u0434\u0432\u043e\u0435",
            "\u0440\u0435\u0431\u044f\u0442\u0430",
            "\u043a\u043e\u043c\u0430\u043d\u0434\u0430",
            "\u044d\u043a\u0438\u043f\u0430\u0436",
            "\u0434\u0435\u0432\u0447\u0430\u0442\u0430",
            "\u043d\u0430\u0440\u043e\u0434");

    /** Short group vocatives allowed right after a greeting ("hi all", "hello both"). */
    private static final Set<String> GREETING_CREW_WORDS = Set.of(
            "all",
            "both",
            "everyone",
            "everybody",
            "team",
            "crew",
            "guys",
            "folks",
            "friends",
            "\u0440\u0435\u0431\u044f\u0442\u0430",
            "\u043a\u043e\u043c\u0430\u043d\u0434\u0430",
            "\u044d\u043a\u0438\u043f\u0430\u0436",
            "\u0432\u0441\u0435",
            "\u0432\u0441\u0435\u043c",
            "\u043e\u0431\u0430",
            "\u043e\u0431\u0435",
            "\u0434\u0435\u0432\u0447\u0430\u0442\u0430",
            "\u043d\u0430\u0440\u043e\u0434");

    /** Single-word greetings. */
    private static final Set<String> GREETING_WORDS = Set.of(
            "hello",
            "hi",
            "hey",
            "greetings",
            "morning",
            "evening",
            "howdy",
            "yo",
            "sup",
            "\u043f\u0440\u0438\u0432\u0435\u0442",
            "\u0437\u0434\u0440\u0430\u0432\u0441\u0442\u0432\u0443\u0439\u0442\u0435",
            "\u0437\u0434\u0440\u0430\u0432\u0441\u0442\u0432\u0443\u0439",
            "\u043f\u0440\u0438\u0432\u0435\u0442\u0441\u0442\u0432\u0443\u044e",
            "\u0441\u0430\u043b\u044e\u0442",
            "\u0445\u0430\u0439");

    /** Multi-word greetings, longest first so "good morning" is not taken as "good". */
    private static final List<String> GREETING_PHRASES = List.of(
            "good afternoon",
            "good evening",
            "good morning",
            "what's up",
            "whats up",
            "\u0434\u043e\u0431\u0440\u043e\u0435 \u0443\u0442\u0440\u043e",
            "\u0434\u043e\u0431\u0440\u044b\u0439 \u0434\u0435\u043d\u044c",
            "\u0434\u043e\u0431\u0440\u044b\u0439 \u0432\u0435\u0447\u0435\u0440",
            "\u0434\u043e\u0431\u0440\u043e\u0439 \u043d\u043e\u0447\u0438",
            "\u0434\u043e\u0431\u0440\u043e\u0433\u043e \u0434\u043d\u044f");

    private static final List<String> POLITE_PREFIXES = List.of(
            "please, ",
            "please ",
            "\u043f\u043e\u0436\u0430\u043b\u0443\u0439\u0441\u0442\u0430, ",
            "\u043f\u043e\u0436\u0430\u043b\u0443\u0439\u0441\u0442\u0430 ");

    /** Prefixes that themselves name the crew ("can you all ..."), so no separate address word follows. */
    private static final List<String> POLITE_CREW_PREFIXES = List.of("can you all ", "could you all ");

    private static final Set<String> QUESTION_OPENERS = Set.of(
            "why",
            "how",
            "what",
            "when",
            "where",
            "who",
            "which",
            "did",
            "do",
            "does",
            "are",
            "is",
            "can",
            "could",
            "should",
            "would",
            "will",
            "have",
            "has",
            "may",
            "shall",
            "\u043f\u043e\u0447\u0435\u043c\u0443",
            "\u043a\u0430\u043a",
            "\u0447\u0442\u043e",
            "\u043a\u043e\u0433\u0434\u0430",
            "\u0433\u0434\u0435",
            "\u043a\u0442\u043e",
            "\u0437\u0430\u0447\u0435\u043c",
            "\u0441\u043a\u043e\u043b\u044c\u043a\u043e",
            "\u0432\u044b",
            "\u0442\u044b",
            "\u0433\u043e\u0442\u043e\u0432\u044b",
            "\u0433\u043e\u0442\u043e\u0432\u0430",
            "\u0433\u043e\u0442\u043e\u0432",
            "\u043c\u043e\u0436\u0435\u0442\u0435",
            "\u0431\u0443\u0434\u0435\u0442\u0435",
            "\u0445\u043e\u0442\u0438\u0442\u0435",
            "\u0443\u043c\u0435\u0435\u0442\u0435",
            "\u043f\u043e\u043d\u0438\u043c\u0430\u0435\u0442\u0435",
            "\u0437\u043d\u0430\u0435\u0442\u0435",
            "\u0432\u0438\u0434\u0438\u0442\u0435",
            "\u0441\u043b\u044b\u0448\u0438\u0442\u0435",
            "\u043b\u0438");

    /** Phrases that clearly name more than one listener in a question or greeting. */
    private static final List<String> PLURAL_PHRASES = List.of(
            "all of you",
            "both of you",
            "the two of you",
            "you all",
            "you both",
            "you two",
            "you guys",
            "you lot",
            "each of you",
            "each one of you",
            "you each",
            "all of the crew",
            "all of the team",
            "everyone here",
            "\u0432\u044b \u0432\u0441\u0435",
            "\u0432\u044b \u043e\u0431\u0430",
            "\u0432\u044b \u043e\u0431\u0435",
            "\u0432\u044b \u0434\u0432\u043e\u0435",
            "\u0443 \u0432\u0441\u0435\u0445",
            "\u043a\u0430\u0436\u0434\u044b\u0439 \u0438\u0437 \u0432\u0430\u0441",
            "\u0432\u0441\u0435 \u0432\u043c\u0435\u0441\u0442\u0435");

    /** Whole words that name the crew in a question or at a vocative position. */
    private static final Set<String> PLURAL_WORDS = Set.of(
            "everyone",
            "everybody",
            "team",
            "crew",
            "guys",
            "both",
            "\u0440\u0435\u0431\u044f\u0442\u0430",
            "\u043a\u043e\u043c\u0430\u043d\u0434\u0430",
            "\u044d\u043a\u0438\u043f\u0430\u0436",
            "\u0434\u0435\u0432\u0447\u0430\u0442\u0430",
            "\u043d\u0430\u0440\u043e\u0434",
            "\u043e\u0431\u0430",
            "\u043e\u0431\u0435",
            "\u0432\u0441\u0435\u043c");

    /** Phrases that ask for one distinct answer from each member. */
    private static final List<String> EACH_PHRASES = List.of(
            "each of you",
            "each one of you",
            "you each",
            "each of the crew",
            "each of the team",
            "one by one",
            "in turn",
            "what does everyone think",
            "what do you all think",
            "what do you each think",
            "what do you two think",
            "what do you both think",
            "what does each",
            "what do each",
            "everyone's opinion",
            "everyones opinion",
            "share your opinions",
            "ask each",
            "\u043a\u0430\u0436\u0434\u044b\u0439 \u0438\u0437 \u0432\u0430\u0441",
            "\u0447\u0442\u043e \u0434\u0443\u043c\u0430\u0435\u0442 \u043a\u0430\u0436\u0434\u044b\u0439",
            "\u0447\u0442\u043e \u0432\u044b \u043a\u0430\u0436\u0434\u044b\u0439",
            "\u043a\u0430\u0436\u0434\u044b\u0439 \u0441\u043a\u0430\u0436\u0438",
            "\u043f\u043e \u043e\u0447\u0435\u0440\u0435\u0434\u0438",
            "\u0441\u043f\u0440\u043e\u0441\u0438 \u043a\u0430\u0436\u0434\u043e\u0433\u043e",
            "\u0447\u0442\u043e \u0434\u0443\u043c\u0430\u044e\u0442 \u0432\u0441\u0435");

    private static final Pattern EACH_RUSSIAN = Pattern.compile("(^|\\s)\u043a\u0430\u0436\u0434\\p{L}*(\\s|$)");
    private static final Pattern MENTION = Pattern.compile(
            "(^|[^\\p{L}\\p{N}_])@(everyone|all|team|crew|everybody|\u0432\u0441\u0435|\u0432\u0441\u0435\u043c|\u0440\u0435\u0431\u044f\u0442\u0430|\u043a\u043e\u043c\u0430\u043d\u0434\u0430)([^\\p{L}\\p{N}_]|$)");

    private TeamOrders() {}

    /**
     * The order a team utterance carries, or empty when the line is not a crew order.
     *
     * @param text the cleaned player line, with any typed prefix or leading companion name already removed
     */
    public static Optional<String> parse(String text) {
        CrewSpeech speech = classify(text);
        return speech.kind() == CrewSpeechKind.ORDER ? Optional.of(speech.content()) : Optional.empty();
    }

    /** Classifies a line addressed to the crew, distinguishing greetings and questions from executable orders. */
    public static CrewSpeech classify(String text) {
        if (text == null || text.isBlank()) {
            return CrewSpeech.NONE;
        }
        String raw = text.strip();
        if (MENTION.matcher(lower(raw)).find() || quotedCrewReference(raw)) {
            return new CrewSpeech(CrewSpeechKind.CLARIFY, raw);
        }
        String stripped = raw;
        boolean implicitCrew = false;
        String lowerRaw = lower(raw);
        for (String prefix : POLITE_CREW_PREFIXES) {
            if (lowerRaw.startsWith(prefix)) {
                stripped = raw.substring(prefix.length()).strip();
                implicitCrew = true;
                break;
            }
        }
        if (!implicitCrew) {
            for (String prefix : POLITE_PREFIXES) {
                if (lowerRaw.startsWith(prefix)) {
                    stripped = raw.substring(prefix.length()).strip();
                    break;
                }
            }
        }
        if (implicitCrew) {
            String rest = stripSeparators(stripped);
            return classifyAfterAddress(rest, raw);
        }
        int address = matchLength(stripped);
        if (address >= 0) {
            String rest = stripSeparators(stripped.substring(address));
            return classifyAfterAddress(rest, raw);
        }
        int greeting = greetingLength(raw);
        if (greeting > 0) {
            String rest = stripSeparators(raw.substring(greeting));
            if (rest.isEmpty()) {
                return CrewSpeech.NONE;
            }
            int trailing = matchLength(rest);
            if (trailing >= 0) {
                String after = stripSeparators(rest.substring(trailing));
                return classifyAfterAddress(after, raw);
            }
            if (isSingleGreetingCrewWord(rest)) {
                return new CrewSpeech(CrewSpeechKind.GREETING, raw);
            }
            if (hasEachMarker(rest)) {
                return new CrewSpeech(CrewSpeechKind.EACH_QUESTION, raw);
            }
            if (looksLikeQuestion(rest) && (hasPluralMarker(rest) || hasAmbiguousRussianYou(rest))) {
                return hasPluralMarker(rest)
                        ? new CrewSpeech(CrewSpeechKind.SHARED_QUESTION, raw)
                        : new CrewSpeech(CrewSpeechKind.CLARIFY, raw);
            }
            return CrewSpeech.NONE;
        }
        if (hasEachMarker(raw) && (looksLikeQuestion(raw) || hasPluralMarker(raw))) {
            return new CrewSpeech(CrewSpeechKind.EACH_QUESTION, raw);
        }
        if (looksLikeQuestion(raw)) {
            if (hasPluralMarker(raw)) {
                return new CrewSpeech(CrewSpeechKind.SHARED_QUESTION, raw);
            }
            if (hasAmbiguousRussianYou(raw)) {
                return new CrewSpeech(CrewSpeechKind.CLARIFY, raw);
            }
        }
        return CrewSpeech.NONE;
    }

    /** Whether a line opens by addressing the crew at all, with or without an order after it. */
    public static boolean isTeamAddress(String text) {
        CrewSpeechKind kind = classify(text).kind();
        return kind == CrewSpeechKind.ORDER
                || kind == CrewSpeechKind.GREETING
                || kind == CrewSpeechKind.SHARED_QUESTION
                || kind == CrewSpeechKind.EACH_QUESTION;
    }

    /** Whether the line reads as a question or a request for an answer. */
    public static boolean looksLikeQuestion(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String trimmed = text.strip();
        if (trimmed.endsWith("?") || trimmed.endsWith("\uff1f")) {
            return true;
        }
        List<String> words = words(trimmed);
        return !words.isEmpty() && QUESTION_OPENERS.contains(words.getFirst());
    }

    private static CrewSpeech classifyAfterAddress(String rest, String raw) {
        if (rest.isEmpty() || isGreetingOnly(rest)) {
            return new CrewSpeech(CrewSpeechKind.GREETING, raw);
        }
        if (hasEachMarker(rest)) {
            return new CrewSpeech(CrewSpeechKind.EACH_QUESTION, raw);
        }
        if (looksLikeQuestion(rest)) {
            return new CrewSpeech(CrewSpeechKind.SHARED_QUESTION, raw);
        }
        return new CrewSpeech(CrewSpeechKind.ORDER, rest);
    }

    /**
     * The length of the crew address that opens {@code text}, or -1 when none does.
     *
     * <p>One address can begin another \u2014 Russian for "all" opens "all together" \u2014 and a set has no order, so the
     * longest opening whole address wins. Taking the shorter one would pass the rest of the longer address through
     * as the order (" together go home"), which reads as work the crew was never given.
     */
    private static int matchLength(String text) {
        String lower = lower(text);
        int best = -1;
        for (String address : ADDRESSES) {
            if (address.length() <= best || !lower.startsWith(address)) {
                continue;
            }
            String rest = text.substring(address.length());
            // A longer word that merely starts with the address ("everyday", the Russian for "only") addresses
            // nobody; only the whole word, or punctuation right after it, does.
            if (rest.isEmpty() || startsWithSeparator(rest)) {
                best = address.length();
            }
        }
        return best;
    }

    private static String stripPolite(String text) {
        String lower = lower(text);
        for (String polite : POLITE_PREFIXES) {
            if (lower.startsWith(polite)) {
                return text.substring(polite.length()).strip();
            }
        }
        for (String polite : POLITE_CREW_PREFIXES) {
            if (lower.startsWith(polite)) {
                return text.substring(polite.length()).strip();
            }
        }
        return text;
    }

    private static int greetingLength(String text) {
        String lower = lower(text);
        for (String phrase : GREETING_PHRASES) {
            if (lower.startsWith(phrase)
                    && (lower.length() == phrase.length() || startsWithSeparator(text.substring(phrase.length())))) {
                return phrase.length();
            }
        }
        int end = wordEnd(text, 0);
        if (end > 0 && GREETING_WORDS.contains(lower.substring(0, end))) {
            return end;
        }
        return 0;
    }

    private static boolean isGreetingOnly(String text) {
        List<String> words = words(text);
        if (words.isEmpty()) {
            return false;
        }
        // A multi-word greeting phrase counts as one greeting.
        String lower = lower(text).replaceAll("[\\p{P}\\p{S}]+", " ").strip().replaceAll("\\s+", " ");
        for (String phrase : GREETING_PHRASES) {
            if (lower.equals(phrase)) {
                return true;
            }
        }
        for (String word : words) {
            if (!GREETING_WORDS.contains(word)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSingleGreetingCrewWord(String rest) {
        String lower = lower(rest).replaceAll("[\\p{P}\\p{S}]+", " ").strip().replaceAll("\\s+", " ");
        return GREETING_CREW_WORDS.contains(lower) || ADDRESSES.contains(lower);
    }

    private static boolean hasPluralMarker(String text) {
        String padded = paddedWords(text);
        for (String phrase : PLURAL_PHRASES) {
            if (padded.contains(" " + phrase + " ")) {
                return true;
            }
        }
        for (String word : words(text)) {
            if (PLURAL_WORDS.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasEachMarker(String text) {
        String padded = paddedWords(text);
        for (String phrase : EACH_PHRASES) {
            if (padded.contains(" " + phrase + " ")) {
                return true;
            }
        }
        return EACH_RUSSIAN.matcher(padded.strip()).find();
    }

    private static boolean hasAmbiguousRussianYou(String text) {
        for (String word : words(text)) {
            if (word.equals("\u0432\u044b")
                    || word.equals("\u0432\u0430\u0441")
                    || word.equals("\u0432\u0430\u043c")
                    || word.equals("\u0432\u0430\u0448")
                    || word.equals("\u0432\u0430\u0448\u0430")
                    || word.equals("\u0432\u0430\u0448\u0435")
                    || word.equals("\u0432\u0430\u0448\u0438")) {
                return true;
            }
        }
        return false;
    }

    private static boolean quotedCrewReference(String raw) {
        for (int i = 0; i < raw.length(); i++) {
            char open = raw.charAt(i);
            char close = switch (open) {
                case '"' -> '"';
                case '\'' -> '\'';
                case '\u00ab' -> '\u00bb';
                case '\u201c' -> '\u201d';
                default -> 0;
            };
            if (close == 0) {
                continue;
            }
            int end = raw.indexOf(close, i + 1);
            if (end < 0) {
                continue;
            }
            String inner = raw.substring(i + 1, end).strip();
            if (inner.isEmpty()) {
                continue;
            }
            String stripped = stripPolite(inner);
            if (matchLength(stripped) >= 0 || isSingleGreetingCrewWord(stripped) || hasPluralMarker(stripped)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> words(String text) {
        List<String> words = new ArrayList<>();
        if (text == null) {
            return words;
        }
        String lower = lower(text);
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '_') {
                current.append(c);
            } else if (!current.isEmpty()) {
                words.add(current.toString());
                current.setLength(0);
            }
        }
        if (!current.isEmpty()) {
            words.add(current.toString());
        }
        return words;
    }

    private static String paddedWords(String text) {
        List<String> words = words(text);
        return words.isEmpty() ? "" : " " + String.join(" ", words) + " ";
    }

    private static String lower(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT);
    }

    private static boolean startsWithSeparator(String text) {
        char first = text.charAt(0);
        return Character.isWhitespace(first)
                || first == ','
                || first == ':'
                || first == '!'
                || first == '-'
                || first == '?';
    }

    private static String stripSeparators(String text) {
        int start = 0;
        while (start < text.length()) {
            char c = text.charAt(start);
            if (!Character.isWhitespace(c) && ",:!-?".indexOf(c) < 0) {
                break;
            }
            start++;
        }
        return text.substring(start).strip();
    }

    private static int wordEnd(String text, int start) {
        int end = start;
        while (end < text.length()) {
            char c = text.charAt(end);
            if (!(Character.isLetterOrDigit(c) || c == '_' || c == '-')) {
                break;
            }
            end++;
        }
        return end;
    }
}
