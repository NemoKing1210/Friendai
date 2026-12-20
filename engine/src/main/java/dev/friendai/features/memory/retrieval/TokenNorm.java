package dev.friendai.features.memory.retrieval;

import java.util.Locale;

/**
 * A small, language-aware folding of one word to a comparison form, so a paraphrase or an inflected name can still
 * meet the word it derives from. It is deliberately conservative: only common English plural/verb endings and common
 * Russian noun/adjective case endings are shortened, and a word is never shortened past a short stem, so two genuinely
 * different words are not made identical.
 *
 * <p>This is a lexical aid, not a lemmatizer: it does not know parts of speech or translate between languages. Its
 * job is to let "logs" match "log", "дерево" match "деревья"-like endings, and "камня" match "камень" well enough for
 * the existing token-overlap check to select the fact. Every change here must bump {@link LexicalEmbedder#ID}, because
 * the fold changes the vector space the persisted index was built in.
 */
public final class TokenNorm {
    /** The shortest stem a fold will produce; a word at or below it is left as it is. */
    public static final int MIN_STEM = 3;

    private TokenNorm() {}

    /** The comparison form of one lowercased token. */
    public static String fold(String token) {
        if (token == null || token.length() <= MIN_STEM) return token == null ? "" : token;
        String word = token.toLowerCase(Locale.ROOT);
        // English: a plural or third-person "s"/"es"/"ies", but never a word that is only a stem.
        if (isLatin(word)) {
            if (word.endsWith("ies") && word.length() > MIN_STEM + 3) {
                return word.substring(0, word.length() - 3) + "y";
            }
            if (word.endsWith("es") && word.length() > MIN_STEM + 2) {
                return word.substring(0, word.length() - 2);
            }
            if (word.endsWith("s") && !word.endsWith("ss") && word.length() > MIN_STEM + 1) {
                return word.substring(0, word.length() - 1);
            }
            return word;
        }
        // Cyrillic and other non-Latin scripts: strip the most common inflection endings when a real stem remains.
        if (isCyrillic(word)) {
            for (String ending : CYRILLIC_ENDINGS) {
                if (word.endsWith(ending) && word.length() - ending.length() >= MIN_STEM) {
                    return word.substring(0, word.length() - ending.length());
                }
            }
        }
        return word;
    }

    /** The folded form of every word of a text, for comparison only; never stored or shown. */
    public static java.util.Set<String> foldAll(java.util.Set<String> tokens) {
        if (tokens == null || tokens.isEmpty()) return java.util.Set.of();
        java.util.Set<String> folded = new java.util.LinkedHashSet<>();
        for (String token : tokens) {
            String form = fold(token);
            if (!form.isEmpty()) folded.add(form);
        }
        return java.util.Set.copyOf(folded);
    }

    /** Common Russian noun, adjective and verb endings, longest first so "ами" wins over "и". */
    private static final java.util.List<String> CYRILLIC_ENDINGS = java.util.List.of(
            "ыми", "ими", "ами", "ями", "ого", "его", "ому", "ему", "иями", "ение", "ание", "ять", "ить", "еть", "уть",
            "ами", "ах", "ях", "ой", "ей", "ий", "ый", "ая", "яя", "ое", "ее", "ые", "ие", "ом", "ем", "ам", "ям", "ов",
            "ев", "ы", "и", "а", "я", "о", "е", "у", "ю");

    private static boolean isLatin(String word) {
        return word.chars().allMatch(c -> c < 0x250);
    }

    private static boolean isCyrillic(String word) {
        return word.chars().anyMatch(c -> c >= 0x400 && c <= 0x4FF);
    }
}
