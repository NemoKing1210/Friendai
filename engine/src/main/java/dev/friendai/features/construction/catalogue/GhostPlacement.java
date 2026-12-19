package dev.friendai.features.construction.catalogue;

import dev.friendai.features.construction.blueprint.BlockSpec;
import dev.friendai.features.construction.blueprint.Blueprint;
import dev.friendai.foundation.spatial.Pos;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Pure transform of a ghost blueprint in the world: origin, clockwise quarter-turns and vertical lift. The server
 * revalidates the confirmed selection before any block is touched.
 */
public record GhostPlacement(Pos origin, int turns, int lift) {
    public static final int MIN_LIFT = -16;
    public static final int MAX_LIFT = 16;

    public GhostPlacement {
        OriginCheck.check(origin);
        if (turns < 0 || turns > 3) throw new IllegalArgumentException("turns must be 0-3");
        if (lift < MIN_LIFT || lift > MAX_LIFT) throw new IllegalArgumentException("lift is out of bounds");
    }

    public static GhostPlacement at(Pos origin) {
        return new GhostPlacement(origin, 0, 0);
    }

    public GhostPlacement rotateClockwise() {
        return new GhostPlacement(origin, (turns + 1) & 3, lift);
    }

    public GhostPlacement rotateCounterClockwise() {
        return new GhostPlacement(origin, (turns + 3) & 3, lift);
    }

    public GhostPlacement nudge(int dx, int dz) {
        return new GhostPlacement(origin.offset(dx, 0, dz), turns, lift);
    }

    public GhostPlacement raise(int dy) {
        int next = Math.clamp(lift + dy, MIN_LIFT, MAX_LIFT);
        return new GhostPlacement(origin, turns, next);
    }

    public int rotatedWidth(Blueprint blueprint) {
        return turns == 1 || turns == 3 ? blueprint.depth() : blueprint.width();
    }

    public int rotatedDepth(Blueprint blueprint) {
        return turns == 1 || turns == 3 ? blueprint.width() : blueprint.depth();
    }

    /** World position of one blueprint cell after rotation and lift. */
    public Pos world(Blueprint blueprint, BlockSpec spec) {
        int x;
        int z;
        switch (turns) {
            case 1 -> {
                x = blueprint.depth() - 1 - spec.z();
                z = spec.x();
            }
            case 2 -> {
                x = blueprint.width() - 1 - spec.x();
                z = blueprint.depth() - 1 - spec.z();
            }
            case 3 -> {
                x = spec.z();
                z = blueprint.width() - 1 - spec.x();
            }
            default -> {
                x = spec.x();
                z = spec.z();
            }
        }
        return new Pos(origin.x() + x, origin.y() + lift + spec.y(), origin.z() + z);
    }

    public List<Pos> blocks(Blueprint blueprint) {
        Objects.requireNonNull(blueprint, "blueprint");
        List<Pos> positions = new ArrayList<>(blueprint.blocks().size());
        for (BlockSpec spec : blueprint.blocks()) positions.add(world(blueprint, spec));
        return List.copyOf(positions);
    }

    public Pos base() {
        return origin.offset(0, lift, 0);
    }

    /** Small origin range guard shared with the preview request. */
    public static final class OriginCheck {
        public static final int MAX_HORIZONTAL = 30_000_000;

        private OriginCheck() {}

        public static void check(Pos origin) {
            if (origin == null) throw new IllegalArgumentException("origin is required");
            if (Math.abs(origin.x()) > MAX_HORIZONTAL || Math.abs(origin.z()) > MAX_HORIZONTAL) {
                throw new IllegalArgumentException("origin is outside the supported world range");
            }
        }
    }
}
