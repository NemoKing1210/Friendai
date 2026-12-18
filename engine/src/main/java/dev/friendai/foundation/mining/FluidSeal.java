package dev.friendai.features.mining;

import dev.friendai.foundation.spatial.Cell;
import dev.friendai.foundation.spatial.CellView;
import dev.friendai.foundation.spatial.Pos;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Fluid neighbours of a mining target that have to be plugged before its first break.
 *
 * <p>A player facing an ore beside water or lava places a block into the fluid cell first and mines the ore from the
 * dry side. This policy names the cells to plug and whether one of them cannot be plugged at all. Fluid directly
 * below the target is deliberately not listed: breaking above lava stays refused by the existing floor rule, so a
 * target whose only hazard is below it is never quietly opened by a plug.
 */
public final class FluidSeal {

    /** Which fluid sits beside the target, for the typed refusal and the owner message. */
    public enum Kind {
        WATER,
        LAVA
    }

    /** The four horizontal neighbours and the cell above, in a fixed order; below is the floor rule's concern. */
    private static final int[][] SIDES = {{1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {0, 1, 0}};

    /**
     * @param cells fluid cells that can be plugged, in deterministic order
     * @param fluid the fluid to name: lava if any lava is involved, otherwise water; null when no fluid is involved
     * @param blockedAt the first fluid cell that cannot be plugged, or null when every fluid cell can be
     */
    public record Plan(List<Pos> cells, Kind fluid, Pos blockedAt) {
        public Plan {
            cells = List.copyOf(cells);
        }

        public boolean empty() {
            return cells.isEmpty();
        }

        public boolean blocked() {
            return blockedAt != null;
        }

        public boolean needsSeal() {
            return !cells.isEmpty();
        }
    }

    private FluidSeal() {}

    public static Plan plan(CellView view, Pos target, Predicate<Pos> sealable) {
        Objects.requireNonNull(view, "view");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(sealable, "sealable");
        List<Pos> cells = new ArrayList<>();
        Kind blockedKind = null;
        Pos blockedAt = null;
        Kind anyKind = null;
        for (int[] direction : SIDES) {
            Pos neighbor = target.offset(direction[0], direction[1], direction[2]);
            Kind kind = kindOf(view.at(neighbor));
            if (kind == null) {
                continue;
            }
            if (anyKind == null || kind == Kind.LAVA) {
                anyKind = kind;
            }
            if (!sealable.test(neighbor)) {
                if (blockedAt == null) {
                    blockedKind = kind;
                    blockedAt = neighbor;
                }
                continue;
            }
            cells.add(neighbor);
        }
        if (blockedAt != null) {
            return new Plan(cells, blockedKind, blockedAt);
        }
        return new Plan(cells, anyKind, null);
    }

    private static Kind kindOf(Cell cell) {
        return switch (cell.kind()) {
            case WATER -> Kind.WATER;
            case LAVA -> Kind.LAVA;
            default -> null;
        };
    }
}
