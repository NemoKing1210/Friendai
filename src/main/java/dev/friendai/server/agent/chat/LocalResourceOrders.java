package dev.friendai.server.agent.chat;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;

/**
 * Exact counted gathering orders for the opt-in local control path: one simple verb, a bounded count and a uniquely
 * resolved carried item. Ambiguous, quoted, conditional, negated or multi-clause lines stay on the model path.
 */
final class LocalResourceOrders {
    private static final Pattern ORDER = Pattern.compile(
            "^(?:please\\s+)?(bring|get|gather|collect|mine|chop|cut|give)\\s+(?:(me)\\s+)?(\\d{1,3})\\s+(.+?)(?:\\s+(?:for|to)\\s+me)?(?:\\s+please)?$");
    private static final Pattern NEGATION = Pattern.compile(
            "(?i)(?:^|\\s)(?:don't|do not|never|not|no|if|unless|when|whether|either|or|и|не|если|когда|или)(?:\\s|$)");
    private static final Pattern CLAUSE =
            Pattern.compile("(?i)(?:;|,|\\band\\b|\\bthen\\b|\\bно\\b|\\bи\\b|\\bпотом\\b)");
    private static final Pattern QUOTES = Pattern.compile("[\"`'\u201c\u201d\u2018\u2019\u00ab\u00bb]");
    private static final Set<String> VAGUE =
            Set.of("some", "any", "few", "several", "many", "a", "an", "немного", "несколько");

    record Order(String itemId, int count, boolean deliver) {}

    private LocalResourceOrders() {}

    static Optional<Order> parse(String text, String companionName, String prefix) {
        if (text == null) return Optional.empty();
        String raw = text.strip();
        if (raw.isEmpty()
                || raw.length() > 80
                || raw.contains("?")
                || raw.contains("\n")
                || QUOTES.matcher(raw).find()) {
            return Optional.empty();
        }
        if (prefix != null && !prefix.isEmpty() && raw.startsWith(prefix)) {
            raw = raw.substring(prefix.length()).stripLeading();
        }
        if (companionName != null && !companionName.isBlank()) {
            String name = companionName.toLowerCase(Locale.ROOT);
            if (raw.toLowerCase(Locale.ROOT).startsWith(name + " ")) {
                raw = raw.substring(companionName.length()).stripLeading();
            }
        }
        String lower = raw.toLowerCase(Locale.ROOT).strip();
        if (NEGATION.matcher(lower).find() || CLAUSE.matcher(lower).find()) return Optional.empty();
        Matcher match = ORDER.matcher(lower);
        if (!match.matches()) return Optional.empty();
        String verb = match.group(1);
        boolean me = match.group(2) != null;
        int count;
        try {
            count = Integer.parseInt(match.group(3));
        } catch (NumberFormatException invalid) {
            return Optional.empty();
        }
        if (count < 1 || count > 64) return Optional.empty();
        String itemPhrase = match.group(4).strip();
        if (itemPhrase.isEmpty() || itemPhrase.split("\\s+").length > 4) return Optional.empty();
        for (String word : itemPhrase.split("\\s+")) {
            if (VAGUE.contains(word)) return Optional.empty();
        }
        Optional<String> item = resolveItem(itemPhrase);
        if (item.isEmpty()) return Optional.empty();
        boolean deliver = me
                || "bring".equals(verb)
                || "give".equals(verb)
                || lower.contains(" for me")
                || lower.contains(" to me");
        return Optional.of(new Order(item.get(), count, deliver));
    }

    private static Optional<String> resolveItem(String phrase) {
        if (phrase.isBlank() || phrase.contains("/") || phrase.contains("\\")) return Optional.empty();
        String normalized = phrase.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", "_");
        if (!normalized.matches("[a-z0-9_]+(:[a-z0-9_]+)?")) return Optional.empty();
        String base = normalized.contains(":") ? normalized : "minecraft:" + normalized;
        Set<String> candidates = new LinkedHashSet<>();
        addVariants(candidates, base);
        if (base.startsWith("minecraft:")) {
            String path = base.substring("minecraft:".length());
            Set<String> paths = new LinkedHashSet<>();
            addVariants(paths, path);
            for (String variant : paths) candidates.add("minecraft:" + variant);
        }
        List<String> found = candidates.stream()
                .filter(candidate -> {
                    Identifier id = Identifier.tryParse(candidate);
                    return id != null && BuiltInRegistries.ITEM.containsKey(id);
                })
                .toList();
        return found.size() == 1 ? Optional.of(found.getFirst()) : Optional.empty();
    }

    private static void addVariants(Set<String> into, String word) {
        if (word == null || word.isBlank()) return;
        into.add(word);
        if (word.endsWith("ies") && word.length() > 4) {
            into.add(word.substring(0, word.length() - 3) + "y");
        }
        if (word.endsWith("es") && word.length() > 3) {
            into.add(word.substring(0, word.length() - 2));
        }
        if (word.endsWith("s") && !word.endsWith("ss") && word.length() > 2) {
            into.add(word.substring(0, word.length() - 1));
        }
    }
}
