package dev.friendai.agent.coordination;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Bounded, durable work experience per permanent companion identity, earned only from verified productive outcomes.
 * It never grants a tool, damage or speed bonus: allocation uses it only as a soft preference after eligibility,
 * equipment, health and team load, and the companion can switch roles when the team needs something else.
 */
public final class WorkExperience {
    public enum Category {
        MINING,
        WOODWORKING,
        BUILDING,
        FARMING,
        CRAFTING,
        LOGISTICS,
        COMBAT,
        EXPLORATION
    }

    public static final int MAX = 12;

    /** Immutable levels per category; missing categories are zero. */
    public record Experience(Map<Category, Integer> levels) {
        public Experience {
            Map<Category, Integer> clean = new EnumMap<>(Category.class);
            if (levels != null) {
                levels.forEach((category, value) -> {
                    if (category != null && value != null && value > 0) {
                        clean.put(category, Math.min(MAX, value));
                    }
                });
            }
            levels = Map.copyOf(clean);
        }

        public int level(Category category) {
            return category == null ? 0 : levels.getOrDefault(category, 0);
        }

        public boolean empty() {
            return levels.isEmpty();
        }

        public Map<String, Integer> persisted() {
            Map<String, Integer> result = new java.util.LinkedHashMap<>();
            for (Category category : Category.values()) {
                int value = level(category);
                if (value > 0) result.put(category.name(), value);
            }
            return Map.copyOf(result);
        }

        public static Experience fromPersisted(Map<String, Integer> saved) {
            if (saved == null || saved.isEmpty()) return new Experience(Map.of());
            Map<Category, Integer> levels = new EnumMap<>(Category.class);
            saved.forEach((name, value) -> {
                if (name == null || value == null || value <= 0) return;
                try {
                    levels.put(Category.valueOf(name), value);
                } catch (IllegalArgumentException unknown) {
                    // A category from a newer build is ignored rather than rejecting the whole record.
                }
            });
            return new Experience(levels);
        }

        private Experience with(Category category, int level) {
            Map<Category, Integer> next = new EnumMap<>(Category.class);
            next.putAll(levels);
            if (level > 0) next.put(category, Math.min(MAX, level));
            else next.remove(category);
            return new Experience(next);
        }
    }

    public static final Experience EMPTY = new Experience(Map.of());

    private WorkExperience() {}

    /** Maps a task tool to the useful work category it actually performs, or null when there is no such category. */
    public static Category categoryOf(String toolName) {
        if (toolName == null || toolName.isBlank()) return null;
        String tool = toolName.strip().toLowerCase(Locale.ROOT);
        if (tool.equals("mine_blocks")
                || tool.equals("excavate")
                || tool.equals("dig")
                || tool.startsWith("mine_")
                || tool.startsWith("dig_")) {
            return Category.MINING;
        }
        if (tool.equals("fell_tree")
                || tool.equals("chop_tree")
                || tool.equals("collect_wood")
                || tool.contains("fell")
                || tool.contains("wood")) {
            return Category.WOODWORKING;
        }
        if (tool.startsWith("build")
                || tool.equals("place_block")
                || tool.equals("place_blueprint")
                || tool.equals("place_structure")
                || tool.contains("shelter")) {
            return Category.BUILDING;
        }
        if (tool.startsWith("farm")
                || tool.startsWith("plant")
                || tool.startsWith("harvest")
                || tool.startsWith("till")
                || tool.equals("breed_animals")) {
            return Category.FARMING;
        }
        if (tool.startsWith("craft") || tool.startsWith("smelt") || tool.startsWith("cook")) {
            return Category.CRAFTING;
        }
        if (tool.equals("move_items")
                || tool.equals("give_items")
                || tool.equals("store_items")
                || tool.equals("collect_items")
                || tool.equals("collect_smelted")
                || tool.startsWith("storage")) {
            return Category.LOGISTICS;
        }
        if (tool.startsWith("attack") || tool.startsWith("defend") || tool.equals("shoot") || tool.equals("protect")) {
            return Category.COMBAT;
        }
        if (tool.startsWith("explore")
                || tool.startsWith("search")
                || tool.equals("scout")
                || tool.startsWith("travel")) {
            return Category.EXPLORATION;
        }
        return null;
    }

    /**
     * Credits at most one gradual step for a successful, measured, productive outcome; a failure, cancellation or
     * no-op success adds nothing, so experience cannot be farmed by repeating empty work.
     */
    public static Experience credit(Experience current, String toolName, int verified) {
        if (verified <= 0) return current == null ? EMPTY : current;
        Category category = categoryOf(toolName);
        if (category == null) return current == null ? EMPTY : current;
        Experience base = current == null ? EMPTY : current;
        return base.with(category, base.level(category) + 1);
    }

    /** The soft preference value for one workload; never an artificial capability. */
    public static int bonus(Experience experience, TeamAssignment.Workload workload) {
        if (experience == null || workload == null) return 0;
        return switch (workload) {
            case BLOCK_MINING -> experience.level(Category.MINING);
            case TREE_FELLING -> experience.level(Category.WOODWORKING);
            case UNSUPPORTED ->
                experience.levels().values().stream()
                        .mapToInt(Integer::intValue)
                        .max()
                        .orElse(0);
        };
    }

    /** A short, count-free role hint for internal team context; empty for an inexperienced companion. */
    public static String strengths(Experience experience) {
        if (experience == null || experience.empty()) return "";
        List<Category> ranked = new ArrayList<>(experience.levels().keySet());
        ranked.sort((a, b) -> {
            int compare = Integer.compare(experience.level(b), experience.level(a));
            return compare != 0 ? compare : a.name().compareTo(b.name());
        });
        List<String> names = new ArrayList<>();
        for (Category category : ranked) {
            if (names.size() >= 3) break;
            names.add(category.name().toLowerCase(Locale.ROOT));
        }
        return names.isEmpty() ? "" : "Demonstrated strengths: " + String.join(", ", names) + ".";
    }
}
