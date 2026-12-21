package dev.friendai.features.cooking.minecraft.task;

import dev.friendai.debug.DebugAction;
import dev.friendai.debug.DebugTarget;
import dev.friendai.features.crafting.Station;
import dev.friendai.features.crafting.minecraft.Stations;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.DropSettle;
import dev.friendai.world.block.BlockBreaker;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Walks back to a station the companion placed for a craft and did not need again, and puts it in the inventory. It
 * runs quietly in place of the default activity, so the companion looks after its things without interrupting the
 * brain.
 */
public final class CollectStationTask implements Task {
    /** How long the companion waits for the station's drop to appear and be picked up after the block breaks. */
    private static final int SETTLE_TICKS = 20;

    private final Station station;
    private final BlockPos pos;
    private BlockBreaker breaker;
    private DropSettle settle;
    private String summary = "";

    public CollectStationTask(Station station, BlockPos pos) {
        this.station = station;
        this.pos = pos;
    }

    @Override
    public String type() {
        return "collect_station";
    }

    @Override
    public boolean emitsEvents() {
        return false;
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (settle != null) {
            if (!settle.tick(c)) {
                return TaskStatus.RUNNING;
            }
            int gathered = settle.collected();
            settle = null;
            summary = gathered > 0
                    ? "put the " + station.noun() + " back"
                    : "broke the " + station.noun() + " at " + coords() + " but the drop did not reach the bag";
            return gathered > 0 ? TaskStatus.SUCCESS : TaskStatus.FAILED;
        }
        Block block = Stations.block(station);
        if (breaker == null) {
            if (block == null || !c.level().getBlockState(pos).is(block)) {
                summary = "the " + station.noun() + " at " + coords() + " is gone";
                return TaskStatus.SUCCESS;
            }
            BlockState state = c.level().getBlockState(pos);
            if (!SmeltTask.hasPickaxe(c.companion(), state)) {
                // Breaking it without the right tool wastes the station; leave it standing and say so.
                summary = "left the " + station.noun() + " at " + coords() + " because I have no tool to pick it up";
                return TaskStatus.SUCCESS;
            }
            breaker = new BlockBreaker(pos, current -> current.is(block));
        }
        BlockBreaker.State state = breaker.tick(c);
        return switch (state) {
            case WORKING -> TaskStatus.RUNNING;
            case BROKEN -> {
                // The drop lands after the vanilla pickup delay: stay until it is in the inventory. Only the station's
                // own
                // item is taken, so a nearby unrelated drop is not vacuumed into this quiet errand.
                breaker.stop(c);
                breaker = null;
                String itemId = BuiltInRegistries.ITEM.getKey(block.asItem()).toString();
                settle = new DropSettle(
                        SETTLE_TICKS,
                        DropSettle.INTERACT_RADIUS,
                        dev.friendai.task.inventory.ItemMatcher.parse(itemId).orElse(null));
                yield TaskStatus.RUNNING;
            }
            case GONE -> {
                summary = "the " + station.noun() + " at " + coords() + " is gone";
                yield TaskStatus.SUCCESS;
            }
            case UNREACHABLE -> {
                summary = "left the " + station.noun() + " at " + coords() + " where I can't reach it";
                yield TaskStatus.SUCCESS;
            }
            case OUT_OF_SIGHT -> {
                summary = "left the " + station.noun() + " at " + coords() + " where I can't see it";
                yield TaskStatus.SUCCESS;
            }
            case PROTECTED -> {
                summary = breaker.reason(state);
                yield TaskStatus.FAILED;
            }
        };
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public void stop(TaskContext c) {
        settle = null;
        if (breaker != null) {
            breaker.stop(c);
            breaker = null;
        }
    }

    @Override
    public String describe() {
        return "fetching back the " + station.noun() + " at " + coords();
    }

    @Override
    public java.util.List<DebugTarget> debugTargets() {
        if (settle != null) {
            return java.util.List.of();
        }
        DebugAction action = breaker == null ? DebugAction.COLLECT : DebugAction.BREAK;
        String detail = breaker == null ? "Collect " + station.noun() : "Take back " + station.noun();
        return java.util.List.of(new DebugTarget(pos.getX(), pos.getY(), pos.getZ(), action, detail));
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    private String coords() {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }
}
