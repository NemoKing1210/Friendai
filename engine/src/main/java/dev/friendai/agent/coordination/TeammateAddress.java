package dev.friendai.agent.coordination;

import java.util.Locale;

/**
 * Makes one direct teammate line name the companion it addresses. The addressee is the resolved roster identity,
 * never inferred from the wording; a line that already names that companion is left unchanged.
 */
public final class TeammateAddress {
    private TeammateAddress() {}

    /** {@code text} prefixed with {@code recipient}, unless it already names that recipient as a word. */
    public static String address(String text, String recipient) {
        String line = text == null ? "" : text.strip();
        String name = recipient == null ? "" : recipient.strip();
        if (name.isEmpty() || line.isEmpty() || names(line, name)) {
            return line;
        }
        return name + ", " + line;
    }

    /** Whether {@code text} already contains {@code name} as a whole word, ignoring case. */
    public static boolean names(String text, String name) {
        if (text == null || name == null || name.isBlank()) {
            return false;
        }
        String haystack = text.toLowerCase(Locale.ROOT);
        String needle = name.strip().toLowerCase(Locale.ROOT);
        int from = 0;
        while (true) {
            int at = haystack.indexOf(needle, from);
            if (at < 0) {
                return false;
            }
            int end = at + needle.length();
            boolean startsWord = at == 0 || !Character.isLetterOrDigit(haystack.codePointBefore(at));
            boolean endsWord = end == haystack.length() || !Character.isLetterOrDigit(haystack.codePointAt(end));
            if (startsWord && endsWord) {
                return true;
            }
            from = at + 1;
        }
    }
}
