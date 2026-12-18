package dev.friendai.server.agent.tools;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.tools.ToolGroup;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** Keeps the vanilla gameplay matrix tied to every advertised family and to real fixture files. */
final class GameplayCoverageMatrixTest {
    private static final Path MATRIX = Path.of("GAMEPLAY_COVERAGE.md");
    private static final Pattern ROW =
            Pattern.compile("^\\| `([A-Z_]+)` \\|.*\\| `(src/gametest/java/[^`]+)` \\|$", Pattern.MULTILINE);

    @Test
    void everyToolFamilyNamesARealFixtureOrALabeledGap() throws IOException {
        String text = Files.readString(MATRIX);
        assertTrue(text.contains("Main survival run"), "the main survival benchmark is distinguished");
        assertTrue(text.contains("Datapack-specific behavior"), "datapack behavior is distinguished from vanilla");
        Set<String> families = new HashSet<>();
        Matcher matcher = ROW.matcher(text);
        while (matcher.find()) {
            String family = matcher.group(1);
            Path fixture = Path.of(matcher.group(2));
            assertTrue(families.add(family), "duplicate family row " + family);
            assertTrue(Files.isRegularFile(fixture), family + " fixture does not exist: " + fixture);
        }
        for (ToolGroup group : ToolGroup.values()) {
            assertTrue(families.contains(group.name()), "missing family row for " + group);
        }
        assertFalse(families.isEmpty());
    }
}
