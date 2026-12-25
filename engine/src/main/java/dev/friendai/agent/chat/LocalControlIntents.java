package dev.friendai.agent.chat;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Narrow opt-in allowlist of immediate local control intents: stop, follow, stay, come, sleep and a where/status
 * query. Only a single short addressed phrase with no negation or extra clause matches; open dialogue, questions
 * about another companion and multi-clause lines return empty so they reach the model exactly as before.
 */
public final class LocalControlIntents {
    public enum Intent {
        STOP,
        FOLLOW,
        STAY,
        COME,
        SLEEP,
        WHERE,
        CAPABILITIES,
        STATUS,
        GOING
    }

    private static final Set<String> NEGATIONS =
            Set.of("don't", "do not", "not", "never", "no", "не", "не надо", "перестань");

    private static final Set<String> STOP = Set.of("stop", "stop now", "halt", "стоп", "стой", "остановись", "хватит");
    private static final Set<String> FOLLOW =
            Set.of("follow", "follow me", "follow me please", "иди за мной", "следуй за мной", "пойдем", "пошли");
    private static final Set<String> STAY =
            Set.of("stay", "stay here", "wait", "wait here", "стой тут", "оставайся", "жди", "жди здесь");
    private static final Set<String> COME = Set.of("come", "come here", "come to me", "подойди", "иди сюда", "ко мне");
    private static final Set<String> SLEEP =
            Set.of("sleep", "go to sleep", "sleep now", "спи", "иди спать", "ложись спать");
    private static final Set<String> WHERE =
            Set.of("where are you", "where are you?", "where r u", "where", "где ты", "ты где");
    private static final Set<String> CAPABILITIES = Set.of(
            "what can you do",
            "what are your abilities",
            "what are your skills",
            "what can you help with",
            "how can you help",
            "help",
            "что ты умеешь",
            "чем можешь помочь",
            "чем ты можешь помочь",
            "что можешь делать");
    private static final Set<String> STATUS = Set.of(
            "what are you doing",
            "what is your status",
            "status",
            "are you busy",
            "what are you up to",
            "чем ты занят",
            "что ты делаешь",
            "что делаешь");
    private static final Set<String> GOING = Set.of(
            "where are you going",
            "where are you headed",
            "where are you going now",
            "куда ты идешь",
            "куда ты идёшь",
            "куда идешь",
            "куда идёшь");
    private static final Set<String> OTHER_SUBJECTS = Set.of("him", "her", "them", "it", "его", "её", "ее", "их");

    private LocalControlIntents() {}

    /** Parses one addressed short control phrase; empty for anything ambiguous, negated or multi-clause. */
    public static Optional<Intent> parse(String text, String companionName, String prefix) {
        if (text == null) return Optional.empty();
        String raw = text.strip();
        if (raw.isEmpty() || raw.length() > 64) return Optional.empty();
        if (raw.contains("\n") || raw.contains(";")) return Optional.empty();
        if (raw.contains("\"") || raw.contains("\u201c") || raw.contains("\u201d")) return Optional.empty();
        if (raw.toLowerCase(Locale.ROOT).contains(" and ")
                || raw.toLowerCase(Locale.ROOT).contains(" но ")) {
            return Optional.empty();
        }
        if (prefix != null && !prefix.isEmpty() && raw.startsWith(prefix)) {
            raw = raw.substring(prefix.length()).stripLeading();
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        if (companionName != null && !companionName.isBlank()) {
            String name = companionName.toLowerCase(Locale.ROOT);
            if (lower.startsWith(name)) {
                lower = lower.substring(name.length()).stripLeading();
                while (lower.startsWith(",") || lower.startsWith(":") || lower.startsWith("-")) {
                    lower = lower.substring(1).stripLeading();
                }
            } else if (lower.endsWith(" " + name)) {
                lower = lower.substring(0, lower.length() - name.length()).strip();
            }
        }
        lower = lower.strip();
        if (lower.chars().filter(c -> c == '?').count() > 1) return Optional.empty();
        boolean question = lower.endsWith("?");
        if (lower.contains("?") && !question) return Optional.empty();
        if (question) lower = lower.substring(0, lower.length() - 1).strip();
        lower = trimTrailingPunctuation(lower);
        if (lower.contains(",")) return Optional.empty();
        if (lower.isEmpty() || lower.split("\\s+").length > 5) return Optional.empty();
        for (String negation : NEGATIONS) {
            if (lower.equals(negation) || lower.startsWith(negation + " ")) return Optional.empty();
        }
        java.util.List<String> words = java.util.List.of(lower.split("\\s+"));
        for (String other : OTHER_SUBJECTS) {
            if (words.contains(other)) return Optional.empty();
        }
        if (CAPABILITIES.contains(lower)) return Optional.of(Intent.CAPABILITIES);
        if (STATUS.contains(lower)) return Optional.of(Intent.STATUS);
        if (GOING.contains(lower)) return Optional.of(Intent.GOING);
        if (!question) {
            if (STOP.contains(lower)) return Optional.of(Intent.STOP);
            if (FOLLOW.contains(lower)) return Optional.of(Intent.FOLLOW);
            if (STAY.contains(lower)) return Optional.of(Intent.STAY);
            if (COME.contains(lower)) return Optional.of(Intent.COME);
            if (SLEEP.contains(lower)) return Optional.of(Intent.SLEEP);
            if (WHERE.contains(lower)) return Optional.of(Intent.WHERE);
        }
        return Optional.empty();
    }

    private static String trimTrailingPunctuation(String text) {
        int end = text.length();
        while (end > 0) {
            char c = text.charAt(end - 1);
            if (c == '.' || c == '!' || c == '?' || Character.isWhitespace(c)) end--;
            else break;
        }
        return text.substring(0, end).strip();
    }

    /** Closed allowlist for documentation and tests. */
    public static List<Intent> intents() {
        return List.of(Intent.values());
    }
}
