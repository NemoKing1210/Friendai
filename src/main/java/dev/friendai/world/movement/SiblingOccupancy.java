package dev.friendai.world.movement;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.foundation.spatial.Cell;
import dev.friendai.foundation.spatial.CellView;
import dev.friendai.foundation.spatial.Pos;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

/**
 * A route view that charges extra time for cells occupied by same-owner siblings, so a search detours around a
 * standing companion when the detour is cheaper than waiting for it. Purely a cost hint: the cell is still standable
 * and remains reachable as a last resort.
 */
public final class SiblingOccupancy implements CellView {
    /** Ticks added for entering a cell a sibling stands in, roughly a seventeen-block detour. */
    public static final double PENALTY = 80.0;

    private final CellView base;
    private final Set<Long> occupied;
    private final double penalty;

    private SiblingOccupancy(CellView base, Set<Long> occupied, double penalty) {
        this.base = base;
        this.occupied = occupied;
        this.penalty = penalty;
    }

    /** Wraps {@code base} with the feet and head cells of the companion's loaded same-owner siblings. */
    public static CellView around(CompanionEntity self, CellView base) {
        if (self.ownerUuid() == null || !(self.level() instanceof ServerLevel level)) {
            return base;
        }
        List<CompanionEntity> siblings = CompanionManager.get(level.getServer()).loadedForOwner(self.ownerUuid());
        if (siblings.size() <= 1) {
            return base;
        }
        Set<Long> cells = new HashSet<>();
        for (CompanionEntity sibling : siblings) {
            if (sibling == self || !sibling.isAlive() || sibling.isRemoved() || sibling.level() != level) {
                continue;
            }
            BlockPos feet = sibling.blockPosition();
            cells.add(Pos.pack(feet.getX(), feet.getY(), feet.getZ()));
            cells.add(Pos.pack(feet.getX(), feet.getY() + 1, feet.getZ()));
        }
        return cells.isEmpty() ? base : new SiblingOccupancy(base, cells, PENALTY);
    }

    @Override
    public Cell at(int x, int y, int z) {
        return base.at(x, y, z);
    }

    @Override
    public double penalty(int x, int y, int z) {
        return occupied.contains(Pos.pack(x, y, z)) ? penalty : 0.0;
    }
}
