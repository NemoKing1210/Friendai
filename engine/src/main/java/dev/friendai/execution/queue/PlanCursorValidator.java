package dev.friendai.execution.queue;

import java.util.List;
import java.util.Map;
import java.util.Optional;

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
            Optional<PlanPath.Target> target = PlanPath.parse(branch.getKey());
            if (target.isEmpty()) return "a saved branch selection is not a plan path";
            PlanNode node = nodeAt(definition.nodes(), target.get());
            if (!(node instanceof PlanNode.Conditional)) {
                return "a saved branch selection names a node that is not a conditional";
            }
        }
        for (Map.Entry<String, Integer> repeat : cursor.repeatIterations().entrySet()) {
            Optional<PlanPath.Target> target = PlanPath.parse(repeat.getKey());
            if (target.isEmpty()) return "a saved repeat count is not a plan path";
            PlanNode node = nodeAt(definition.nodes(), target.get());
            if (!(node instanceof PlanNode.Repeat loop)) {
                return "a saved repeat count names a node that is not a repeat";
            }
            if (repeat.getValue() < 0 || repeat.getValue() > loop.maxIterations()) {
                return "a saved repeat count is outside its loop's bound";
            }
        }
        if (!cursor.pendingActionPath().isEmpty() && cursor.pendingAction() == null) {
            return "a saved pending step has no action";
        }
        if (!cursor.pendingActionPath().isEmpty()) {
            Optional<PlanPath.Target> target = PlanPath.parse(cursor.pendingActionPath());
            if (target.isEmpty()) return "a saved pending step is not a plan path";
            PlanNode node = nodeAt(definition.nodes(), target.get());
            if (!(node instanceof PlanNode.Action)) {
                return "a saved pending step names a node that is not an action";
            }
        }
        return null;
    }

    /** The node a parsed path names, or null when the path does not fit the tree. */
    private static PlanNode nodeAt(List<PlanNode> root, PlanPath.Target target) {
        List<PlanNode> sequence = root;
        for (int i = 0; i < target.route().size(); i += 2) {
            int nodeIndex = target.route().get(i);
            int kind = target.route().get(i + 1);
            if (nodeIndex < 0 || nodeIndex >= sequence.size()) return null;
            sequence = childSequence(sequence.get(nodeIndex), kind);
            if (sequence == null) return null;
        }
        int index = target.index();
        if (index < 0 || index >= sequence.size()) return null;
        return sequence.get(index);
    }

    private static List<PlanNode> childSequence(PlanNode parent, int kind) {
        return switch (parent) {
            case PlanNode.Conditional conditional ->
                switch (kind) {
                    case 1 -> conditional.thenNodes();
                    case 2 -> conditional.elseNodes();
                    default -> null;
                };
            case PlanNode.Repeat repeat -> kind == 3 ? repeat.body() : null;
            case PlanNode.Action action -> null;
        };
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
