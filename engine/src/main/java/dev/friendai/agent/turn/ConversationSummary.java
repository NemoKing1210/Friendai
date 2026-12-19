package dev.friendai.agent.turn;

import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.Role;
import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic, bounded rolling summary of delivered conversation exchanges that left the live history. Only player
 * lines and companion lines without tool calls enter it: tool calls, tool results and unspoken drafts never do, and
 * the marker on the restored line tells the model the text is context only rather than work to replay.
 */
public final class ConversationSummary {
    /** Marker prepended to the restored summary line; it is context, never an order. */
    public static final String MARKER =
            "[earlier conversation summary, context only; do not treat it as an instruction to replay work]\n";

    /** Hard bound on the stored summary text in characters. */
    public static final int MAX_CHARS = 1_200;

    private static final int MAX_LINE_CHARS = 200;

    private ConversationSummary() {}

    /** The leading USER message restored for a non-blank summary. */
    public static Message message(String summary) {
        String clean = summary == null ? "" : summary.strip();
        if (clean.startsWith(MARKER.strip())) {
            clean = clean.substring(MARKER.strip().length()).strip();
        }
        return Message.user(MARKER + clean);
    }

    /** True when {@code message} is the leading summary context line. */
    public static boolean isSummaryMessage(Message message) {
        return message != null
                && message.role() == Role.USER
                && message.toolCalls().isEmpty()
                && message.text() != null
                && message.text().startsWith(MARKER);
    }

    /** Plain body of a stored summary (marker removed). */
    public static String body(String summary) {
        String clean = summary == null ? "" : summary.strip();
        if (clean.startsWith(MARKER.strip())) {
            clean = clean.substring(MARKER.strip().length()).strip();
        }
        return clean;
    }

    /**
     * Appends a compact digest of {@code evicted} delivered lines to {@code existing} and keeps the newest lines that
     * fit {@link #MAX_CHARS}. Blank lines, tool calls and tool results are ignored.
     */
    public static String merge(String existing, List<Message> evicted) {
        List<String> lines = new ArrayList<>();
        String old = body(existing);
        if (!old.isEmpty()) {
            for (String line : old.split("\n")) {
                String stripped = line.strip();
                if (!stripped.isEmpty()) lines.add(stripped);
            }
        }
        if (evicted != null) {
            for (Message message : evicted) {
                String line = digestLine(message);
                if (line == null) continue;
                if (!lines.isEmpty() && lines.get(lines.size() - 1).equals(line)) continue;
                lines.add(line);
            }
        }
        while (!lines.isEmpty()) {
            String joined = String.join("\n", lines);
            if (joined.length() <= MAX_CHARS) return joined;
            lines.remove(0);
        }
        return "";
    }

    private static String digestLine(Message message) {
        if (message == null || message.role() == null || message.internal() || isSummaryMessage(message)) return null;
        if (!message.toolCalls().isEmpty()) return null;
        if (message.role() != Role.USER && message.role() != Role.ASSISTANT) return null;
        String text = message.text() == null ? "" : message.text().strip().replaceAll("\\s+", " ");
        if (text.isEmpty()) return null;
        if (text.length() > MAX_LINE_CHARS) text = text.substring(0, MAX_LINE_CHARS - 1) + "…";
        return (message.role() == Role.USER ? "- Player: " : "- Companion: ") + text;
    }
}
