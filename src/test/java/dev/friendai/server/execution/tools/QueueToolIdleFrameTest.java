package dev.friendai.server.execution.tools;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.GuardFacts;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.QueuedStep;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The queue_add idle dry run must judge progress conditions against the queue's own clock and odometer. */
class QueueToolIdleFrameTest {
    private static QueuedStep step() {
        return new QueuedStep("jump", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of());
    }

    /**
     * When the guard holds the plan takes the empty {@code then} arm and finishes idle; when it does not, the
     * {@code else} arm emits an action, so the plan would really do something.
     */
    private static PlanDefinition planWith(Guard guard) {
        return new PlanDefinition(
                List.of(new PlanNode.Conditional(guard, List.of(), List.of(new PlanNode.Action(step())))));
    }

    /** A facts double whose progress frame is the supplied queue clock and odometer. */
    private static GuardFacts at(long clock, long distance) {
        return new GuardFacts() {
            @Override
            public int countItems(String idOrTag) {
                return 0;
            }

            @Override
            public int emptySlots() {
                return 36;
            }

            @Override
            public float healthFraction() {
                return 1f;
            }

            @Override
            public int ownerDistance() {
                return 0;
            }

            @Override
            public int countBlocks(String idOrTag, int radius) {
                return 0;
            }

            @Override
            public String dimension() {
                return "minecraft:overworld";
            }

            @Override
            public long simulationTick() {
                return clock;
            }

            @Override
            public int distanceTravelled() {
                return (int) distance;
            }

            @Override
            public long travelledMilliBlocks() {
                // The full odometer: the guard subtracts the plan's baseline (passed as refresh startDistance).
                return distance * 1000L;
            }
        };
    }

    @Test
    void aTimeElapsedConditionUsesTheQueueClockFrameNotZero() {
        PlanDefinition plan = planWith(new Guard.TimeElapsed(100));
        assertFalse(
                QueueTools.finishesIdleAt(at(150, 0), plan, 150, 0),
                "a fresh plan at queue clock 150 has not waited 100 ticks yet");
        assertTrue(
                QueueTools.finishesIdleAt(at(150, 0), plan, 50, 0),
                "a plan started at queue clock 50 has already waited 100 ticks");
    }

    @Test
    void aFutureRepeatIsNotIdleAtALargeQueueClock() {
        PlanDefinition repeat = new PlanDefinition(
                List.of(new PlanNode.Repeat(List.of(new PlanNode.Action(step())), new Guard.TimeElapsed(2400), 24)));
        assertFalse(
                QueueTools.finishesIdleAt(at(5000, 0), repeat, 5000, 0),
                "a repeat waiting 2400 future ticks runs its body instead of finishing idle");
        assertTrue(
                QueueTools.finishesIdleAt(at(5000, 0), repeat, 2000, 0),
                "a repeat whose wait already elapsed finishes idle");
    }

    @Test
    void aDistanceConditionUsesTheQueueOdometerNotZero() {
        PlanDefinition plan = planWith(new Guard.DistanceTravelled(40));
        assertTrue(
                QueueTools.finishesIdleAt(at(0, 40), plan, 0, 0),
                "40 of the required 40 blocks already travelled on the queue odometer");
        assertFalse(
                QueueTools.finishesIdleAt(at(0, 40), plan, 0, 40_000),
                "a fresh plan at odometer 40 blocks has not travelled yet");
        assertFalse(
                QueueTools.finishesIdleAt(at(0, 5), plan, 0, 0),
                "only 5 blocks travelled, so the condition is not yet met and the else arm would run");
    }
}
