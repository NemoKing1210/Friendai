package dev.friendai.agent.perception;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded storage facts for the perception prompt: a carrier the companion may inspect now, a remembered record whose
 * source is only evidence, and an inaccessible container whose contents are unknown. Only an observed entry may show
 * counts as withdrawable stock; an unknown one says so instead of pretending a remembered count is still there.
 */
public final class ContainerEvidence {
    public enum State {
        /** Read from the live container now. */
        OBSERVED,
        /** A remembered record only; not verified now. */
        REMEMBERED,
        /** The container cannot be inspected now, so its contents stay unknown. */
        UNKNOWN
    }

    /** One bounded storage row: where it is, how it is known and its top items when observed. */
    public record Known(State state, String label, int x, int y, int z, Map<String, Integer> items, double distance) {
        public Known {
            state = state == null ? State.UNKNOWN : state;
            label = label == null || label.isBlank() ? "container" : label.strip();
            items = items == null ? Map.of() : Map.copyOf(items);
            distance = Double.isNaN(distance) || distance < 0 ? 0.0 : distance;
        }

        public Known(State state, String label, int x, int y, int z, Map<String, Integer> items) {
            this(state, label, x, y, z, items, 0.0);
        }
    }

    private ContainerEvidence() {}

    /** The prompt line for the nearest bounded rows, or empty without any known container. */
    public static String promptLine(List<Known> rows) {
        if (rows == null || rows.isEmpty()) return "";
        List<Known> ordered = new ArrayList<>(rows);
        ordered.sort(Comparator.comparingDouble(Known::distance)
                .thenComparingInt(Known::x)
                .thenComparingInt(Known::y)
                .thenComparingInt(Known::z));
        StringBuilder out = new StringBuilder("Storage evidence:");
        int shown = 0;
        for (Known row : ordered) {
            if (shown++ >= 4) break;
            out.append("\n- ")
                    .append(row.label())
                    .append(" at ")
                    .append(row.x())
                    .append(' ')
                    .append(row.y())
                    .append(' ')
                    .append(row.z())
                    .append(": ");
            if (row.state() == State.OBSERVED) {
                out.append("observed now: ").append(row.items().isEmpty() ? "empty" : counts(row.items()));
            } else if (row.state() == State.REMEMBERED) {
                out.append("remembered, unverified: ").append(row.items().isEmpty() ? "unknown" : counts(row.items()));
            } else {
                out.append("unknown, cannot inspect now");
            }
        }
        if (ordered.size() > 4) out.append("\n- ").append(ordered.size() - 4).append(" more not shown");
        return out.toString();
    }

    private static String counts(Map<String, Integer> items) {
        Map<String, Integer> sorted = new LinkedHashMap<>();
        items.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue()
                        .reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(6)
                .forEach(entry -> sorted.put(entry.getKey(), entry.getValue()));
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Integer> entry : sorted.entrySet()) {
            if (!out.isEmpty()) out.append(", ");
            out.append(entry.getKey()).append('×').append(entry.getValue());
        }
        return out.toString();
    }
}
