package dev.friendai.agent.coordination;

/** Shared character-count rules for short teammate messages and assignment notes. */
public final class TeammateText {
    private TeammateText() {}

    /** Count Unicode code points, so multilingual text and emoji keep the same bound as plain ASCII. */
    public static int length(String text) {
        return text == null ? 0 : text.codePointCount(0, text.length());
    }

    /** Clips to at most {@code maxCodePoints} code points without splitting a surrogate pair. */
    public static String clip(String text, int maxCodePoints) {
        if (text == null || maxCodePoints <= 0) return "";
        if (length(text) <= maxCodePoints) return text;
        int end = text.offsetByCodePoints(0, maxCodePoints);
        return text.substring(0, end);
    }
}
