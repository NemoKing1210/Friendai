package dev.friendai.execution.tool;

import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import java.util.List;

/** What the brain sees of the tools: their specs and a way to run a call. Never throws. */
public interface ToolExecutor {
    List<ToolSpec> specs(AccessLevel access);

    ToolResult execute(ToolCall call, Caller caller);

    /**
     * Runs a call from a turn and says whether that turn answers the owner's own words. A tool that treats a call as
     * an owner order consults this flag so the companion's self-initiated event turns are never mistaken for one.
     */
    default ToolResult execute(ToolCall call, Caller caller, boolean ownerOrdered) {
        return execute(call, caller);
    }

    /** All tools, regardless of access. */
    default List<ToolSpec> specs() {
        return specs(AccessLevel.OWNER);
    }

    /** Runs for an anonymous caller at this level: manual runs and older call sites. */
    default ToolResult execute(ToolCall call, AccessLevel access) {
        return execute(call, new Caller(null, "", access));
    }

    /** Runs with owner rights: manual runs and existing callers. */
    default ToolResult execute(ToolCall call) {
        return execute(call, AccessLevel.OWNER);
    }

    /**
     * Holds activation of visible queued work until the companion's announcement line has been delivered. The default
     * has nothing to hold, so executors that do not own a world queue ignore it.
     */
    default void beginAnnouncement() {}

    /**
     * Releases an announcement hold once the announcement line was delivered or the turn settled without one; admitted
     * work may then activate on the next boundary.
     */
    default void endAnnouncement() {}

    /**
     * Drops a pending announcement before its line was delivered: queued work admitted under the hold is cancelled
     * instead of activating without the line that was going to announce it.
     */
    default void cancelAnnouncement() {}
}
