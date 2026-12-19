package dev.friendai.features.social;

import dev.friendai.features.memory.Category;
import dev.friendai.features.memory.Fact;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Bounded companion-authored conversation topics that pass the same length, safety and dedupe rules as the bank. */
public final class OwnTopics {
    public static final int MAX_TOPICS = 8;
    public static final int MAX_LENGTH = TopicBank.MAX_LENGTH;
    public static final String AUTHOR = "own-topic";
    private static final Pattern PRIVATE =
            Pattern.compile("(?i)(password|api[\\s_-]?key|token|secret|sk-[a-z0-9_-]+|https?://|www\\.)");
    private static final Pattern COORDINATES =
            Pattern.compile("(?i)(\\b-?\\d{1,7}\\s*,\\s*-?\\d{1,7}\\b|\\b[xyz]\\s*=\\s*-?\\d+\\b)");

    private OwnTopics() {}

    /** Keeps only safe, unique, bounded question-like topics that the language filter does not ban. */
    public static List<String> allowed(List<String> proposed, TopicRing ring, String language) {
        if (proposed == null) return List.of();
        Set<String> seen = new LinkedHashSet<>();
        List<String> kept = new ArrayList<>();
        for (String raw : proposed) {
            if (raw == null) continue;
            String text = raw.strip().replaceAll("\\s+", " ");
            if (text.isEmpty() || text.length() > MAX_LENGTH) continue;
            if (kept.size() >= MAX_TOPICS) break;
            if (!TopicBank.asks(text)) continue;
            if (PRIVATE.matcher(text).find() || COORDINATES.matcher(text).find()) continue;
            if (BannedTopics.banned(text, language)) continue;
            String key = text.toLowerCase(Locale.ROOT);
            if (!seen.add(key)) continue;
            if (ring != null && !ring.allows("own:" + key)) continue;
            kept.add(text);
        }
        return List.copyOf(kept);
    }

    /** Reads the stored own-topic facts in their original order. */
    public static List<String> fromFacts(List<Fact> facts) {
        List<String> topics = new ArrayList<>();
        for (Fact fact : facts) {
            if (fact.category() == Category.NOTE && AUTHOR.equals(fact.authorName()) && topics.size() < MAX_TOPICS) {
                topics.add(fact.text());
            }
        }
        return List.copyOf(topics);
    }

    public static List<TopicCandidate> candidates(List<String> topics) {
        List<TopicCandidate> candidates = new ArrayList<>(topics.size());
        for (String topic : topics) {
            candidates.add(new TopicCandidate("own:" + topic.toLowerCase(Locale.ROOT), topic, TopicBank.asks(topic)));
        }
        return List.copyOf(candidates);
    }
}
