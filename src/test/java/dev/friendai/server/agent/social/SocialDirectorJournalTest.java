package dev.friendai.server.agent.social;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.friendai.foundation.social.Happening;
import dev.friendai.foundation.social.HappeningJournal;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SocialDirectorJournalTest {
    private static Happening happening(String key, String text, int tick) {
        return new Happening(Happening.Kind.DEATH, Happening.Importance.HIGH, tick, key, text);
    }

    @Test
    void anOlderSeventhHappeningIsAnnouncedAfterTheNewestSix() {
        HappeningJournal journal = new HappeningJournal();
        for (int i = 1; i <= 7; i++) {
            journal.add(happening("event-" + i, "happening " + i, i));
        }
        Set<String> spoken = new HashSet<>();
        for (int i = 7; i >= 2; i--) {
            SocialDirector.Fact next = SocialDirector.nextJournalFact(journal, spoken);
            assertEquals("event-" + i, next.key(), "the newest unspoken happening comes first");
            spoken.add(next.key());
        }
        SocialDirector.Fact seventh = SocialDirector.nextJournalFact(journal, spoken);
        assertEquals("event-1", seventh.key(), "the seventh entry is still announced after the newest six");
        assertEquals("happening 1", seventh.text());
    }
}
