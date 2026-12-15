package dev.friendai.protocol.control;

import dev.friendai.features.memory.MenuStatus;
import dev.friendai.foundation.text.UserMessage;

/**
 * One answer to a menu action, drawn where the action was taken instead of only in the action bar. The Tasks tab uses
 * it to explain, in the row the owner just pressed Retry on, why that row did not run.
 *
 * <p>A separate frame rather than a field of the snapshot: the snapshot is a wide record every menu reads, while this
 * is one short line about one row, and an older client simply never receives it.
 *
 * @param jobId the history row the answer belongs to, so a stale notice is never drawn under another row
 */
public record MenuNoticeView(long jobId, boolean ok, UserMessage message) {
    public static final int MAX_FRAME_BYTES = 4_096;
    /** The control view operation for a menu notice; 131 keeps the snapshot, terrain map and roster page unchanged. */
    public static final int OPERATION = 131;

    public MenuNoticeView {
        if (jobId < 0) throw new IllegalArgumentException("notice job id cannot be negative");
        if (message == null) throw new IllegalArgumentException("a notice needs a message");
    }

    /** The status shape the shared bounded status body already encodes. */
    public MenuStatus status() {
        return new MenuStatus(ok, message);
    }
}
