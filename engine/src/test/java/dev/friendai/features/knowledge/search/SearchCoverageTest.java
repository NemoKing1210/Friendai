package dev.friendai.features.knowledge.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.spatial.Pos;
import org.junit.jupiter.api.Test;

class SearchCoverageTest {
    @Test
    void surfaceCoverageDoesNotExcludeDeepBand() {
        SearchCoverage coverage = new SearchCoverage();
        coverage.record(
                "minecraft:overworld",
                new Pos(20, 64, 20),
                "minecraft:iron_ore",
                ResourceSearchProfile.Strategy.SURFACE,
                SearchCoverage.Outcome.INSPECTED,
                100);
        assertFalse(coverage.inspected(
                "minecraft:overworld", new Pos(20, 0, 20), "minecraft:iron_ore", ResourceSearchProfile.Strategy.CAVE));
    }

    @Test
    void coverageViewpointsAreBoundedPerSector() {
        SearchCoverage coverage = new SearchCoverage();
        for (int i = 0; i < 12; i++)
            coverage.record(
                    "minecraft:overworld",
                    new Pos(1 + i, 64, 1),
                    "wood",
                    ResourceSearchProfile.Strategy.SURFACE,
                    SearchCoverage.Outcome.INSPECTED,
                    i);
        assertTrue(coverage.snapshot().size() <= 8);
    }

    @Test
    void anotherFamilysVisitsDoNotFillThisSectorsCap() {
        SearchCoverage coverage = new SearchCoverage();
        Pos vp = new Pos(16, 64, 16);
        // Eight visits from another family share the sector; the wood family's own cap must still be open.
        for (int i = 0; i < 8; i++) {
            coverage.record(
                    "minecraft:overworld",
                    vp,
                    "minecraft:cow",
                    ResourceSearchProfile.Strategy.SURFACE,
                    SearchCoverage.Outcome.INSPECTED,
                    i);
        }

        coverage.record(
                "minecraft:overworld",
                vp,
                "minecraft:oak_log",
                ResourceSearchProfile.Strategy.SURFACE,
                SearchCoverage.Outcome.INSPECTED,
                9);

        assertTrue(
                coverage.inspected(
                        "minecraft:overworld", vp, "minecraft:oak_log", ResourceSearchProfile.Strategy.SURFACE),
                "the wood visit was recorded instead of being dropped by the cow family's count");
    }

    @Test
    void coverageRoundTripsWithoutInventingViewpoints() {
        SearchCoverage coverage = new SearchCoverage();
        coverage.record(
                "minecraft:overworld",
                new Pos(-17, 8, 31),
                "minecraft:coal",
                ResourceSearchProfile.Strategy.CAVE,
                SearchCoverage.Outcome.INSPECTED,
                99);
        assertEquals(
                coverage.snapshot(), SearchCoverage.fromJson(coverage.toJson()).snapshot());
    }

    @Test
    void aSectorIsSuppressedOnlyWhileItsCoverageIsFresh() {
        SearchCoverage coverage = new SearchCoverage();
        Pos vp = new Pos(20, 64, 20);
        coverage.record(
                "minecraft:overworld",
                vp,
                "minecraft:oak_log",
                ResourceSearchProfile.Strategy.SURFACE,
                SearchCoverage.Outcome.INSPECTED,
                100);

        assertTrue(
                coverage.covered(
                        "minecraft:overworld",
                        vp,
                        "minecraft:oak_log",
                        ResourceSearchProfile.Strategy.SURFACE,
                        150,
                        100),
                "the sector is covered while the visit is fresh");
        assertFalse(
                coverage.covered(
                        "minecraft:overworld",
                        vp,
                        "minecraft:oak_log",
                        ResourceSearchProfile.Strategy.SURFACE,
                        250,
                        100),
                "after the window the ground may be searched again");
    }

    @Test
    void anUnrelatedFamilyNoLongerSuppressesAWoodSearchForever() {
        SearchCoverage coverage = new SearchCoverage();
        Pos vp = new Pos(48, 64, 48);
        // A cow search inspected the sector long ago; a tree search must not be kept out of it forever.
        coverage.record(
                "minecraft:overworld",
                vp,
                "minecraft:cow",
                ResourceSearchProfile.Strategy.SURFACE,
                SearchCoverage.Outcome.INSPECTED,
                100);

        assertTrue(
                coverage.coveredAcrossFamilies(
                        "minecraft:overworld", vp, ResourceSearchProfile.Strategy.SURFACE, 150, 100),
                "a fresh cross-family sweep still avoids the sector");
        assertFalse(
                coverage.coveredAcrossFamilies(
                        "minecraft:overworld", vp, ResourceSearchProfile.Strategy.SURFACE, 400, 100),
                "but the suppression is bounded, so the tree search may revisit after the window");
    }

    @Test
    void aBackwardsClockKeepsTheSectorSuppressed() {
        SearchCoverage coverage = new SearchCoverage();
        Pos vp = new Pos(0, 64, 0);
        coverage.record(
                "minecraft:overworld",
                vp,
                "wood",
                ResourceSearchProfile.Strategy.SURFACE,
                SearchCoverage.Outcome.INSPECTED,
                100);
        assertTrue(
                coverage.covered("minecraft:overworld", vp, "wood", ResourceSearchProfile.Strategy.SURFACE, 50, 10),
                "a clock that moved backwards must not reopen the sector");
    }
}
