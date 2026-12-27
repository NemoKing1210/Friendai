package dev.friendai.features.mining;

import dev.friendai.foundation.spatial.Cell;
import dev.friendai.foundation.spatial.CellView;
import dev.friendai.foundation.spatial.CostModel;
import dev.friendai.foundation.spatial.MoveGenerator;
import dev.friendai.foundation.spatial.Node;
import dev.friendai.foundation.spatial.PathGoal;
import dev.friendai.foundation.spatial.PathStep;
import dev.friendai.foundation.spatial.Pos;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;

/** Resumable four-edge lookahead over safe cardinal excavation routes. */
public final class ExplorationPlanner {

    public enum Status {
        RUNNING,
        READY,
        NO_ROUTE
    }

    private static final int LOOKAHEAD = 4;
    private static final int[][] HEADINGS = {{0, -1}, {1, 0}, {0, 1}, {-1, 0}};

    private record Branch(
            Node node,
            Set<Pos> removed,
            Set<Long> visited,
            PathStep first,
            List<PathStep> steps,
            int firstHeading,
            int depth,
            double cost) {}

    private final CellView source;
    private final Node start;
    private final int targetY;
    private final int heading;
    private final MiningBounds bounds;
    private final Set<Pos> supports;
    private final Set<Node> refusedDestinations;
    private final Set<Long> walkedStances;
    private final CostModel costs;
    private final int maxNodes;
    private final ArrayDeque<Branch> pending = new ArrayDeque<>();
    private int expanded;
    private Status status = Status.RUNNING;
    private PathStep nextStep;
    private List<PathStep> plannedPath = List.of();
    private double bestProgress = Double.POSITIVE_INFINITY;
    private boolean bestFollowsHeading;
    private double bestCost = Double.POSITIVE_INFINITY;
    private int bestHeadingRank = Integer.MAX_VALUE;

    public ExplorationPlanner(
            CellView view,
            Node start,
            int targetY,
            int heading,
            MiningBounds bounds,
            Set<Pos> supports,
            CostModel costs,
            int maxNodes) {
        this(view, start, targetY, heading, bounds, supports, Set.of(), costs, maxNodes);
    }

    /** Refused first steps stay out of this retry; later stances may still use those cells safely. */
    public ExplorationPlanner(
            CellView view,
            Node start,
            int targetY,
            int heading,
            MiningBounds bounds,
            Set<Pos> supports,
            Set<Node> refusedDestinations,
            CostModel costs,
            int maxNodes) {
        this(view, start, targetY, heading, bounds, supports, refusedDestinations, List.of(), costs, maxNodes);
    }

    /** Stances already walked this leg cannot become outbound destinations again. */
    public ExplorationPlanner(
            CellView view,
            Node start,
            int targetY,
            int heading,
            MiningBounds bounds,
            Set<Pos> supports,
            Set<Node> refusedDestinations,
            List<Node> walkedRoute,
            CostModel costs,
            int maxNodes) {
        if (heading < 0 || heading > 3 || maxNodes < 1) {
            throw new IllegalArgumentException("heading must be 0..3 and maxNodes must be positive");
        }
        this.source = view;
        this.start = start;
        this.targetY = targetY;
        this.heading = heading;
        this.bounds = bounds;
        this.supports = Set.copyOf(supports);
        this.refusedDestinations = Set.copyOf(refusedDestinations);
        Set<Long> visited = new HashSet<>();
        for (Node stance : walkedRoute) {
            visited.add(stance.pack());
        }
        visited.add(start.pack());
        this.walkedStances = Set.copyOf(visited);
        this.costs = costs;
        this.maxNodes = maxNodes;
    }

    /** Spends one shared expansion/time budget across every heading and branch. */
    public Status step(long budgetNanos, LongSupplier clock) {
        if (status != Status.RUNNING) {
            return status;
        }
        long begin = clock.getAsLong();
        if (budgetNanos <= 0) {
            return Status.RUNNING;
        }
        if (pending.isEmpty() && expanded == 0) {
            pending.add(new Branch(start, Set.of(), walkedStances, null, List.of(), -1, 0, 0));
        }
        while (!pending.isEmpty() && expanded < maxNodes) {
            if (clock.getAsLong() - begin >= budgetNanos) {
                return Status.RUNNING;
            }
            Branch branch = pending.removeFirst();
            expanded++;
            if (branch.depth() == LOOKAHEAD) {
                continue;
            }
            expand(branch);
        }
        if (!pending.isEmpty()) {
            pending.clear();
        }
        status = nextStep == null ? Status.NO_ROUTE : Status.READY;
        return status;
    }

    public Optional<PathStep> nextStep() {
        return status == Status.READY ? Optional.of(nextStep) : Optional.empty();
    }

    /**
     * The scored branch's whole step chain from the start, not only its first edge: consecutive verified descents can
     * be walked as one run instead of stopping to plan at every landing. Empty until {@link Status#READY}.
     */
    public List<PathStep> plannedPath() {
        return status == Status.READY ? plannedPath : List.of();
    }

    public int expanded() {
        return expanded;
    }

    private void expand(Branch branch) {
        CellView view = projected(branch.removed());
        PathGoal goal = new PathGoal() {
            @Override
            public boolean isGoal(Node node, CellView ignored) {
                return false;
            }

            @Override
            public double heuristic(Node node, CostModel ignored) {
                return 0;
            }

            @Override
            public boolean protects(Pos pos) {
                return supports.contains(pos);
            }
        };
        MoveGenerator moves = new MoveGenerator(view, costs, goal);
        List<PathStep> edges = new ArrayList<>();
        moves.neighbours(branch.node(), 0, 0, 0, edges::add);
        for (PathStep edge : edges) {
            if (branch.first() == null && refusedDestinations.contains(edge.to())) {
                continue;
            }
            int dy = edge.to().y() - branch.node().y();
            if (dy > 0 || (start.y() <= targetY && dy != 0)) {
                continue;
            }
            MiningPathPolicy policy = new MiningPathPolicy(view, bounds, supports, costs);
            Optional<PathStep> prepared = policy.prepare(view, edge);
            if (prepared.isEmpty()) {
                continue;
            }
            PathStep accepted = prepared.get();
            if (breaksRouteFloor(accepted, branch)) {
                continue;
            }
            long key = accepted.to().pack();
            if (branch.visited().contains(key)) {
                continue;
            }
            int edgeHeading = direction(accepted);
            if (edgeHeading < 0) {
                continue;
            }
            int firstHeading = branch.first() == null ? edgeHeading : branch.firstHeading();
            PathStep first = branch.first() == null ? accepted : branch.first();
            List<PathStep> chain = new ArrayList<>(branch.steps());
            chain.add(accepted);
            Set<Pos> removed = new HashSet<>(branch.removed());
            removed.addAll(accepted.breaks());
            Set<Long> visited = new HashSet<>(branch.visited());
            visited.add(key);
            Branch child = new Branch(
                    accepted.to(),
                    Set.copyOf(removed),
                    Set.copyOf(visited),
                    first,
                    List.copyOf(chain),
                    firstHeading,
                    branch.depth() + 1,
                    branch.cost() + accepted.cost());
            consider(child);
            if (child.depth() < LOOKAHEAD) {
                pending.addLast(child);
            }
        }
    }

    /**
     * Whether this edge digs out the floor under a stance the run already stood on.
     *
     * <p>Each edge on its own is reversible, but a run of them need not be: a descent that reverses direction lands
     * directly under the stance it left, and digging that landing's head removes the block the earlier stance stands
     * on. The walk down is fine; the walk back is not, so the live return probe refuses the whole descent before a
     * single block is broken. A straight stair keeps every earlier floor, and reversing is what the run may not do.
     */
    private static boolean breaksRouteFloor(PathStep step, Branch branch) {
        if (step.breaks().isEmpty()) {
            return false;
        }
        if (step.breaks().contains(branch.node().support())) {
            return true;
        }
        for (PathStep walked : branch.steps()) {
            if (step.breaks().contains(walked.from().support())) {
                return true;
            }
        }
        return false;
    }

    /** A search above the target follows the descent first. At depth, the heading guides the tunnel. */
    private void consider(Branch branch) {
        double progressCost;
        if (start.y() > targetY) {
            int remaining = Math.max(0, branch.node().y() - targetY);
            int overshoot = Math.max(0, targetY - branch.node().y());
            progressCost = remaining * 1000.0 + overshoot * 50.0;
        } else {
            // At or below the hint, prefer a longer safe tunnel before comparing movement costs.
            progressCost = -branch.depth() * 100.0;
        }
        boolean followsHeading = branch.steps().stream().allMatch(step -> direction(step) == heading);
        int progress = Double.compare(progressCost, bestProgress);
        boolean better;
        if (start.y() > targetY && progress != 0) {
            better = progress < 0;
        } else if (followsHeading != bestFollowsHeading) {
            better = followsHeading;
        } else if (progress != 0) {
            better = progress < 0;
        } else {
            better = branch.cost() < bestCost
                    || (Double.compare(branch.cost(), bestCost) == 0 && rank(branch) < bestHeadingRank);
        }
        if (better) {
            bestProgress = progressCost;
            bestFollowsHeading = followsHeading;
            bestCost = branch.cost();
            bestHeadingRank = rank(branch);
            nextStep = branch.first();
            plannedPath = branch.steps();
        }
    }

    private int rank(Branch branch) {
        return branch.firstHeading() == heading ? 0 : branch.firstHeading() + 1;
    }

    private CellView projected(Set<Pos> removed) {
        return (x, y, z) -> removed.contains(new Pos(x, y, z)) ? Cell.AIR : source.at(x, y, z);
    }

    private static int direction(PathStep step) {
        int dx = step.to().x() - step.from().x();
        int dz = step.to().z() - step.from().z();
        for (int i = 0; i < HEADINGS.length; i++) {
            if (dx == HEADINGS[i][0] && dz == HEADINGS[i][1]) {
                return i;
            }
        }
        return -1;
    }
}
