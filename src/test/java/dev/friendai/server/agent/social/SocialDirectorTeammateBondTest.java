package dev.friendai.server.agent.social;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.social.SocialMemoryRepository;
import dev.friendai.features.social.SocialMemorySave;
import dev.friendai.features.social.TeammateBonds;
import dev.friendai.foundation.companion.CompanionId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SocialDirectorTeammateBondTest {
    private static final CompanionId A = CompanionId.create();
    private static final CompanionId B = CompanionId.create();

    @Test
    void readingATeammateBondAfterIdleDaysReturnsTheDecayedTierAndSavesIt() {
        Map<UUID, SocialMemorySave> saved = new HashMap<>();
        SocialMemoryRepository memory = new SocialMemoryRepository() {
            @Override
            public SocialMemorySave state(UUID owner) {
                return saved.getOrDefault(owner, SocialMemorySave.EMPTY);
            }

            @Override
            public void save(UUID owner, SocialMemorySave value) {
                saved.put(owner, value);
            }
        };
        UUID owner = UUID.randomUUID();
        TeammateBonds source = new TeammateBonds();
        assertTrue(source.credit(A, B, "deed:one", "shared team work", 6, 1));
        assertTrue(source.credit(A, B, "deed:two", "shared team work", 5, 2));
        assertEquals(10, source.score(A, B), "two deeds across days reach the acquaintance tier");
        saved.put(owner, new SocialMemorySave(List.of(), Map.of(), true, source.snapshot()));

        SocialDirector director = new SocialDirector(memory);
        assertEquals(10, director.teammateBondScore(owner, A, B, 2));
        assertTrue(director.teammateBondLine(owner, A, B, 2).contains("started to get used"));

        assertEquals(7, director.teammateBondScore(owner, A, B, 5), "three idle days decay three points");
        String line = director.teammateBondLine(owner, A, B, 5);
        assertFalse(line.contains("started to get used"), "the decayed tier is read back: " + line);
        TeammateBonds.PairState stored = saved.get(owner).teammates().get(TeammateBonds.key(A, B));
        assertEquals(7, stored.points(), "the decayed pair is saved back");
        assertEquals(5, stored.lastDay());
        assertEquals(0, stored.awardedToday());
        assertEquals(List.of("shared team work", "shared team work"), stored.reasons());
    }
}
