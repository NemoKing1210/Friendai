package dev.friendai.features.social;

import dev.friendai.agent.coordination.TeamAssignment;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalStatus;
import java.util.ArrayList;
import java.util.List;

/**
 * Grounds a crew conversation in what the team really did. Only verified receipts and completed goals become topics:
 * a reported-but-unverified job, a blocked outcome or an active proposal contributes nothing, so a companion can never
 * claim an unconfirmed result as a shared memory. Each topic keeps a stable identity (assignment id or goal id), so
 * {@link TopicRing} consumes it once and a later cadence window does not repeat the same story.
 */
public final class CrewTopics {
    private CrewTopics() {}

    /** Verified team assignment receipts that actually delivered a measured quantity. */
    public static List<TopicCandidate> fromTeamOutcomes(List<TeamAssignment.Outcome> outcomes) {
        if (outcomes == null || outcomes.isEmpty()) {
            return List.of();
        }
        List<TopicCandidate> topics = new ArrayList<>();
        for (TeamAssignment.Outcome outcome : outcomes) {
            if (outcome == null
                    || outcome.evidence() == null
                    || outcome.verified() <= 0
                    || outcome.itemId().isBlank()) {
                continue;
            }
            String item = label(outcome.itemId());
            String text = "Our team finished some work together: "
                    + outcome.verified()
                    + " "
                    + item
                    + (outcome.complete() ? " gathered." : " gathered so far.");
            topics.add(new TopicCandidate("crew:team:" + outcome.ref().assignmentId(), text));
        }
        return List.copyOf(topics);
    }

    /** Goals the world actually proved done; an active, blocked or abandoned goal is never grounded. */
    public static List<TopicCandidate> fromFinishedGoals(List<Goal> goals) {
        if (goals == null || goals.isEmpty()) {
            return List.of();
        }
        List<TopicCandidate> topics = new ArrayList<>();
        for (Goal goal : goals) {
            if (goal == null
                    || goal.status() != GoalStatus.DONE
                    || goal.text() == null
                    || goal.text().isBlank()) {
                continue;
            }
            topics.add(new TopicCandidate(
                    "crew:goal:" + goal.id(),
                    "We finished a shared job: " + goal.text().strip()));
        }
        return List.copyOf(topics);
    }

    private static String label(String itemId) {
        String label = itemId;
        int colon = label.indexOf(':');
        if (colon >= 0) label = label.substring(colon + 1);
        return label.replace('_', ' ');
    }
}
