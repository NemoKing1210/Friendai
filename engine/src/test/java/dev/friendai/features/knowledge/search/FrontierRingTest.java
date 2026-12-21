package dev.friendai.features.knowledge.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.spatial.Pos;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FrontierRingTest {
    @Test
    void oneRingHasTwelveDistinctHeadingsWithTheCardinalsFirst() {
        List<Pos> ring = FrontierRing.offsets(16);
        assertEquals(12, ring.size(), "four cardinals, four diagonals and four half-cardinals");
        assertEquals(new Pos(0, 0, -16), ring.get(0), "the first cardinal is unchanged for tie-breaks");
        assertEquals(new Pos(16, 0, 0), ring.get(1));
        assertEquals(new Pos(0, 0, 16), ring.get(2));
        assertEquals(new Pos(-16, 0, 0), ring.get(3));
        assertEquals(new Pos(16, 0, -16), ring.get(4), "a diagonal is on the ring's corner");
        assertTrue(
                ring.subList(8, 12).stream().allMatch(p -> p.x() != 0 && p.z() != 0),
                "the last four are half-cardinals, off the axes");
        assertEquals(new HashSet<>(ring).size(), ring.size(), "no two headings coincide");
    }

    @Test
    void pointsCoverEveryRingUpToTheRadiusAndDoNotRepeat() {
        List<Pos> points = FrontierRing.points(48);
        // Three rings, twelve points each, no repeats.
        assertEquals(36, points.size());
        Set<Pos> unique = new HashSet<>(points);
        assertEquals(36, unique.size(), "viewpoints are deduplicated");
        assertTrue(unique.contains(new Pos(32, 0, -32)), "the third ring's diagonal is sampled");
        assertTrue(points.stream().anyMatch(p -> p.x() == 16 && p.z() == 16), "the second ring's diagonal too");
    }

    @Test
    void aRadiusSmallerThanOneRingFallsBackToTheOrigin() {
        assertEquals(List.of(new Pos(0, 0, 0)), FrontierRing.offsets(0));
        assertEquals(List.of(new Pos(0, 0, 0)), FrontierRing.points(8), "no ring fits a radius under 16");
    }

    @Test
    void aroundKeepsTheOriginHeight() {
        List<Pos> around = FrontierRing.around(new Pos(100, 64, 100), 16);
        assertEquals(12, around.size());
        assertTrue(around.stream().allMatch(p -> p.y() == 64), "every viewpoint keeps the search's height");
        assertTrue(around.contains(new Pos(116, 64, 84)), "a diagonal from the origin");
        assertFalse(around.contains(new Pos(100, 64, 100)), "the origin itself is not a ring viewpoint");
    }
}
