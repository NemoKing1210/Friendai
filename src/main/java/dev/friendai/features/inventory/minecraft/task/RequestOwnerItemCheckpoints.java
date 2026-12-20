package dev.friendai.features.inventory.minecraft.task;

import dev.friendai.features.inventory.OwnerItemRequest;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskState;
import java.util.Optional;

/** Versioned checkpoint for an open {@link RequestOwnerItemTask}: item, total, received count and expiry tick. */
public final class RequestOwnerItemCheckpoints {
    private static final String VERSION = "v1";

    private RequestOwnerItemCheckpoints() {}

    static String encode(String itemId, int requested, int received, long expiresAtTick) {
        if (itemId == null || itemId.isBlank() || requested < 1 || received < 0 || received >= requested) {
            return null;
        }
        return VERSION + "|" + itemId + "|" + requested + "|" + received + "|" + expiresAtTick;
    }

    public static Optional<Task> request(TaskState state, TaskContext context) {
        if (state == null
                || !RequestOwnerItemTask.TYPE.equals(state.type())
                || state.data() == null
                || state.data().isBlank()) {
            return Optional.empty();
        }
        try {
            String[] p = state.data().split("\\|", -1);
            if (p.length != 5 || !VERSION.equals(p[0]) || p[1].isBlank()) return Optional.empty();
            int requested = Integer.parseInt(p[2]);
            int received = Integer.parseInt(p[3]);
            long expires = Long.parseLong(p[4]);
            if (requested < 1
                    || requested > OwnerItemRequest.MAX_COUNT
                    || received < 0
                    || received >= requested
                    || expires <= 0L) {
                return Optional.empty();
            }
            long now =
                    context != null && context.level() != null ? context.level().getGameTime() : 0L;
            int remainingTicks = (int) Math.max(1L, expires - now);
            return Optional.of(RequestOwnerItemTask.resumed(p[1], remainingTicks, requested, received, expires));
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }
}
