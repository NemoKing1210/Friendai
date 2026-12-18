package dev.friendai.features.companion.view;

import java.util.List;

/**
 * One bounded view of the owner's active or most recent crew plan for the companion menu: overall verified counts,
 * per-worker receipts and the running assignments. Deliberately small and derived from the in-memory team run;
 * nothing here is persisted and no diagnostic text is included.
 */
public record TeamPlanView(
        boolean present,
        boolean active,
        boolean complete,
        int workers,
        int requested,
        int verified,
        int remaining,
        int blocked,
        List<Row> rows) {
    public static final int MAX_ROWS = 16;
    public static final int MAX_TEXT_BYTES = 128;
    public static final TeamPlanView EMPTY = new TeamPlanView(false, false, true, 0, 0, 0, 0, 0, List.of());

    public TeamPlanView {
        rows = rows == null ? List.of() : List.copyOf(rows);
    }

    /** One worker's assignment or receipt row; {@code state} is a neutral code such as running, done or blocked. */
    public record Row(
            String worker,
            String itemId,
            int requested,
            int verified,
            boolean blocked,
            String evidence,
            String state) {}
}
