package dev.friendai.agent.chat;

import dev.friendai.agent.coordination.TeamAssignment;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Recognizes the workload a crew order names, so a multi-body order can be divided without a model.
 *
 * <p>Two workloads divide today: tree felling and mining one named block type into exact single-block targets. The
 * grammar is deliberately small: a workload noun plus a gathering or mining verb, an optional number of targets, and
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

    private static final Set<String> GATHER_WORDS = Set.of(
            "gather",
            "collect",
            "chop",
            "fell",
            "cut",
            "get",
            "bring",
            "take",
            "harvest",
            "mine",
            "dig",
            "quarry",
            "break",
            "excavate");

    private static final List<String> GATHER_STEMS = List.of(
            "собер", "собир", "наруб", "сруб", "руб", "заготов", "добуд", "принес", "накос", "спили", "коп", "накоп",
            "выкоп", "разраб");

    private static final Set<String> QUESTION_WORDS = Set.of(
            "why", "how", "what", "when", "where", "who", "which", "did", "do", "does", "are", "is", "can", "could",
            "should", "would", "почему", "как", "что", "когда", "где", "кто", "зачем", "сколько");

    private record BlockType(String matcher, Set<String> words, List<String> stems) {
        boolean matches(String word) {
            return words.contains(word) || stems.stream().anyMatch(word::startsWith);
        }
    }

    /** More specific nouns come before stone, so "каменный уголь" counts as coal rather than as stone. */
    private static final List<BlockType> BLOCKS = List.of(
            new BlockType("minecraft:cobblestone", Set.of("cobblestone", "cobble"), List.of("булыж")),
            new BlockType("minecraft:dirt", Set.of("dirt"), List.of("земл")),
            new BlockType("minecraft:sand", Set.of("sand"), List.of("песок", "песк")),
            new BlockType("minecraft:gravel", Set.of("gravel"), List.of("грави")),
            new BlockType("#minecraft:coal_ores", Set.of("coal"), List.of("угол", "угл")),
            new BlockType("#minecraft:iron_ores", Set.of("iron"), List.of("желез")),
            new BlockType("#minecraft:copper_ores", Set.of("copper"), List.of("мед")),
            new BlockType("#minecraft:gold_ores", Set.of("gold"), List.of("золот")),
            new BlockType("#minecraft:diamond_ores", Set.of("diamond"), List.of("алмаз")),
            new BlockType("#minecraft:redstone_ores", Set.of("redstone"), List.of("редстоун")),
            new BlockType("#minecraft:lapis_ores", Set.of("lapis"), List.of("лазурит")),
            new BlockType("#minecraft:emerald_ores", Set.of("emerald"), List.of("изумруд")),
            new BlockType("minecraft:stone", Set.of("stone", "stones"), List.of("кам")));

    /** The part of an order this policy can act on: its workload, block matcher and optional target count. */
    public record Parsed(TeamAssignment.Workload workload, String target, int quantity) {
        public static final Parsed UNSUPPORTED = new Parsed(TeamAssignment.Workload.UNSUPPORTED, "", 0);

        public Parsed {
            if (workload == null) throw new IllegalArgumentException("workload");
            target = target == null ? "" : target.strip();
            quantity = Math.max(0, Math.min(64, quantity));
        }
    }

    private TeamWorkload() {}

    /** The divisible workload an order names, or {@link TeamAssignment.Workload#UNSUPPORTED}. */
    public static TeamAssignment.Workload classify(String order) {
        return parse(order).workload();
    }

    /** The workload, its block matcher and optional quantity, or {@link Parsed#UNSUPPORTED}. */
    public static Parsed parse(String order) {
        List<String> words = tokenize(order);
        if (words.isEmpty() || QUESTION_WORDS.contains(words.getFirst())) {
            return Parsed.UNSUPPORTED;
        }
        boolean gather = words.stream().anyMatch(TeamWorkload::namesGathering);
        if (!gather) {
            return Parsed.UNSUPPORTED;
        }
        int quantity = quantity(words);
        if (words.stream().anyMatch(TeamWorkload::namesTree)) {
            return new Parsed(TeamAssignment.Workload.TREE_FELLING, "", quantity);
        }
        BlockType block = block(words);
        if (block != null) {
            return new Parsed(TeamAssignment.Workload.BLOCK_MINING, block.matcher(), quantity);
        }
        return Parsed.UNSUPPORTED;
    }

    private static BlockType block(List<String> words) {
        for (BlockType type : BLOCKS) {
            if (words.stream().anyMatch(type::matches)) {
                return type;
            }
        }
        return null;
    }

    private static int quantity(List<String> words) {
        for (String word : words) {
            if (word.length() > 0 && word.chars().allMatch(Character::isDigit)) {
                try {
                    return Integer.parseInt(word);
                } catch (NumberFormatException tooLarge) {
                    return 64;
                }
            }
        }
        return 0;
    }

    /** Whether the line asks for a gathering/mining work verb, even when no supported target was named. */
    public static boolean namesGatheringWork(String order) {
        return tokenize(order).stream().anyMatch(TeamWorkload::namesGathering);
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
