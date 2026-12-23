package dev.friendai.features.social;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Builds casual owner-facing intent descriptors from verified facts only.
 *
 * <p>Pure: the adapter reads biome, time, weather, dimension, the current tool, a carried item and the free-time
 * state from the live world and passes them in; an empty or blank field simply produces no candidate that would need
 * it. Every descriptor is an English instruction for the model to phrase in its own words and in the owner's language,
 * never a ready-made line, and it names only the supplied facts. Stable identities let the existing topic ring avoid
 * repeating the same observation.
 */
public final class OwnerSmallTalk {
    /** Longest cleaned field carried into a descriptor; keeps every instruction inside {@link TopicBank#MAX_LENGTH}. */
    public static final int MAX_FIELD_CHARS = 24;

    /** The verified facts the companion currently has about its situation. Blank means unknown, never guessed. */
    public record Facts(
            String biome,
            boolean night,
            boolean raining,
            String dimension,
            String activity,
            String carried,
            boolean freeTime) {
        public Facts {
            biome = clean(biome, MAX_FIELD_CHARS);
            dimension = clean(dimension, MAX_FIELD_CHARS);
            activity = clean(activity, MAX_FIELD_CHARS);
            carried = clean(carried, MAX_FIELD_CHARS);
        }
    }

    /** One grounded opener: the closed kind it belongs to and the candidate to raise. */
    public record Opener(OwnerConversation.Kind kind, TopicCandidate candidate) {
        public Opener {
            if (kind == null || candidate == null) {
                throw new IllegalArgumentException("an opener needs a kind and a candidate");
            }
        }
    }

    private OwnerSmallTalk() {}

    /**
     * Every opener this set of verified facts supports, in a stable order. Scene candidates need at least one
     * verified surroundings fact; activity candidates need the current tool; the carried-item tip needs a carried
     * item; the playful kind needs nothing factual because it must not claim anything about the world.
     */
    public static List<Opener> candidates(Facts facts) {
        if (facts == null) {
            return List.of();
        }
        List<Opener> openers = new ArrayList<>(9);
        String activity = activitySummary(facts);
        if (!activity.isEmpty()) {
            openers.add(opener(
                    OwnerConversation.Kind.SMALL_OBSERVATION,
                    "open:observation:activity",
                    "make one short observation about what you are doing: " + activity));
            openers.add(opener(
                    OwnerConversation.Kind.CASUAL_REMARK,
                    "open:remark:activity",
                    "make one short casual remark about what you are doing: " + activity));
        }
        String scene = sceneSummary(facts);
        if (!scene.isEmpty()) {
            openers.add(opener(
                    OwnerConversation.Kind.SMALL_OBSERVATION,
                    "open:observation:scene",
                    "make one short observation about the verified surroundings: " + scene));
            openers.add(opener(
                    OwnerConversation.Kind.CASUAL_REMARK,
                    "open:remark:scene",
                    "make one short casual remark about the verified surroundings: " + scene));
        }
        if (!facts.activity().isEmpty()) {
            openers.add(opener(
                    OwnerConversation.Kind.USEFUL_TIP,
                    "open:tip:activity",
                    "give one short useful tip tied to what you are doing: " + facts.activity()));
            openers.add(opener(
                    OwnerConversation.Kind.QUESTION,
                    "open:question:activity",
                    "ask the owner one short question about what you are doing: " + facts.activity()));
        }
        if (!facts.carried().isEmpty()) {
            openers.add(opener(
                    OwnerConversation.Kind.USEFUL_TIP,
                    "open:tip:carried",
                    "give one short useful tip about the item you carry: " + facts.carried()));
            openers.add(opener(
                    OwnerConversation.Kind.CASUAL_REMARK,
                    "open:remark:carried",
                    "make one short casual remark about the item you carry: " + facts.carried()));
        }
        String playful = activity.isEmpty()
                ? "tell one short light joke or playful line in your own words; claim no memory or place"
                : "tell one short light joke or playful line in your own words about " + activity
                        + "; claim no memory or place";
        openers.add(opener(
                OwnerConversation.Kind.LIGHT_JOKE_OR_STORY,
                "open:joke:" + (facts.activity().isEmpty() ? "general" : facts.activity()),
                bounded(playful)));
        return List.copyOf(openers);
    }

    /** The verified surroundings in a bounded phrase, or empty when nothing is known. */
    public static String sceneSummary(Facts facts) {
        if (facts == null) {
            return "";
        }
        List<String> parts = new ArrayList<>(4);
        if (!facts.biome().isEmpty()) {
            parts.add(facts.biome() + " biome");
        }
        parts.add(facts.night() ? "night" : "day");
        if (facts.raining()) {
            parts.add("raining");
        }
        if (!facts.dimension().isEmpty()) {
            parts.add("in " + facts.dimension());
        }
        return clean(String.join(", ", parts), 48);
    }

    private static String activitySummary(Facts facts) {
        if (!facts.activity().isEmpty()) {
            return facts.activity();
        }
        return facts.freeTime() ? "free time" : "";
    }

    private static Opener opener(OwnerConversation.Kind kind, String id, String text) {
        String bounded = bounded(text);
        return new Opener(kind, new TopicCandidate(id, bounded, kind == OwnerConversation.Kind.QUESTION));
    }

    private static String bounded(String text) {
        if (text.length() <= TopicBank.MAX_LENGTH) {
            return text;
        }
        return text.substring(0, TopicBank.MAX_LENGTH - 1) + "…";
    }

    /** A display-safe lowercase phrase: underscores to spaces, collapsed whitespace and a hard bound. */
    private static String clean(String raw, int max) {
        if (raw == null) {
            return "";
        }
        String text = raw.strip().replace('_', ' ').replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        if (text.length() > max) {
            text = text.substring(0, max).strip();
        }
        return text;
    }
}
