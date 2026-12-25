package dev.friendai.agent.turn;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;

/**
 * Small, bounded reading of an order and a short correction to one of its parameters. It keeps the target,
 * location, restrictions and remaining wording of the original order and changes only an explicit count or scale
 * change, so "put a chest by the furnace, without moving my logs" followed by "make it double" still names the same
 * chest and place with count 2.
 */
public final class OrderCorrection {
    public record Fields(String target, int count, String location, Set<String> restrictions) {
        public Fields {
            target = target == null ? "" : target.strip();
            location = location == null ? "" : location.strip();
            restrictions = restrictions == null ? Set.of() : Set.copyOf(restrictions);
        }
    }

    private static final Set<String> VERBS = Set.of(
            "put", "place", "build", "make", "craft", "get", "bring", "fetch", "deliver", "give", "stock", "store",
            "light", "mine", "gather", "collect", "clear", "plant", "harvest", "smelt", "cook", "take", "move");
    private static final Set<String> ARTICLES = Set.of("a", "an", "the", "some", "another");
    private static final Set<String> LOCATION_WORDS =
            Set.of("by", "at", "near", "in", "on", "under", "behind", "beside", "inside", "outside", "next");
    private static final Set<String> RESTRICTION_WORDS = Set.of("without", "only", "using", "except");
    private static final Map<String, Integer> NUMBERS = Map.ofEntries(
            Map.entry("one", 1),
            Map.entry("two", 2),
            Map.entry("three", 3),
            Map.entry("four", 4),
            Map.entry("five", 5),
            Map.entry("six", 6),
            Map.entry("seven", 7),
            Map.entry("eight", 8),
            Map.entry("nine", 9),
            Map.entry("ten", 10),
            Map.entry("eleven", 11),
            Map.entry("twelve", 12),
            Map.entry("twenty", 20),
            Map.entry("thirty", 30),
            Map.entry("sixty", 60));

    private OrderCorrection() {}

    /** Whether a short line is a correction to an earlier order rather than a new order or a clarification answer. */
    public static boolean isCorrection(String text) {
        if (text == null) return false;
        String lower = text.strip().toLowerCase(Locale.ROOT);
        if (lower.isEmpty() || lower.endsWith("?") || lower.length() > 120) return false;
        if (lower.startsWith("no ") || lower.startsWith("no,")) return true;
        for (String prefix : List.of(
                "make it ",
                "make them ",
                "make that ",
                "make this ",
                "double ",
                "triple ",
                "halve ",
                "half ",
                "change ",
                "set ",
                "actually",
                "instead ",
                "only change ")) {
            if (lower.startsWith(prefix)) return true;
        }
        return lower.contains(" instead");
    }

    public static Fields fields(String order) {
        String text = order == null ? "" : order.strip();
        String lower = text.toLowerCase(Locale.ROOT);
        OptionalInt annotatedCount = OptionalInt.empty();
        int correctionAt = lower.indexOf(" (correction: ");
        if (correctionAt > 0) {
            String annotation = lower.substring(correctionAt);
            java.util.regex.Matcher count =
                    java.util.regex.Pattern.compile("; count (\\d{1,3})\\)").matcher(annotation);
            if (count.find()) {
                annotatedCount = OptionalInt.of(Integer.parseInt(count.group(1)));
            }
            text = text.substring(0, correctionAt).strip();
            lower = text.toLowerCase(Locale.ROOT);
        }
        List<String> words = List.of(lower.split("[^a-z0-9_]+"));
        int index = 0;
        while (index < words.size()
                && (words.get(index).isEmpty()
                        || VERBS.contains(words.get(index))
                        || ARTICLES.contains(words.get(index))
                        || NUMBERS.containsKey(words.get(index))
                        || words.get(index).matches("\\d+"))) {
            index++;
        }
        StringBuilder target = new StringBuilder();
        while (index < words.size()) {
            String word = words.get(index);
            if (word.isEmpty()) {
                index++;
                continue;
            }
            if (LOCATION_WORDS.contains(word) || RESTRICTION_WORDS.contains(word)) break;
            if (word.equals("next")
                    && index + 1 < words.size()
                    && words.get(index + 1).equals("to")) break;
            if (!target.isEmpty()) target.append(' ');
            target.append(word);
            index++;
        }
        String location = "";
        String restrictions = "";
        for (int i = 0; i < words.size(); i++) {
            String word = words.get(i);
            if (location.isEmpty() && LOCATION_WORDS.contains(word)) {
                int end = i;
                while (end < words.size() && !RESTRICTION_WORDS.contains(words.get(end))) end++;
                location = String.join(" ", words.subList(i, end)).strip();
                i = end - 1;
                continue;
            }
            if (restrictions.isEmpty() && RESTRICTION_WORDS.contains(word)) {
                restrictions = String.join(" ", words.subList(i, words.size())).strip();
                break;
            }
        }
        int count = explicitCount(lower).orElse(1);
        if (annotatedCount.isPresent()) count = annotatedCount.getAsInt();
        Set<String> kept = new LinkedHashSet<>();
        if (!restrictions.isBlank()) kept.add(restrictions);
        return new Fields(target.toString(), count, location, kept);
    }

    /**
     * Combines the previous order with a short correction. The previous wording stays intact so any detail the simple
     * parser does not understand is preserved for the planner; an explicit count or scale change is also appended.
     */
    public static String merge(String previousOrder, String correction) {
        String previous = previousOrder == null ? "" : previousOrder.strip();
        String change = correction == null ? "" : correction.strip();
        if (previous.isEmpty()) return change;
        Fields before = fields(previous);
        int count = changedCount(before.count(), change);
        StringBuilder out = new StringBuilder(previous).append(" (correction: ").append(change);
        if (count != before.count()) {
            out.append("; count ").append(count);
        }
        return out.append(')').toString();
    }

    private static int changedCount(int previous, String correction) {
        String lower = correction == null ? "" : correction.toLowerCase(Locale.ROOT);
        if (lower.contains("double") || lower.contains("twice")) return Math.max(1, previous * 2);
        if (lower.contains("triple") || lower.contains("thrice")) return Math.max(1, previous * 3);
        if (lower.contains("half") || lower.contains("halve")) return Math.max(1, previous / 2);
        return explicitCount(lower).orElse(previous);
    }

    private static OptionalInt explicitCount(String lower) {
        if (lower.contains("stack")) return OptionalInt.of(64);
        for (String word : lower.split("[^a-z0-9_]+")) {
            if (word.matches("\\d{1,3}")) {
                try {
                    int value = Integer.parseInt(word);
                    if (value > 0) return OptionalInt.of(value);
                } catch (NumberFormatException ignored) {
                    // fall through to words
                }
            }
            Integer value = NUMBERS.get(word);
            if (value != null) return OptionalInt.of(value);
        }
        return OptionalInt.empty();
    }
}
