package dev.friendai.features.knowledge;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.spatial.Pos;
import org.junit.jupiter.api.Test;

class SharedObservationTest {
    private static final CompanionId SOURCE = CompanionId.create();

    @Test
    void aBlockedObservationIsScopedByDimensionAndExpires() {
        ResourceKnowledge book = new ResourceKnowledge(KnowledgeLimits.DEFAULTS);
        Pos entrance = new Pos(4, 64, 7);
        book.shareObservation(new ResourceKnowledge.SharedObservation(
                "route", "minecraft:overworld", entrance, SOURCE, 100, 400, true, "farm entrance blocked by fence"));

        assertTrue(book.blockedAt("minecraft:overworld", entrance, 200));
        assertFalse(book.blockedAt("minecraft:the_nether", entrance, 200), "same coordinates in another dimension");
        assertFalse(book.blockedAt("minecraft:overworld", entrance, 400), "the report expires");
        assertTrue(book.sharedObservations("minecraft:overworld", 399).stream()
                .anyMatch(observation -> observation.note().contains("blocked")));
    }

    @Test
    void openingTheEntranceSupersedesTheOlderBlockedReport() {
        ResourceKnowledge book = new ResourceKnowledge(KnowledgeLimits.DEFAULTS);
        Pos entrance = new Pos(4, 64, 7);
        book.shareObservation(new ResourceKnowledge.SharedObservation(
                "route", "minecraft:overworld", entrance, SOURCE, 100, 500, true, "blocked"));
        assertTrue(book.blockedAt("minecraft:overworld", entrance, 150));

        CompanionId other = CompanionId.create();
        book.shareObservation(new ResourceKnowledge.SharedObservation(
                "route", "minecraft:overworld", entrance, other, 200, 600, false, "entrance opened"));

        assertFalse(book.blockedAt("minecraft:overworld", entrance, 250), "the newer opening report wins");
        assertTrue(book.sharedObservations("minecraft:overworld", 250).stream()
                .noneMatch(ResourceKnowledge.SharedObservation::blocked));
    }

    @Test
    void indexedBlockedLookupMatchesScanAcrossKindsReplacementAndExpiry() {
        ResourceKnowledge book = new ResourceKnowledge(KnowledgeLimits.DEFAULTS);
        Pos entrance = new Pos(4, 64, 7);
        Pos other = new Pos(5, 64, 7);
        book.shareObservation(new ResourceKnowledge.SharedObservation(
                "route", "minecraft:overworld", entrance, SOURCE, 100, 300, true, "route blocked"));
        book.shareObservation(new ResourceKnowledge.SharedObservation(
                "door", "minecraft:overworld", entrance, SOURCE, 100, 500, true, "door blocked"));
        book.shareObservation(new ResourceKnowledge.SharedObservation(
                "route", "minecraft:overworld", other, SOURCE, 100, 300, true, "other blocked"));

        assertTrue(book.blockedAt("minecraft:overworld", entrance, 250));
        assertTrue(book.blockedAt("minecraft:overworld", other, 250));
        assertFalse(book.blockedAt("minecraft:overworld", new Pos(6, 64, 7), 250));

        book.shareObservation(new ResourceKnowledge.SharedObservation(
                "route", "minecraft:overworld", entrance, SOURCE, 200, 600, false, "route opened"));
        assertTrue(book.blockedAt("minecraft:overworld", entrance, 250), "the other blocked kind still applies");
        assertFalse(book.blockedAt("minecraft:overworld", other, 300), "the other report expired");
        assertFalse(book.blockedAt("minecraft:overworld", entrance, 600), "the remaining report expired");
    }

    @Test
    void anotherOwnersBookKeepsItsPrivacy() {
        ResourceKnowledge owner = new ResourceKnowledge(KnowledgeLimits.DEFAULTS);
        ResourceKnowledge other = new ResourceKnowledge(KnowledgeLimits.DEFAULTS);
        Pos entrance = new Pos(4, 64, 7);
        other.shareObservation(new ResourceKnowledge.SharedObservation(
                "route", "minecraft:overworld", entrance, SOURCE, 100, 500, true, "private report"));

        assertFalse(owner.blockedAt("minecraft:overworld", entrance, 150));
        assertTrue(owner.sharedObservations("minecraft:overworld", 150).isEmpty());
    }
}
