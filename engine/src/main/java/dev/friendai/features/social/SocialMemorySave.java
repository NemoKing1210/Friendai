package dev.friendai.features.social;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The part of the director's session state that must outlive a restart: the subjects already raised and the taste
 * learned from whether the owner answered.
 *
 * <p>Both halves are the exact shapes the live ring and taste use, so restoring them costs no conversion: the raised
 * list is oldest first and capped at {@link TopicRing#CAPACITY}, the taste map holds positive weights only (the answer
 * streaks are session-only) and is capped at {@link TopicTaste#MAX_TOPICS}. Decoding is strict and bounded: unknown
 * fields are ignored, and anything oversized, repeated or malformed yields an empty result so the caller starts clean
 * instead of trusting half a record.
 */
public record SocialMemorySave(
        List<String> raised,
        Map<String, Integer> taste,
        boolean routineSpeech,
        Map<String, dev.friendai.features.social.TeammateBonds.PairState> teammates) {
    /** Raised subjects kept, taken from the ring so the two bounds cannot drift apart. */
    public static final int MAX_RAISED = TopicRing.CAPACITY;
    /** Taste weights kept, taken from the taste model. */
    public static final int MAX_TASTE = TopicTaste.MAX_TOPICS;
    /** Longest subject or taste key accepted, the same bound the opener bank writes. */
    public static final int MAX_TOPIC_CHARS = TopicBank.MAX_LENGTH;
    /** A weight is a small count of answers, never an arbitrary number read from disk. */
    public static final int MAX_WEIGHT = 1_000;
    /** Decoded text larger than this is rejected before parsing; well above the two per-owner caps. */
    static final int MAX_INPUT = 32 * 1024;

    /** Nothing remembered yet, and what a missing, corrupt or newer record becomes. */
    public static final SocialMemorySave EMPTY = new SocialMemorySave(List.of(), Map.of(), true, Map.of());

    public SocialMemorySave {
        raised = List.copyOf(raised);
        taste = Map.copyOf(taste);
        teammates = teammates == null ? Map.of() : Map.copyOf(teammates);
    }

    public SocialMemorySave(List<String> raised, Map<String, Integer> taste) {
        this(raised, taste, true, Map.of());
    }

    public SocialMemorySave(List<String> raised, Map<String, Integer> taste, boolean routineSpeech) {
        this(raised, taste, routineSpeech, Map.of());
    }

    /** The JSON payload carried by the owner record; keys are sorted so an unchanged state encodes identically. */
    public String encode() {
        JsonObject root = new JsonObject();
        JsonArray topics = new JsonArray();
        for (String topic : raised) {
            topics.add(topic);
        }
        root.add("raised", topics);
        JsonObject weights = new JsonObject();
        taste.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> weights.addProperty(entry.getKey(), entry.getValue()));
        root.add("taste", weights);
        if (!routineSpeech) {
            root.addProperty("routineSpeech", false);
        }
        if (!teammates.isEmpty()) {
            JsonObject pairs = new JsonObject();
            teammates.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
                JsonObject pair = new JsonObject();
                pair.addProperty("points", entry.getValue().points());
                pair.addProperty("day", entry.getValue().lastDay());
                pair.addProperty("awarded", entry.getValue().awardedToday());
                pair.add("reasons", strings(entry.getValue().reasons()));
                pair.add("receipts", strings(entry.getValue().receipts()));
                pairs.add(entry.getKey(), pair);
            });
            root.add("teammates", pairs);
        }
        return root.toString();
    }

    /** The saved state, or empty when the text is missing, oversized, over a bound or broken. */
    public static Optional<SocialMemorySave> decode(String saved) {
        if (saved == null || saved.length() > MAX_INPUT) {
            return Optional.empty();
        }
        try {
            JsonObject root = JsonParser.parseString(saved).getAsJsonObject();
            List<String> raised = decodeRaised(root.getAsJsonArray("raised"));
            if (raised == null) {
                return Optional.empty();
            }
            Map<String, Integer> taste = decodeTaste(root.getAsJsonObject("taste"));
            if (taste == null) {
                return Optional.empty();
            }
            JsonElement speech = root.get("routineSpeech");
            if (speech != null
                    && (!speech.isJsonPrimitive()
                            || !speech.getAsJsonPrimitive().isBoolean())) {
                return Optional.empty();
            }
            Map<String, TeammateBonds.PairState> teammates = decodeTeammates(root.get("teammates"));
            if (teammates == null) {
                return Optional.empty();
            }
            return Optional.of(new SocialMemorySave(raised, taste, speech == null || speech.getAsBoolean(), teammates));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private static List<String> decodeRaised(JsonArray topics) {
        if (topics == null || topics.size() > MAX_RAISED) {
            return null;
        }
        List<String> raised = new ArrayList<>(topics.size());
        for (JsonElement element : topics) {
            if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                return null;
            }
            String topic = element.getAsString();
            if (!valid(topic) || raised.contains(topic)) {
                return null;
            }
            raised.add(topic);
        }
        return raised;
    }

    private static Map<String, Integer> decodeTaste(JsonObject weights) {
        if (weights == null || weights.size() > MAX_TASTE) {
            return null;
        }
        Map<String, Integer> taste = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : weights.entrySet()) {
            String topic = entry.getKey();
            JsonElement value = entry.getValue();
            // A weight that is not a number at all is a malformed record; a number outside the accepted range is
            // clamped, so one odd weight cannot cost the whole learned taste or the raised ring beside it.
            if (!valid(topic)
                    || value == null
                    || !value.isJsonPrimitive()
                    || !value.getAsJsonPrimitive().isNumber()) {
                return null;
            }
            taste.put(topic, TopicTaste.clampWeight(value.getAsInt()));
        }
        return taste;
    }

    private static Map<String, TeammateBonds.PairState> decodeTeammates(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return Map.of();
        }
        if (!element.isJsonObject()) {
            return null;
        }
        JsonObject pairs = element.getAsJsonObject();
        if (pairs.size() > TeammateBonds.MAX_PAIRS) {
            return null;
        }
        Map<String, TeammateBonds.PairState> out = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : pairs.entrySet()) {
            String key = entry.getKey();
            if (key == null
                    || key.isBlank()
                    || key.length() > 100
                    || !entry.getValue().isJsonObject()) {
                return null;
            }
            JsonObject pair = entry.getValue().getAsJsonObject();
            int points = integer(pair, "points");
            int day = integer(pair, "day");
            int awarded = integer(pair, "awarded");
            if (points < 0 || awarded < 0 || awarded > TeammateBonds.DAILY_CAP) {
                return null;
            }
            List<String> reasons = boundedStrings(pair.get("reasons"), 3, TeammateBonds.MAX_REASON_CHARS);
            List<String> receipts =
                    boundedStrings(pair.get("receipts"), TeammateBonds.MAX_RECEIPTS, TeammateBonds.MAX_RECEIPT_CHARS);
            if (reasons == null || receipts == null) {
                return null;
            }
            out.put(key, new TeammateBonds.PairState(points, day, awarded, reasons, receipts));
        }
        return Map.copyOf(out);
    }

    private static int integer(JsonObject object, String field) {
        JsonElement value = object.get(field);
        if (value == null
                || !value.isJsonPrimitive()
                || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("missing number: " + field);
        }
        return value.getAsInt();
    }

    private static List<String> boundedStrings(JsonElement element, int maxCount, int maxChars) {
        if (element == null || !element.isJsonArray()) {
            return null;
        }
        JsonArray array = element.getAsJsonArray();
        if (array.size() > maxCount) {
            return null;
        }
        List<String> out = new ArrayList<>(array.size());
        for (JsonElement value : array) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                return null;
            }
            String text = value.getAsString();
            if (text.isBlank() || text.length() > maxChars) {
                return null;
            }
            out.add(text);
        }
        return List.copyOf(out);
    }

    private static JsonArray strings(List<String> values) {
        JsonArray array = new JsonArray();
        if (values != null) values.forEach(array::add);
        return array;
    }

    private static boolean valid(String topic) {
        return !topic.isBlank() && topic.length() <= MAX_TOPIC_CHARS;
    }
}
