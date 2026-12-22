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

    /**
     * Fits a message into {@code maxCodePoints} by ending it at the last sentence or word boundary that fits,
     * falling back to {@link #clip} when there is no usable boundary. Text already within the limit is returned
     * unchanged.
     */
    public static String fit(String text, int maxCodePoints) {
        if (text == null || maxCodePoints <= 0) return "";
        if (length(text) <= maxCodePoints) return text;
        String head = clip(text, maxCodePoints);
        int sentence = lastBoundary(head, true);
        if (sentence >= Math.max(0, maxCodePoints / 3)) {
            return head.substring(0, sentence).strip();
        }
        int word = lastBoundary(head, false);
        if (word >= Math.max(0, maxCodePoints / 3)) {
            return head.substring(0, word).strip();
        }
        return head;
    }

    private static int lastBoundary(String head, boolean sentence) {
        int end = head.length();
        for (int i = end - 1; i > 0; i--) {
            char ch = head.charAt(i);
            if (sentence) {
                if ((ch == '.' || ch == '!' || ch == '?' || ch == '…')
                        && i + 1 < end
                        && Character.isWhitespace(head.charAt(i + 1))) {
                    return i + 1;
                }
            } else if (Character.isWhitespace(ch)) {
                return i;
            }
        }
        return -1;
    }
}
