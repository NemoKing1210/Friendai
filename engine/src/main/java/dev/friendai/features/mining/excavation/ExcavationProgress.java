package dev.friendai.features.mining.excavation;

import java.util.LinkedHashMap;
import java.util.Map;

/** Counters for one excavation; the report is built only from these values. */
public final class ExcavationProgress {
    private int attempted;
    private int broken;
    private int skipped;
    private int refused;
    private int ticks;
    private final Map<String, Integer> taken = new LinkedHashMap<>();
    private final Map<String, Integer> reasons = new LinkedHashMap<>();
    /** Refusals only, separate from skips, so a partial dig can name the wall that stopped it. */
    private final Map<String, Integer> refusals = new LinkedHashMap<>();

    public void markAttempted() {
        attempted++;
    }

    public void markBroken() {
        broken++;
    }

    public void markSkipped(String reason) {
        skipped++;
        reasons.merge(reason, 1, Integer::sum);
    }

    public void markRefused(String reason) {
        refused++;
        reasons.merge(reason, 1, Integer::sum);
        refusals.merge(reason, 1, Integer::sum);
    }

    public void markTick() {
        ticks++;
    }

    public void addTaken(String itemId, int count) {
        if (itemId != null && count > 0) {
            taken.merge(itemId, count, Integer::sum);
        }
    }

    public int attempted() {
        return attempted;
    }

    public int broken() {
        return broken;
    }

    public int skipped() {
        return skipped;
    }

    public int refused() {
        return refused;
    }

    public int ticks() {
        return ticks;
    }

    public Map<String, Integer> taken() {
        return Map.copyOf(taken);
    }

    public Map<String, Integer> reasons() {
        return Map.copyOf(reasons);
    }

    /**
     * The refusals that kept cells solid, most frequent first and at most three, as
     * {@code reason (count), ...}. Empty when nothing was refused: a skip is not a refusal.
     */
    public String refusalSummary() {
        if (refusals.isEmpty()) return "";
        return refusals.entrySet().stream()
                .sorted((left, right) -> {
                    int byCount = Integer.compare(right.getValue(), left.getValue());
                    return byCount != 0 ? byCount : left.getKey().compareTo(right.getKey());
                })
                .limit(3)
                .map(entry -> entry.getKey() + " (" + entry.getValue() + ")")
                .collect(java.util.stream.Collectors.joining(", "));
    }

    /** Restores the counters of a checkpoint; used only by the adapter's decoder. */
    public void restore(int broken, int skipped, Map<String, Integer> taken) {
        this.broken = Math.max(0, broken);
        this.skipped = Math.max(0, skipped);
        if (taken != null) {
            taken.forEach(this::addTaken);
        }
    }
}
