package dev.friendai.features.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MemoryPromptRendererTest {
    private static final UUID O = UUID.fromString("00000000-0000-0000-0000-0000000000e1");
    private static final UUID T = UUID.fromString("00000000-0000-0000-0000-0000000000e2");
    private static final UUID G = UUID.fromString("00000000-0000-0000-0000-0000000000e3");
    private static final UUID X = UUID.fromString("00000000-0000-0000-0000-0000000000e4");
    private static final MemoryLimits L = MemoryLimits.DEFAULTS;

    private final MemoryBook book = new MemoryBook();
    private final Caller ownerCaller = new Caller(O, "Steve", AccessLevel.OWNER);
    private final Caller trustedCaller = new Caller(T, "Tia", AccessLevel.TRUSTED);
    private final Caller guestCaller = new Caller(G, "Gus", AccessLevel.GUEST);

    @BeforeEach
    void setUp() {
        book.touch(O, "Steve", 1);
        book.setTrusted(T, "Tia", true, 2);
        book.touch(G, "Gus", 3);
        book.touch(X, "Alex", 4);
        book.addFact(Subject.player(O), Category.PREFERENCE, "Do not move items between chests.", O, "Steve", 1, L);
        book.addFact(Subject.WORLD, Category.PLACE, "Main base at 120 64 -30, overworld.", O, "Steve", 1, L);
        book.addFact(Subject.player(T), Category.NOTE, "Likes caves.", T, "Tia", 1, L);
        book.addFact(Subject.player(G), Category.PROFILE, "Gus likes cats.", G, "Gus", 1, L);
        book.addFact(Subject.player(X), Category.PROFILE, "Alex builds.", X, "Alex", 1, L);
        book.addFact(Subject.player(X), Category.PLACE, "Alex mines at 5 6 7.", X, "Alex", 1, L);
    }

    @Test
    void aSelectedBlockNamesEachSubjectAndFitsTheLabelBudget() {
        List<Fact> facts = new ArrayList<>();
        facts.addAll(book.facts(Subject.player(O)));
        facts.addAll(book.facts(Subject.WORLD));
        facts.addAll(book.facts(Subject.player(X)));

        String block = MemoryPromptRenderer.renderSelection(book, O, ownerCaller, L, 90, facts, 10_000, text -> text);

        assertTrue(block.contains("(about Steve): Do not move items between chests."), block);
        assertTrue(block.contains("(about World): Main base at 120 64 -30"), block);
        assertTrue(block.contains("(about Alex): Alex builds."), block);

        String tight = MemoryPromptRenderer.renderSelection(book, O, ownerCaller, L, 90, facts, 80, text -> text);
        String heading = "Closest remembered facts to what was just said (word match, not meaning):\n";
        String body = tight.substring(tight.indexOf(heading) + heading.length());
        assertTrue(body.length() <= 80, "labels count toward the budget: " + body);
        assertTrue(tight.contains("(about Steve):"), "the best-ranked row stays: " + tight);
        assertFalse(tight.contains("(about Alex):"), "the lowest-ranked row is dropped whole: " + tight);
    }

    @Test
    void ownerSeesOwnerWorldAndIndex() {
        String block = MemoryPromptRenderer.render(book, O, ownerCaller);
        assertTrue(block.contains("About Steve (owner):"));
        assertTrue(block.contains("World:"));
        assertTrue(block.contains("Also known: Alex (2 facts), Gus (1 fact), Tia (1 fact); use recall."));
        assertFalse(block.contains("About Gus"));
    }

    @Test
    void trustedSeesWorldAndSelfButNotTheOwnersFacts() {
        String block = MemoryPromptRenderer.render(book, O, trustedCaller);
        assertTrue(block.contains("World:"));
        assertTrue(block.contains("About Tia (trusted):"));
        assertFalse(block.contains("Do not move items between chests."), block);
        assertFalse(block.contains("About Steve"));
        assertFalse(block.contains("Alex"));
        assertFalse(block.contains("Gus"));
    }

    @Test
    void trustedVisibilityAgreesAcrossRenderRetrievalAndAudit() {
        String prompt = MemoryPromptRenderer.render(book, O, trustedCaller, L, 90, text -> text);
        String retrieved = dev.friendai.features.memory.retrieval.MemoryRetrieval.prompt(
                book,
                O,
                trustedCaller,
                "Do not move items between chests, main base",
                new dev.friendai.features.memory.retrieval.MemoryRetrieval.Settings(true, 10, 6_000),
                new dev.friendai.features.memory.retrieval.RetrievalCache(),
                text -> text);
        String audit = MemoryAudit.overview(book, O, trustedCaller, L, 90, 0L, "", 20, true, 6_000, text -> text);

        assertTrue(prompt.contains("Main base at 120 64 -30"), prompt);
        assertTrue(audit.contains("Main base at 120 64 -30"), audit);
        assertFalse(prompt.contains("Do not move items between chests."), prompt);
        assertFalse(audit.contains("Do not move items between chests."), audit);
        assertFalse(retrieved.contains("Do not move items between chests."), retrieved);
        assertTrue(retrieved.contains("Main base at 120 64 -30"), retrieved);
    }

    @Test
    void guestSeesOnlySelf() {
        String block = MemoryPromptRenderer.render(book, O, guestCaller);
        assertTrue(block.contains("About Gus (guest):"));
        assertFalse(block.contains("Steve"));
        assertFalse(block.contains("World:"));
        assertFalse(block.contains("Alex"));
    }

    @Test
    void foreignAuthorIsMarked() {
        String block = MemoryPromptRenderer.render(book, O, trustedCaller);
        String tiaLine = block.lines()
                .filter(line -> line.contains("Likes caves"))
                .findFirst()
                .orElseThrow();
        assertTrue(tiaLine.endsWith("(from Tia)"), tiaLine);
        assertFalse(block.contains("(from Steve)"));
    }

    @Test
    void usesCurrentNameOfSubject() {
        book.touch(G, "Gustav", 9);
        assertTrue(MemoryPromptRenderer.render(book, O, guestCaller).contains("About Gustav (guest):"));
    }

    @Test
    void aProfileStatementCapturedFromAMessageReachesThePrompt() {
        MemoryBook captured = new MemoryBook();
        captured.touch(O, "Steve", 1);
        AutoProfile.record(captured, O, "Steve", "I don't like spiders. Call me Boss.", 5, L);

        String block = MemoryPromptRenderer.render(captured, O, ownerCaller);

        assertTrue(block.contains("Dislikes spiders."), block);
        assertTrue(block.contains("Prefers to be called Boss."), block);
    }

    @Test
    void aFullBookIsBoundedRowByRowInsteadOfCrowdingThePrompt() {
        MemoryBook full = new MemoryBook();
        full.ensurePlayer(O, "Steve");
        MemoryLimits big = new MemoryLimits(512, 200, 200);
        for (int i = 1; i <= 80; i++) {
            full.addFact(Subject.WORLD, Category.PLACE, "place " + i + " " + "x".repeat(120), O, "Steve", i, big);
        }

        String block = MemoryPromptRenderer.render(full, O, ownerCaller, big, 90, 700, text -> text);

        assertTrue(block.length() <= 700, "the block stays under its cap: " + block.length());
        assertTrue(block.contains("World:"), block);
        assertTrue(block.contains("[1]"), block);
        assertFalse(block.contains("[80]"), "the last rows are dropped whole: " + block);
    }

    @Test
    void emptyBook() {
        assertEquals("Memory: nothing remembered yet.", MemoryPromptRenderer.render(new MemoryBook(), O, ownerCaller));
    }

    @Test
    void countsLineNamesTheBooksAndMarksAFullOne() {
        String block = MemoryPromptRenderer.render(book, O, ownerCaller, new MemoryLimits(160, 1, 1), 90, text -> text);
        assertTrue(block.contains("you 1/1 (full)"), block);
        assertTrue(block.contains("world 1/1 (full)"), block);
    }

    @Test
    void redactionAppliesToThePromptBlock() {
        book.addFact(Subject.player(O), Category.NOTE, "key SECRET", O, "Steve", 5, L);
        String block = MemoryPromptRenderer.render(book, O, ownerCaller, L, 90, text -> text.replace("SECRET", "***"));
        assertTrue(block.contains("key ***"), block);
        assertFalse(block.contains("SECRET"), block);
    }
}
