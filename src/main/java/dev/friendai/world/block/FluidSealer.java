package dev.friendai.world.block;

import dev.friendai.task.TaskContext;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.world.movement.MaterialPicker;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * Plugs the water or lava cells beside a mining target with carried building blocks before the first break, one cell
 * per tick, and confirms each replacement landed. Every placement goes through {@link
 * dev.friendai.task.interact.CompanionHands#placeTransient}, so vanilla placement, protection and material rules
 * apply. A plug is not recorded for cleanup: it is what holds the fluid back after the target is gone.
 */
public final class FluidSealer {

    public enum State {
        WORKING,
        READY,
        REFUSED
    }

    /** How long one cell may refuse to take the block before the seal is given up. */
    private static final int PLACE_TIMEOUT_TICKS = 20;

    private final BlockPos target;
    private final List<BlockPos> cells;
    private final MaterialPicker materials;
    private int index;
    private int waited;
    private String failure = "";

    /**
     * @param target the block about to be mined; the companion is already in reach of it, and its face is the first
     *     anchor tried for the cells beside it
     * @param cells fluid cells to plug, all in world coordinates
     */
    public FluidSealer(BlockPos target, List<BlockPos> cells, MaterialPicker materials) {
        this.target = target.immutable();
        this.cells = List.copyOf(cells);
        this.materials = materials;
    }

    public State tick(TaskContext c) {
        if (PlaceGuard.protects(c, target)) {
            failure = "the target is in a protected place";
            return State.REFUSED;
        }
        while (index < cells.size()) {
            BlockPos cell = cells.get(index);
            if (sealed(c.level(), cell)) {
                index++;
                waited = 0;
                continue;
            }
            if (PlaceGuard.protects(c, cell) || !c.companion().hands().canInteract(cell)) {
                failure = "the fluid cell is protected";
                return State.REFUSED;
            }
            Anchor anchor = anchor(c, cell);
            if (anchor == null) {
                failure = "nothing to build against";
                return State.REFUSED;
            }
            if (PlaceGuard.protects(c, anchor.pos()) || !c.companion().hands().canInteract(anchor.pos())) {
                failure = "the anchor is protected";
                return State.REFUSED;
            }
            Optional<ItemStack> taken = materials.takeCheapest(c.companion().inventory());
            if (taken.isEmpty()) {
                failure = materials.hasSpendable(c.companion().inventory())
                        ? "no building material"
                        : "the blocks I carry are still needed by the plan";
                return State.REFUSED;
            }
            c.companion().hands().placeTransient(taken.get(), anchor.pos(), anchor.face());
            if (!sealed(c.level(), cell)) {
                if (++waited > PLACE_TIMEOUT_TICKS) {
                    failure = "the placement was refused";
                    return State.REFUSED;
                }
                return State.WORKING;
            }
            index++;
            waited = 0;
            return State.WORKING;
        }
        return State.READY;
    }

    public List<BlockPos> cells() {
        return cells;
    }

    /** Why the seal stopped, in the summary's words. */
    public String failure() {
        return failure;
    }

    private record Anchor(BlockPos pos, Direction face) {}

    /**
     * A sturdy face the block can be placed against. The target itself is preferred: the companion already sees it
     * and is in reach of it, so clicking its face into the fluid cell is ordinary placement, not reaching around a
     * wall.
     */
    private @Nullable Anchor anchor(TaskContext c, BlockPos cell) {
        ServerLevel level = c.level();
        for (Direction side : Direction.values()) {
            if (!cell.relative(side).equals(target)) {
                continue;
            }
            Direction face = side.getOpposite();
            BlockState state = level.getBlockState(target);
            if (!state.isAir() && state.isFaceSturdy(level, target, face)) {
                return new Anchor(target, face);
            }
        }
        for (Direction side : Direction.values()) {
            BlockPos against = cell.relative(side);
            BlockState state = level.getBlockState(against);
            Direction face = side.getOpposite();
            if (!state.isAir() && state.isFaceSturdy(level, against, face)) {
                return new Anchor(against, face);
            }
        }
        return null;
    }

    private static boolean sealed(ServerLevel level, BlockPos cell) {
        BlockState state = level.getBlockState(cell);
        return state.getFluidState().isEmpty()
                && !state.getCollisionShape(level, cell).isEmpty();
    }
}
