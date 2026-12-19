package dev.friendai.features.survival;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Bounded per-owner record of the owner's recent death places: dimension, position, cause, time and a short bounded
 * drop summary. Pure policy shared by the server store, guide task and recovery view; secrets and URLs are masked
 * before anything is stored or rendered, and only the owner may read the list.
 */
public final class OwnerDeathLog {
    public static final int MAX_ENTRIES = 10;
    public static final int MAX_DROPS = 8;
    public static final int MAX_TEXT_CHARS = 160;
    private static final Pattern SECRET = Pattern.compile(
            "(?i)(\\bsk-[a-z0-9_-]{8,}|\\bbearer\\s+\\S+|\\bapi[_-]?key\\s*[:=]\\s*\\S+|\\bpassword\\s*[:=]\\s*\\S+|\\btoken\\s*[:=]\\s*\\S+)");
    private static final Pattern URL = Pattern.compile("(?i)(https?://\\S+|www\\.\\S+)");
    private static final Pattern CONTROLS = Pattern.compile("[\\p{Cntrl}]");

    public enum Guidance {
        SAME_DIMENSION,
        PORTAL_ROUTE,
        REFUSED_OTHER_DIMENSION
    }

    public record Entry(String dimension, int x, int y, int z, String cause, List<String> drops, long atMillis) {
        public Entry {
            dimension = cleanText(dimension, 80);
            cause = cleanText(cause, MAX_TEXT_CHARS);
            List<String> bounded = new ArrayList<>();
            if (drops != null) {
                for (String drop : drops) {
                    String cleaned = cleanText(drop, 64);
                    if (!cleaned.isEmpty() && bounded.size() < MAX_DROPS) bounded.add(cleaned);
                }
            }
            drops = List.copyOf(bounded);
        }

        public String describe() {
            String how = cause.isEmpty() ? "" : ", " + cause;
            String lost = drops.isEmpty() ? "" : ", dropped " + String.join(", ", drops);
            return x + " " + y + " " + z + " in " + dimension + how + lost;
        }
    }

    private OwnerDeathLog() {}

    /** Appends one death, evicting the oldest beyond {@link #MAX_ENTRIES}. */
    public static List<Entry> record(List<Entry> current, Entry entry) {
        if (entry == null) return current == null ? List.of() : List.copyOf(current);
        List<Entry> next = new ArrayList<>(current == null ? List.of() : current);
        next.add(entry);
        while (next.size() > MAX_ENTRIES) next.removeFirst();
        return List.copyOf(next);
    }

    /** Index 1 is the newest death; empty when out of range. */
    public static java.util.Optional<Entry> select(List<Entry> entries, int newestIndex) {
        if (entries == null || entries.isEmpty() || newestIndex < 1 || newestIndex > entries.size()) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(entries.get(entries.size() - newestIndex));
    }

    public static java.util.Optional<Entry> latest(List<Entry> entries) {
        return select(entries, 1);
    }

    /** Forgets by newest-first index (1 is newest), returning the new bounded list. */
    public static List<Entry> forget(List<Entry> entries, int newestIndex) {
        if (entries == null || entries.isEmpty() || newestIndex < 1 || newestIndex > entries.size()) {
            return entries == null ? List.of() : List.copyOf(entries);
        }
        List<Entry> next = new ArrayList<>(entries);
        next.remove(next.size() - newestIndex);
        return List.copyOf(next);
    }

    /** A death in another dimension may be visited only through an allowed portal route. */
    public static Guidance guidance(Entry entry, String currentDimension, boolean portalAvailable) {
        if (entry == null || currentDimension == null || currentDimension.equals(entry.dimension())) {
            return Guidance.SAME_DIMENSION;
        }
        return portalAvailable ? Guidance.PORTAL_ROUTE : Guidance.REFUSED_OTHER_DIMENSION;
    }

    /** Masks credentials, URLs and control characters from free text. */
    public static String cleanText(String raw, int maxChars) {
        if (raw == null) return "";
        String text = CONTROLS.matcher(raw).replaceAll(" ");
        text = SECRET.matcher(text).replaceAll("***");
        text = URL.matcher(text).replaceAll("***");
        text = text.strip().replaceAll("\\s+", " ");
        if (text.length() > Math.max(1, maxChars)) text = text.substring(0, Math.max(1, maxChars));
        return text;
    }
}
