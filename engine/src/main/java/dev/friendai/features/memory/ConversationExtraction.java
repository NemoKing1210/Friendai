package dev.friendai.features.memory;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.features.memory.transcript.Speaker;
import dev.friendai.foundation.social.Traits;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Opt-in condensation of ordinary conversation into long-term facts. The journal keeps a bounded pending batch,
 * acknowledges it only after a usable response, and the parser accepts strict JSON with no secrets, URLs, control
 * tokens or coordinate lists.
 */
public final class ConversationExtraction {
    public static final int PLAYER_LINE_CADENCE = 12;
    public static final int MAX_PENDING_LINES = 64;
    public static final int MAX_LINE_CHARS = 300;
    public static final int MAX_FACTS = 8;

    private static final Pattern URL = Pattern.compile("(?i)(https?://|www\\.)");
    private static final Pattern COORDINATES =
            Pattern.compile("(?i)(\\b-?\\d{1,7}\\s*,\\s*-?\\d{1,7}\\b|\\b[xyz]\\s*=\\s*-?\\d+\\b)");
    private static final Pattern SECRET = Pattern.compile(
            "(?i)(\\bsk-[a-z0-9_-]{8,}|\\bbearer\\s+\\S+|\\bapi[_-]?key\\s*[:=]|\\bpassword\\s*[:=]|\\bsecret\\s*[:=]|\\btoken\\s*[:=]|\\b[a-f0-9]{32,}\\b)");
    private static final Pattern CONTROLS = Pattern.compile("[\\p{Cntrl}\\u0000-\\u001f\\u007f]");

    private ConversationExtraction() {}

    /**
     * One journaled line: who spoke, their text, and which companion's conversation it was. A companion line belongs
     * to the exchange it answered, so two companions' interleaved replies can never be folded into one owner's facts.
     */
    public record Line(Speaker speaker, String text, String companion) {
        public Line {
            if (speaker == null) throw new IllegalArgumentException("speaker is required");
            text = text == null ? "" : text;
            companion = companion == null ? "" : companion.strip();
        }

        public Line(Speaker speaker, String text) {
            this(speaker, text, "");
        }
    }

    public record FactProposal(Category category, String text) {
        public FactProposal {
            if (category == null) throw new IllegalArgumentException("category is required");
            if (text == null || text.isBlank()) throw new IllegalArgumentException("text is required");
        }
    }

    /** One requested manner change; the supported range is -2..2 and the adapter applies at most one step. */
    public record TraitProposal(Traits.Kind kind, int step) {
        public TraitProposal {
            if (kind == null) throw new IllegalArgumentException("trait kind is required");
            if (step < -2 || step > 2) throw new IllegalArgumentException("trait step must be -2..2");
        }
    }

    /** One condensation response: facts plus optional bounded manner and own-topic proposals. */
    public record Update(List<FactProposal> facts, List<TraitProposal> traits, List<String> topics) {
        public Update {
            facts = facts == null ? List.of() : List.copyOf(facts);
            traits = traits == null ? List.of() : List.copyOf(traits);
            topics = topics == null ? List.of() : List.copyOf(topics);
        }
    }

    public static final int MAX_TRAIT_PROPOSALS = 5;
    public static final int MAX_TOPIC_PROPOSALS = 4;
    public static final int MAX_TOPIC_CHARS = 120;

    /** Bounded per-owner pending journal. Server-thread owned; a failed pass leaves it untouched. */
    public static final class Journal {
        private final List<Line> pending = new ArrayList<>();
        private int playerLines;
        private boolean sessionStartDue;

        public void record(Speaker speaker, String text) {
            record(speaker, text, "");
        }

        /** Records one line, tagging a companion line with the body that said it. */
        public void record(Speaker speaker, String text, String companion) {
            if (text == null || text.isBlank()) return;
            String clean = text.strip().replaceAll("\\s+", " ");
            if (clean.length() > MAX_LINE_CHARS) clean = clean.substring(0, MAX_LINE_CHARS);
            pending.add(new Line(speaker, clean, companion));
            if (speaker == Speaker.PLAYER) playerLines++;
            while (pending.size() > MAX_PENDING_LINES) {
                pending.remove(0);
            }
        }

        /** The next player line after a new session is due even before the cadence threshold. */
        public void markSessionStart() {
            sessionStartDue = true;
        }

        public boolean due() {
            return !pending.isEmpty() && (playerLines >= PLAYER_LINE_CADENCE || sessionStartDue);
        }

        public List<Line> snapshot() {
            return List.copyOf(pending);
        }

        /** Takes over another journal's pending lines and counters, so a reconnect continues what was kept. */
        public void copyFrom(Journal other) {
            if (other == null) return;
            pending.clear();
            pending.addAll(other.pending);
            playerLines = other.playerLines;
            sessionStartDue = other.sessionStartDue;
        }

        public void acknowledge() {
            pending.clear();
            playerLines = 0;
            sessionStartDue = false;
        }

        /** Removes only the lines a completed request covered, leaving anything recorded while it was in flight. */
        public void acknowledge(List<Line> consumed) {
            if (consumed == null || consumed.isEmpty()) return;
            for (Line line : consumed) {
                if (pending.remove(line) && line.speaker() == Speaker.PLAYER && playerLines > 0) {
                    playerLines--;
                }
            }
            sessionStartDue = false;
        }

        public int pendingLines() {
            return pending.size();
        }

        public int playerLines() {
            return playerLines;
        }
    }

    /** Masks recognizable credentials before a line enters the pending journal or request. */
    public static String maskSensitive(String text) {
        if (text == null) return "";
        return SECRET.matcher(text).replaceAll("***");
    }

    /** Rejects control tokens, keys, URLs and coordinate lists from extracted fact text. */
    public static boolean unsafe(String text) {
        if (text == null) return true;
        return CONTROLS.matcher(text).find()
                || SECRET.matcher(text).find()
                || URL.matcher(text).find()
                || COORDINATES.matcher(text).find();
    }

    /**
     * Whether a proposed fact is grounded in evidence the owner actually gave: an extractor that invents a preference
     * from the companion's own small talk or from a guest remark must not write it as an owner fact. A fact is
     * accepted when it shares a content word with at least one owner line of the exchange; the check is deliberately
     * lexical and conservative, so an unsupported inference is dropped rather than stored.
     *
     * @param ownerLines the owner's own lines in this exchange, already masked for credentials, oldest first
     */
    public static boolean supportedBy(String factText, List<String> ownerLines) {
        if (factText == null || factText.isBlank()) return false;
        if (ownerLines == null || ownerLines.isEmpty()) return false;
        Set<String> factTokens = contentTokens(factText);
        if (factTokens.isEmpty()) return false;
        for (String line : ownerLines) {
            if (line == null) continue;
            Set<String> lineTokens = contentTokens(line);
            for (String token : factTokens) {
                if (lineTokens.contains(token)) return true;
            }
        }
        return false;
    }

    /** Lower-cased word tokens, without the function words a preference or a greeting shares with everything. */
    static Set<String> contentTokens(String text) {
        Set<String> tokens = new java.util.LinkedHashSet<>();
        for (String raw : text.toLowerCase(java.util.Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (raw.length() < 2 || STOPWORDS.contains(raw)) continue;
            tokens.add(raw);
        }
        return tokens;
    }

    private static final Set<String> STOPWORDS = Set.of(
            "the",
            "and",
            "you",
            "your",
            "are",
            "was",
            "were",
            "have",
            "has",
            "had",
            "for",
            "with",
            "that",
            "this",
            "from",
            "about",
            "they",
            "them",
            "their",
            "not",
            "but",
            "all",
            "any",
            "can",
            "will",
            "would",
            "should",
            "could",
            "just",
            "like",
            "likes",
            "liked",
            "also",
            "more",
            "most",
            "some",
            "such",
            "when",
            "what",
            "who",
            "how",
            "why",
            "where",
            "there",
            "here",
            "then",
            "than",
            "over",
            "under",
            "very",
            "really",
            "please",
            "want",
            "wants",
            "wanted",
            "owner",
            "companion",
            "player",
            "minecraft");

    /**
     * Parses the strict response object {@code {"facts":[{"category":"NOTE","text":"..."}]}}. Any malformed object,
     * unknown key, missing field, unknown category, oversized item, duplicate key or unsafe text rejects the whole
     * response, so a partially trusted reply is never applied.
     */
    public static List<FactProposal> parse(String response, int maxFacts, int maxChars) {
        return parseUpdate(response, maxFacts, maxChars).facts();
    }

    /** Parses strict JSON facts plus optional manner steps and own-topic questions from the same response. */
    public static Update parseUpdate(String response, int maxFacts, int maxChars) {
        if (response == null || response.isBlank()) throw new IllegalArgumentException("empty extraction response");
        JsonElement root;
        try {
            root = JsonParser.parseString(response);
        } catch (RuntimeException malformed) {
            throw new IllegalArgumentException("extraction response is not JSON");
        }
        if (!root.isJsonObject()) throw new IllegalArgumentException("extraction response must be an object");
        JsonObject object = root.getAsJsonObject();
        for (String key : object.keySet()) {
            if (!key.equals("facts") && !key.equals("traits") && !key.equals("topics")) {
                throw new IllegalArgumentException("unknown extraction field: " + key);
            }
        }
        if (object.isEmpty()) throw new IllegalArgumentException("extraction response is empty");
        if (object.has("facts") && !object.get("facts").isJsonArray()) {
            throw new IllegalArgumentException("facts must be an array");
        }
        List<FactProposal> facts =
                object.has("facts") ? parseFacts(object.getAsJsonArray("facts"), maxFacts, maxChars) : List.of();
        List<TraitProposal> traits = object.has("traits") ? parseTraits(object.get("traits")) : List.of();
        List<String> topics = object.has("topics") ? parseTopics(object.get("topics")) : List.of();
        return new Update(facts, traits, topics);
    }

    private static List<FactProposal> parseFacts(com.google.gson.JsonArray array, int maxFacts, int maxChars) {
        int limit = Math.max(0, Math.min(MAX_FACTS, maxFacts));
        if (array.size() > limit) throw new IllegalArgumentException("too many extraction facts");
        List<FactProposal> facts = new ArrayList<>(array.size());
        for (JsonElement element : array) {
            if (!element.isJsonObject()) throw new IllegalArgumentException("each fact must be an object");
            JsonObject item = element.getAsJsonObject();
            if (item.size() != 2 || !item.has("category") || !item.has("text")) {
                throw new IllegalArgumentException("each fact needs only category and text");
            }
            if (!item.get("category").isJsonPrimitive()
                    || !item.get("category").getAsJsonPrimitive().isString()
                    || !item.get("text").isJsonPrimitive()
                    || !item.get("text").getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("fact category and text must be strings");
            }
            Category category = Category.parse(item.get("category").getAsString())
                    .orElseThrow(() -> new IllegalArgumentException("unknown fact category"));
            String text = item.get("text").getAsString().strip();
            if (text.isEmpty() || text.length() > Math.max(1, maxChars)) {
                throw new IllegalArgumentException("fact text is empty or too long");
            }
            if (unsafe(text)) throw new IllegalArgumentException("fact contains unsafe text");
            facts.add(new FactProposal(category, text));
        }
        return List.copyOf(facts);
    }

    private static List<TraitProposal> parseTraits(JsonElement element) {
        if (!element.isJsonObject()) throw new IllegalArgumentException("traits must be an object");
        JsonObject object = element.getAsJsonObject();
        if (object.size() > MAX_TRAIT_PROPOSALS) throw new IllegalArgumentException("too many trait proposals");
        List<TraitProposal> traits = new ArrayList<>(object.size());
        for (var entry : object.entrySet()) {
            Traits.Kind kind;
            try {
                kind = Traits.Kind.valueOf(entry.getKey().strip().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException unknown) {
                throw new IllegalArgumentException("unknown trait: " + entry.getKey());
            }
            JsonElement value = entry.getValue();
            if (value == null
                    || !value.isJsonPrimitive()
                    || !value.getAsJsonPrimitive().isNumber()) {
                throw new IllegalArgumentException("trait step must be an integer");
            }
            double raw = value.getAsDouble();
            int step = (int) raw;
            if (raw != step) throw new IllegalArgumentException("trait step must be an integer");
            traits.add(new TraitProposal(kind, step));
        }
        return List.copyOf(traits);
    }

    private static List<String> parseTopics(JsonElement element) {
        if (!element.isJsonArray()) throw new IllegalArgumentException("topics must be an array");
        var array = element.getAsJsonArray();
        if (array.size() > MAX_TOPIC_PROPOSALS) throw new IllegalArgumentException("too many topic proposals");
        List<String> topics = new ArrayList<>(array.size());
        for (JsonElement item : array) {
            if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("each topic must be a string");
            }
            String text = item.getAsString().strip();
            if (text.isEmpty() || text.length() > MAX_TOPIC_CHARS) {
                throw new IllegalArgumentException("topic text is empty or too long");
            }
            if (unsafe(text)) throw new IllegalArgumentException("topic contains unsafe text");
            topics.add(text);
        }
        return List.copyOf(topics);
    }
}
