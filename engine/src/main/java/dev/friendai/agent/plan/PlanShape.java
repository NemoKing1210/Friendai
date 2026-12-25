package dev.friendai.agent.plan;

import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanNode;

/**
 * The plan shape one consultation can commit. A new plan and a whole-tree replacement accept conditionals and
 * repeats; a repair of a started plan commits through {@code queue_edit replace}, whose parser takes flat actions
 * only, so the planner is told the narrower shape before it answers instead of learning it from a refusal.
 */
public enum PlanShape {
    /** Actions, conditionals and repeats, the full plan grammar. */
    TREE(""),
    /** Flat actions only, the shape {@code queue_edit action=replace} accepts. */
    ACTIONS(
            "Answer with a flat steps array of actions only: every step must be {tool, args, ...} with no nested nodes.");

    private final String promptLine;

    PlanShape(String promptLine) {
        this.promptLine = promptLine;
    }

    /** The extra planner-prompt rule for this shape; empty when the full grammar is accepted. */
    public String promptLine() {
        return promptLine;
    }

    /** Whether a parsed plan may be committed as this shape. */
    public boolean admits(PlanDefinition plan) {
        return this == TREE || plan == null || flat(plan.nodes());
    }

    /** Why the plan cannot be committed as this shape, or empty when it can. */
    public java.util.Optional<String> refusal(PlanDefinition plan) {
        return admits(plan)
                ? java.util.Optional.empty()
                : java.util.Optional.of("a replacement accepts flat actions only; a conditional or repeat "
                        + "cannot be committed in place");
    }

    private static boolean flat(java.util.List<PlanNode> nodes) {
        return nodes.stream().allMatch(PlanNode.Action.class::isInstance);
    }
}
