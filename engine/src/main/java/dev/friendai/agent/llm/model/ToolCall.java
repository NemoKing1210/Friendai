package dev.friendai.agent.llm.model;

import com.google.gson.JsonObject;

/**
 * A tool invocation requested by the model.
 *
 * <p>{@link #name()} is a string for every call that reaches history: a provider envelope without a function name is
 * stored under {@link #UNNAMED}, a placeholder no registered tool uses, so a malformed call becomes one ordered error
 * result instead of a null that breaks the offered-name check and every later echo.
 *
 * @param arguments parsed arguments, or null if the model sent malformed JSON
 * @param rawArguments the arguments exactly as the model sent them
 * @param signature opaque provider token that must be echoed back (Gemini thoughtSignature), nullable
 */
public record ToolCall(String id, String name, JsonObject arguments, String rawArguments, String signature) {

    /** The name a call the provider did not name is carried under; it is never offered and never executes. */
    public static final String UNNAMED = "unnamed_tool";

    /** This call's name, with a missing or blank one replaced by {@link #UNNAMED}. */
    public String normalizedName() {
        return name == null || name.isBlank() ? UNNAMED : name;
    }

    /** A copy under its normalized name, or this call when it already has one. */
    public ToolCall normalized() {
        String normalized = normalizedName();
        return normalized.equals(name) ? this : new ToolCall(id, normalized, arguments, rawArguments, signature);
    }
}
