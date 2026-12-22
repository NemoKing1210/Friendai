package dev.friendai.features.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class MemoryCompactorTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID GUS = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
    private static final MemoryLimits L = new MemoryLimits(160, 20, 30);
    private static final long NOW = 100_000;

    private record Spec(Subject subject, Category category, String text, UUID author) {}

    /** A file-loaded book can hold the exact duplicates the live writer collapses, which is what compaction sees. */
    private static MemoryBook loaded(Spec... specs) {
        MemoryFile file = new MemoryFile();
        file.nextId = specs.length + 1;
        for (int i = 0; i < specs.length; i++) {
            Spec spec = specs[i];
            MemoryFile.FactEntry entry = new MemoryFile.FactEntry();
            entry.id = i + 1;
            entry.subject = spec.subject().key();
            entry.category = spec.category().name();
            entry.text = spec.text();
            entry.authorUuid = spec.author().toString();
            entry.authorName = spec.author().equals(OWNER) ? "owner" : "Gus";
            entry.createdAt = NOW;
            file.facts.add(entry);
        }
        return MemoryBook.fromFile(file);
    }

    private static Spec note(Subject subject, String text, UUID author) {
        return new Spec(subject, Category.NOTE, text, author);
    }

    private static Spec pref(Subject subject, String text, UUID author) {
        return new Spec(subject, Category.PREFERENCE, text, author);
    }

    @Test
    void exactDuplicatesMergeToTheNewestText() {
        MemoryBook book = loaded(
                pref(Subject.player(OWNER), "Likes redstone", OWNER),
                pref(Subject.player(OWNER), "likes  REDSTONE", OWNER));
        MemoryCompactor.Plan plan = MemoryCompactor.plan(book, OWNER, null, L, true, 5);
        assertEquals(1, plan.merges().size(), plan.toString());
        assertEquals(2, plan.before());
        assertEquals(1, plan.after());
        MemoryCompactor.Merge merge = plan.merges().get(0);
        assertEquals(2, merge.ids().size());
        assertTrue(merge.text().toLowerCase().contains("redstone"));
    }

    @Test
    void promisesAreNeverMerged() {
        MemoryBook book = loaded(
                new Spec(Subject.player(OWNER), Category.PROMISE, "I will bring wood", OWNER),
                new Spec(Subject.player(OWNER), Category.PROMISE, "I will bring wood", OWNER));
        assertTrue(MemoryCompactor.plan(book, OWNER, null, L, true, 5).empty());
    }

    @Test
    void ownerAuthoredFactsAreNotMergedWithoutTheOwnersRequest() {
        MemoryBook book = loaded(
                note(Subject.player(OWNER), "the base is north", OWNER),
                note(Subject.player(OWNER), "the base is north", OWNER));
        assertTrue(MemoryCompactor.plan(book, OWNER, null, L, false, 5).empty());
        assertFalse(MemoryCompactor.plan(book, OWNER, null, L, true, 5).empty());
    }

    @Test
    void aSupersededNoteKeepsTheLongerText() {
        MemoryBook book = loaded(
                note(Subject.player(GUS), "base by the river", GUS),
                note(Subject.player(GUS), "the base by the river is ready", GUS));
        MemoryCompactor.Plan plan = MemoryCompactor.plan(book, OWNER, null, L, true, 5);
        assertEquals(1, plan.merges().size());
        assertEquals("the base by the river is ready", plan.merges().get(0).text());
        assertTrue(plan.merges().get(0).reason().contains("superseded"));
    }

    @Test
    void aNearDuplicateNoteMergesAndADistinctOneDoesNot() {
        MemoryBook book = loaded(
                note(Subject.player(GUS), "farm near the river is ready", GUS),
                note(Subject.player(GUS), "farm near the river is nearly ready", GUS),
                note(Subject.player(GUS), "the mine has iron and gold", GUS));
        MemoryCompactor.Plan plan = MemoryCompactor.plan(book, OWNER, null, L, true, 5);
        assertEquals(1, plan.merges().size());
        assertEquals(2, plan.merges().get(0).ids().size());
        assertFalse(plan.merges().get(0).ids().contains(3));
    }

    @Test
    void differentCategoriesNeverMerge() {
        MemoryBook book =
                loaded(pref(Subject.player(GUS), "likes cats", GUS), note(Subject.player(GUS), "likes cats", GUS));
        assertTrue(MemoryCompactor.plan(book, OWNER, null, L, true, 5).empty());
    }

    @Test
    void thePlanIsDeterministicAndCapped() {
        java.util.List<Spec> specs = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) {
            specs.add(pref(Subject.player(OWNER), "same " + i, OWNER));
            specs.add(pref(Subject.player(OWNER), "same " + i, OWNER));
        }
        MemoryBook book = loaded(specs.toArray(Spec[]::new));
        MemoryCompactor.Plan first = MemoryCompactor.plan(book, OWNER, null, L, true, 2);
        MemoryCompactor.Plan second = MemoryCompactor.plan(book, OWNER, null, L, true, 2);
        assertEquals(first.merges(), second.merges());
        assertEquals(2, first.merges().size());
    }

    @Test
    void applyFreesAUnitandLetsANewFactIn() {
        MemoryLimits two = new MemoryLimits(160, 2, 30);
        MemoryBook full = loaded(
                pref(Subject.player(OWNER), "Likes redstone", OWNER),
                pref(Subject.player(OWNER), "Likes redstone", OWNER));
        MemoryCompactor.Plan plan = MemoryCompactor.plan(full, OWNER, null, two, true, 5);
        MemoryCompactor.Applied applied = MemoryCompactor.apply(full, plan, OWNER, "owner", NOW, two);
        assertEquals(1, applied.added());
        assertEquals(1, applied.removed());
        assertEquals(1, applied.after());
        assertTrue(full.addFact(Subject.player(OWNER), Category.PLACE, "Base at 1 2 3", OWNER, "owner", NOW, two)
                        .id()
                > 0);
    }

    @Test
    void applyingAPunctuationDuplicateOnAFullBookUpdatesInPlace() {
        MemoryLimits two = new MemoryLimits(160, 2, 30);
        MemoryBook full = loaded(
                pref(Subject.player(OWNER), "Likes redstone!", OWNER),
                pref(Subject.player(OWNER), "likes  REDSTONE", OWNER));
        MemoryCompactor.Plan plan = MemoryCompactor.plan(full, OWNER, null, two, true, 5);
        assertEquals(1, plan.merges().size(), plan.toString());

        MemoryCompactor.Applied applied = MemoryCompactor.apply(full, plan, OWNER, "owner", NOW, two);

        assertEquals(1, applied.added());
        assertEquals(1, applied.removed());
        assertEquals(1, applied.after());
        assertEquals(1, full.facts(Subject.player(OWNER)).size());
    }

    private static MemoryBook loadedAt(long createdAt, Spec... specs) {
        MemoryFile file = new MemoryFile();
        file.nextId = specs.length + 1;
        for (int i = 0; i < specs.length; i++) {
            Spec spec = specs[i];
            MemoryFile.FactEntry entry = new MemoryFile.FactEntry();
            entry.id = i + 1;
            entry.subject = spec.subject().key();
            entry.category = spec.category().name();
            entry.text = spec.text();
            entry.authorUuid = spec.author().toString();
            entry.authorName = spec.author().equals(OWNER) ? "owner" : "Gus";
            entry.createdAt = createdAt;
            file.facts.add(entry);
        }
        return MemoryBook.fromFile(file);
    }

    @Test
    void staleInferredFactsDecayAtTheThresholdWhileOwnerFactsAndPromisesStay() {
        long old = NOW - FactProvenance.STALE_AFTER_MILLIS - 1;
        Spec ownerPlace = new Spec(Subject.player(OWNER), Category.PLACE, "my old base", OWNER);
        Spec inferredNote = note(Subject.player(OWNER), "temporary observation", GUS);
        Spec promise = new Spec(Subject.player(OWNER), Category.PROMISE, "I will bring wood", GUS);
        MemoryLimits limits = new MemoryLimits(160, 3, 30);
        MemoryBook book = loadedAt(old, ownerPlace, inferredNote, promise);

        MemoryCompactor.Plan auto = MemoryCompactor.autoPlan(book, OWNER, limits, NOW, 100);
        assertEquals(1, auto.stale().size(), auto.toString());
        assertEquals(2, auto.stale().get(0).id(), "only the inferred stale note is decayed");
        assertTrue(
                auto.stale().get(0).reason().contains("stale"),
                auto.stale().get(0).toString());

        MemoryCompactor.Applied applied = MemoryCompactor.apply(book, auto, OWNER, "owner", NOW, limits);
        assertEquals(1, applied.cleared().size());
        assertEquals(2, applied.after());
        assertTrue(book.fact(1).isPresent(), "the owner-authored place stays without an explicit request");
        assertTrue(book.fact(3).isPresent(), "a promise is never touched");
        assertTrue(book.fact(2).isEmpty(), "the stale inferred note freed its slot");
        assertTrue(book.addFact(Subject.player(OWNER), Category.NOTE, "fresh observation", OWNER, "owner", NOW, limits)
                        .id()
                > 0);

        MemoryCompactor.Plan explicit = MemoryCompactor.plan(book, OWNER, null, limits, true, 5, NOW);
        assertTrue(
                explicit.stale().stream().anyMatch(stale -> stale.id() == 1),
                "an explicit request may clear an owner-authored stale place");
        assertTrue(explicit.stale().stream().noneMatch(stale -> stale.id() == 3), "never a promise");
    }

    @Test
    void staleFactsBelowTheThresholdDoNotRunAutomatically() {
        long old = NOW - FactProvenance.STALE_AFTER_MILLIS - 1;
        MemoryLimits limits = new MemoryLimits(160, 10, 30);
        MemoryBook book = loadedAt(old, note(Subject.player(OWNER), "old observation", GUS));
        assertTrue(
                MemoryCompactor.autoPlan(book, OWNER, limits, NOW, 50).empty(),
                "one fact of ten is below the 50% threshold");
    }

    @Test
    void aSubjectFilterLeavesOtherBooksAlone() {
        MemoryBook book = loaded(
                pref(Subject.player(OWNER), "Likes redstone", OWNER),
                pref(Subject.player(OWNER), "Likes redstone", OWNER),
                pref(Subject.player(GUS), "Likes cats", GUS),
                pref(Subject.player(GUS), "Likes cats", GUS));
        MemoryCompactor.Plan plan = MemoryCompactor.plan(book, OWNER, Subject.player(OWNER), L, true, 5);
        assertEquals(1, plan.merges().size());
        assertTrue(plan.merges().get(0).ids().stream().allMatch(id -> id <= 2));
    }

    @Test
    void anOwnerAuthoredInferredPreferenceDecaysWhileADirectOneStays() {
        long now = FactProvenance.STALE_AFTER_MILLIS + 2 * NOW;
        long old = now - FactProvenance.STALE_AFTER_MILLIS - 1;
        MemoryLimits limits = new MemoryLimits(160, 4, 30);
        MemoryBook book = new MemoryBook();
        Fact direct =
                book.addFact(Subject.player(OWNER), Category.PREFERENCE, "Likes tea", OWNER, "owner", old, limits);
        Fact inferred = book.addFact(
                Subject.player(OWNER),
                Category.PREFERENCE,
                "Seems to like mornings",
                OWNER,
                "owner",
                old,
                limits,
                Fact.Source.INFERRED);

        MemoryCompactor.Plan auto = MemoryCompactor.autoPlan(book, OWNER, limits, now, 1);

        assertTrue(auto.stale().stream().anyMatch(stale -> stale.id() == inferred.id()), auto.toString());
        assertTrue(auto.stale().stream().noneMatch(stale -> stale.id() == direct.id()), auto.toString());
    }

    @Test
    void aMergeKeepsInferredProvenanceInsteadOfPromotingIt() {
        MemoryLimits limits = new MemoryLimits(160, 10, 30);
        MemoryFile file = new MemoryFile();
        file.nextId = 3;
        String[] texts = {"There is a cave east", "there is a  cave east"};
        for (int i = 0; i < texts.length; i++) {
            MemoryFile.FactEntry entry = new MemoryFile.FactEntry();
            entry.id = i + 1;
            entry.subject = Subject.player(OWNER).key();
            entry.category = Category.NOTE.name();
            entry.text = texts[i];
            entry.authorUuid = OWNER.toString();
            entry.authorName = "owner";
            entry.createdAt = NOW;
            entry.source = Fact.Source.INFERRED.name();
            file.facts.add(entry);
        }
        MemoryBook book = MemoryBook.fromFile(file);

        MemoryCompactor.Plan plan = MemoryCompactor.plan(book, OWNER, null, limits, true, 5, 0);
        assertEquals(1, plan.merges().size(), plan.toString());
        MemoryCompactor.Applied applied = MemoryCompactor.apply(book, plan, OWNER, "owner", NOW, limits);

        assertEquals(1, applied.added());
        Fact kept = book.facts(Subject.player(OWNER)).getFirst();
        assertEquals(Fact.Source.INFERRED, kept.source(), "an inferred merge must not become direct");
    }
}
