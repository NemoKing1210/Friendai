package dev.friendai.execution.queue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** A validated immutable plan tree. */
public record PlanDefinition(List<PlanNode> nodes) {
    public PlanDefinition {
        nodes = List.copyOf(nodes == null ? List.of() : nodes);
        if (nodes.isEmpty()) throw new IllegalArgumentException("plan must not be empty");
    }

    /** Plan ids any condition in this tree asks about, in no particular order. */
    public Set<Long> referencedPlanIds() {
        Set<Long> ids = new HashSet<>();
        nodes.forEach(node -> ids.addAll(node.referencedPlanIds()));
        return Set.copyOf(ids);
    }

    /** Goal ids any condition in this tree asks about, so the goal record answers them for as long as it is queued. */
    public Set<Long> referencedGoalIds() {
        Set<Long> ids = new HashSet<>();
        nodes.forEach(node -> ids.addAll(node.referencedGoalIds()));
        return Set.copyOf(ids);
    }

    /**
     * Every action the plan can execute, in order: both arms of a conditional, since either may run, and the body of
     * a repeat. A caller that judges the plan's work as a whole — the duplicate guard, an owner-facing digest — reads
     * this instead of the top-level nodes, which say nothing about what a nested branch does.
     */
    public List<QueuedStep> executableActions() {
        return actions(nodes);
    }

    private static List<QueuedStep> actions(List<PlanNode> nodes) {
        List<QueuedStep> out = new java.util.ArrayList<>();
        for (PlanNode node : nodes) {
            switch (node) {
                case PlanNode.Action action -> out.add(action.step());
                case PlanNode.Conditional branch -> {
                    out.addAll(actions(branch.thenNodes()));
                    out.addAll(actions(branch.elseNodes()));
                }
                case PlanNode.Repeat repeat -> out.addAll(actions(repeat.body()));
            }
        }
        return List.copyOf(out);
    }

    /** Returns the bounded worst-case number of emitted actions, saturating on overflow. */
    public long worstCaseActions() {
        long total = 0;
        for (PlanNode node : nodes) total = saturatedAdd(total, cost(node));
        return total;
    }

    private static long cost(PlanNode node) {
        if (node instanceof PlanNode.Action) return 1;
        if (node instanceof PlanNode.Conditional conditional) {
            return Math.max(cost(conditional.thenNodes()), cost(conditional.elseNodes()));
        }
        PlanNode.Repeat repeat = (PlanNode.Repeat) node;
        return saturatedMultiply(cost(repeat.body()), repeat.maxIterations());
    }

    private static long cost(List<PlanNode> nodes) {
        long total = 0;
        for (PlanNode node : nodes) total = saturatedAdd(total, cost(node));
        return total;
    }

    private static long saturatedAdd(long a, long b) {
        return Long.MAX_VALUE - a < b ? Long.MAX_VALUE : a + b;
    }

    private static long saturatedMultiply(long a, long b) {
        return a != 0 && b > Long.MAX_VALUE / a ? Long.MAX_VALUE : a * b;
    }
}
