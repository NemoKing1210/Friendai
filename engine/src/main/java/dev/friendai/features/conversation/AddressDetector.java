package dev.friendai.features.conversation;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Decides whether a chat message is addressed to the companion and extracts what it said. */
public record AddressDetector(String name, String prefix, boolean respondToName, boolean listenAll) {
    private static final String WORD_CHARS = "[\\p{L}\\p{N}_]";
    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final Set<String> VOCATIVES = Set.of("hey", "hi", "ok", "okay", "эй", "окей", "привет");

    /** Finds the longest complete leading name, with an optional "hey" or equivalent before it. */
    public static String leadingName(String message, Iterable<String> names) {
        String text = message == null ? "" : message.strip();
        int start = skipSeparators(text, 0);
        int afterGreeting = afterGreeting(text, start);
        String direct = "";
        String greeted = "";
        for (String name : names) {
            if (name.length() > direct.length() && matchesName(text, start, name)) direct = name;
            if (afterGreeting != start && name.length() > greeted.length() && matchesName(text, afterGreeting, name)) {
                greeted = name;
            }
        }
        return !greeted.isEmpty() && afterGreeting + greeted.length() > start + direct.length() ? greeted : direct;
    }

    public static String stripLeadingName(String name, String message) {
        if (name == null || name.isBlank() || message == null) return message;
        String text = message.strip();
        int start = skipSeparators(text, 0);
        if (!matchesName(text, start, name)) start = afterGreeting(text, start);
        if (!matchesName(text, start, name)) return message;
        String rest = text.substring(skipSeparators(text, start + name.length()));
        return rest.isEmpty() ? message : rest;
    }

    private static boolean matchesName(String text, int start, String name) {
        int end = start + name.length();
        return text.regionMatches(true, start, name, 0, name.length())
                && (end == text.length() || !nameCharacter(text.codePointAt(end)));
    }

    private static int afterGreeting(String text, int start) {
        int end = start;
        while (end < text.length() && nameCharacter(text.codePointAt(end))) {
            end += Character.charCount(text.codePointAt(end));
        }
        return VOCATIVES.contains(text.substring(start, end).toLowerCase(Locale.ROOT))
                ? skipSeparators(text, end)
                : start;
    }

    private static boolean nameCharacter(int character) {
        return Character.isLetterOrDigit(character) || character == '_' || character == '-';
    }

    private static int skipSeparators(String text, int position) {
        while (position < text.length()) {
            char character = text.charAt(position);
            if (!Character.isWhitespace(character) && ",:!".indexOf(character) < 0) break;
            position++;
        }
        return position;
    }

    /** @return the text for the brain, or empty if the message is not for the companion */
    public Optional<String> match(String message) {
        String msg = message.strip();
        Pattern leadingName = Pattern.compile("^" + Pattern.quote(name) + "(?!" + WORD_CHARS + ")[,:!]?\\s*", FLAGS);

        if (prefix != null && !prefix.isEmpty() && msg.startsWith(prefix)) {
            String rest = msg.substring(prefix.length()).stripLeading();
            rest = leadingName.matcher(rest).replaceFirst("");
            return Optional.of(rest.isBlank() ? message : rest.strip());
        }
        if (respondToName) {
            Pattern anywhere =
                    Pattern.compile("(?<!" + WORD_CHARS + ")" + Pattern.quote(name) + "(?!" + WORD_CHARS + ")", FLAGS);
            Matcher m = anywhere.matcher(msg);
            if (m.find()) {
                if (m.start() == 0) {
                    String rest = leadingName.matcher(msg).replaceFirst("");
                    return Optional.of(rest.isBlank() ? message : rest.strip());
                }
                return Optional.of(message);
            }
        }
        return listenAll ? Optional.of(message) : Optional.empty();
    }
}
