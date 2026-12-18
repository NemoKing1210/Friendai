package dev.friendai.agent.coordination;

import java.text.Normalizer;
import java.util.Locale;

/**
 * Makes one direct teammate line name the companion it addresses. The addressee is the resolved roster identity,
 * never inferred from the wording; a line that already names that companion is left unchanged.
 *
 * <p>A leading address in another script is compared with the same conservative canonical key as the roster name,
 * so a genuine opening transliteration ("Таррагон, ..." for Tarragon) is normalized to the authoritative name once
 * instead of being prefixed again. The key uses fixed letter transliterations, not fuzzy matching, so similar but
 * distinct names are never treated as the same recipient.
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
        int tokenEnd = leadingTokenEnd(line);
        if (tokenEnd > 0) {
            String token = line.substring(0, tokenEnd);
            String key = canonicalKey(token);
            if (!key.isEmpty() && key.equals(canonicalKey(name))) {
                return name + line.substring(tokenEnd);
            }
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

    private static int leadingTokenEnd(String line) {
        int index = 0;
        while (index < line.length()) {
            int cp = line.codePointAt(index);
            if (!Character.isLetterOrDigit(cp) && cp != '\'' && cp != '\u2019' && cp != '-') break;
            index += Character.charCount(cp);
        }
        if (index == 0) return 0;
        // A leading address is either the whole line or followed by a separator/whitespace, never a hyphenated word
        // whose next character continues the word; the loop already stopped only at non-name characters.
        return index;
    }

    /** A deterministic Latin skeleton shared by literal and commonly transliterated names in either script. */
    static String canonicalKey(String raw) {
        if (raw == null) return "";
        String text = Normalizer.normalize(raw, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT);
        StringBuilder key = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 'a' && c <= 'z') {
                key.append(c);
            } else if (c >= '\u0430' && c <= '\u044f'
                    || c == '\u0451'
                    || c == '\u0456'
                    || c == '\u0457'
                    || c == '\u0454'
                    || c == '\u0491') {
                key.append(cyrillic(c));
            } else if (Character.isLetterOrDigit(c)) {
                // Unknown scripts cannot be compared conservatively with a Latin/cyrillic roster name.
                return "";
            }
        }
        String normalized = key.toString()
                .replace("kh", "h")
                .replace("ph", "f")
                .replace("ck", "k")
                .replace("w", "u")
                .replace("ou", "u")
                .replace("ts", "c");
        return normalized;
    }

    private static String cyrillic(char c) {
        return switch (c) {
            case '\u0430' -> "a";
            case '\u0431' -> "b";
            case '\u0432' -> "v";
            case '\u0433', '\u0491' -> "g";
            case '\u0434' -> "d";
            case '\u0435', '\u0451', '\u0454' -> "e";
            case '\u0436' -> "zh";
            case '\u0437' -> "z";
            case '\u0438', '\u0456', '\u0457' -> "i";
            case '\u0439' -> "i";
            case '\u043a' -> "k";
            case '\u043b' -> "l";
            case '\u043c' -> "m";
            case '\u043d' -> "n";
            case '\u043e' -> "o";
            case '\u043f' -> "p";
            case '\u0440' -> "r";
            case '\u0441' -> "s";
            case '\u0442' -> "t";
            case '\u0443' -> "u";
            case '\u0444' -> "f";
            case '\u0445' -> "kh";
            case '\u0446' -> "ts";
            case '\u0447' -> "ch";
            case '\u0448' -> "sh";
            case '\u0449' -> "sh";
            case '\u044a', '\u044c' -> "";
            case '\u044b' -> "i";
            case '\u044d' -> "e";
            case '\u044e' -> "u";
            case '\u044f' -> "a";
            default -> "";
        };
    }
}
