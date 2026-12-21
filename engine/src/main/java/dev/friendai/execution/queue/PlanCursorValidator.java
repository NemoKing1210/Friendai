package dev.friendai.execution.queue;

import java.util.List;
import java.util.Map;

/**
 * Pure check that a decoded {@link PlanCursor} describes the tree it continues. A save written by an older version, a
 * corrupted record or a wrong migration can carry frame routes, sequence indices, branch keys or a pending path that no
 * longer fit, and the interpreter would then throw on every tick. Returning a reason lets the loader isolate only that
 * plan while every other queued job loads unchanged.
 */
public final class PlanCursorValidator {
    private PlanCursorValidator() {}

    /** Null when the cursor fits its definition; otherwise one short reason for the isolation notice. */
    public static String problem(PlanDefinition definition, PlanCursor cursor) {
        if (definition == null) return "the plan has no definition";
        if (cursor == null) return null;
        for (PlanCursor.Frame frame : cursor.stack()) {
            String problem = frameProblem(definition.nodes(), frame);
            if (problem != null) return problem;
        }
        for (Map.Entry<String, Boolean> branch : cursor.selectedBranches().entrySet()) {
            if (branch.getKey().isBlank()) return "a saved branch selection names no path";
        }
        for (Map.Entry<String, Integer> repeat : cursor.repeatIterations().entrySet()) {
            if (repeat.getKey().isBlank() || repeat.getValue() < 0) return "a saved repeat count is invalid";
        }
        if (!cursor.pendingActionPath().isEmpty() && cursor.pendingAction() == null) {
            return "a saved pending step has no action";
        }
        return null;
    }

    private static String frameProblem(List<PlanNode> root, PlanCursor.Frame frame) {
        List<Integer> route = frame.route();
        List<PlanNode> sequence = root;
        for (int i = 0; i < route.size(); i += 2) {
            int nodeIndex = route.get(i);
            int kind = route.get(i + 1);
            if (nodeIndex < 0 || nodeIndex >= sequence.size()) return "a saved frame route points outside its sequence";
            PlanNode parent = sequence.get(nodeIndex);
            sequence = switch (parent) {
                case PlanNode.Conditional conditional -> {
                    if (kind != 1 && kind != 2) yield null;
                    yield kind == 1 ? conditional.thenNodes() : conditional.elseNodes();
                }
                case PlanNode.Repeat repeat -> kind == 3 ? repeat.body() : null;
                case PlanNode.Action action -> null;
            };
            if (sequence == null) return "a saved frame route names a node kind that does not match";
        }
        int next = frame.nextIndex();
        if (next < 0 || next > sequence.size()) return "a saved frame position is outside its sequence";
        return null;
    }
}
