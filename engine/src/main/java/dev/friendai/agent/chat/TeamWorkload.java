package dev.friendai.agent.chat;

import dev.friendai.agent.coordination.TeamAssignment;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Recognizes the workload a crew order names, so a multi-body order can be divided without a model.
 *
 * <p>Only tree felling is divisible today. The grammar is deliberately small: a tree noun plus a gathering verb, and
 * a question is never an order. Anything else stays {@link TeamAssignment.Workload#UNSUPPORTED} and keeps the typed
 * refusal, so a crew order the build cannot divide starts nothing.
 *
 * <p>Russian stems are written plainly; this class is pure and the repository's English-only rule applies to code and
 * comments, not to the vocabularies a player-facing grammar must carry.
 */
public final class TeamWorkload {
    private static final Set<String> TREE_WORDS = Set.of(
            "tree", "trees", "wood", "woods", "log", "logs", "timber", "trunk", "trunks", "лес", "леса", "лесу",
            "лесов", "лесах", "лесом");

    private static final List<String> TREE_STEMS = List.of("дерев", "дров", "брев", "брёв");

    private static final Set<String> GATHER_WORDS =
            Set.of("gather", "collect", "chop", "fell", "cut", "get", "bring", "take", "harvest");

    private static final List<String> GATHER_STEMS =
            List.of("собер", "собир", "наруб", "сруб", "руб", "заготов", "добуд", "принес", "накос", "спили");

    private static final Set<String> QUESTION_WORDS = Set.of(
            "why", "how", "what", "when", "where", "who", "which", "did", "do", "does", "are", "is", "can", "could",
            "should", "would", "почему", "как", "что", "когда", "где", "кто", "зачем", "сколько");

    private TeamWorkload() {}

    /** The divisible workload an order names, or {@link TeamAssignment.Workload#UNSUPPORTED}. */
    public static TeamAssignment.Workload classify(String order) {
        List<String> words = tokenize(order);
        if (words.isEmpty() || QUESTION_WORDS.contains(words.getFirst())) {
            return TeamAssignment.Workload.UNSUPPORTED;
        }
        boolean tree = words.stream().anyMatch(TeamWorkload::namesTree);
        boolean gather = words.stream().anyMatch(TeamWorkload::namesGathering);
        return tree && gather ? TeamAssignment.Workload.TREE_FELLING : TeamAssignment.Workload.UNSUPPORTED;
    }

    private static boolean namesTree(String word) {
        return TREE_WORDS.contains(word) || TREE_STEMS.stream().anyMatch(word::startsWith);
    }

    private static boolean namesGathering(String word) {
        return GATHER_WORDS.contains(word) || GATHER_STEMS.stream().anyMatch(word::startsWith);
    }

    /** Lower-case words, with every non-letter and non-digit turned into a separator. */
    private static List<String> tokenize(String order) {
        if (order == null) {
            return List.of();
        }
        String text = order.toLowerCase(Locale.ROOT);
        List<String> words = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isLetterOrDigit(c)) {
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
}
