package dev.friendai.server.agent.social;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.social.JokeBank;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JokeServiceTest {
    @TempDir
    Path temp;

    @Test
    void loadsBuiltInsAndUserStoriesAndRetainsTheLastGoodSetOnBadReload() throws Exception {
        Path userFile = temp.resolve("friendai").resolve("jokes.txt");
        Files.createDirectories(userFile.getParent());
        Files.writeString(userFile, "A farm story\n# a comment\n<bad markup>\na farm story\n");
        JokeService service = new JokeService(temp, "A built-in creeper story\n");
        List<JokeBank.Entry> good = service.entries();
        assertEquals(2, good.size(), "one builtin plus one unique user story");
        assertEquals(1, service.lastLoad().skippedInvalid());
        assertEquals(1, service.lastLoad().skippedDuplicate());
        assertEquals(1, service.lastLoad().userEntries());

        Files.writeString(userFile, "x".repeat(JokeBank.MAX_FILE_BYTES + 1));
        service.reload();
        assertEquals(good, service.entries(), "an oversized reload keeps the last good stories");
        assertTrue(service.lastLoad().retainedPrevious());
        assertTrue(service.lastLoad().failed());

        Files.delete(userFile);
        service.reload();
        assertEquals(1, service.entries().size(), "a deleted user file falls back to the built-ins");
        assertFalse(service.lastLoad().failed());
    }

    @Test
    void quietMomentSelectionUsesTheLoadedStoryBank() throws Exception {
        JokeService service = new JokeService(temp, "A built-in creeper story\n");
        var chosen = service.choose(JokeBank.History.empty(), "near a creeper", 1_000L, 0L, true);
        assertTrue(chosen.isPresent());
        assertTrue(chosen.get().entry().text().contains("creeper"));
        assertTrue(service.choose(chosen.get().history(), "creeper", 2_000L, 0L, true)
                .isEmpty());
        assertTrue(service.choose(JokeBank.History.empty(), "creeper", 2_000L, 0L, false)
                .isEmpty());
    }
}
