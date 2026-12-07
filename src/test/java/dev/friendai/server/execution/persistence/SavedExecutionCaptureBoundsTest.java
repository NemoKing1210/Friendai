package dev.friendai.server.execution.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.friendai.task.TaskState;
import org.junit.jupiter.api.Test;

/**
 * A live activation counter is not a document: an open-ended task (a farm tended for days) keeps counting past the
 * bound a saved document may claim. Capture must saturate instead of throwing, or the whole body save fails.
 */
class SavedExecutionCaptureBoundsTest {
    @Test
    void aLiveElapsedCountBeyondTheCapIsSaturatedAtCapture() {
        assertEquals(
                SavedExecution.MAX_ACTIVE_ELAPSED_TICKS,
                TaskPersistenceCoordinator.boundedElapsed(Integer.MAX_VALUE),
                "an activation that ran longer than the format's cap still has to save");

        SavedExecution.Activation activation = new SavedExecution.Activation(
                0,
                new TaskState("tend_farm", "0,64,0,8"),
                TaskPersistenceCoordinator.boundedElapsed(Integer.MAX_VALUE),
                0);
        assertEquals(SavedExecution.MAX_ACTIVE_ELAPSED_TICKS, activation.elapsedTicks());
    }

    @Test
    void aTimedBudgetUnderTheCapIsSavedExactlySoItsRemainingTimeSurvives() {
        int elapsed = 1_200;

        assertEquals(elapsed, TaskPersistenceCoordinator.boundedElapsed(elapsed));
        assertEquals(0, TaskPersistenceCoordinator.boundedElapsed(-5), "a counter never goes below zero");
    }
}
