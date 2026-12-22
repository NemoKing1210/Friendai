package dev.friendai.agent.turn;

import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.Role;
import java.util.ArrayList;
import java.util.List;

/**
 * Bounded in-memory history. Trimming drops whole leading turns (a USER message — a real order or the opening line
 * of an event-only turn — and everything up to the next one), so the history never starts with a tool result or an
 * assistant tool call whose results were cut off — providers reject such history. A mid-turn machine note is not a
 * boundary, so the turn in progress is never dropped and a long tool loop can temporarily exceed the limit.
 */
public final class ConversationMemory {
    /** At most this many evicted messages are kept for the next rolling summary update. */
    private static final int MAX_EVICTED = 64;

    private int maxMessages;
    /** Input token cap; 0 means the message count alone bounds the history. */
    private int tokenBudget;

    private final List<Message> messages = new ArrayList<>();
    private final List<Message> evicted = new ArrayList<>();

    public ConversationMemory(int maxMessages) {
        this(maxMessages, 0);
    }

    public ConversationMemory(int maxMessages, int tokenBudget) {
        this.maxMessages = Math.max(1, maxMessages);
        this.tokenBudget = Math.max(0, tokenBudget);
    }

    public void add(Message m) {
        messages.add(m);
        trim();
        // History that never started with a USER message (it cannot be built through the brain) is repaired.
        while (!messages.isEmpty() && messages.get(0).role() != Role.USER && nextUserIndexAfterHead() > 0) {
            messages.remove(0);
        }
    }

    /** Applies newly loaded limits and immediately trims the stored history to them. */
    public void setLimits(int maxMessages, int tokenBudget) {
        this.maxMessages = Math.max(1, maxMessages);
        this.tokenBudget = Math.max(0, tokenBudget);
        trim();
    }

    private void trim() {
        while (overLimit()) {
            int nextTurn = nextUserIndexAfterHead();
            if (nextTurn < 0) {
                break;
            }
            recordEvicted(messages.subList(0, nextTurn));
            messages.subList(0, nextTurn).clear();
        }
    }

    private boolean overLimit() {
        if (messages.size() > maxMessages) return true;
        return tokenBudget > 0 && RequestBudget.estimateHistoryTokens(messages) > tokenBudget;
    }

    private void recordEvicted(List<Message> dropped) {
        for (Message message : dropped) {
            evicted.add(message);
        }
        while (evicted.size() > MAX_EVICTED) {
            evicted.remove(0);
        }
    }

    /** Messages dropped by trimming since the last drain, oldest first; the caller merges them into a summary. */
    public List<Message> drainEvicted() {
        if (evicted.isEmpty()) return List.of();
        List<Message> copy = List.copyOf(evicted);
        evicted.clear();
        return copy;
    }

    /** Drops recorded evictions without summarizing them (used after seeding from a restored summary). */
    public void clearEvicted() {
        evicted.clear();
    }

    /**
     * Rewrites the text of one stored message in place, keeping its role, its call ids and its position. Used when a
     * later fact — a tool call that failed — turns out to contradict prose that was held back from the owner: the
     * provider still needs the assistant envelope that introduced those calls, but the withheld sentence must not
     * come back as something the companion has already said.
     */
    public void amendText(Message message, String text) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i) == message) {
                messages.set(
                        i,
                        new Message(
                                message.role(),
                                text,
                                message.toolCalls(),
                                message.toolCallId(),
                                message.toolName(),
                                message.internal(),
                                message.opensTurn()));
                return;
            }
        }
    }

    private int nextUserIndexAfterHead() {
        for (int i = 1; i < messages.size(); i++) {
            Message message = messages.get(i);
            if (message.role() == Role.USER && (!message.internal() || message.opensEventTurn())) {
                return i;
            }
        }
        return -1;
    }

    public List<Message> snapshot() {
        return new ArrayList<>(messages);
    }

    /**
     * Starts the conversation from lines an earlier session delivered. The same whole-turn trim applies, so a
     * seeded history obeys the rules a live one does: it never exceeds the limit and never starts with a tool
     * result or an assistant message whose call was cut off.
     */
    public void seed(List<Message> initial) {
        messages.clear();
        evicted.clear();
        if (initial == null) {
            return;
        }
        for (Message message : initial) {
            if (message != null) {
                add(message);
            }
        }
        evicted.clear();
    }

    public void clear() {
        messages.clear();
        evicted.clear();
    }
}
