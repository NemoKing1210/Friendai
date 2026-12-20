package dev.friendai.features.construction.minecraft.task;

import dev.friendai.features.construction.blueprint.Blueprint;
import dev.friendai.features.construction.minecraft.build.BlueprintStore;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import java.util.List;
import net.minecraft.core.BlockPos;

/**
 * Drops unfinished build records for the companion's owner in its current dimension. Blocks already placed stay in
 * the world; only the resume record is removed, so the owner can start a new site without the old one being offered
 * again. The optional blueprint and origin narrow which records are dropped.
 */
public final class AbandonBuildTask implements Task {
    private final Blueprint blueprint;
    private final BlockPos origin;
    private String summary = "";

    public AbandonBuildTask(Blueprint blueprint, BlockPos origin) {
        this.blueprint = blueprint;
        this.origin = origin;
    }

    @Override
    public String type() {
        return "build_structure";
    }

    @Override
    public boolean hasTimeout() {
        return false;
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        BlueprintStore store = BlueprintStore.forLevel(c.level());
        String dimension = c.level().dimension().identifier().toString();
        List<BlueprintStore.InProgress> records =
                store.listInProgress(c.companion().ownerUuid(), dimension);
        StringBuilder dropped = new StringBuilder();
        int count = 0;
        for (BlueprintStore.InProgress record : records) {
            if (blueprint != null && !sameBlueprint(blueprint, record.blueprint())) {
                continue;
            }
            if (origin != null && !origin.equals(record.origin())) {
                continue;
            }
            store.deleteInProgress(record.id());
            dev.friendai.server.construction.BuildSiteBoardService.retire(c.level(), record.id());
            if (count > 0) {
                dropped.append(", ");
            }
            dropped.append(record.blueprint().name())
                    .append(" at ")
                    .append(record.origin().getX())
                    .append(' ')
                    .append(record.origin().getY())
                    .append(' ')
                    .append(record.origin().getZ());
            count++;
        }
        if (count == 0) {
            summary = records.isEmpty() ? "no unfinished build to abandon" : "no unfinished build matches";
            return TaskStatus.FAILED;
        }
        summary = "abandoned " + count + (count == 1 ? " unfinished build: " : " unfinished builds: ") + dropped;
        return TaskStatus.SUCCESS;
    }

    @Override
    public void stop(TaskContext c) {}

    @Override
    public String describe() {
        return "abandoning unfinished builds";
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    private static boolean sameBlueprint(Blueprint wanted, Blueprint found) {
        return wanted.name().equals(found.name())
                && wanted.width() == found.width()
                && wanted.height() == found.height()
                && wanted.depth() == found.depth()
                && wanted.blocks().equals(found.blocks());
    }
}
