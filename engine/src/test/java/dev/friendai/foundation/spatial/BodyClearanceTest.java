package dev.friendai.foundation.spatial;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.testutil.GridCellView;
import org.junit.jupiter.api.Test;

class BodyClearanceTest {
    @Test
    void anOpenFieldLetsTheBodyStand() {
        GridCellView view = new GridCellView("##########", "..........", "..........");
        assertTrue(BodyClearance.fits(view, 0.5, 1.0, 0.5));
    }

    @Test
    void anOverhangOverTheHeadStopsTheRise() {
        // A solid cell at the head's level, over an off-centre x, is what a jump into a low corridor hits.
        GridCellView view = new GridCellView("##########", "..........", "....#.....");
        assertFalse(BodyClearance.fits(view, 4.5, 1.0, 0.5), "the body's head is inside the overhang");
        assertTrue(BodyClearance.fits(view, 0.5, 1.0, 0.5), "well away from it the body stands");
    }

    @Test
    void aBodyClearWhereItStandsCannotRiseIntoACeilingOneBlockUp() {
        // A ceiling two blocks above the feet clears a standing body, but not a jump of one block.
        GridCellView view = new GridCellView("##########", "..........", "..........", "##########");
        assertTrue(BodyClearance.fits(view, 0.5, 1.0, 0.5));
        assertFalse(BodyClearance.rise(view, 0.5, 1.0, 0.5, 1.0));
    }

    @Test
    void theBodyWidthCountsNextToIt() {
        // The head cell is free but the cell beside it at leg height is solid: an off-centre body touches it.
        GridCellView view = new GridCellView("##########", "..........", ".#........");
        assertTrue(BodyClearance.fits(view, 2.5, 1.0, 0.5), "centred in a clear cell it fits");
        assertFalse(BodyClearance.fits(view, 1.7, 1.0, 0.5), "near the solid cell its box overlaps it");
    }

    @Test
    void aClosedDoorIsNotFree() {
        GridCellView view = new GridCellView("######D###", "..........");
        assertFalse(BodyClearance.fits(view, 6.5, 1.0, 0.5));
    }
}
