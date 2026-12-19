package dev.friendai.server.agent;

import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.Role;
import dev.friendai.agent.turn.RequestBudget;
import dev.friendai.features.memory.transcript.Speaker;
import dev.friendai.features.memory.transcript.TranscriptEntry;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns transcript rows into the chat history a recreated conversation starts from.
 *
 * <p>The transcript is newest-first and the history is oldest-first, so the selection is reversed. Only text
 * becomes a message: a {@link Speaker#PLAYER} row is a player line and a {@link Speaker#COMPANION} row is a line
 * that was actually spoken, which is why no tool call, tool result or unspoken draft can ever be restored. The
 * restored history must start at a player line, because providers reject a history that opens with an assistant
 * message; leading companion rows are dropped rather than guessed at.
 */
public final class RecentConversation {

    private RecentConversation() {}

    /** At most {@code maxMessages} of the newest rows, oldest first, starting at a player line. */
    public static List<Message> messages(List<TranscriptEntry> newestFirst, int maxMessages) {
        return messages(newestFirst, maxMessages, false);
    }

    /**
     * The same selection for a turn of one privacy. A broadcast turn keeps only broadcast rows, so a whisper the
     * player gave privately is never re-read into a public request; a private turn keeps both, because the speaker
     * was party to everything said.
     */
    public static List<Message> messages(List<TranscriptEntry> newestFirst, int maxMessages, boolean privateTurn) {
        return messages(newestFirst, maxMessages, privateTurn, 0);
    }

    /**
     * The same selection bounded by the model's history token budget as well as the message cap. Newer rows win;
     * the newest fitting exchange stays even when one message alone exceeds the budget, so the normal request
     * refusal reports it instead of silently returning nothing.
     */
    public static List<Message> messages(
            List<TranscriptEntry> newestFirst, int maxMessages, boolean privateTurn, int tokenBudget) {
        if (newestFirst == null || newestFirst.isEmpty() || maxMessages < 1) {
            return List.of();
        }
        List<TranscriptEntry> visible = new ArrayList<>(newestFirst.size());
        for (TranscriptEntry entry : newestFirst) {
            if (entry != null && (privateTurn || entry.audience().broadcast())) {
                visible.add(entry);
            }
        }
        List<Message> newest = new ArrayList<>();
        int used = 0;
        for (TranscriptEntry entry : visible) {
            if (newest.size() >= maxMessages) break;
            if (entry == null || entry.text() == null || entry.text().isBlank()) continue;
            Message message = entry.speaker() == Speaker.PLAYER
                    ? Message.user(entry.text())
                    : Message.assistant(entry.text(), List.of());
            int cost = RequestBudget.estimateTokens(message);
            if (tokenBudget > 0 && !newest.isEmpty() && used + cost > tokenBudget) break;
            newest.add(message);
            used += cost;
        }
        List<Message> messages = new ArrayList<>(newest.size());
        for (int i = newest.size() - 1; i >= 0; i--) {
            messages.add(newest.get(i));
        }
        int start = 0;
        while (start < messages.size() && messages.get(start).role() != Role.USER) {
            start++;
        }
        return start == messages.size() ? List.of() : List.copyOf(messages.subList(start, messages.size()));
    }
}
