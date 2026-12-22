package dev.friendai.agent.llm.model;

import java.util.List;

public record Message(
        Role role,
        String text,
        List<ToolCall> toolCalls,
        String toolCallId,
        String toolName,
        boolean internal,
        boolean opensTurn) {
    public Message(Role role, String text, List<ToolCall> toolCalls, String toolCallId, String toolName) {
        this(role, text, toolCalls, toolCallId, toolName, false);
    }

    public Message {
        text = text == null ? "" : text;
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
    }

    public Message(
            Role role, String text, List<ToolCall> toolCalls, String toolCallId, String toolName, boolean internal) {
        this(role, text, toolCalls, toolCallId, toolName, internal, false);
    }

    public static Message user(String text) {
        return new Message(Role.USER, text, List.of(), null, null, false);
    }

    /** A mid-turn machine note carried as a USER message; trimming never treats it as a new exchange. */
    public static Message internalUser(String text) {
        return new Message(Role.USER, text, List.of(), null, null, true);
    }

    /**
     * The opening line of a turn that carries only automatic events. The turn is synthetic, but it is complete, so
     * trimming may drop it as a whole; a mid-turn machine note ({@link #internalUser(String)}) may not.
     */
    public static Message eventTurn(String text) {
        return new Message(Role.USER, text, List.of(), null, null, true, true);
    }

    /** True only for the opening line of an event-only turn; see {@link #eventTurn(String)}. */
    public boolean opensEventTurn() {
        return opensTurn && internal && role == Role.USER;
    }

    public static Message assistant(String text, List<ToolCall> calls) {
        return new Message(Role.ASSISTANT, text, calls, null, null, false);
    }

    public static Message toolResult(String toolCallId, String toolName, String content) {
        return new Message(Role.TOOL, content, List.of(), toolCallId, toolName, false);
    }
}
