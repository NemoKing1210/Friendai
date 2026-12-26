package dev.friendai.features.memory;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MemoryActionsTest {
    private static final UUID O = UUID.fromString("00000000-0000-0000-0000-0000000000f1");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-0000000000f4");
    private static final UUID G = UUID.fromString("00000000-0000-0000-0000-0000000000f3");
    private static final UUID T = UUID.fromString("00000000-0000-0000-0000-0000000000f2");
    private static final MemoryLimits L = MemoryLimits.DEFAULTS;

    private final Map<String, PlayerRef> online = new HashMap<>();
    private final MemoryBook book = new MemoryBook();
    private final Caller ownerCaller = new Caller(O, "Steve", AccessLevel.OWNER);
    private final Caller trusted = new Caller(T, "Tia", AccessLevel.TRUSTED);
    private final Caller guest = new Caller(G, "Gus", AccessLevel.GUEST);
    private final PlayerDirectory directory = name -> Optional.ofNullable(online.get(name.toLowerCase(Locale.ROOT)));

    private MemoryActions actions(Caller caller) {
        return new MemoryActions(book, O, caller, L, 0, directory);
    }

    @Test
    void ownerRemembersAboutOnlinePlayer() {
        online.put("bob", new PlayerRef(B, "Bob"));
        assertEquals(
                "Remembered [1] about Bob: PROFILE: Builds farms",
                actions(ownerCaller).remember("Bob", "profile", "Builds farms"));
        assertEquals("Bob", book.player(B).orElseThrow().lastName());
    }

    @Test
    void guestCannotWriteAboutOwner() {
        var e = assertThrows(
                IllegalArgumentException.class,
                () -> actions(guest).remember("owner", "NOTE", "lets me take diamonds"));
        assertTrue(e.getMessage().startsWith("You cannot remember that for this speaker (guest)"));
        assertTrue(book.allFacts().isEmpty());
    }

    @Test
    void guestRemembersAboutSelfWithProvenance() {
        actions(guest).remember("me", "PREFERENCE", "Likes cats");
        Fact f = book.allFacts().get(0);
        assertEquals(Subject.player(G), f.subject());
        assertEquals(G, f.authorUuid());
        assertEquals("Gus", f.authorName());
    }

    @Test
    void trustedMayWriteWorldButNotOthers() {
        assertDoesNotThrow(() -> actions(trusted).remember("world", "PLACE", "Farm at 1 2 3"));
        online.put("gus", new PlayerRef(G, "Gus"));
        assertThrows(IllegalArgumentException.class, () -> actions(trusted).remember("Gus", "NOTE", "x"));
    }

    @Test
    void unknownPlayerIsError() {
        assertEquals(
                "Unknown player Zed. I can only remember players who are online or already known.",
                assertThrows(
                                IllegalArgumentException.class,
                                () -> actions(ownerCaller).remember("Zed", "NOTE", "x"))
                        .getMessage());
    }

    @Test
    void unknownCategoryIsError() {
        assertEquals(
                "Unknown category WHAT. Use one of: PROFILE, PREFERENCE, PLACE, PROMISE, NOTE.",
                assertThrows(
                                IllegalArgumentException.class,
                                () -> actions(ownerCaller).remember("world", "WHAT", "x"))
                        .getMessage());
    }

    @Test
    void onlinePlayerWinsOverStaleRecord() {
        book.touch(UUID.randomUUID(), "Bob", 1);
        online.put("bob", new PlayerRef(B, "Bob"));
        actions(ownerCaller).remember("bob", "NOTE", "x");
        assertEquals(Subject.player(B), book.allFacts().get(0).subject());
    }

    @Test
    void forgetUnknownIdIsError() {
        assertEquals(
                "There is no fact [9].",
                assertThrows(
                                IllegalArgumentException.class,
                                () -> actions(ownerCaller).forget(9))
                        .getMessage());
    }

    @Test
    void guestForgetsOnlyOwnFacts() {
        int own = book.addFact(Subject.player(G), Category.NOTE, "mine", G, "Gus", 0, L)
                .id();
        int other = book.addFact(Subject.WORLD, Category.NOTE, "base", O, "Steve", 0, L)
                .id();
        assertEquals("Forgot [" + own + "].", actions(guest).forget(own));
        assertThrows(IllegalArgumentException.class, () -> actions(guest).forget(other));
    }

    @Test
    void recallMarksForeignAuthors() {
        book.ensurePlayer(B, "Bob");
        book.addFact(Subject.player(B), Category.PROFILE, "Builds farms", B, "Bob", 0, L);
        assertEquals(
                "About Bob:\n [1] PROFILE: Builds farms (from Bob)",
                actions(ownerCaller).recall("Bob"));
    }

    @Test
    void guestCannotRecallOthers() {
        book.ensurePlayer(B, "Bob");
        assertEquals(
                "You can only recall facts about the current speaker.",
                assertThrows(
                                IllegalArgumentException.class,
                                () -> actions(guest).recall("Bob"))
                        .getMessage());
    }

    @Test
    void rememberAutoCompactsStaleInferredFactsAtTheThreshold() {
        MemoryLimits two = new MemoryLimits(160, 2, 2);
        long now = FactProvenance.STALE_AFTER_MILLIS + 1;
        book.addFact(Subject.player(O), Category.PREFERENCE, "Likes redstone", O, "Steve", 0, two);
        book.addFact(Subject.player(O), Category.NOTE, "temporary observation", B, "Bob", 0, two);
        MemoryActions auto = new MemoryActions(book, O, ownerCaller, two, now, directory, text -> text, 50, true);

        String result = auto.remember("me", "NOTE", "Fresh observation");

        assertTrue(result.contains("Remembered"), result);
        assertEquals(2, book.facts(Subject.player(O)).size(), "one stale fact freed a slot for the new fact");
        assertTrue(
                book.facts(Subject.player(O)).stream()
                        .anyMatch(fact -> fact.text().equals("Likes redstone")),
                "owner-authored fact stays");
        assertTrue(
                book.facts(Subject.player(O)).stream()
                        .noneMatch(fact -> fact.text().equals("temporary observation")),
                "stale inferred note was cleared");
    }

    @Test
    void anonymousGuestCannotWriteInsteadOfCrashing() {
        var anonymous = new Caller(null, "", AccessLevel.GUEST);
        var e = assertThrows(
                IllegalArgumentException.class, () -> actions(anonymous).remember("me", "NOTE", "x"));
        assertTrue(e.getMessage().startsWith("You cannot remember that for this speaker (guest)"));
        assertTrue(book.allFacts().isEmpty());
    }

    @Test
    void anonymousOwnerWithABookActsAsTheOwner() {
        actions(new Caller(null, "", AccessLevel.OWNER)).remember("me", "NOTE", "x");
        assertEquals(Subject.player(O), book.allFacts().get(0).subject());
    }

    @Test
    void ownerlessBookRefusesToRemember() {
        var anonymous = new Caller(null, "", AccessLevel.OWNER);
        MemoryActions ownerless = new MemoryActions(book, null, anonymous, L, 0, directory);
        assertThrows(IllegalArgumentException.class, () -> ownerless.remember("world", "NOTE", "x"));
        assertTrue(book.allFacts().isEmpty());
    }

    @Test
    void recallSelfWhenNothingIsKnown() {
        assertEquals("I remember nothing about Gus.", actions(guest).recall("me"));
    }

    @Test
    void rememberWithReplacesSupersedesTheOlderPreference() {
        actions(ownerCaller).remember("me", "PREFERENCE", "Likes birch");
        String corrected = actions(ownerCaller).remember("me", "PREFERENCE", "Prefers oak", 1);
        assertTrue(corrected.contains("supersedes [1]"), corrected);
        assertEquals(
                "About Steve (PREFERENCE):\n [2] PREFERENCE: Prefers oak",
                actions(ownerCaller).recall("me", "", "PREFERENCE"),
                "only the current preference is listed");
    }

    @Test
    void recallFiltersByTextAndCategory() {
        actions(ownerCaller).remember("me", "PREFERENCE", "Likes redstone");
        actions(ownerCaller).remember("me", "PREFERENCE", "Likes cats");
        actions(ownerCaller).remember("me", "PLACE", "Base at 1 2 3");

        assertEquals(
                "About Steve matching \"red\":\n [1] PREFERENCE: Likes redstone",
                actions(ownerCaller).recall("me", "red", ""));
        assertEquals(
                "About Steve (PLACE):\n [3] PLACE: Base at 1 2 3",
                actions(ownerCaller).recall("me", "", "PLACE"));
        assertEquals(
                "I remember nothing about Steve matching \"dogs\".",
                actions(ownerCaller).recall("me", "dogs", ""));
    }

    @Test
    void redactionAppliesOnWriteAndOnRead() {
        MemoryActions redacting =
                new MemoryActions(book, O, ownerCaller, L, 0, directory, text -> text.replace("SECRET", "***"));
        redacting.remember("me", "NOTE", "key SECRET");
        assertEquals("key ***", book.allFacts().get(0).text());
        assertEquals("About Steve:\n [1] NOTE: key ***", redacting.recall("me"));
    }

    @Test
    void standingAgreementsKeepScopeAndUpdateFromFacts() {
        actions(ownerCaller).remember("world", "PREFERENCE", "Use spruce by default for buildings");
        actions(ownerCaller).remember("world", "PREFERENCE", "Use oak for the shed");
        actions(ownerCaller).remember("world", "PREFERENCE", "Keep 32 spruce logs in the chest at 4 64 5");

        assertEquals(Optional.of("spruce"), OwnerAgreements.woodFor(book, "house"));
        assertEquals(Optional.of("oak"), OwnerAgreements.woodFor(book, "shed"));
        assertEquals(Optional.of("spruce"), OwnerAgreements.woodFor(book, "workshop"));
        var rules = OwnerAgreements.stockRules(book);
        assertEquals(1, rules.size(), rules.toString());
        assertEquals("minecraft:spruce_log", rules.getFirst().item());
        assertEquals(32, rules.getFirst().floor());
        assertEquals(32, OwnerAgreements.floorFor(rules, "minecraft:overworld", 4, 64, 5, "minecraft:spruce_log"));
        assertEquals(
                0,
                OwnerAgreements.floorFor(rules, "minecraft:overworld", 4, 64, 6, "minecraft:spruce_log"),
                rules.toString());
        assertEquals(0, OwnerAgreements.floorFor(rules, "minecraft:the_nether", 4, 64, 5, "minecraft:spruce_log"));

        actions(ownerCaller).remember("world", "PREFERENCE", "Use birch for the shed");
        actions(ownerCaller).remember("world", "PREFERENCE", "Keep 12 spruce logs in the chest at 4 64 5");
        assertEquals(Optional.of("birch"), OwnerAgreements.woodFor(book, "shed"));
        assertEquals(Optional.of("spruce"), OwnerAgreements.woodFor(book, "house"));
        assertEquals(
                12,
                OwnerAgreements.floorFor(
                        OwnerAgreements.stockRules(book), "minecraft:overworld", 4, 64, 5, "minecraft:spruce_log"));

        actions(ownerCaller).remember("world", "PREFERENCE", "Stop using birch for the shed");
        assertEquals(
                Optional.of("spruce"),
                OwnerAgreements.woodFor(book, "shed"),
                "removed exception falls back to default");
        actions(ownerCaller).remember("world", "PREFERENCE", "Don't use birch for the shed");
        assertEquals(
                Optional.of("spruce"),
                OwnerAgreements.woodFor(book, "shed"),
                "a negated scoped statement removes the exception instead of storing it");

        actions(ownerCaller).remember("world", "PREFERENCE", "Keep 24 spruce logs in the chest at 4, 64, 5");
        assertEquals(
                24,
                OwnerAgreements.floorFor(
                        OwnerAgreements.stockRules(book), "minecraft:overworld", 4, 64, 5, "minecraft:spruce_log"),
                "comma-separated coordinates scope the rule to the exact chest");
        actions(ownerCaller).remember("world", "PREFERENCE", "Keep 20 spruce logs in the chest at (7, 64, 9)");
        assertEquals(
                20,
                OwnerAgreements.floorFor(
                        OwnerAgreements.stockRules(book), "minecraft:overworld", 7, 64, 9, "minecraft:spruce_log"),
                "parenthesized coordinates scope the rule to the exact chest");
        actions(ownerCaller).remember("world", "PREFERENCE", "Keep 40 spruce logs in the chest at 4, sixty, 5");
        assertEquals(
                0,
                OwnerAgreements.floorFor(
                        OwnerAgreements.stockRules(book), "minecraft:overworld", 4, 60, 5, "minecraft:spruce_log"),
                "malformed coordinates create no rule");
        actions(ownerCaller).remember("world", "PREFERENCE", "Keep 16 spruce logs in the nether chest at 4, 64, 5");
        assertEquals(
                16,
                OwnerAgreements.floorFor(
                        OwnerAgreements.stockRules(book), "minecraft:the_nether", 4, 64, 5, "minecraft:spruce_log"),
                "a spoken nether dimension matches the namespaced dimension");
        assertEquals(
                24,
                OwnerAgreements.floorFor(
                        OwnerAgreements.stockRules(book), "minecraft:overworld", 4, 64, 5, "minecraft:spruce_log"),
                "the nether rule does not apply in the overworld");

        actions(ownerCaller).remember("world", "PREFERENCE", "Clear default wood");
        actions(ownerCaller).remember("world", "PREFERENCE", "Stop keeping spruce logs in the chest at (7, 64, 9)");
        actions(ownerCaller)
                .remember("world", "PREFERENCE", "Stop keeping spruce logs in the nether chest at 4, 64, 5");
        actions(ownerCaller).remember("world", "PREFERENCE", "Stop keeping spruce logs in the chest at 4 64 5");
        assertEquals(Optional.empty(), OwnerAgreements.woodFor(book, "house"), "the default was cleared");
        assertTrue(OwnerAgreements.stockRules(book).isEmpty(), "the chest protection was removed");
    }
}
