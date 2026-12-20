package dev.friendai.features.inventory.minecraft.task;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.task.Task;
import dev.friendai.task.TaskState;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class RequestOwnerItemCheckpointsTest {
    @Test
    void anOpenRequestRoundTripsItsItemCountsAndExpiry() {
        String data = RequestOwnerItemCheckpoints.encode("minecraft:bone", 4, 1, 500L);
        Optional<Task> restored =
                RequestOwnerItemCheckpoints.request(new TaskState(RequestOwnerItemTask.TYPE, data), null);
        assertTrue(restored.isPresent());
        assertEquals(RequestOwnerItemTask.TYPE, restored.get().type());
        assertTrue(
                restored.get().describe().contains("minecraft:bone"),
                restored.get().describe());
        assertTrue(restored.get().describe().contains("4"), restored.get().describe());
    }

    @Test
    void malformedOrCompletedOrForeignCheckpointsAreRejected() {
        assertTrue(RequestOwnerItemCheckpoints.request(new TaskState("other", "v1|minecraft:bone|4|1|500"), null)
                .isEmpty());
        assertTrue(RequestOwnerItemCheckpoints.request(
                        new TaskState(RequestOwnerItemTask.TYPE, "v2|minecraft:bone|4|1|500"), null)
                .isEmpty());
        assertTrue(RequestOwnerItemCheckpoints.request(
                        new TaskState(RequestOwnerItemTask.TYPE, "v1|minecraft:bone|4|4|500"), null)
                .isEmpty());
        assertTrue(RequestOwnerItemCheckpoints.request(
                        new TaskState(RequestOwnerItemTask.TYPE, "v1|minecraft:bone|65|1|500"), null)
                .isEmpty());
        assertEquals(null, RequestOwnerItemCheckpoints.encode("minecraft:bone", 2, 2, 500L));
        assertEquals(null, RequestOwnerItemCheckpoints.encode("", 2, 0, 500L));
    }
}
