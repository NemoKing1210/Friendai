package dev.friendai.agent.perception;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class SurfaceContextTest {
    @Test
    void openSkyIsTheSurface() {
        SurfaceContext.Reading reading = SurfaceContext.classify(true, 64, 64, true, 15);
        assertEquals(SurfaceContext.Zone.SURFACE, reading.zone());
        assertEquals(0, reading.depthBelowSurface());
        assertEquals("Surface: on the surface", reading.toPromptText());
    }

    @Test
    void coveredShallowSpotIsUnderground() {
        SurfaceContext.Reading shallow = SurfaceContext.classify(true, 60, 64, false, 5);
        assertEquals(SurfaceContext.Zone.SHALLOW_CAVE, shallow.zone());
        assertEquals(4, shallow.depthBelowSurface());
        assertEquals("Surface: underground, shallow cave (4 blocks below the surface)", shallow.toPromptText());

        SurfaceContext.Reading covered = SurfaceContext.classify(true, 64, 64, false, 15);
        assertEquals(SurfaceContext.Zone.SHALLOW_CAVE, covered.zone());
        assertEquals(0, covered.depthBelowSurface());
        assertEquals("Surface: underground, shallow cave", covered.toPromptText());
    }

    @Test
    void litDeepSpotStaysShallowButDarkDeepSpotIsDeep() {
        SurfaceContext.Reading lit = SurfaceContext.classify(true, 30, 64, false, 12);
        assertEquals(SurfaceContext.Zone.SHALLOW_CAVE, lit.zone());
        assertEquals(34, lit.depthBelowSurface());

        SurfaceContext.Reading deep = SurfaceContext.classify(true, 30, 64, false, 2);
        assertEquals(SurfaceContext.Zone.DEEP_CAVE, deep.zone());
        assertEquals(34, deep.depthBelowSurface());
        assertEquals("Surface: underground, deep cave (34 blocks below the surface)", deep.toPromptText());
    }

    @Test
    void boundariesUseDepthAndLightThresholds() {
        assertEquals(
                SurfaceContext.Zone.SHALLOW_CAVE,
                SurfaceContext.classify(true, 44, 64, false, 0).zone());
        assertEquals(
                SurfaceContext.Zone.DEEP_CAVE,
                SurfaceContext.classify(true, 43, 64, false, 7).zone());
        assertEquals(
                SurfaceContext.Zone.SHALLOW_CAVE,
                SurfaceContext.classify(true, 43, 64, false, 8).zone());
    }

    @Test
    void unloadedColumnIsUnknownAndRendersNoLine() {
        SurfaceContext.Reading unknown = SurfaceContext.classify(false, 64, 64, true, 15);
        assertEquals(SurfaceContext.Zone.UNKNOWN, unknown.zone());
        assertEquals("", unknown.toPromptText());
        assertEquals("", SurfaceContext.Reading.UNKNOWN.toPromptText());
    }
}
