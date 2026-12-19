package dev.friendai.agent.perception;

import dev.friendai.features.combat.Threat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure change summary between two perception snapshots, rendered as one bounded {@code Since last look: ...} line.
 * The baseline is cleared by a reset condition: first look, death, dimension change, owner change or a teleport jump.
 */
public final class PerceptionDelta {
    /** A movement larger than this many blocks between observations is treated as a teleport and resets the baseline. */
    public static final double TELEPORT_DISTANCE = 32.0;

    /** Most change clauses kept on the line. */
    public static final int MAX_CLAUSES = 7;

    /** Hard character cap for the whole line. */
    public static final int MAX_TEXT = 280;

    /** The minimum movement reported as a change. */
    public static final double MIN_MOVE = 0.5;

    /** Per-map diff entries shown before a remainder count. */
    private static final int MAX_MAP_CHANGES = 3;

    /** Identity of the observation behind a snapshot, used to decide whether the baseline stays valid. */
    public record Context(String dimension, String position, UUID owner, boolean alive) {}

    private PerceptionDelta() {}

    /** Whether a delta may not be shown against {@code previous}: first look, death, dimension/owner change or teleport. */
    public static boolean resets(Context previous, Context current) {
        if (previous == null || current == null || !current.alive() || !previous.alive()) {
            return true;
        }
        if (!Objects.equals(previous.dimension(), current.dimension())) {
            return true;
        }
        if (!Objects.equals(previous.owner(), current.owner())) {
            return true;
        }
        double[] before = position(previous.position());
        double[] after = position(current.position());
        return before != null && after != null && distance(before, after) > TELEPORT_DISTANCE;
    }

    /**
     * The bounded {@code Since last look: ...} line, or the empty string when nothing changed or the baseline resets.
     */
    public static String delta(
            PerceptionSnapshot previous, PerceptionSnapshot current, Context previousContext, Context currentContext) {
        if (previous == null || current == null || resets(previousContext, currentContext)) {
            return "";
        }
        List<String> clauses = new ArrayList<>();
        if (previous.health() != current.health() || previous.maxHealth() != current.maxHealth()) {
            clauses.add("health "
                    + PerceptionSnapshot.number(previous.health())
                    + '/'
                    + PerceptionSnapshot.number(previous.maxHealth())
                    + " -> "
                    + PerceptionSnapshot.number(current.health())
                    + '/'
                    + PerceptionSnapshot.number(current.maxHealth()));
        }
        if (previous.food() != current.food()) {
            clauses.add("food " + previous.food() + " -> " + current.food());
        }
        String threats = signedDiff(threatCounts(previous.threats()), threatCounts(current.threats()));
        if (!threats.isEmpty()) {
            clauses.add("threats " + threats);
        }
        String inventory = signedDiff(previous.inventory(), current.inventory());
        if (!inventory.isEmpty()) {
            clauses.add("inventory " + inventory);
        }
        String blocks = signedDiff(previous.nearbyBlocks(), current.nearbyBlocks());
        if (!blocks.isEmpty()) {
            clauses.add("nearby blocks " + blocks);
        }
        String entities = signedDiff(previous.nearbyEntities(), current.nearbyEntities());
        if (!entities.isEmpty()) {
            clauses.add("nearby entities " + entities);
        }
        double[] before = position(previous.position());
        double[] after = position(current.position());
        if (before != null && after != null) {
            double moved = distance(before, after);
            if (moved >= MIN_MOVE) {
                clauses.add("moved " + String.format(java.util.Locale.ROOT, "%.1f", moved) + " blocks");
            }
        }
        if (clauses.isEmpty()) {
            return "";
        }
        int shown = Math.min(MAX_CLAUSES, clauses.size());
        StringBuilder line = new StringBuilder("Since last look: ");
        for (int i = 0; i < shown; i++) {
            if (i > 0) {
                line.append("; ");
            }
            line.append(clauses.get(i));
        }
        if (clauses.size() > shown) {
            line.append("; (+").append(clauses.size() - shown).append(" more)");
        }
        if (line.length() > MAX_TEXT) {
            line.setLength(MAX_TEXT - 3);
            line.append("...");
        }
        return line.toString();
    }

    private static Map<String, Integer> threatCounts(List<Threat> threats) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        if (threats != null) {
            for (Threat threat : threats) {
                if (threat != null) {
                    counts.merge(threat.type(), 1, Integer::sum);
                }
            }
        }
        return counts;
    }

    private static String signedDiff(Map<String, Integer> before, Map<String, Integer> after) {
        Map<String, Integer> left = before == null ? Map.of() : before;
        Map<String, Integer> right = after == null ? Map.of() : after;
        List<String> changes = new ArrayList<>();
        java.util.TreeSet<String> names = new java.util.TreeSet<>(left.keySet());
        names.addAll(right.keySet());
        for (String name : names) {
            int was = left.getOrDefault(name, 0);
            int now = right.getOrDefault(name, 0);
            if (was == now) {
                continue;
            }
            if (now > was) {
                changes.add("+" + name + "×" + (now - was));
            } else {
                changes.add("-" + name + "×" + (was - now));
            }
        }
        if (changes.isEmpty()) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        int shown = Math.min(MAX_MAP_CHANGES, changes.size());
        for (int i = 0; i < shown; i++) {
            if (i > 0) {
                text.append(", ");
            }
            text.append(changes.get(i));
        }
        if (changes.size() > shown) {
            text.append(" (+").append(changes.size() - shown).append(" more)");
        }
        return text.toString();
    }

    private static double[] position(String text) {
        if (text == null) {
            return null;
        }
        String[] parts = text.trim().split("\\s+");
        if (parts.length != 3) {
            return null;
        }
        try {
            return new double[] {
                Double.parseDouble(parts[0]), Double.parseDouble(parts[1]), Double.parseDouble(parts[2])
            };
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private static double distance(double[] a, double[] b) {
        double dx = a[0] - b[0];
        double dy = a[1] - b[1];
        double dz = a[2] - b[2];
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
