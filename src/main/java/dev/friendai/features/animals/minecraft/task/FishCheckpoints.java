package dev.friendai.features.animals.minecraft.task;

import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskState;
import java.util.Optional;

/** Versioned checkpoint for a counted {@link FishTask}: the total request and the confirmed catches already taken. */
public final class FishCheckpoints {
    private static final String VERSION = "v1";
    private static final int FIELDS = 3;
    private static final int MAX_COUNT = 16;

    private FishCheckpoints() {}

    static String encode(FishTask task) {
        return VERSION + "|" + task.requestedCount() + "|" + task.caughtSoFar();
    }

    public static Optional<Task> fish(TaskState state, TaskContext context) {
        if (state == null
                || !FishTask.TYPE.equals(state.type())
                || state.data() == null
                || state.data().isBlank()) {
            return Optional.empty();
        }
        try {
            String[] fields = state.data().split("\\|", -1);
            if (fields.length != FIELDS || !VERSION.equals(fields[0])) return Optional.empty();
            int count = Integer.parseInt(fields[1]);
            int caught = Integer.parseInt(fields[2]);
            if (count < 1 || count > MAX_COUNT || caught < 0 || caught > count) return Optional.empty();
            return Optional.of(FishTask.resumed(count, caught));
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }
}
