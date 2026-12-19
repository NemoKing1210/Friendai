package dev.friendai.features.social;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Bounded, pure policy for unprompted combat lines beside {@link ConversationCadence}: routine fight and danger
 * news is coalesced into at most one line per window, while an urgent warning (real danger to the owner or
 * companion) still gets through sooner. Stateful in memory only, never persisted.
 */
public final class CombatCommentary {
    /** At most one routine combat line per this many ticks (30 seconds). */
    public static final int ROUTINE_WINDOW_TICKS = 600;

    /** Urgent warnings keep a short spacing so one retreat does not flood the log. */
    public static final int URGENT_GAP_TICKS = 100;

    /** Most distinct mob kinds named in one grouped danger sentence. */
    public static final int MAX_KINDS = 3;

    public enum Urgency {
        ROUTINE,
        URGENT
    }

    private int lastRoutineTick = Integer.MIN_VALUE / 2;
    private int lastUrgentTick = Integer.MIN_VALUE / 2;

    /** Whether a line of this urgency may be posted at {@code tick}. */
    public boolean allowed(Urgency urgency, int tick) {
        if (urgency == Urgency.URGENT) {
            return tick - lastUrgentTick >= URGENT_GAP_TICKS || tick < lastUrgentTick;
        }
        return tick - lastRoutineTick >= ROUTINE_WINDOW_TICKS || tick < lastRoutineTick;
    }

    /** Records that a line of this urgency was actually posted at {@code tick}. */
    public void record(Urgency urgency, int tick) {
        if (urgency == Urgency.URGENT) {
            lastUrgentTick = tick;
        } else {
            lastRoutineTick = tick;
        }
    }

    /** Retreating is an urgent warning; fight start/end and out-of-arrows are routine news. */
    public static Urgency noticeUrgency(String text) {
        return isRetreat(text) ? Urgency.URGENT : Urgency.ROUTINE;
    }

    /** Whether a controller notice is an unprompted combat line subject to the commentary policy. */
    public static boolean isCombatNotice(String text) {
        if (text == null) {
            return false;
        }
        return isRetreat(text)
                || text.startsWith("out of arrows;")
                || text.startsWith("fight over:")
                || text.startsWith("guarding: attacking a ")
                || (text.startsWith("a ")
                        && (text.contains(" attacked me; fighting back")
                                || text.endsWith("; defending")
                                || text.endsWith("is attacking a teammate; defending them")));
    }

    private static boolean isRetreat(String text) {
        return text != null && text.startsWith("retreating:");
    }

    /**
     * One bounded structured fact for a group of nearby hostile labels, e.g. {@code nearby hostile mobs: 2 zombies
     * and a skeleton}. The model phrases any warning itself. Duplicates are counted, at most {@link #MAX_KINDS}
     * kinds are named and the rest becomes a count; empty input yields the empty string.
     */
    public static String dangerFact(List<String> labels) {
        if (labels == null || labels.isEmpty()) {
            return "";
        }
        Map<String, Integer> counts = new TreeMap<>();
        for (String label : labels) {
            if (label == null || label.isBlank()) {
                continue;
            }
            counts.merge(label.strip(), 1, Integer::sum);
        }
        if (counts.isEmpty()) {
            return "";
        }
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(counts.entrySet());
        sorted.sort((a, b) -> {
            int byCount = Integer.compare(b.getValue(), a.getValue());
            return byCount != 0 ? byCount : a.getKey().compareTo(b.getKey());
        });
        List<String> parts = new ArrayList<>();
        int shown = 0;
        for (Map.Entry<String, Integer> entry : sorted) {
            if (shown >= MAX_KINDS) {
                break;
            }
            parts.add(phrase(entry.getKey(), entry.getValue()));
            shown++;
        }
        String joined;
        if (parts.size() == 1) {
            joined = parts.getFirst();
        } else if (parts.size() == 2) {
            joined = parts.getFirst() + " and " + parts.get(1);
        } else {
            joined = String.join(", ", parts.subList(0, parts.size() - 1)) + " and " + parts.getLast();
        }
        int extra = 0;
        for (int i = shown; i < sorted.size(); i++) {
            extra += sorted.get(i).getValue();
        }
        return "nearby hostile mobs: " + joined + (extra > 0 ? " (+" + extra + " more)" : "");
    }

    private static String phrase(String label, int count) {
        return count == 1 ? "a " + label : count + " " + plural(label);
    }

    private static String plural(String label) {
        if (label.endsWith("y") && label.length() > 1 && "aeiou".indexOf(label.charAt(label.length() - 2)) < 0) {
            return label.substring(0, label.length() - 1) + "ies";
        }
        return label + "s";
    }
}
