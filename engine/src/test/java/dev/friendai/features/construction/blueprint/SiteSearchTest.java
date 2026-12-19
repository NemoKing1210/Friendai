package dev.friendai.features.construction.blueprint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class SiteSearchTest {
    @Test
    void candidatesStartAtTheRequestedSiteAndOrderByDistance() {
        List<SiteSearch.Offset> offsets = SiteSearch.candidates(4, 9);
        assertEquals(9, offsets.size());
        assertEquals(new SiteSearch.Offset(0, 0), offsets.getFirst());
        long previous = 0;
        for (SiteSearch.Offset offset : offsets) {
            long distance = (long) offset.dx() * offset.dx() + (long) offset.dz() * offset.dz();
            assertTrue(distance >= previous, "candidates must be ordered by distance: " + offsets);
            previous = distance;
        }
        assertEquals(new SiteSearch.Offset(-4, 0), offsets.get(1), "nearest ring, deterministic first offset");
    }

    @Test
    void baseHeightKeepsTheFoundationWithinTheCap() {
        assertEquals(10, SiteSearch.baseY(10, new int[] {10, 10, 10}, 4), "flat ground keeps the centre height");
        assertEquals(9, SiteSearch.baseY(12, new int[] {5, 6, 12}, 4), "a lower column lowers the base to the cap");
        assertEquals(4, SiteSearch.baseY(4, new int[] {10, 10}, 4), "high ground is cut down instead of raised");
    }
}
