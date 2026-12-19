package dev.friendai.task.plan;

import dev.friendai.debug.DebugTarget;
import dev.friendai.debug.WorkSet;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskState;
import dev.friendai.task.TaskStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;
import net.minecraft.core.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs a list of tasks one after another inside the single-task {@link dev.friendai.server.execution.ExecutionCoordinator}: each step's
 * task is built when the step begins, a step that fails stops the plan, and a step crash or timeout is contained.
 */
public final class SequenceTask implements Task {
    private static final Logger LOGGER = LoggerFactory.getLogger("friendai/task");

    private final String goal;
    private final List<PlanEntry> entries;
    private final IntSupplier stepTimeoutTicks;
    private final List<String> done = new ArrayList<>();

    private Task active;
    private int index;
    private int elapsed;
    private int stepStart;
    private String summary = "";

    /** @param goal short human description, may be null or blank, then the plan is described without it */
    public SequenceTask(String goal, List<PlanEntry> entries, IntSupplier stepTimeoutTicks) {
        this.goal = goal == null || goal.isBlank() ? null : goal.strip();
        this.entries = entries;
        this.stepTimeoutTicks = stepTimeoutTicks;
    }

    @Override
    public String type() {
        return "run_plan";
    }

    /** The plan itself, or the tool of the step that is running; a step still waiting in the queue does not match. */
    @Override
    public boolean matches(String name) {
        return type().equals(name)
                || (active != null
                        && index < entries.size()
                        && entries.get(index).tool().equals(name));
    }

    @Override
    public boolean hasTimeout() {
        return active != null && active.hasTimeout();
    }

    @Override
    public long progressStamp() {
        return active == null ? dev.friendai.task.ProgressWatch.UNKNOWN : active.progressStamp();
    }

    @Override
    public int waitingTicks() {
        return active == null ? -1 : active.waitingTicks();
    }

    @Override
    public int waitingLimitTicks() {
        return active == null ? 0 : active.waitingLimitTicks();
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (active == null) {
            if (index >= entries.size()) {
                summary = prefix() + "done: " + doneText();
                return TaskStatus.SUCCESS;
            }
            PlanEntry entry = entries.get(index);
            try {
                active = entry.factory().create(c);
                active.start(c);
                stepStart = elapsed;
            } catch (IllegalArgumentException e) {
                safeTerminate(active, c);
                return fail(entry.tool(), e.getMessage());
            } catch (RuntimeException e) {
                LOGGER.warn("Plan step {}/{} ({}) crashed while starting", index + 1, entries.size(), entry.tool(), e);
                safeTerminate(active, c);
                return fail(entry.tool(), "task crashed: " + e.getClass().getSimpleName());
            }
        }
        elapsed++;
        TaskStatus status;
        try {
            status = active.tick(c);
        } catch (RuntimeException e) {
            LOGGER.warn(
                    "Plan step {}/{} ({}) crashed",
                    index + 1,
                    entries.size(),
                    entries.get(index).tool(),
                    e);
            safeTerminate(active, c);
            return fail(
                    entries.get(index).tool(), "task crashed: " + e.getClass().getSimpleName());
        }
        if (status == TaskStatus.RUNNING && active.hasTimeout() && elapsed - stepStart > stepTimeoutTicks.getAsInt()) {
            safeTerminate(active, c);
            return fail(entries.get(index).tool(), "timed out");
        }
        if (status == TaskStatus.SUCCESS) {
            done.add(active.resultSummary());
            release(active, c);
            active = null;
            index++;
            return TaskStatus.RUNNING;
        }
        if (status == TaskStatus.FAILED) {
            release(active, c);
            return fail(entries.get(index).tool(), active.resultSummary());
        }
        return TaskStatus.RUNNING;
    }

    /** A terminal outer task must still release the step it was running. */
    @Override
    public void onTerminal(TaskContext c) {
        safeTerminate(active, c);
        active = null;
    }

    /** A cancelled plan hands the runner its current step's cleanup, such as a build's scaffold. */
    @Override
    public Task cleanupAfterCancel(TaskContext c) {
        return active == null ? null : active.cleanupAfterCancel(c);
    }

    /**
     * The remaining plan, so a reload continues at the same step. The running step is saved too when it knows how to
     * save itself (a build), so a build keeps the work and the scaffold already in the world.
     */
    @Override
    public String saveData() {
        List<PlanSave.Step> steps = new ArrayList<>(entries.size());
        for (PlanEntry entry : entries) {
            steps.add(new PlanSave.Step(entry.tool(), entry.args(), entry.principal()));
        }
        String activeData = active == null ? null : active.saveData();
        TaskState activeState = activeData == null ? null : new TaskState(active.type(), activeData);
        return PlanSave.encode(goal, index, done, activeState, steps);
    }

    /**
     * A plan read back from a save: it continues at {@code index}, already reported the {@code done} summaries, and
     * resumes {@code active} (a build) instead of starting that step again.
     */
    public static SequenceTask resumed(
            String goal,
            List<PlanEntry> entries,
            int index,
            List<String> done,
            Task active,
            IntSupplier stepTimeoutTicks) {
        SequenceTask plan = new SequenceTask(goal, entries, stepTimeoutTicks);
        plan.index = Math.min(index, entries.size());
        plan.done.addAll(done);
        plan.active = active;
        return plan;
    }

    @Override
    public void stop(TaskContext c) {
        if (active != null) {
            safeStop(active, c);
            active = null;
        }
    }

    @Override
    public String describe() {
        if (index >= entries.size()) {
            return prefix() + "done: " + doneText();
        }
        String progress = "step " + (index + 1) + "/" + entries.size();
        return active == null
                ? prefix() + progress + " (" + entries.get(index).tool() + ")"
                : prefix() + progress + ": " + active.describe();
    }

    @Override
    public List<DebugTarget> debugTargets() {
        return active == null ? List.of() : active.debugTargets();
    }

    @Override
    public List<BlockPos> workClaims() {
        return active == null ? List.of() : active.workClaims();
    }

    @Override
    public List<WorkSet> debugWorkSets() {
        return active == null ? List.of() : active.debugWorkSets();
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    private TaskStatus fail(String tool, String reason) {
        active = null;
        summary = prefix() + "stopped at step " + (index + 1) + "/" + entries.size() + " (" + tool + "): " + reason
                + "; done before: " + doneText();
        return TaskStatus.FAILED;
    }

    private void safeTerminate(Task task, TaskContext c) {
        if (task == null) return;
        safeStop(task, c);
        release(task, c);
    }

    /** Terminal cleanup for a child that ended on its own; cancellation uses {@link Task#stop}. */
    private void release(Task task, TaskContext c) {
        try {
            task.onTerminal(c);
        } catch (RuntimeException e) {
            LOGGER.warn(
                    "Plan step {}/{} ({}) failed terminal cleanup",
                    index + 1,
                    Math.max(entries.size(), index + 1),
                    task.type(),
                    e);
        }
    }

    private void safeStop(Task task, TaskContext c) {
        try {
            task.stop(c);
        } catch (RuntimeException e) {
            LOGGER.warn(
                    "Plan step {}/{} ({}) failed to stop",
                    index + 1,
                    entries.size(),
                    entries.get(Math.min(index, entries.size() - 1)).tool(),
                    e);
        }
    }

    private String prefix() {
        return goal == null ? "plan " : "plan \"" + goal + "\" ";
    }

    private String doneText() {
        if (done.isEmpty()) {
            return "nothing";
        }
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < done.size(); i++) {
            if (i > 0) {
                text.append("; ");
            }
            text.append(i + 1).append(") ").append(done.get(i));
        }
        return text.toString();
    }
}
