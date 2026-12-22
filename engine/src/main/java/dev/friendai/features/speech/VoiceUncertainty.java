package dev.friendai.features.speech;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Resolves a spoken order against the item names the world actually has, so a recognizer's near-miss never becomes the
 * wrong expensive action. Given the words of a transcript and the set of item ids in the registry, a word that is a
 * close match to two or more different items is ambiguous: the companion should ask which one instead of picking. A
 * word that matches exactly one item, or none, is not this helper's business — the normal order path decides.
 *
 * <p>Pure: the caller passes the registry keys in, so no Minecraft types and no world access are needed, and a unit
 * test pins the rule directly. Edit distance is bounded to one insertion, deletion or substitution, which is what a
 * recognizer's single-letter slip looks like and keeps a real word from matching an unrelated one.
 */
public final class VoiceUncertainty {
    /** Longest a word may be for a one-edit near-miss to still read as the other word; longer words need an exact hit. */
    private static final int MAX_FUZZY_WORD = 24;

    private VoiceUncertainty() {}

    /** One ambiguous word and the item ids it could mean. */
    public record Ambiguity(String word, List<String> candidates) {
        public Ambiguity {
            word = word == null ? "" : word;
            candidates = candidates == null ? List.of() : List.copyOf(candidates);
        }
    }

    /**
     * The first ambiguous item word in the transcript, or empty when every item-like word matches at most one item. The
     * candidates are the registry ids whose last path segment (with underscores and hyphens turned to spaces) is within
     * one edit of the word. A word that names exactly one item is not ambiguous and is returned as no result.
     */
    public static java.util.Optional<Ambiguity> ambiguousItem(String transcript, Set<String> itemIds) {
        if (transcript == null || transcript.isBlank() || itemIds == null || itemIds.isEmpty()) {
            return java.util.Optional.empty();
        }
        for (String word : words(transcript)) {
            if (word.length() < 2 || word.length() > MAX_FUZZY_WORD) continue;
            Set<String> matches = new LinkedHashSet<>();
            for (String id : itemIds) {
                // A spoken word matches an item when it equals or is one slip from one of the item's own name tokens:
                // "iron" belongs to iron_ore and iron_ingot, "irn" is one deletion from it, and matching a whole
                // multi-word name against a single spoken word would never succeed.
                if (nameTokens(id).stream().anyMatch(token -> token.equals(word) || oneEdit(token, word))) {
                    matches.add(id);
                }
            }
            if (matches.size() > 1) {
                return java.util.Optional.of(new Ambiguity(word, new ArrayList<>(matches)));
            }
        }
        return java.util.Optional.empty();
    }

    /**
     * The bounded set of counts a spoken number could mean, or empty when the word is not a count or is unambiguous.
     * Recognisers routinely confuse counts that differ by one digit ("20" and "22", "100" and "10"); a quantity that
     * could be either must be asked about before an expensive order spends that many items.
     */
    public static java.util.Optional<Ambiguity> ambiguousCount(String transcript) {
        if (transcript == null || transcript.isBlank()) return java.util.Optional.empty();
        for (String word : words(transcript)) {
            String digits = digitsOf(word);
            if (digits.isEmpty() || digits.length() > MAX_COUNT_DIGITS) continue;
            int value = Integer.parseInt(digits);
            java.util.List<String> near = new java.util.ArrayList<>();
            // Only a real confusable pair counts: the digits must be one transcription slip from each other, so a
            // number is not "ambiguous" merely because some unrelated value happens to sit nearby.
            for (int offset : new int[] {-1, 1, -10, 10, -100, 100}) {
                int candidate = value + offset;
                if (candidate > 0 && oneEdit(digits, Integer.toString(candidate)))
                    near.add(Integer.toString(candidate));
            }
            if (!near.isEmpty()) {
                java.util.List<String> options = new java.util.ArrayList<>();
                options.add(digits);
                options.addAll(near);
                return java.util.Optional.of(new Ambiguity(word, options));
            }
        }
        return java.util.Optional.empty();
    }

    /** Small English number words a recogniser returns as words rather than digits. */
    private static final java.util.Map<String, Integer> NUMBER_WORDS = java.util.Map.ofEntries(
            java.util.Map.entry("one", 1),
            java.util.Map.entry("two", 2),
            java.util.Map.entry("three", 3),
            java.util.Map.entry("four", 4),
            java.util.Map.entry("five", 5),
            java.util.Map.entry("six", 6),
            java.util.Map.entry("seven", 7),
            java.util.Map.entry("eight", 8),
            java.util.Map.entry("nine", 9),
            java.util.Map.entry("ten", 10),
            java.util.Map.entry("eleven", 11),
            java.util.Map.entry("twelve", 12),
            java.util.Map.entry("fifteen", 15),
            java.util.Map.entry("twenty", 20),
            java.util.Map.entry("thirty", 30),
            java.util.Map.entry("forty", 40),
            java.util.Map.entry("fifty", 50),
            java.util.Map.entry("sixty", 60));

    /** The digits of a numeric token or a small number word, or an empty string when the word is not a number. */
    private static String digitsOf(String word) {
        if (word.isEmpty()) return "";
        if (word.chars().allMatch(Character::isDigit)) return word;
        Integer value = NUMBER_WORDS.get(word);
        return value == null ? "" : Integer.toString(value);
    }

    private static final int MAX_COUNT_DIGITS = 3;

    /** The significant tokens of an item's short name, e.g. {@code ["iron", "ore"]} for {@code minecraft:iron_ore}. */
    private static List<String> nameTokens(String id) {
        List<String> tokens = new ArrayList<>();
        for (String token : itemName(id).split(" ")) {
            if (!token.isBlank()) tokens.add(token);
        }
        return tokens;
    }

    /** The clarification question for an ambiguity, in the speaker's own words: two short options and a way out. */
    /**
     * The companion names a spoken line could mean when its opening word is one slip from two of them: "Ad" may be
     * Ada or Adam. A name that is exactly one companion is not ambiguous, and a line that names no companion at all
     * returns empty, so clearance is never guessed for a consequential order.
     */
    public static java.util.Optional<Ambiguity> ambiguousCompanion(String transcript, Set<String> names) {
        if (transcript == null || transcript.isBlank() || names == null || names.size() < 2) {
            return java.util.Optional.empty();
        }
        java.util.List<String> spoken = words(transcript);
        if (spoken.isEmpty()) return java.util.Optional.empty();
        String first = spoken.getFirst();
        if (first.length() < 2) return java.util.Optional.empty();
        Set<String> exact = new LinkedHashSet<>();
        Set<String> near = new LinkedHashSet<>();
        for (String name : names) {
            if (name == null || name.isBlank()) continue;
            String clean = name.strip();
            if (clean.equalsIgnoreCase(first)) exact.add(clean);
            else if (clean.length() <= MAX_FUZZY_WORD && oneEdit(clean.toLowerCase(java.util.Locale.ROOT), first))
                near.add(clean);
        }
        // An exact name wins: a misheard prefix never overrides what the speaker clearly said.
        if (exact.size() == 1) return java.util.Optional.empty();
        if (exact.size() > 1) {
            return java.util.Optional.of(new Ambiguity(first, new java.util.ArrayList<>(exact)));
        }
        if (near.size() > 1) {
            return java.util.Optional.of(new Ambiguity(first, new java.util.ArrayList<>(near)));
        }
        return java.util.Optional.empty();
    }

    public static String question(Ambiguity ambiguity) {
        List<String> names =
                ambiguity.candidates().stream().map(VoiceUncertainty::itemName).toList();
        String joined = String.join(" or ", names.subList(0, Math.min(2, names.size())));
        return "did you mean " + joined + "? say it again or type it";
    }

    /** The item's short name: its path with underscores and hyphens read as spaces. */
    static String itemName(String id) {
        if (id == null || id.isBlank()) return "";
        String path = id.indexOf(':') >= 0 ? id.substring(id.indexOf(':') + 1) : id;
        return path.replace('_', ' ').replace('-', ' ').trim().toLowerCase(Locale.ROOT);
    }

    private static List<String> words(String transcript) {
        List<String> out = new ArrayList<>();
        for (String part : transcript.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (!part.isBlank()) out.add(part);
        }
        return out;
    }

    /** True when the two words differ by at most one insertion, deletion or substitution. */
    static boolean oneEdit(String a, String b) {
        if (a.equals(b)) return true;
        int la = a.length(), lb = b.length();
        if (Math.abs(la - lb) > 1) return false;
        int i = 0, j = 0, edits = 0;
        while (i < la && j < lb) {
            if (a.charAt(i) == b.charAt(j)) {
                i++;
                j++;
                continue;
            }
            if (++edits > 1) return false;
            if (la > lb) i++;
            else if (lb > la) j++;
            else {
                i++;
                j++;
            }
        }
        return edits + (la - i) + (lb - j) <= 1;
    }
}
