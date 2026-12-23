package dev.friendai.features.mining;

import dev.friendai.foundation.spatial.CellView;
import dev.friendai.foundation.spatial.CostModel;
import dev.friendai.foundation.spatial.GoalReach;
import dev.friendai.foundation.spatial.Node;
import dev.friendai.foundation.spatial.PathGoal;
import dev.friendai.foundation.spatial.Pos;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Reach goal that only accepts safe, dry stances around explicitly selected resource blocks. */
public final class MiningGoal implements PathGoal {

    private final List<Pos> targets;
    private final double reach;
    private final double eyeHeight;
    private final Set<Pos> protectedSupports;
    private final Set<Node> excludedStances;
    private final boolean allowOccludedApproach;
    private final boolean stepDownTargets;
    private final boolean sealFluid;
    private final boolean allowWater;

    public MiningGoal(List<Pos> targets, double reach, double eyeHeight, Set<Pos> protectedSupports) {
        this(targets, reach, eyeHeight, protectedSupports, Set.of());
    }

    public MiningGoal(
            List<Pos> targets, double reach, double eyeHeight, Set<Pos> protectedSupports, Set<Node> excludedStances) {
        this(targets, reach, eyeHeight, protectedSupports, excludedStances, false);
    }

    public MiningGoal(
            List<Pos> targets,
            double reach,
            double eyeHeight,
            Set<Pos> protectedSupports,
            Set<Node> excludedStances,
            boolean allowOccludedApproach) {
        this(targets, reach, eyeHeight, protectedSupports, excludedStances, allowOccludedApproach, false);
    }

    /**
     * @param stepDownTargets the caller planned a carved passage, so a target one block forward and one block down is
     *     an intended step rather than an underfoot resource; see
     *     {@link MiningSafety#canBreak(CellView, Node, Pos, Set, boolean)}.
     */
    public MiningGoal(
            List<Pos> targets,
            double reach,
            double eyeHeight,
            Set<Pos> protectedSupports,
            Set<Node> excludedStances,
            boolean allowOccludedApproach,
            boolean stepDownTargets) {
        this(
                targets,
                reach,
                eyeHeight,
                protectedSupports,
                excludedStances,
                allowOccludedApproach,
                stepDownTargets,
                false);
    }

    /**
     * @param sealFluid the caller will plug water or lava beside or above the target before the first break, so the
     *     goal accepts such targets; see {@link MiningSafety#canBreak(CellView, Node, Pos, Set, boolean, boolean)}.
     */
    public MiningGoal(
            List<Pos> targets,
            double reach,
            double eyeHeight,
            Set<Pos> protectedSupports,
            Set<Node> excludedStances,
            boolean allowOccludedApproach,
            boolean stepDownTargets,
            boolean sealFluid) {
        this(
                targets,
                reach,
                eyeHeight,
                protectedSupports,
                excludedStances,
                allowOccludedApproach,
                stepDownTargets,
                sealFluid,
                false);
    }

    /** The wet-stance form: a body that breathes water may work from a submerged stance. */
    public MiningGoal(
            List<Pos> targets,
            double reach,
            double eyeHeight,
            Set<Pos> protectedSupports,
            Set<Node> excludedStances,
            boolean allowOccludedApproach,
            boolean stepDownTargets,
            boolean sealFluid,
            boolean allowWater) {
        this.targets = List.copyOf(targets);
        this.reach = reach;
        this.eyeHeight = eyeHeight;
        this.protectedSupports = Set.copyOf(protectedSupports);
        this.excludedStances = Set.copyOf(excludedStances);
        this.allowOccludedApproach = allowOccludedApproach;
        this.stepDownTargets = stepDownTargets;
        this.sealFluid = sealFluid;
        this.allowWater = allowWater;
    }

    @Override
    public boolean isGoal(Node node, CellView view) {
        return allowOccludedApproach
                ? approachAt(node, view).isPresent()
                : targetAt(node, view).isPresent();
    }

    private Optional<Pos> approachAt(Node node, CellView view) {
        if (excludedStances.contains(node)) {
            return Optional.empty();
        }
        for (Pos target : targets) {
            double dx = target.x() + 0.5 - (node.x() + 0.5);
            double dy = target.y() + 0.5 - (node.y() + eyeHeight);
            double dz = target.z() + 0.5 - (node.z() + 0.5);
            if (dx * dx + dy * dy + dz * dz <= reach * reach
                    && MiningSafety.canApproach(
                            view, node, target, protectedSupports, stepDownTargets, sealFluid, allowWater)) {
                return Optional.of(target);
            }
        }
        return Optional.empty();
    }

    /** First target that is safe and visible from this stance, if any. */
    public Optional<Pos> targetAt(Node node, CellView view) {
        if (excludedStances.contains(node)) {
            return Optional.empty();
        }
        for (Pos target : targets) {
            if (MiningSafety.canBreak(view, node, target, protectedSupports, stepDownTargets, sealFluid, allowWater)
                    && new GoalReach(List.of(target), reach, eyeHeight).reachedTarget(node, view) != null) {
                return Optional.of(target);
            }
        }
        return Optional.empty();
    }

    /**
     * The target a route ending at {@code node} aimed at: the directly breakable target, the close-approach
     * target when occluded approach is allowed, or the nearest candidate in reach when a world change hid its face
     * between planning and arrival. The last case keeps a failed walk attributable to a concrete target instead of
     * leaving the session to retry it blindly.
     */
    public Optional<Pos> plannedTarget(Node node, CellView view) {
        Optional<Pos> direct = targetAt(node, view);
        if (direct.isPresent()) {
            return direct;
        }
        if (allowOccludedApproach) {
            Optional<Pos> approach = approachAt(node, view);
            if (approach.isPresent()) {
                return approach;
            }
        }
        Pos nearest = null;
        double nearestSquared = Double.MAX_VALUE;
        for (Pos target : targets) {
            double dx = target.x() + 0.5 - (node.x() + 0.5);
            double dy = target.y() + 0.5 - (node.y() + eyeHeight);
            double dz = target.z() + 0.5 - (node.z() + 0.5);
            double distance = dx * dx + dy * dy + dz * dz;
            if (distance <= reach * reach && distance < nearestSquared) {
                nearest = target;
                nearestSquared = distance;
            }
        }
        return Optional.ofNullable(nearest);
    }

    @Override
    public double heuristic(Node node, CostModel costs) {
        return new GoalReach(targets, reach, eyeHeight).heuristic(node, costs);
    }

    @Override
    public boolean protects(Pos pos) {
        return targets.contains(pos) || protectedSupports.contains(pos);
    }
}
