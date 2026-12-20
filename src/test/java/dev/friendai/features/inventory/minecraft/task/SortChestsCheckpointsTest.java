package dev.friendai.features.inventory.minecraft.task;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.task.Task;
import dev.friendai.task.TaskState;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SortChestsCheckpointsTest {
    @Test
    void anEmptyHandedSortCheckpointResumesTheSameRadius() {
        String data = SortChestsCheckpoints.encode(12, null, List.of(), null);
        Optional<Task> restored = SortChestsCheckpoints.sort(new TaskState(SortChestsTask.TYPE, data), null);
        assertTrue(restored.isPresent());
        assertEquals(SortChestsTask.TYPE, restored.get().type());
        assertTrue(restored.get().describe().contains("12"), restored.get().describe());
    }

    @Test
    void malformedOrOutOfRangeCheckpointsAreRejected() {
        assertTrue(
                SortChestsCheckpoints.sort(new TaskState("other", "v1|8"), null).isEmpty());
        assertTrue(SortChestsCheckpoints.sort(new TaskState(SortChestsTask.TYPE, "v1|0"), null)
                .isEmpty());
        assertTrue(SortChestsCheckpoints.sort(new TaskState(SortChestsTask.TYPE, "v1|17"), null)
                .isEmpty());
        assertTrue(SortChestsCheckpoints.sort(new TaskState(SortChestsTask.TYPE, "v2|8|1|not-base64"), null)
                .isEmpty());
    }
}
