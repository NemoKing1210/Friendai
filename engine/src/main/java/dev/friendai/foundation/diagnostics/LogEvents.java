package dev.friendai.foundation.diagnostics;

import java.util.List;

/**
 * The closed set of machine-readable event names. Scripts, digests and the model rely on these tokens, so a new
 * kind of record adds a constant here and a row to the log README in the same change.
 */
public final class LogEvents {
    public static final String TURN_START = "turn.start";
    public static final String TURN_END = "turn.end";
    public static final String EVENT_DROPPED = "event.dropped";
    public static final String EVENT_POSTED = "event.posted";
    public static final String ASSISTANT_TEXT = "assistant.text";
    public static final String ASSISTANT_DELIVERED = "assistant.delivered";
    public static final String ASSISTANT_DIRECT = "assistant.direct";
    public static final String ASSISTANT_SUPPRESSED = "assistant.suppressed";
    public static final String TOOL_CALL = "tool.call";
    public static final String TOOL_RESULT = "tool.result";
    public static final String SKILL_SELECT = "skill.select";
    public static final String LLM_REQUEST = "llm.request";
    public static final String LLM_RESPONSE = "llm.response";
    public static final String LLM_USAGE = "llm.usage";
    public static final String LLM_ERROR = "llm.error";
    public static final String LLM_ATTEMPT = "llm.attempt";
    public static final String LLM_RETRY = "llm.retry";
    public static final String LLM_DISCARDED = "llm.discarded";
    public static final String ROUTE_DECISION = "route.decision";
    public static final String COMPANION_SELECT = "companion.select";
    public static final String PLAN_REQUEST = "plan.request";
    public static final String PLAN_DELIVERED = "plan.delivered";
    public static final String PLAN_FAILED = "plan.failed";
    public static final String PLAN_FALLBACK = "plan.fallback";
    public static final String PLANNER_ATTEMPT = "planner.attempt";
    public static final String TASK_START = "task.start";
    public static final String TASK_PROGRESS = "task.progress";
    public static final String TASK_PHASE = "task.phase";
    public static final String TASK_SNAPSHOT = "task.snapshot";
    public static final String TASK_HOLD = "task.hold";
    public static final String TASK_RESUME = "task.resume";
    public static final String TASK_FINISH = "task.finish";
    public static final String TASK_CANCEL = "task.cancel";
    public static final String TASK_RESTORE = "task.restore";
    public static final String TASK_REJECT = "task.reject";
    public static final String SPAN_START = "span.start";
    public static final String SPAN_END = "span.end";
    public static final String PLAN_START = "plan.start";
    public static final String PLAN_STEP = "plan.step";
    public static final String PLAN_FINISH = "plan.finish";
    public static final String QUEUE_ADD = "queue.add";
    public static final String QUEUE_ACTIVATE = "queue.activate";
    public static final String QUEUE_BLOCK = "queue.block";
    public static final String SHIFT_START = "shift.start";
    public static final String SHIFT_END = "shift.end";
    public static final String SHIFT_REPORT = "shift.report";
    public static final String SHIFT_WAIT = "shift.wait";
    public static final String SHIFT_DEVELOPMENT = "shift.development";
    public static final String EFFECTIVENESS_WINDOW = "effectiveness.window";
    public static final String TEAM_OBJECTIVE = "team.objective";
    public static final String TEAM_ASSIGNMENT = "team.assignment";
    public static final String TEAM_DEPENDENCY = "team.dependency";
    public static final String TEAM_HANDOFF = "team.handoff";
    public static final String TEAM_OUTCOME = "team.outcome";
    public static final String TEAM_REPORT = "team.report";
    public static final String CONFIG_LOAD = "config.load";
    public static final String CONFIG_SAVE = "config.save";
    public static final String CONFIG_MIGRATE = "config.migrate";
    public static final String CONFIG_ERROR = "config.error";
    public static final String SERVER_START = "server.start";
    public static final String SERVER_STOP = "server.stop";
    public static final String SERVER_WARN = "server.warn";
    public static final String SERVER_ERROR = "server.error";
    public static final String SERVER_TICK_COST = "server.tick_cost";
    public static final String BUDGET_SNAPSHOT = "budget.snapshot";
    public static final String CLIENT_ERROR = "client.error";
    public static final String SPEECH_INPUT = "speech.input";
    public static final String SPEECH_STREAM = "speech.stream";
    public static final String SPEECH_PLAY = "speech.play";
    public static final String SPEECH_DROP = "speech.drop";
    public static final String SPEECH_ERROR = "speech.error";
    public static final String SPEECH_SUMMARY = "speech.summary";
    public static final String STREAM_START = "stream.start";
    public static final String RESOURCE_DECISION = "resource.decision";
    public static final String CRAFT_DECISION = "craft.decision";
    public static final String INVENTORY_DELTA = "inventory.delta";
    public static final String OUTCOME_CHECK = "outcome.check";
    public static final String DIAGNOSTIC_LOOP = "diagnostic.loop";
    public static final String CLOCK_GAP = "clock.gap";
    public static final String LOG_DROPPED = "log.dropped";
    public static final String LOG_SUPPRESSED = "log.suppressed";
    public static final String LOG_HEALTH = "log.health";

    private static final List<String> ALL = List.of(
            TURN_START,
            TURN_END,
            EVENT_DROPPED,
            EVENT_POSTED,
            ASSISTANT_TEXT,
            ASSISTANT_DELIVERED,
            ASSISTANT_DIRECT,
            ASSISTANT_SUPPRESSED,
            TOOL_CALL,
            TOOL_RESULT,
            SKILL_SELECT,
            LLM_REQUEST,
            LLM_RESPONSE,
            LLM_USAGE,
            LLM_ERROR,
            LLM_ATTEMPT,
            LLM_RETRY,
            LLM_DISCARDED,
            ROUTE_DECISION,
            COMPANION_SELECT,
            PLAN_REQUEST,
            PLAN_DELIVERED,
            PLAN_FAILED,
            PLAN_FALLBACK,
            PLANNER_ATTEMPT,
            TASK_START,
            TASK_PROGRESS,
            TASK_PHASE,
            TASK_SNAPSHOT,
            TASK_HOLD,
            TASK_RESUME,
            TASK_FINISH,
            TASK_CANCEL,
            TASK_RESTORE,
            TASK_REJECT,
            SPAN_START,
            SPAN_END,
            PLAN_START,
            PLAN_STEP,
            PLAN_FINISH,
            QUEUE_ADD,
            QUEUE_ACTIVATE,
            QUEUE_BLOCK,
            SHIFT_START,
            SHIFT_END,
            SHIFT_REPORT,
            SHIFT_WAIT,
            SHIFT_DEVELOPMENT,
            EFFECTIVENESS_WINDOW,
            TEAM_OBJECTIVE,
            TEAM_ASSIGNMENT,
            TEAM_DEPENDENCY,
            TEAM_HANDOFF,
            TEAM_OUTCOME,
            TEAM_REPORT,
            CONFIG_LOAD,
            CONFIG_SAVE,
            CONFIG_MIGRATE,
            CONFIG_ERROR,
            SERVER_START,
            SERVER_STOP,
            SERVER_WARN,
            SERVER_ERROR,
            SERVER_TICK_COST,
            BUDGET_SNAPSHOT,
            CLIENT_ERROR,
            SPEECH_INPUT,
            SPEECH_STREAM,
            SPEECH_PLAY,
            SPEECH_DROP,
            SPEECH_ERROR,
            SPEECH_SUMMARY,
            STREAM_START,
            RESOURCE_DECISION,
            CRAFT_DECISION,
            INVENTORY_DELTA,
            OUTCOME_CHECK,
            DIAGNOSTIC_LOOP,
            CLOCK_GAP,
            LOG_DROPPED,
            LOG_SUPPRESSED,
            LOG_HEALTH);

    private LogEvents() {}

    /** Every known event token, in declaration order. */
    public static List<String> all() {
        return ALL;
    }
}
