package dev.friendai.features.social;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.coordination.TeamAssignment;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalStatus;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.features.memory.Category;
import dev.friendai.features.memory.Fact;
import dev.friendai.features.memory.Subject;
import dev.friendai.foundation.companion.CompanionId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SocialTopicsTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-0000000000b2");

    private static Fact fact(int id, Category category, String text, UUID author) {
        return new Fact(id, new Subject.Player(OWNER), category, text, author, "Owner", 0);
    }

    @Test
    void ownerStatementsBecomeAttributedCandidates() {
        List<TopicCandidate> candidates = SocialTopics.fromFacts(
                List.of(
                        fact(4, Category.PREFERENCE, "I like building with oak", OWNER),
                        fact(5, Category.PROMISE, "I will bring the diamonds", OWNER)),
                OWNER);

        assertEquals(2, candidates.size());
        assertEquals("fact:4", candidates.get(0).id());
        assertEquals(
                "owner stated earlier (preference): I like building with oak",
                candidates.get(0).text());
        assertEquals("fact:5", candidates.get(1).id());
    }

    @Test
    void inferredAndForeignFactsAreExcluded() {
        assertFalse(SocialTopics.eligible(fact(1, Category.NOTE, "a cave nearby", OWNER), OWNER));
        assertFalse(SocialTopics.eligible(fact(2, Category.PLACE, "home", OWNER), OWNER));
        assertFalse(SocialTopics.eligible(fact(3, Category.PREFERENCE, "I like stone", OTHER), OWNER));
        assertTrue(SocialTopics.eligible(fact(4, Category.PROFILE, "I am a builder", OWNER), OWNER));
    }

    @Test
    void learnedLanguageMetadataIsNotSmallTalkButProfileStatementsRemainEligible() {
        List<TopicCandidate> candidates = SocialTopics.fromFacts(
                List.of(
                        fact(6, Category.PROFILE, "Writes in Russian.", OWNER),
                        fact(7, Category.PROFILE, "I am a builder", OWNER)),
                OWNER);

        assertEquals(1, candidates.size());
        assertEquals("fact:7", candidates.getFirst().id());
    }

    @Test
    void aForgottenFactIsSimplyAbsent() {
        assertEquals(List.of(), SocialTopics.fromFacts(List.of(), OWNER));
        assertEquals(List.of(), SocialTopics.fromFacts(null, OWNER));
        assertTrue(SocialTopics.fromFacts(List.of(fact(9, Category.PREFERENCE, "  ", OWNER)), OWNER)
                .isEmpty());
    }

    @Test
    void crewTopicsUseOnlyVerifiedSharedWorkAndFinishedGoals() {
        CompanionId worker = CompanionId.create();
        TeamAssignment.Outcome verified = new TeamAssignment.Outcome(
                new TeamAssignment.AssignmentRef(UUID.randomUUID(), worker, 1L),
                "minecraft:oak_log",
                8,
                8,
                false,
                TaskWorkResult.Evidence.PICKED_UP,
                "");
        TeamAssignment.Outcome unverified = new TeamAssignment.Outcome(
                new TeamAssignment.AssignmentRef(UUID.randomUUID(), worker, 2L), "minecraft:cobblestone", 12, 0, true);
        TeamAssignment.Outcome partial = new TeamAssignment.Outcome(
                new TeamAssignment.AssignmentRef(UUID.randomUUID(), worker, 3L),
                "minecraft:oak_log",
                8,
                3,
                false,
                TaskWorkResult.Evidence.CARRIED,
                "");

        List<TopicCandidate> topics = CrewTopics.fromTeamOutcomes(List.of(verified, unverified, partial));

        assertEquals(2, topics.size(), "only measured receipts become topics");
        assertEquals("crew:team:" + verified.ref().assignmentId(), topics.get(0).id());
        assertEquals(
                "team verified shared outcome: gathered 8 oak log (complete)",
                topics.get(0).text());
        assertEquals(
                "team verified shared outcome: gathered 3 oak log (partial)",
                topics.get(1).text());
        assertTrue(topics.stream().noneMatch(t -> t.text().contains("cobblestone")));

        Goal done = new Goal(
                1L,
                "build a shared shelter",
                List.of(),
                GoalStatus.DONE,
                0,
                0,
                List.of(),
                0,
                false,
                0,
                "",
                List.of(),
                null,
                null);
        Goal active = new Goal(
                2L,
                "unfinished secret plan",
                List.of(),
                GoalStatus.ACTIVE,
                0,
                0,
                List.of(),
                0,
                true,
                0,
                "",
                List.of(),
                null,
                null);
        Goal abandoned = new Goal(
                3L,
                "abandoned idea",
                List.of(),
                GoalStatus.ABANDONED,
                0,
                0,
                List.of(),
                0,
                true,
                0,
                "",
                List.of(),
                null,
                null);
        List<TopicCandidate> goals = CrewTopics.fromFinishedGoals(List.of(done, active, abandoned));
        assertEquals(1, goals.size());
        assertEquals("crew:goal:1", goals.get(0).id());
        assertTrue(goals.get(0).text().contains("build a shared shelter"));
    }

    @Test
    void nothingIsBuiltFromTheHappeningJournal() {
        // The builder takes facts only; happenings travel the separate HIGH news path and are consumer once there.
        assertEquals(List.of(), SocialTopics.fromFacts(List.of(), OWNER));
        assertFalse(SocialTopics.eligible(null, OWNER));
        assertFalse(SocialTopics.eligible(fact(1, Category.PREFERENCE, "x", OWNER), null));
    }
}
