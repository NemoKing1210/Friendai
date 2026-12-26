package dev.friendai.features.memory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Standing owner agreements read from the existing memory facts: material defaults with project-scoped exceptions and
 * stock floors for selected storage containers. Facts are ordinary memory entries, so they persist and reload with the
 * memory book; the latest active matching statement wins, and a scoped exception never changes the default.
 */
public final class OwnerAgreements {
    public record StockRule(String item, int floor, String dimension, int x, int y, int z) {
        public StockRule {
            item = item == null ? "" : item.strip();
            dimension = dimension == null ? "" : dimension.strip();
            floor = Math.max(0, floor);
        }

        public boolean matches(String dim, int px, int py, int pz) {
            return !item.isBlank()
                    && (dimension.isEmpty() || dimension.equals(dim))
                    && (x == Integer.MIN_VALUE || (x == px && y == py && z == pz));
        }
    }

    private static final Set<String> WOODS = Set.of(
            "oak",
            "spruce",
            "birch",
            "jungle",
            "acacia",
            "dark_oak",
            "mangrove",
            "cherry",
            "pale_oak",
            "crimson",
            "warped",
            "bamboo");

    private static final Pattern DEFAULT_USE = Pattern.compile(
            "(?i)\\b(?:use|prefer)\\s+([a-z_]+)(?:\\s+(?:planks?|wood|logs?))?\\s+by\\s+default(?:\\s+for\\s+(.+))?");
    private static final Pattern DEFAULT_LABEL =
            Pattern.compile("(?i)\\bdefault\\s+(?:wood|material)\\s*[:=]\\s*([a-z_]+)");
    private static final Pattern SCOPED_USE =
            Pattern.compile("(?i)\\buse\\s+([a-z_]+)(?:\\s+(?:planks?|wood|logs?))?\\s+for\\s+(?:the\\s+)?([^.;]+)");
    private static final Pattern STOP_SCOPE = Pattern.compile(
            "(?i)\\b(?:stop|don't|do\\s+not)\\s+(?:(?:using|use)\\s+)?[a-z_]+(?:\\s+(?:planks?|wood|logs?))?\\s+for\\s+(?:the\\s+)?([^.;]+)");
    private static final Pattern STOP_DEFAULT = Pattern.compile(
            "(?i)\\b(?:stop|clear|forget|remove)\\s+(?:using\\s+)?(?:the\\s+)?default\\s+(?:wood|material)\\b|(?i)\\bno\\s+default\\s+(?:wood|material)\\b");
    private static final Pattern STOCK_KEEP = Pattern.compile(
            "(?i)\\bkeep\\s+(\\d{1,5})\\s+(?:of\\s+)?([a-z0-9_:\\s-]+?)\\s+in\\s+(?:the\\s+)?(?:([a-z0-9_:]+)\\s+)?(?:chest|container|storage)(?:\\s+at\\s+\\(?\\s*(-?\\d{1,7})\\s*[,\\s]+\\s*(-?\\d{1,7})\\s*[,\\s]+\\s*(-?\\d{1,7})\\s*\\)?)?\\s*[.!]?\\s*$");
    private static final Pattern STOCK_STOP = Pattern.compile(
            "(?i)\\b(?:stop|clear|forget|remove)\\s+(?:keeping|protecting|protection\\s+of)?\\s*(?:the\\s+)?([a-z0-9_:\\s-]+?)\\s+in\\s+(?:the\\s+)?(?:([a-z0-9_:]+)\\s+)?(?:chest|container|storage)(?:\\s+at\\s+\\(?\\s*(-?\\d{1,7})\\s*[,\\s]+\\s*(-?\\d{1,7})\\s*[,\\s]+\\s*(-?\\d{1,7})\\s*\\)?)?\\s*[.!]?\\s*$");

    private OwnerAgreements() {}

    /** The wood family agreed for a project, using the longest matching scoped exception, else the default. */
    public static Optional<String> woodFor(MemoryBook book, String projectName) {
        if (book == null) return Optional.empty();
        Map<String, String> rules = woodRules(book);
        String project = normalizeScope(projectName);
        String best = "";
        String chosen = "";
        for (Map.Entry<String, String> entry : rules.entrySet()) {
            String scope = entry.getKey();
            if (scope.isEmpty() || project.isEmpty()) continue;
            if ((project.equals(scope) || project.contains(scope)) && scope.length() > best.length()) {
                best = scope;
                chosen = entry.getValue();
            }
        }
        if (!chosen.isEmpty()) return Optional.of(chosen);
        String fallback = rules.get("");
        return fallback == null || fallback.isBlank() ? Optional.empty() : Optional.of(fallback);
    }

    /** Active material rules by scope ("" is the default), in fact order with later statements replacing earlier. */
    public static Map<String, String> woodRules(MemoryBook book) {
        Map<String, String> rules = new LinkedHashMap<>();
        if (book == null) return rules;
        List<Fact> facts = new ArrayList<>(book.allFacts());
        facts.sort(java.util.Comparator.comparingInt(Fact::id));
        for (Fact fact : facts) {
            if (!fact.active()) continue;
            String text = fact.text() == null ? "" : fact.text().strip();
            Matcher stopDefault = STOP_DEFAULT.matcher(text);
            if (stopDefault.find()) {
                rules.remove("");
                continue;
            }
            Matcher stop = STOP_SCOPE.matcher(text);
            if (stop.find()) {
                rules.remove(normalizeScope(stop.group(1)));
                continue;
            }
            Matcher useDefault = DEFAULT_USE.matcher(text);
            if (useDefault.find()) {
                String wood = normalizeWood(useDefault.group(1));
                if (wood != null) rules.put("", wood);
                continue;
            }
            Matcher label = DEFAULT_LABEL.matcher(text);
            if (label.find()) {
                String wood = normalizeWood(label.group(1));
                if (wood != null) rules.put("", wood);
                continue;
            }
            Matcher scoped = SCOPED_USE.matcher(text);
            if (scoped.find()) {
                String wood = normalizeWood(scoped.group(1));
                String scope = normalizeScope(scoped.group(2));
                if (wood != null && scope != null && !scope.isEmpty()) rules.put(scope, wood);
            }
        }
        return rules;
    }

    /** Active stock floors in the order they were stated; a later rule for the same container/item wins. */
    public static List<StockRule> stockRules(MemoryBook book) {
        if (book == null) return List.of();
        Map<String, StockRule> rules = new LinkedHashMap<>();
        List<Fact> facts = new ArrayList<>(book.allFacts());
        facts.sort(java.util.Comparator.comparingInt(Fact::id));
        for (Fact fact : facts) {
            if (!fact.active()) continue;
            String text = fact.text() == null ? "" : fact.text().strip();
            Matcher stop = STOCK_STOP.matcher(text);
            if (stop.find() && !text.toLowerCase(Locale.ROOT).contains("keep ")) {
                StockRule removed =
                        stockRule(stop.group(1), 1, stop.group(2), stop.group(3), stop.group(4), stop.group(5));
                if (removed != null) rules.remove(stockKey(removed));
                continue;
            }
            Matcher keep = STOCK_KEEP.matcher(text);
            if (!keep.find()) continue;
            int floor = parseCount(keep.group(1));
            StockRule rule =
                    stockRule(keep.group(2), floor, keep.group(3), keep.group(4), keep.group(5), keep.group(6));
            if (rule != null && rule.floor() > 0) {
                rules.remove(stockKey(new StockRule(rule.item(), 1, rule.dimension(), rule.x(), rule.y(), rule.z())));
                rules.put(stockKey(rule), rule);
            }
        }
        return List.copyOf(rules.values());
    }

    /** The largest active stock floor that applies to this exact container and item. */
    public static int floorFor(List<StockRule> rules, String dimension, int x, int y, int z, String item) {
        if (rules == null || rules.isEmpty() || item == null || item.isBlank()) return 0;
        int floor = 0;
        for (StockRule rule : rules) {
            if (rule.item().equals(item) && rule.matches(dimension == null ? "" : dimension, x, y, z)) {
                floor = Math.max(floor, rule.floor());
            }
        }
        return floor;
    }

    private static StockRule stockRule(String rawItem, int floor, String dimension, String x, String y, String z) {
        String item = normalizeItem(rawItem);
        if (item.isEmpty()) return null;
        int px = Integer.MIN_VALUE, py = Integer.MIN_VALUE, pz = Integer.MIN_VALUE;
        if (x != null && y != null && z != null) {
            try {
                px = Integer.parseInt(x);
                py = Integer.parseInt(y);
                pz = Integer.parseInt(z);
            } catch (NumberFormatException bad) {
                return null;
            }
        }
        return new StockRule(item, floor, normalizeDimension(dimension), px, py, pz);
    }

    private static String normalizeDimension(String raw) {
        if (raw == null || raw.isBlank()) return "minecraft:overworld";
        String value = raw.strip().toLowerCase(Locale.ROOT);
        if (value.startsWith("the ")) value = value.substring(4).strip();
        return switch (value) {
            case "nether", "the_nether" -> "minecraft:the_nether";
            case "overworld" -> "minecraft:overworld";
            case "end", "the_end" -> "minecraft:the_end";
            default -> value.contains(":") ? value : "minecraft:" + value;
        };
    }

    private static String stockKey(StockRule rule) {
        return rule.dimension() + "|" + rule.x() + "," + rule.y() + "," + rule.z() + "|" + rule.item();
    }

    private static String normalizeWood(String raw) {
        String value = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
        if (value.endsWith("_planks")) value = value.substring(0, value.length() - "_planks".length());
        if (value.endsWith("_log")) value = value.substring(0, value.length() - "_log".length());
        return WOODS.contains(value) ? value : null;
    }

    private static String normalizeScope(String raw) {
        if (raw == null) return "";
        String value = raw.strip().toLowerCase(Locale.ROOT);
        if (value.startsWith("the ")) value = value.substring(4).strip();
        return value.replaceAll("[^a-z0-9_\\s-]", "").replaceAll("\\s+", " ").strip();
    }

    private static String normalizeItem(String raw) {
        if (raw == null) return "";
        String value = raw.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (value.matches("(?i)(?:planks?|wood|logs?)\\s+.*"))
            value = value.replaceFirst("(?i)^(?:planks?|wood|logs?)\\s+", "");
        if (value.contains(":")) return value.replace(' ', '_');
        String[] words = value.split(" ");
        if (words.length >= 2) {
            String family = words[words.length - 2];
            String kind = words[words.length - 1];
            if (WOODS.contains(family)) {
                if (kind.startsWith("plank")) return "minecraft:" + family + "_planks";
                if (kind.startsWith("log")) return "minecraft:" + family + "_log";
            }
        }
        if (WOODS.contains(value)) return "minecraft:" + value + "_log";
        String compact = value.replace(' ', '_');
        return compact.isEmpty() ? "" : "minecraft:" + compact;
    }

    private static int parseCount(String raw) {
        try {
            return Math.max(0, Integer.parseInt(raw));
        } catch (RuntimeException invalid) {
            return 0;
        }
    }
}
