package dev.friendai.features.memory;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.features.memory.transcript.Speaker;
import java.util.ArrayList;
import java.util.List;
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

    public record Line(Speaker speaker, String text) {
        public Line {
            if (speaker == null) throw new IllegalArgumentException("speaker is required");
            text = text == null ? "" : text;
        }
    }

    public record FactProposal(Category category, String text) {
        public FactProposal {
            if (category == null) throw new IllegalArgumentException("category is required");
            if (text == null || text.isBlank()) throw new IllegalArgumentException("text is required");
        }
    }

    /** Bounded per-owner pending journal. Server-thread owned; a failed pass leaves it untouched. */
    public static final class Journal {
        private final List<Line> pending = new ArrayList<>();
        private int playerLines;
        private boolean sessionStartDue;

        public void record(Speaker speaker, String text) {
            if (text == null || text.isBlank()) return;
            String clean = text.strip().replaceAll("\\s+", " ");
            if (clean.length() > MAX_LINE_CHARS) clean = clean.substring(0, MAX_LINE_CHARS);
            pending.add(new Line(speaker, clean));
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
     * Parses the strict response object {@code {"facts":[{"category":"NOTE","text":"..."}]}}. Any malformed object,
     * unknown key, missing field, unknown category, oversized item, duplicate key or unsafe text rejects the whole
     * response, so a partially trusted reply is never applied.
     */
    public static List<FactProposal> parse(String response, int maxFacts, int maxChars) {
        if (response == null || response.isBlank()) throw new IllegalArgumentException("empty extraction response");
        JsonElement root;
        try {
            root = JsonParser.parseString(response);
        } catch (RuntimeException malformed) {
            throw new IllegalArgumentException("extraction response is not JSON");
        }
        if (!root.isJsonObject()) throw new IllegalArgumentException("extraction response must be an object");
        JsonObject object = root.getAsJsonObject();
        if (object.size() != 1 || !object.has("facts") || !object.get("facts").isJsonArray()) {
            throw new IllegalArgumentException("extraction response needs only a facts array");
        }
        var array = object.getAsJsonArray("facts");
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
}
