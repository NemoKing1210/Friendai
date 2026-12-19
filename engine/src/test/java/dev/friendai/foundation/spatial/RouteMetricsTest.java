package dev.friendai.foundation.spatial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RouteMetricsTest {
    @Test
    void foundButStationaryRoutesShowReplansAndZeroProgress() {
        RouteMetrics metrics = new RouteMetrics();
        metrics.reset(0.0, 0.0, 10L);
        metrics.observe(0.0, 0.0, true, 10L);
        metrics.attempt(SearchResult.Status.FOUND, false, 12, false);
        metrics.replan();
        metrics.attempt(SearchResult.Status.FOUND, false, 12, false);
        metrics.replan();
        metrics.observe(0.0, 0.0, true, 11L);

        var facts = metrics.facts("home", 8.0, 11L);
        assertEquals("2", facts.get("attempt"));
        assertEquals("2", facts.get("replans"));
        assertEquals("0.0", facts.get("moved"));
        assertEquals("-1", facts.get("firstProgressTicks"), "no productive movement was observed");
        assertEquals("found", facts.get("outcome"));
    }

    @Test
    void successfulTravelRecordsFirstProgressAndDistanceGained() {
        RouteMetrics metrics = new RouteMetrics();
        metrics.reset(0.0, 0.0, 100L);
        metrics.observe(0.0, 0.0, true, 100L);
        metrics.observe(1.0, 0.0, true, 101L);
        metrics.observe(2.0, 0.0, true, 102L);
        metrics.attempt(SearchResult.Status.FOUND, false, 30, false);

        assertEquals(2.0, metrics.travelled(), 0.0001);
        assertEquals(1L, metrics.firstProgressTicks(102L));
        assertEquals(2L, metrics.elapsedTicks(102L));
        var facts = metrics.facts("far", 5.0, 102L);
        assertEquals("2.0", facts.get("moved"));
        assertEquals("1", facts.get("firstProgressTicks"));
        assertTrue(metrics.summary(5.0).contains("attempts=1"));
    }

    @Test
    void onlyACleanFirstAttemptFoundIsRoutine() {
        RouteMetrics clean = new RouteMetrics();
        clean.reset(0.0, 0.0, 0L);
        clean.attempt(SearchResult.Status.FOUND, false, 12, false);
        assertTrue(clean.cleanFound());

        RouteMetrics replanned = new RouteMetrics();
        replanned.reset(0.0, 0.0, 0L);
        replanned.replan();
        replanned.attempt(SearchResult.Status.FOUND, false, 12, false);
        assertTrue(!replanned.cleanFound(), "a route after a replan is not routine");

        RouteMetrics second = new RouteMetrics();
        second.reset(0.0, 0.0, 0L);
        second.attempt(SearchResult.Status.FOUND, false, 12, false);
        second.attempt(SearchResult.Status.FOUND, false, 12, false);
        assertTrue(!second.cleanFound(), "a later attempt is not the first one");

        RouteMetrics partial = new RouteMetrics();
        partial.reset(0.0, 0.0, 0L);
        partial.attempt(SearchResult.Status.FOUND, true, 12, false);
        assertTrue(!partial.cleanFound(), "a partial route is not clean");

        RouteMetrics probe = new RouteMetrics();
        probe.reset(0.0, 0.0, 0L);
        probe.attempt(SearchResult.Status.FOUND, false, 12, true);
        assertTrue(!probe.cleanFound(), "a material probe is not a routine route");

        RouteMetrics missing = new RouteMetrics();
        missing.reset(0.0, 0.0, 0L);
        missing.attempt(SearchResult.Status.NO_PATH, false, 12, false);
        assertTrue(!missing.cleanFound(), "no path is a failure, not routine");
    }

    @Test
    void suspendedBudgetAndTrimmedReuseAreCountedSeparately() {
        RouteMetrics metrics = new RouteMetrics();
        metrics.reset(0.0, 0.0, 0L);
        metrics.suspended();
        metrics.suspended();
        metrics.trimmed();
        metrics.attempt(SearchResult.Status.PARTIAL, true, 4, false);

        var facts = metrics.facts("edge", 3.0, 5L);
        assertEquals("2", facts.get("suspended"));
        assertEquals("1", facts.get("trimmed"));
        assertEquals("partial", facts.get("outcome"));
    }
}
