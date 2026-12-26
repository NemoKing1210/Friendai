package dev.friendai.features.cooking.minecraft.task;

import dev.friendai.debug.DebugAction;
import dev.friendai.debug.DebugTarget;
import dev.friendai.features.crafting.Station;
import dev.friendai.features.crafting.minecraft.Stations;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.DropCollector;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.block.BlockBreaker;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Walks back to a station the companion placed for a craft and did not need again, and puts it in the inventory. It
 * runs quietly in place of the default activity, so the companion looks after its things without interrupting the
 * brain.
 */
public final class CollectStationTask implements Task {
    /** How long the companion walks to and collects the station's drop after the block breaks. */
    private static final int COLLECT_TICKS = 200;
    /** How far from the broken station its drop may land and still belong to this errand. */
    private static final int COLLECT_RADIUS = 6;

    private final Station station;
    private final BlockPos pos;
    private BlockBreaker breaker;
    private DropCollector collector;
    private String summary = "";

    public CollectStationTask(Station station, BlockPos pos) {
        this.station = station;
        this.pos = pos;
    }

    @Override
    public boolean ownsDropCollection() {
        return true;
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
        if (collector != null) {
            if (collector.tick(c) != DropCollector.State.DONE) {
                return TaskStatus.RUNNING;
            }
            int gathered = collector.collected();
            String dropCell = collector.leftovers().stream()
                    .map(left -> left.cell().toShortString())
                    .findFirst()
                    .orElse(coords());
            collector.stop(c);
            collector = null;
            if (gathered > 0) {
                summary = "put the " + station.noun() + " back";
                return TaskStatus.SUCCESS;
            }
            java.util.Map<String, String> facts = new java.util.LinkedHashMap<>();
            facts.put("station", station.noun());
            facts.put("broken_at", coords());
            facts.put("drop_cell", dropCell);
            c.decision(dev.friendai.foundation.diagnostics.LogEvents.INVENTORY_DELTA, "station_drop_missed", facts);
            summary = "broke the " + station.noun() + " at " + coords()
                    + " but the drop did not reach the bag (drop cell " + dropCell + ")";
            return TaskStatus.FAILED;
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
                collector = new DropCollector(
                        Vec3.atCenterOf(pos),
                        COLLECT_RADIUS,
                        ItemMatcher.parse(itemId).orElse(null),
                        java.util.Set.of(),
                        COLLECT_TICKS);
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
        if (collector != null) {
            collector.stop(c);
            collector = null;
        }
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
        if (collector != null) {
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
