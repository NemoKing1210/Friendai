package dev.friendai.agent.chat;

import dev.friendai.agent.llm.model.ToolCall;
import java.util.Optional;

/**
 * Legacy entry point for chat shortcuts. No chat phrase starts a task before the model interprets it; explicit
 * controls (the companion menu, {@code /friendai stop} and other commands) work without a provider.
 */
public final class LocalOrders {
    private LocalOrders() {}

    /** Ordinary chat never becomes a direct tool call here. */
    public static Optional<ToolCall> parse(String text) {
        return Optional.empty();
    }
}
