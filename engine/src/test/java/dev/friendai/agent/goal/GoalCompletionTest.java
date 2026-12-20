package dev.friendai.agent.goal;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.GuardFacts;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** A goal closes on complete, world-checkable evidence and never on a free-form or unmet requirement. */
class GoalCompletionTest {
    private static GuardFacts cards(int count, int slots) {
        return new GuardFacts() {
            @Override
            public int countItems(String id) {
                return count;
            }

            @Override
            public int emptySlots() {
                return slots;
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
            public int countBlocks(String id, int radius) {
                return 0;
            }

            @Override
            public String dimension() {
                return "minecraft:overworld";
            }
        };
    }

    private static Goal goal(String text, List<Criterion> criteria) {
        return new Goal(1, text, criteria, GoalStatus.ACTIVE, 0, 0, List.of(), 0, false);
    }

    @Test
    void aFullyProvenGoalIsComplete() {
        Goal goal = goal(
                "gather logs",
                List.of(new Criterion("12 logs", Optional.of(new Guard.HasItem("minecraft:oak_log", 12)))));

        assertTrue(GoalCompletion.check(goal, cards(12, 4)).complete());
    }

    @Test
    void aPartlyProvenGoalStaysOpen() {
        Goal goal = goal(
                "gather logs",
                List.of(new Criterion("12 logs", Optional.of(new Guard.HasItem("minecraft:oak_log", 12)))));

        assertFalse(GoalCompletion.check(goal, cards(5, 4)).complete());
    }

    @Test
    void aFreeFormCriterionStaysOpen() {
        Goal goal = goal("have a nice house", List.of(new Criterion("looks good", Optional.empty())));

        assertFalse(GoalCompletion.check(goal, cards(64, 4)).complete());
    }

    @Test
    void aGoalWithNoCriteriaNeedsTheModel() {
        Goal goal = goal("be helpful", List.of());

        assertFalse(GoalCompletion.check(goal, cards(64, 4)).complete());
    }

    @Test
    void aGoalThatIsNotActiveIsNotClosedAgain() {
        Goal done = new Goal(
                1,
                "gather",
                List.of(new Criterion("1 log", Optional.of(new Guard.HasItem("minecraft:oak_log", 1)))),
                GoalStatus.DONE,
                0,
                0,
                List.of(),
                0,
                false);

        assertFalse(GoalCompletion.check(done, cards(4, 4)).complete());
    }

    @Test
    void noFactSourceProvesNothing() {
        Goal goal = goal(
                "gather logs", List.of(new Criterion("1 log", Optional.of(new Guard.HasItem("minecraft:oak_log", 1)))));

        assertFalse(GoalCompletion.check(goal, null).complete());
    }
}
