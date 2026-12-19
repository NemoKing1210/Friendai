package dev.friendai.agent.perception;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class DayTimeTest {
    @Test
    void phasesCoverDawnNoonDuskAndMidnightBoundaries() {
        assertEquals("morning", DayTime.phase(0));
        assertEquals("morning", DayTime.phase(5_999));
        assertEquals("noon", DayTime.phase(6_000));
        assertEquals("noon", DayTime.phase(8_999));
        assertEquals("afternoon", DayTime.phase(9_000));
        assertEquals("afternoon", DayTime.phase(11_999));
        assertEquals("dusk", DayTime.phase(12_000));
        assertEquals("dusk", DayTime.phase(13_499));
        assertEquals("night", DayTime.phase(13_500));
        assertEquals("night", DayTime.phase(16_499));
        assertEquals("midnight", DayTime.phase(16_500));
        assertEquals("midnight", DayTime.phase(19_499));
        assertEquals("night", DayTime.phase(19_500));
        assertEquals("night", DayTime.phase(22_499));
        assertEquals("dawn", DayTime.phase(22_500));
        assertEquals("dawn", DayTime.phase(23_999));
    }

    @Test
    void phasesWrapAroundTheDayClock() {
        assertEquals("morning", DayTime.phase(24_000));
        assertEquals("midnight", DayTime.phase(-6_000));
        assertEquals("dawn", DayTime.phase(-1_000));
    }

    @Test
    void describesMinutesUntilTheNextSunsetOrSunrise() {
        assertEquals("morning, sunset in 10 min", DayTime.describe(0));
        assertEquals("noon, sunset in 5 min", DayTime.describe(6_000));
        assertEquals("afternoon, sunset in 1 min", DayTime.describe(11_999));
        assertEquals("dusk, sunrise in 10 min", DayTime.describe(12_000));
        assertEquals("midnight, sunrise in 5 min", DayTime.describe(18_000));
        assertEquals("dawn, sunrise in 1 min", DayTime.describe(23_999));
    }

    @Test
    void namesTheNoCycleCaseExplicitly() {
        assertEquals("no day cycle", DayTime.NO_CYCLE);
    }
}
