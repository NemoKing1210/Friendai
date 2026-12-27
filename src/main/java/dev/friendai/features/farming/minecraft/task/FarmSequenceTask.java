package dev.friendai.features.farming.minecraft.task;

import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** Runs one bounded farm pass per crop over the same area in a single job. */
public final class FarmSequenceTask implements Task {
    private final List<FarmTask> passes;
    private int index;
    private FarmTask current;
    private final List<String> done = new ArrayList<>();
    private String summary = "";

    public FarmSequenceTask(List<FarmTask> passes) {
        if (passes.isEmpty()) throw new IllegalArgumentException("give at least one crop");
        this.passes = List.copyOf(passes);
    }

    @Override
    public String type() {
        return "farm";
    }

    @Override
    public void start(TaskContext c) {
        current = null;
        index = 0;
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (current == null) {
            if (index >= passes.size()) {
                summary = "farm passes finished: " + String.join("; ", done);
                return TaskStatus.SUCCESS;
            }
            current = passes.get(index++);
            current.start(c);
        }
        TaskStatus status = current.tick(c);
        if (status == TaskStatus.RUNNING) return TaskStatus.RUNNING;
        done.add(current.resultSummary());
        boolean failed = status == TaskStatus.FAILED;
        current = null;
        if (index >= passes.size()) {
            summary = "farm passes finished: " + String.join("; ", done);
            return failed && done.size() == passes.size() && passes.size() == 1 ? TaskStatus.FAILED : TaskStatus.SUCCESS;
        }
        return TaskStatus.RUNNING;
    }

    @Override
    public void stop(TaskContext c) {
        if (current != null) {
            current.stop(c);
            current = null;
        }
    }

    @Override
    public String describe() {
        return "farming " + passes.size() + " crop passes over one area";
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
