package dev.friendai.features.animals.minecraft.task;

import dev.friendai.features.animals.PetBonds;
import dev.friendai.features.animals.PetBonds.Bond;
import dev.friendai.features.animals.PetBonds.Kind;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.jetbrains.annotations.Nullable;

/** Reports the stored location and state of the companion's bonded pets, or of one kind. */
public final class PetStatusTask implements Task {
    private final @Nullable Kind kind;
    private boolean done;
    private TaskStatus terminal = TaskStatus.RUNNING;
    private String summary = "";

    public PetStatusTask(@Nullable Kind kind) {
        this.kind = kind;
    }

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
            summary = "I don't have an owner to keep pets for";
            terminal = TaskStatus.FAILED;
            return terminal;
        }
        List<Bond> bonds;
        if (kind == null) {
            bonds = c.petBonds().bonds(owner);
        } else {
            bonds = c.petBonds().bond(owner, kind).map(List::of).orElse(List.of());
        }
        if (bonds.isEmpty()) {
            if (kind != null) {
                summary = "I don't have a " + kind.name().toLowerCase(Locale.ROOT);
                terminal = TaskStatus.FAILED;
            } else {
                summary = "I don't have any pets";
                terminal = TaskStatus.SUCCESS;
            }
            return terminal;
        }
        List<String> lines = new ArrayList<>(bonds.size());
        for (Bond bond : bonds) {
            lines.add(PetBonds.location(bond) + " (" + bond.state().name().toLowerCase(Locale.ROOT) + ")");
        }
        summary = String.join("; ", lines);
        terminal = TaskStatus.SUCCESS;
        return terminal;
    }

    @Override
    public void stop(TaskContext c) {}

    @Override
    public String describe() {
        return kind == null
                ? "checking on my pets"
                : "checking on my " + kind.name().toLowerCase(Locale.ROOT);
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
