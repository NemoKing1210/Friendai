package dev.friendai.foundation.spatial;

import java.util.ArrayList;
import java.util.List;

/**
 * Collapses a run of plain steps into the fewest straight legs the body can actually walk.
 *
 * <p>The search produces one node per block, which makes the executor re-aim at a new centre every block. A run of
 * {@code WALK}/{@code WALK_DIAGONAL} steps with no breaks or placements can be crossed as one straight leg whenever
 * the body's whole width and height clears the segment between the run's first cell and a farther cell — including
 * at an angle the eight-connected grid cannot express, which is what an open field crossed at 20 degrees needs. A
 * leg that is not clear falls back to the searched steps, then to the collinear merge, so a run whose line is
 * broken only slightly is still walked as before.
 *
 * <p>Every intermediate node must still be standable in the view the smoother is given, so a run that a stale world
 * has closed is left split.
 */
public final class PathSmoother {
    /**
     * The longest route that is smoothed. The pass costs one standable check per step, and it runs while the search's
     * own time slice is already spent, so a route long enough to make that check dominate is adopted as searched: the
     * executor walks per-node steps perfectly well, only with one re-aim per block.
     */
    public static final int MAX_SMOOTHED_STEPS = 1_024;

    /** How many far ends of one run are probed as a straight leg before the run is adopted as searched. */
    private static final int MAX_SHORTCUT_PROBES = 8;

    private PathSmoother() {}

    /** A route with each plain run merged into straight legs where the body can walk them; the same instance otherwise. */
    public static Path simplify(Path path, CellView view) {
        return simplify(path, view, true);
    }

    /** Simplifies while optionally keeping a farmland-avoiding search's detour across sensitive cells. */
    public static Path simplify(Path path, CellView view, boolean avoidFarmland) {
        List<PathStep> steps = path.steps();
        if (steps.size() < 2 || steps.size() > MAX_SMOOTHED_STEPS) {
            return path;
        }
        List<PathStep> merged = new ArrayList<>(steps.size());
        int i = 0;
        while (i < steps.size()) {
            PathStep first = steps.get(i);
            if (!plain(first) || !MoveGenerator.standable(view, first.to())) {
                merged.add(first);
                i++;
                continue;
            }
            int runEnd = i;
            while (runEnd + 1 < steps.size()
                    && plain(steps.get(runEnd + 1))
                    && steps.get(runEnd + 1).from().equals(steps.get(runEnd).to())
                    && MoveGenerator.standable(view, steps.get(runEnd + 1).to())) {
                runEnd++;
            }
            int far = farthestStraight(steps, i, runEnd, view, avoidFarmland);
            if (far < 0) {
                // The straight line is not clear, so keep the collinear merge: a run that only bends once still walks
                // as two legs, as it did before short cuts existed.
                far = i;
                while (far + 1 <= runEnd && sameDirection(steps.get(i), steps.get(far + 1))) {
                    far++;
                }
            }
            merged.add(leg(steps, i, far));
            i = far + 1;
        }
        if (merged.size() == steps.size()) {
            return path;
        }
        double cost = 0.0;
        int breaks = 0;
        int places = 0;
        for (PathStep step : merged) {
            cost += step.cost();
            breaks += step.breaks().size();
            places += step.places().size();
        }
        return new Path(merged, cost, breaks, places, path.partial());
    }

    private static boolean plain(PathStep step) {
        return step.breaks().isEmpty()
                && step.places().isEmpty()
                && (step.move() == Move.WALK || step.move() == Move.WALK_DIAGONAL);
    }

    /**
     * The farthest node of the run the body can cross in one straight leg from the run's first node. Probes the
     * run's end first, then a fixed set of evenly spaced far ends, so the pass stays bounded on a long route. A leg
     * is limited to {@link StraightWalk#MAX_SHORTCUT_LENGTH} blocks and must keep the run's own height.
     */
    private static int farthestStraight(
            List<PathStep> steps, int start, int end, CellView view, boolean avoidFarmland) {
        Node from = steps.get(start).from();
        int reach = Math.min(end, start + StraightWalk.MAX_SHORTCUT_LENGTH);
        int probes = Math.min(MAX_SHORTCUT_PROBES, reach - start);
        for (int probe = 0; probe <= probes; probe++) {
            int candidate = reach - (int) Math.round((double) (reach - start) * probe / Math.max(1, probes));
            if (candidate <= start) {
                continue;
            }
            Node to = steps.get(candidate).to();
            if (to.y() == from.y() && StraightWalk.clear(view, from, to, avoidFarmland)) {
                return candidate;
            }
        }
        return -1;
    }

    private static boolean sameDirection(PathStep first, PathStep next) {
        return next.to().x() - next.from().x() == first.to().x() - first.from().x()
                && next.to().z() - next.from().z()
                        == first.to().z() - first.from().z();
    }

    /** One leg over the steps {@code start..end}, priced as the sum of what it replaces. */
    private static PathStep leg(List<PathStep> steps, int start, int end) {
        PathStep first = steps.get(start);
        PathStep last = steps.get(end);
        double cost = 0.0;
        for (int i = start; i <= end; i++) {
            cost += steps.get(i).cost();
        }
        return new PathStep(first.from(), last.to(), first.move(), List.of(), List.of(), cost, 0);
    }
}
