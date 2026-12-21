package dev.friendai.presentation.companion;

import java.util.List;

/**
 * One job of the companion's queue as the menu draws it in the chain view.
 * {@code planId} is 0 for a direct job; {@code state} is the lower-case {@code JobState} name, with
 * {@code blocked} for a pending job that cannot start yet and {@code ready} for one that can.
 * {@code progressDone}/{@code progressTotal} carry a structured plan's real cursor progress on its synthetic row;
 * both are 0 on a job row and on a plan whose progress cannot be measured.
 * {@code noteMessage} is the structured, translatable form of the reason the row shows; the client renders its key
 * so a non-English player reads the note in their own language, and {@code note} keeps the exact English sentence the
 * model and the log have always seen.
 */
public record QueueRow(
        long id,
        long planId,
        String planGoal,
        String planStatus,
        String tool,
        String args,
        String state,
        String note,
        List<Long> after,
        int attempts,
        int maxAttempts,
        int priority,
        int progressDone,
        int progressTotal,
        QueueNote noteMessage) {
    /** A job row or a plan without a measured progress ratio. */
    public QueueRow(
            long id,
            long planId,
            String planGoal,
            String planStatus,
            String tool,
            String args,
            String state,
            String note,
            List<Long> after,
            int attempts,
            int maxAttempts,
            int priority) {
        this(id, planId, planGoal, planStatus, tool, args, state, note, after, attempts, maxAttempts, priority, 0, 0);
    }

    /** The same row with a measured progress ratio but no structured note. */
    public QueueRow(
            long id,
            long planId,
            String planGoal,
            String planStatus,
            String tool,
            String args,
            String state,
            String note,
            List<Long> after,
            int attempts,
            int maxAttempts,
            int priority,
            int progressDone,
            int progressTotal) {
        this(
                id,
                planId,
                planGoal,
                planStatus,
                tool,
                args,
                state,
                note,
                after,
                attempts,
                maxAttempts,
                priority,
                progressDone,
                progressTotal,
                QueueNote.EMPTY);
    }

    public QueueRow {
        planGoal = planGoal == null ? "" : planGoal;
        planStatus = planStatus == null ? "" : planStatus;
        tool = tool == null ? "" : tool;
        args = args == null ? "" : args;
        state = state == null ? "" : state;
        note = note == null ? "" : note;
        after = after == null ? List.of() : List.copyOf(after);
        progressDone = Math.max(0, progressDone);
        progressTotal = Math.max(0, progressTotal);
        noteMessage = noteMessage == null ? QueueNote.EMPTY : noteMessage;
    }

    /** A structured plan's measured progress, or false when the row carries none. */
    public boolean hasProgress() {
        return progressTotal > 0;
    }
}
