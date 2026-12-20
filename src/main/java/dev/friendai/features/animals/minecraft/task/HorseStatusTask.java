package dev.friendai.features.animals.minecraft.task;

import dev.friendai.features.animals.HorseBond;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import java.util.Optional;
import java.util.UUID;

/** Reports the companion's remembered horse location, dimension and saddle state. */
public final class HorseStatusTask implements Task {
    private boolean done;
    private TaskStatus terminal = TaskStatus.RUNNING;
    private String summary = "";

    @Override
    public String type() {
        return "tame_animal";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) return terminal;
        done = true;
        UUID owner = c.companion().ownerUuid();
        if (owner == null) {
            summary = "I don't have an owner to keep a horse for";
            terminal = TaskStatus.FAILED;
            return terminal;
        }
        Optional<HorseBond.Bond> bond = c.horseBonds().bond(owner);
        if (bond.isEmpty()) {
            summary = "I don't have a horse";
            terminal = TaskStatus.FAILED;
            return terminal;
        }
        summary = "my " + HorseBond.location(bond.get()).orElse("horse");
        terminal = TaskStatus.SUCCESS;
        return terminal;
    }

    @Override
    public void stop(TaskContext c) {}

    @Override
    public String describe() {
        return "checking where my horse is";
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
