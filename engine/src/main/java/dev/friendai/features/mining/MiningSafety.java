package dev.friendai.features.mining;

import dev.friendai.foundation.spatial.Cell;
import dev.friendai.foundation.spatial.CellView;
import dev.friendai.foundation.spatial.Move;
import dev.friendai.foundation.spatial.MoveGenerator;
import dev.friendai.foundation.spatial.Node;
import dev.friendai.foundation.spatial.PathStep;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.foundation.spatial.Standable;
import java.util.HashSet;
import java.util.Set;

/** Plain-data checks shared by mining goals and mining-specific edge policies. */
public final class MiningSafety {

    private static final int[][] NEIGHBORS = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    private MiningSafety() {}

    /** What a break leaves under the target and the stance. */
    public enum FloorRisk {
        SAFE,
        LAVA_BELOW_TARGET,
        LAVA_BELOW_STANCE,
        LAVA_BEHIND,
        NO_SUPPORT_AFTER
    }

    /**
     * A pure floor-and-back check. {@code behind} is the cell behind the target in the direction the companion
     * faces; it may be null when the caller has no facing.
     */
    public static FloorRisk floorRisk(CellView view, Pos target, Pos stance, Pos behind) {
        if (view.at(target.x(), target.y() - 1, target.z()).kind() == Cell.Kind.LAVA) {
            return FloorRisk.LAVA_BELOW_TARGET;
        }
        if (view.at(stance.x(), stance.y() - 1, stance.z()).kind() == Cell.Kind.LAVA) {
            return FloorRisk.LAVA_BELOW_STANCE;
        }
        if (behind != null && view.at(behind).kind() == Cell.Kind.LAVA) {
            return FloorRisk.LAVA_BEHIND;
        }
        if (!view.at(stance.x(), stance.y() - 1, stance.z()).supports()) {
            return FloorRisk.NO_SUPPORT_AFTER;
        }
        return FloorRisk.SAFE;
    }

    /** Whether a target may be extracted from this stance without removing its feet, head, or support. */
    public static boolean canBreak(CellView view, Node stance, Pos target, Set<Pos> protectedSupports) {
        return canBreak(view, stance, target, protectedSupports, false, false);
    }

    /**
     * Whether a planned passage may take the cell one block forward and one block down, the move every descending
     * stair is made of. The plain rule keeps a full block between the entity's nominal cell and a floor resource,
     * because the live footprint can extend over an adjacent support when movement has not centered perfectly in its
     * destination cell. A caller that planned the drop as a step ({@code stepDown}) may take it, but only when the
     * cell above the target is already open and the cell below it holds a body, so the result is a step and not a
     * hole.
     */
    public static boolean canBreak(
            CellView view, Node stance, Pos target, Set<Pos> protectedSupports, boolean stepDown) {
        return canBreak(view, stance, target, protectedSupports, stepDown, false);
    }

    /**
     * The full form: {@code sealFluid} lets a caller that will plug water or lava above or beside the target consider
     * it breakable. Fluid directly below the target is still refused; sealing is handled by the caller before the
     * first break.
     */
    public static boolean canBreak(
            CellView view, Node stance, Pos target, Set<Pos> protectedSupports, boolean stepDown, boolean sealFluid) {
        return canBreak(view, stance, target, protectedSupports, stepDown, sealFluid, false);
    }

    /** The wet-stance form: a body that breathes water may work from feet and head inside water. */
    public static boolean canBreak(
            CellView view,
            Node stance,
            Pos target,
            Set<Pos> protectedSupports,
            boolean stepDown,
            boolean sealFluid,
            boolean allowWater) {
        if (target.equals(stance.pos())
                || target.equals(stance.head())
                || target.equals(stance.support())
                || protectedSupports.contains(target)
                || !safeNode(view, stance, allowWater)
                || (!safeTarget(view, target, sealFluid) || buriesStance(view, stance, target))) {
            return false;
        }
        if (target.y() == stance.y() - 1
                && Math.max(Math.abs(target.x() - stance.x()), Math.abs(target.z() - stance.z())) == 1) {
            return stepDown
                    && view.at(target.offset(0, 1, 0)).free()
                    && view.at(target.offset(0, -1, 0)).supports();
        }
        return true;
    }

    /** A supported approach cell may still need its feet or head cleared by the final planned edge. */
    public static boolean canApproach(CellView view, Node stance, Pos target, Set<Pos> protectedSupports) {
        return canApproach(view, stance, target, protectedSupports, false, false);
    }

    /** The approach form of {@link #canBreak(CellView, Node, Pos, Set, boolean)}: a planned step may be approached. */
    public static boolean canApproach(
            CellView view, Node stance, Pos target, Set<Pos> protectedSupports, boolean stepDown) {
        return canApproach(view, stance, target, protectedSupports, stepDown, false);
    }

    /** The seal-tolerant approach form; see {@link #canBreak(CellView, Node, Pos, Set, boolean, boolean)}. */
    public static boolean canApproach(
            CellView view, Node stance, Pos target, Set<Pos> protectedSupports, boolean stepDown, boolean sealFluid) {
        return canApproach(view, stance, target, protectedSupports, stepDown, sealFluid, false);
    }

    /** The wet-stance form of the approach check; see {@link #canBreak(CellView, Node, Pos, Set, boolean, boolean, boolean)}. */
    public static boolean canApproach(
            CellView view,
            Node stance,
            Pos target,
            Set<Pos> protectedSupports,
            boolean stepDown,
            boolean sealFluid,
            boolean allowWater) {
        if (target.equals(stance.pos())
                || target.equals(stance.head())
                || target.equals(stance.support())
                || protectedSupports.contains(target)
                || !view.at(stance.support()).supports()
                || view.at(stance.support()).kind() == Cell.Kind.UNLOADED
                || (!safeTarget(view, target, sealFluid) || buriesStance(view, stance, target))) {
            return false;
        }
        if (target.y() == stance.y() - 1
                && Math.max(Math.abs(target.x() - stance.x()), Math.abs(target.z() - stance.z())) == 1) {
            return stepDown
                    && view.at(target.offset(0, 1, 0)).free()
                    && view.at(target.offset(0, -1, 0)).supports();
        }
        Cell feet = view.at(stance.pos());
        Cell head = view.at(stance.head());
        if (!allowWater && (feet.kind() == Cell.Kind.WATER || head.kind() == Cell.Kind.WATER)) {
            return false;
        }
        if ((!feet.free() && !feet.breakable()) || (!head.free() && !head.breakable())) {
            return false;
        }
        return true;
    }

    /** Checks target hazards independently of the stance. */
    static boolean safeTarget(CellView view, Pos target) {
        return safeTarget(view, target, false);
    }

    /**
     * Checks target hazards independently of the stance. With {@code sealFluid} a water or lava cell beside or above
     * the target is tolerated because the caller will plug it first; a fluid cell directly below stays a refusal.
     */
    static boolean safeTarget(CellView view, Pos target, boolean sealFluid) {
        Cell targetCell = view.at(target);
        if (targetCell.kind() == Cell.Kind.UNLOADED
                || targetCell.kind() == Cell.Kind.WATER
                || targetCell.kind() == Cell.Kind.LAVA) {
            return false;
        }
        for (int[] d : NEIGHBORS) {
            Cell neighbor = view.at(target.x() + d[0], target.y() + d[1], target.z() + d[2]);
            if (neighbor.kind() == Cell.Kind.UNLOADED) {
                return false;
            }
            if (neighbor.kind() == Cell.Kind.WATER || neighbor.kind() == Cell.Kind.LAVA) {
                if (!sealFluid || d[1] < 0) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Whether breaking the target brings a falling block down on the body. Sand and gravel only ever move straight
     * down: a falling target, or the falling column resting on it, drops through the target's own column and nowhere
     * else. That is a danger only when the body stands in that column; sand under a plant, gravel beside an ore and a
     * sand floor two cells away stay where they are or fall clear of the stance.
     */
    private static boolean buriesStance(CellView view, Node stance, Pos target) {
        if (target.x() != stance.x() || target.z() != stance.z()) {
            return false;
        }
        return view.at(target).falls() || view.at(target.offset(0, 1, 0)).falls();
    }

    /** Whether this edge is cardinal, dry, supported, and can be traversed back without more world changes. */
    public static boolean reversible(CellView view, PathStep step) {
        return reversible(view, step, false);
    }

    /** The wet-stance form of reverting one step; see {@link #canBreak(CellView, Node, Pos, Set, boolean, boolean, boolean)}. */
    public static boolean reversible(CellView view, PathStep step, boolean allowWater) {
        int dx = step.to().x() - step.from().x();
        int dy = step.to().y() - step.from().y();
        int dz = step.to().z() - step.from().z();
        if (Math.abs(dx) + Math.abs(dz) != 1 || Math.abs(dy) > 1 || !allowedMove(step.move(), dy)) {
            return false;
        }

        Set<Pos> removed = new HashSet<>(step.breaks());
        CellView projected = (x, y, z) -> removed.contains(new Pos(x, y, z)) ? Cell.AIR : view.at(x, y, z);
        // The stance a step leaves needs free feet and head, but not a floor: a companion that broke the rim under
        // itself rests its box on a neighbour's edge with nothing under its own cell, and demanding a floor there
        // refused every step away from it, leaving it unable to plan at all. Where the step lands still has to hold.
        if (!standable(projected, step.from(), allowWater) || !safeNode(projected, step.to(), allowWater)) {
            return false;
        }
        // A descent is only reversible when the landing can be climbed back to the stance it left. The planner must
        // prove the same one-block ascent the live return assessment probes, or it offers a step down the session
        // refuses at the landing, and the leg spends its retries on routes it can never walk back.
        if (dy < 0 && !canAscendBack(projected, step.to(), step.from())) {
            return false;
        }
        for (Pos block : step.breaks()) {
            if (!view.at(block).breakable()
                    || block.equals(step.from().support())
                    || block.equals(step.to().support())) {
                return false;
            }
        }
        return step.places().isEmpty();
    }

    /**
     * The one-block cardinal ascent {@link MoveGenerator} would emit from {@code from} to {@code to}, reproduced so a
     * planned descent always has a walk-only way back. Every condition here is one the generator itself applies: a
     * climbable column gets a straight CLIMB instead of this ascent, the cell above the lower head must be open for
     * the jump, the upper stance must hold the body, and the rise must fit a walking jump.
     */
    private static boolean canAscendBack(CellView view, Node from, Node to) {
        if (onLadderOrVine(view, from)) {
            return false;
        }
        if (!Standable.enterable(view.at(from.pos().offset(0, 2, 0)))) {
            return false;
        }
        if (!MoveGenerator.standable(view, to) || view.at(to.pos()).kind() == Cell.Kind.WATER) {
            return false;
        }
        return MoveGenerator.feetHeight(view, to) - MoveGenerator.feetHeight(view, from)
                <= MoveGenerator.MAX_JUMP_RISE + 1e-9;
    }

    private static boolean onLadderOrVine(CellView view, Node node) {
        return view.at(node.pos()).kind() == Cell.Kind.CLIMBABLE
                || view.at(node.head()).kind() == Cell.Kind.CLIMBABLE
                || view.at(node.support()).kind() == Cell.Kind.CLIMBABLE;
    }

    private static boolean allowedMove(Move move, int dy) {
        return switch (move) {
            case WALK, CRAWL -> dy == 0;
            case DIG -> dy == 0;
            case ASCEND, DIG_ASCEND -> dy == 1;
            case DESCEND, DIG_DESCEND -> dy == -1;
            default -> false;
        };
    }

    private static boolean standable(CellView view, Node node) {
        return standable(view, node, false);
    }

    private static boolean standable(CellView view, Node node, boolean allowWater) {
        Cell feet = view.at(node.pos());
        Cell head = view.at(node.head());
        return (allowWater || feet.kind() != Cell.Kind.WATER)
                && feet.free()
                && (allowWater || head.kind() != Cell.Kind.WATER)
                && head.free();
    }

    /** Package-private so {@link MiningEntry} names a standable stance without a second copy of the rule. */
    static boolean safeNode(CellView view, Node node) {
        return safeNode(view, node, false);
    }

    /** The wet-stance form: feet and head may be water when the body can breathe there. */
    static boolean safeNode(CellView view, Node node, boolean allowWater) {
        Cell feet = view.at(node.pos());
        Cell head = view.at(node.head());
        Cell support = view.at(node.support());
        return (allowWater || feet.kind() != Cell.Kind.WATER)
                && feet.free()
                && (allowWater || head.kind() != Cell.Kind.WATER)
                && head.free()
                && support.supports()
                && support.kind() != Cell.Kind.UNLOADED;
    }
}
