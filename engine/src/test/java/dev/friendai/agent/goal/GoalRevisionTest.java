package dev.friendai.agent.goal;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.companion.CompanionId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GoalRevisionTest {
    private static Goal goal(long planId, String text) {
        return new Goal(
                3,
                text,
                List.of(new Criterion("2 logs", java.util.Optional.empty())),
                GoalStatus.ACTIVE,
                planId,
                0,
                List.of(),
                10,
                false,
                0,
                "",
                List.of(),
                new CompanionId(UUID.fromString("00000000-0000-0000-0000-000000000009")));
    }

    @Test
    void theLivePlanLinkIsNotPartOfTheRevision() {
        assertTrue(GoalRevision.same(goal(7, "gather logs"), goal(0, "gather logs")));
    }

    @Test
    void changedWorkIsADifferentRevision() {
        assertFalse(GoalRevision.same(goal(7, "gather logs"), goal(0, "gather stone")));
        Goal blocked = goal(7, "gather logs").withStatus(GoalStatus.BLOCKED);
        assertFalse(GoalRevision.same(goal(7, "gather logs"), blocked));
    }
}
