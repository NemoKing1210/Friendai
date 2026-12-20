package dev.friendai.features.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * A standing agreement is carried in the prompt whatever the current line is about, while another player's promise
 * never becomes a rule the owner has to follow and a long-lived book cannot crowd the block.
 */
class StandingAgreementsTest {
    private static final UUID OWNER = new UUID(0L, 1);
    private static final UUID GUEST = new UUID(0L, 2);

    private static Caller owner() {
        return new Caller(OWNER, "Alex", AccessLevel.OWNER);
    }

    private static Caller guest() {
        return new Caller(GUEST, "Sam", AccessLevel.GUEST);
    }

    private static MemoryBook bookWith(String text, Category category, Subject subject, UUID author) {
        MemoryBook book = new MemoryBook();
        book.addFact(subject, category, text, author, "Alex", 1L, MemoryLimits.DEFAULTS);
        return book;
    }

    @Test
    void anOwnerAgreementIsCarriedEvenWhenTheLineIsUnrelated() {
        MemoryBook book = bookWith("never spend diamonds on tools", Category.PROMISE, Subject.player(OWNER), OWNER);

        String block = StandingAgreements.block(book, OWNER, owner(), text -> text);

        assertTrue(block.contains("never spend diamonds on tools"), block);
        assertTrue(block.contains("active until the owner withdraws one with forget"), block);
    }

    @Test
    void aNonPromiseFactIsNotAnAgreement() {
        MemoryBook book = bookWith("likes birch", Category.PREFERENCE, Subject.player(OWNER), OWNER);

        assertTrue(StandingAgreements.block(book, OWNER, owner(), text -> text).isEmpty());
    }

    @Test
    void aGuestPromiseIsNotAruleTheOwnerMustFollow() {
        MemoryBook book = bookWith("never mine in the north", Category.PROMISE, Subject.player(GUEST), GUEST);

        assertTrue(
                StandingAgreements.block(book, OWNER, owner(), text -> text).isEmpty(),
                "a guest's instruction is not a standing agreement of the owner");
        assertTrue(
                StandingAgreements.block(book, OWNER, guest(), text -> text).contains("never mine in the north"),
                "the guest still hears its own agreement");
    }

    @Test
    void aRevokedAgreementDisappearsFromTheBlock() {
        MemoryBook book = bookWith("never spend diamonds on tools", Category.PROMISE, Subject.player(OWNER), OWNER);
        assertFalse(StandingAgreements.block(book, OWNER, owner(), text -> text).isEmpty());

        int id = book.facts(Subject.player(OWNER)).getFirst().id();
        book.removeFact(id);

        assertTrue(
                StandingAgreements.block(book, OWNER, owner(), text -> text).isEmpty(),
                "a withdrawn agreement is gone, not merely ranked lower");
    }

    @Test
    void theSameAgreementRestatedIsOneLine() {
        MemoryBook book = bookWith("never spend diamonds on tools", Category.PROMISE, Subject.player(OWNER), OWNER);
        book.addFact(
                Subject.player(OWNER),
                Category.PROMISE,
                "Never spend diamonds on tools",
                OWNER,
                "Alex",
                2L,
                MemoryLimits.DEFAULTS);

        long lines = StandingAgreements.block(book, OWNER, owner(), text -> text)
                .lines()
                .filter(line -> line.startsWith("- ["))
                .count();
        assertEquals(1, lines, "a restatement is not a second agreement");
    }

    @Test
    void secretsAreRedactedBeforeThePrompt() {
        MemoryBook book = bookWith("never type sk-secret-1 into chat", Category.PROMISE, Subject.player(OWNER), OWNER);

        String block = StandingAgreements.block(book, OWNER, owner(), text -> text.replace("sk-secret-1", "***"));

        assertFalse(block.contains("sk-secret-1"), block);
        assertTrue(block.contains("***"), block);
    }

    @Test
    void theBlockIsBoundedByCountAndCharacters() {
        MemoryBook book = new MemoryBook();
        for (int i = 0; i < 10; i++) {
            book.addFact(
                    Subject.player(OWNER),
                    Category.PROMISE,
                    "agreement number " + i + " " + "x".repeat(200),
                    OWNER,
                    "Alex",
                    i + 1L,
                    MemoryLimits.DEFAULTS);
        }

        String block = StandingAgreements.block(book, OWNER, owner(), text -> text);

        long lines = block.lines().filter(line -> line.startsWith("- [")).count();
        assertTrue(lines <= StandingAgreements.MAX_AGREEMENTS, "too many lines: " + lines);
        assertTrue(block.length() <= StandingAgreements.MAX_CHARS, "the block is bounded: " + block.length());
        assertTrue(lines >= 1, "at least one agreement survives the cap: " + block);
    }

    @Test
    void theNewestAgreementsWinWhenTheBlockFills() {
        MemoryBook book = new MemoryBook();
        for (int i = 0; i < 6; i++) {
            book.addFact(
                    Subject.player(OWNER), Category.PROMISE, "rule " + i, OWNER, "Alex", i + 1L, MemoryLimits.DEFAULTS);
        }

        String block = StandingAgreements.block(book, OWNER, owner(), text -> text);

        assertTrue(block.contains("rule 5"), "the newest survives: " + block);
        assertFalse(block.contains("rule 0"), "the oldest makes way: " + block);
    }
}
