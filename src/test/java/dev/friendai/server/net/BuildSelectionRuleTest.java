package dev.friendai.server.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.friendai.foundation.companion.CompanionId;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** A build ghost follows an explicit selection; it never falls back to the primary for a selected, unloaded sibling. */
final class BuildSelectionRuleTest {
    private static final CompanionId SELECTED = CompanionId.create();

    @Test
    void anExplicitSelectionWithNoLoadedBodyYieldsNoCompanion() {
        Function<CompanionId, String> unloaded = id -> null;
        Supplier<String> primary = () -> "primary";
        assertNull(
                BuildRequestHandler.resolveCompanion(SELECTED, unloaded, primary),
                "a selected but unloaded sibling must not fall back to the primary");
    }

    @Test
    void anExplicitLoadedSelectionWins() {
        assertEquals(
                "selected",
                BuildRequestHandler.resolveCompanion(
                        SELECTED, id -> SELECTED.equals(id) ? "selected" : null, () -> "primary"));
    }

    @Test
    void withNoSelectionThePrimaryIsUsed() {
        assertEquals("primary", BuildRequestHandler.resolveCompanion(null, id -> "selected", () -> "primary"));
    }
}
