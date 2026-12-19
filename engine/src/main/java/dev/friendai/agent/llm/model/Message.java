package dev.friendai.agent.llm.model;

import java.util.List;

public record Message(
        Role role, String text, List<ToolCall> toolCalls, String toolCallId, String toolName, boolean internal) {
    public Message(Role role, String text, List<ToolCall> toolCalls, String toolCallId, String toolName) {
        this(role, text, toolCalls, toolCallId, toolName, false);
    }

    public Message {
        text = text == null ? "" : text;
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
    }

    public static Message user(String text) {
        return new Message(Role.USER, text, List.of(), null, null, false);
    }

    /** A mid-turn machine note carried as a USER message; trimming never treats it as a new exchange. */
    public static Message internalUser(String text) {
        return new Message(Role.USER, text, List.of(), null, null, true);
    }

    public static Message assistant(String text, List<ToolCall> calls) {
        return new Message(Role.ASSISTANT, text, calls, null, null, false);
    }

    public static Message toolResult(String toolCallId, String toolName, String content) {
        return new Message(Role.TOOL, content, List.of(), toolCallId, toolName, false);
    }
}
