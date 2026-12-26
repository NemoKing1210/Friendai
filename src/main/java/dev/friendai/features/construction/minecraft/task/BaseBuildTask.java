package dev.friendai.features.construction.minecraft.task;

import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import java.util.List;

/** Runs the existing build task for each facility or road of one base stage, then records the stage verified. */
public final class BaseBuildTask implements Task {
    private final List<BuildTask> delegates;
    private final Runnable onComplete;
    private final String description;
    private int index;
    private boolean done;
    private TaskStatus status = TaskStatus.RUNNING;
    private String summary = "";

    public BaseBuildTask(List<BuildTask> delegates, Runnable onComplete, String description) {
        this.delegates = delegates == null ? List.of() : List.copyOf(delegates);
        this.onComplete = onComplete == null ? () -> {} : onComplete;
        this.description = description == null ? "build base" : description;
    }

    @Override
    public String type() {
        return "build_base";
    }

    @Override
    public void start(TaskContext context) {
        if (!delegates.isEmpty()) delegates.getFirst().start(context);
    }

    @Override
    public TaskStatus tick(TaskContext context) {
        if (done) return status;
        if (delegates.isEmpty()) {
            done = true;
            status = TaskStatus.FAILED;
            summary = "the base stage has no build work";
            return status;
        }
        BuildTask current = delegates.get(index);
        TaskStatus result = current.tick(context);
        if (result == TaskStatus.RUNNING) return TaskStatus.RUNNING;
        if (result != TaskStatus.SUCCESS) {
            done = true;
            status = result;
            summary = current.resultSummary();
            return status;
        }
        index++;
        if (index >= delegates.size()) {
            onComplete.run();
            done = true;
            status = TaskStatus.SUCCESS;
            summary = "built " + description;
            return status;
        }
        delegates.get(index).start(context);
        return TaskStatus.RUNNING;
    }

    @Override
    public void stop(TaskContext context) {
        if (index < delegates.size()) delegates.get(index).stop(context);
    }

    @Override
    public String describe() {
        return description;
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
