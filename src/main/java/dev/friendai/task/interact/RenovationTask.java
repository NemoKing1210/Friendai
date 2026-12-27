package dev.friendai.task.interact;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.construction.base.RenovationPlan;
import dev.friendai.features.inventory.minecraft.task.MoveItemsTask;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.task.inventory.DropCollector;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.Approach;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.phys.Vec3;

/**
 * Renovation execution: moves every approved source container into its eligible replacement through the ordinary
 * container task, verifies the source is empty, then removes only emptied source blocks and collects their drops.
 * A failure or full destination leaves the source in place; the checkpoint resumes a committed move without
 * withdrawing its contents twice.
 */
public final class RenovationTask implements Task {
    public enum Phase {
        MOVE,
        BREAK,
        DONE
    }

    private final List<RenovationPlan.Move> moves;
    private final List<BlockPos> sources;
    private Phase phase = Phase.MOVE;
    private int moveIndex;
    private int breakIndex;
    private MoveItemsTask active;
    private Approach approach;
    private DropCollector collector;
    private boolean finished;
    private String summary = "";

    public RenovationTask(RenovationPlan plan, List<BlockPos> sources) {
        this.moves = plan == null ? List.of() : List.copyOf(plan.moves());
        this.sources = sources == null ? List.of() : List.copyOf(sources);
    }

    private RenovationTask(
            List<RenovationPlan.Move> moves,
            List<BlockPos> sources,
            Phase phase,
            int moveIndex,
            int breakIndex,
            MoveItemsTask active) {
        this.moves = List.copyOf(moves);
        this.sources = List.copyOf(sources);
        this.phase = phase;
        this.moveIndex = moveIndex;
        this.breakIndex = breakIndex;
        this.active = active;
    }

    @Override
    public String type() {
        return "renovate_base";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (finished) return TaskStatus.SUCCESS;
        if (phase == Phase.DONE) return finish(TaskStatus.SUCCESS, summary.isEmpty() ? "renovation complete" : summary);
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (collector != null) {
            if (collector.tick(c) == DropCollector.State.COLLECTING) return TaskStatus.RUNNING;
            collector = null;
            breakIndex++;
            return TaskStatus.RUNNING;
        }
        if (phase == Phase.MOVE) {
            while (moveIndex < moves.size()) {
                RenovationPlan.Move move = moves.get(moveIndex);
                BlockPos from = pos(move.source());
                BlockPos to = pos(move.destination());
                if (active == null) {
                    Optional<Container> source = ContainerAccess.at(level, from);
                    if (source.isEmpty()) return fail("source container at " + coords(from) + " is gone");
                    int count = InventoryOps.count(source.get(), ItemMatcher.any());
                    if (count == 0) {
                        moveIndex++;
                        continue;
                    }
                    active = new MoveItemsTask(ItemMatcher.any(), count, from, to);
                    active.start(c);
                }
                TaskStatus status = active.tick(c);
                if (status == TaskStatus.RUNNING) return TaskStatus.RUNNING;
                String childSummary = active.resultSummary();
                active = null;
                if (status == TaskStatus.FAILED) {
                    return fail("moving items from " + coords(from) + " failed: " + childSummary);
                }
                if (!sourceEmpty(level, from)) {
                    return fail("source " + coords(from) + " still holds items after the move");
                }
                moveIndex++;
            }
            phase = Phase.BREAK;
        }
        while (breakIndex < sources.size()) {
            BlockPos source = sources.get(breakIndex);
            if (!level.hasChunkAt(source)) return fail("source " + coords(source) + " is not loaded");
            if (ContainerAccess.at(level, source).isEmpty()) {
                breakIndex++;
                continue;
            }
            Container container = ContainerAccess.at(level, source).orElseThrow();
            int left = InventoryOps.count(container, ItemMatcher.any());
            if (left > 0) {
                return fail("source " + coords(source) + " still holds " + left + " item(s); it was not removed");
            }
            if (PlaceGuard.protects(c, source)) {
                return fail("source " + coords(source) + " is protected; it was not removed");
            }
            if (approach == null) approach = new Approach(source);
            switch (approach.tick(c)) {
                case MOVING -> {
                    return TaskStatus.RUNNING;
                }
                case UNREACHABLE -> {
                    return fail("the source " + coords(source) + " could not be reached for removal");
                }
                case IN_REACH -> approach = null;
            }
            if (!companion.hands().breakBlock(source)) {
                return fail("the source " + coords(source) + " could not be broken");
            }
            collector = new DropCollector(Vec3.atCenterOf(source), 2);
            if (collector.tick(c) == DropCollector.State.COLLECTING) return TaskStatus.RUNNING;
            collector = null;
            breakIndex++;
        }
        phase = Phase.DONE;
        summary = "renovation complete: moved " + moves.size() + " container(s), removed " + sources.size()
                + " source(s)";
        return finish(TaskStatus.SUCCESS, summary);
    }

    private static boolean sourceEmpty(ServerLevel level, BlockPos from) {
        Optional<Container> source = ContainerAccess.at(level, from);
        return source.isEmpty() || InventoryOps.count(source.get(), ItemMatcher.any()) == 0;
    }

    @Override
    public void stop(TaskContext c) {
        if (active != null) {
            active.stop(c);
            active = null;
        }
        if (approach != null) {
            approach.stop(c);
            approach = null;
        }
        if (collector != null) {
            collector.stop(c);
            collector = null;
        }
    }

    @Override
    public String describe() {
        return "renovating a base facility (moves " + Math.min(moveIndex, moves.size()) + "/" + moves.size() + ", "
                + "removals " + Math.min(breakIndex, sources.size()) + "/" + sources.size() + ")";
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public String saveData() {
        if (phase == Phase.DONE) return null;
        JsonObject root = new JsonObject();
        root.addProperty("v", 1);
        root.addProperty("phase", phase.name());
        root.addProperty("moveIndex", moveIndex);
        root.addProperty("breakIndex", breakIndex);
        JsonArray moveArray = new JsonArray();
        for (RenovationPlan.Move move : moves) {
            JsonArray one = new JsonArray();
            addPos(one, move.source());
            addPos(one, move.destination());
            one.add(move.itemCount());
            moveArray.add(one);
        }
        root.add("moves", moveArray);
        JsonArray sourceArray = new JsonArray();
        for (BlockPos source : sources) sourceArray.add(source.asLong());
        root.add("sources", sourceArray);
        if (active != null) {
            String data = active.saveData();
            if (data != null) root.addProperty("active", data);
        }
        return root.toString();
    }

    public static Optional<Task> restore(String data, TaskContext context) {
        try {
            JsonObject root = JsonParser.parseString(data).getAsJsonObject();
            if (root.get("v").getAsInt() != 1) return Optional.empty();
            Phase phase = Phase.valueOf(root.get("phase").getAsString());
            int moveIndex = root.get("moveIndex").getAsInt();
            int breakIndex = root.get("breakIndex").getAsInt();
            List<RenovationPlan.Move> moves = new ArrayList<>();
            for (var element : root.getAsJsonArray("moves")) {
                JsonArray one = element.getAsJsonArray();
                moves.add(new RenovationPlan.Move(
                        new dev.friendai.foundation.spatial.Pos(
                                one.get(0).getAsInt(),
                                one.get(1).getAsInt(),
                                one.get(2).getAsInt()),
                        new dev.friendai.foundation.spatial.Pos(
                                one.get(3).getAsInt(),
                                one.get(4).getAsInt(),
                                one.get(5).getAsInt()),
                        one.get(6).getAsInt()));
            }
            List<BlockPos> sources = new ArrayList<>();
            for (var element : root.getAsJsonArray("sources")) sources.add(BlockPos.of(element.getAsLong()));
            if (moveIndex < 0 || moveIndex > moves.size() || breakIndex < 0 || breakIndex > sources.size()) {
                return Optional.empty();
            }
            MoveItemsTask active = null;
            if (root.has("active")) {
                Optional<Task> child = dev.friendai.features.inventory.minecraft.task.MoveItemsCheckpoints.move(
                        new dev.friendai.task.TaskState(
                                "move_items", root.get("active").getAsString()),
                        context);
                if (child.isPresent() && child.get() instanceof MoveItemsTask move) active = move;
            }
            return Optional.of(new RenovationTask(moves, sources, phase, moveIndex, breakIndex, active));
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }

    private static void addPos(JsonArray array, dev.friendai.foundation.spatial.Pos pos) {
        array.add(pos.x());
        array.add(pos.y());
        array.add(pos.z());
    }

    private static BlockPos pos(dev.friendai.foundation.spatial.Pos pos) {
        return new BlockPos(pos.x(), pos.y(), pos.z());
    }

    private TaskStatus fail(String message) {
        finished = true;
        summary = message;
        return TaskStatus.FAILED;
    }

    private TaskStatus finish(TaskStatus status, String message) {
        finished = true;
        summary = message;
        return status;
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }
}
