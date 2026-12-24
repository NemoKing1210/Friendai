package dev.friendai.foundation.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TickStageTimerTest {
    @Test
    void measuresNamedStagesWithoutCountingAsyncWait() {
        long[] now = {1_000_000L};
        TickStageTimer timer = new TickStageTimer(() -> now[0]);
        long tickStart = now[0];
        long start = timer.begin();
        now[0] += 4_000_000L;
        timer.end("sessions", start);
        start = timer.begin();
        now[0] += 2_000_000L;
        timer.end("social", start);
        timer.tick(tickStart);

        TickStageTimer.Window window = timer.drain();
        assertEquals(1, window.ticks());
        assertEquals("sessions", window.worstStage());
        assertEquals(4_000_000L, window.worstStageNanos());
        assertEquals(2, window.stages().size());
        var sessions = window.stages().stream()
                .filter(s -> s.name().equals("sessions"))
                .findFirst()
                .orElseThrow();
        assertEquals(1L, sessions.samples());
        assertEquals(4_000_000L, sessions.totalNanos());
        assertEquals(4_000_000L, sessions.p95Nanos());
        assertEquals(0, timer.snapshot().ticks(), "drain starts a fresh window");
    }

    @Test
    void worstTickIsMeasuredFromZeroNotFromClockBaseline() {
        long[] now = {1_000_000_000L};
        TickStageTimer timer = new TickStageTimer(() -> now[0]);
        long tickStart = now[0];
        now[0] += 3_000_000L;
        timer.tick(tickStart);
        tickStart = now[0];
        now[0] += 7_000_000L;
        timer.tick(tickStart);

        TickStageTimer.Window window = timer.drain();
        assertEquals(2, window.ticks());
        assertEquals(7_000_000L, window.worstTickNanos());
        assertEquals("7", timer.facts(window).get("worstTickMs"));

        TickStageTimer.Window fresh = timer.snapshot();
        assertEquals(0, fresh.ticks());
        assertEquals(0L, fresh.worstTickNanos(), "a fresh window reports no tick until one is measured");
    }

    @Test
    void histogramStaysBoundedAcrossManyObservations() {
        TickStageTimer timer = new TickStageTimer(() -> 0L);
        for (int i = 0; i < 10_000; i++) timer.record("stage", i * 1_000L);
        TickStageTimer.Stage stage = timer.snapshot().stages().getFirst();
        assertEquals(10_000L, stage.samples());
        assertEquals(9_999_000L, stage.maxNanos());
        assertTrue(stage.p95Nanos() >= 9_000_000L);
        assertEquals(1, timer.stageNames().size());
    }

    @Test
    void worstStageStatsComeFirstAndSurviveTheRecordKeyBound() {
        long[] now = {0L};
        TickStageTimer timer = new TickStageTimer(() -> now[0]);
        long tickStart = now[0];
        for (int i = 0; i < 9; i++) {
            long start = timer.begin();
            now[0] += 1_000_000L;
            timer.end("stage" + i, start);
        }
        long start = timer.begin();
        now[0] += 9_000_000L;
        timer.end("persistence", start);
        timer.tick(tickStart);

        TickStageTimer.Window window = timer.snapshot();
        var facts = timer.facts(window);
        String firstStage = facts.keySet().stream()
                .filter(key -> key.startsWith("stage.") && key.endsWith(".count"))
                .findFirst()
                .orElseThrow();
        assertEquals("stage.persistence.count", firstStage, "the worst stage row is emitted first");
        assertEquals("9", facts.get("stage.persistence.maxMs"));
        assertTrue(facts.containsKey("stage.persistence.p95Ms"));

        var bounded = LogEventData.build(LogContext.NONE, facts);
        assertEquals("persistence", bounded.get("worstStage"));
        assertEquals("9", bounded.get("worstStageMs"));
        assertEquals("9", bounded.get("stage.persistence.maxMs"), "worst-stage max survives the key bound");
        assertTrue(bounded.containsKey("stage.persistence.p95Ms"), "worst-stage p95 survives the key bound");
        assertTrue(bounded.containsKey("stage.persistence.count"));
        assertTrue(bounded.containsKey(LogEventData.TRUNCATED_KEY), "dropped stage facts are counted");
    }

    @Test
    void bothSessionSubstagesSurviveTheRecordKeyBound() {
        long[] now = {0L};
        TickStageTimer timer = new TickStageTimer(() -> now[0]);
        long tickStart = now[0];
        // A session aggregate spike is attributed to its two substages under the same payload cap.
        long start = timer.begin();
        now[0] += 12_000_000L;
        timer.end("sessions.scheduled", start);
        start = timer.begin();
        now[0] += 40_000_000L;
        timer.end("sessions.idle", start);
        now[0] += 8_000_000L;
        timer.end("sessions", tickStart);
        for (int i = 0; i < 12; i++) {
            start = timer.begin();
            now[0] += (i + 1) * 500_000L;
            timer.end("other" + i, start);
        }
        timer.tick(tickStart);
        var facts = timer.facts(timer.snapshot());
        var bounded = LogEventData.build(LogContext.NONE, facts);
        assertEquals("60", bounded.get("stage.sessions.maxMs"));
        assertEquals("12", bounded.get("stage.sessions.scheduled.maxMs"), "scheduled substage max survives");
        assertEquals("12", bounded.get("stage.sessions.scheduled.p95Ms"), "scheduled substage p95 survives");
        assertEquals("40", bounded.get("stage.sessions.idle.maxMs"), "idle substage max survives");
        assertEquals("40", bounded.get("stage.sessions.idle.p95Ms"), "idle substage p95 survives");
        assertTrue(bounded.containsKey("stage.sessions.scheduled.count"));
        assertTrue(bounded.containsKey("stage.sessions.idle.count"));
    }

    @Test
    void reportsP50P95AndFactsWithoutClaimingServerTickScope() {
        long[] now = {0L};
        TickStageTimer timer = new TickStageTimer(() -> now[0]);
        long tickStart = now[0];
        for (int i = 0; i < 100; i++) {
            long start = timer.begin();
            now[0] += (i + 1) * 1_000_000L;
            timer.end("sessions", start);
        }
        timer.tick(tickStart);

        TickStageTimer.Window window = timer.snapshot();
        var sessions = window.stages().getFirst();
        org.junit.jupiter.api.Assertions.assertTrue(sessions.p50Nanos() <= sessions.p95Nanos());
        org.junit.jupiter.api.Assertions.assertTrue(sessions.p50Nanos() >= 45_000_000L);
        var facts = timer.facts(window);
        org.junit.jupiter.api.Assertions.assertEquals("100", facts.get("stage.sessions.count"));
        org.junit.jupiter.api.Assertions.assertTrue(facts.containsKey("stage.sessions.p50Ms"));
        org.junit.jupiter.api.Assertions.assertTrue(facts.containsKey("stage.sessions.p95Ms"));
        org.junit.jupiter.api.Assertions.assertFalse(facts.containsKey("tps"));
        org.junit.jupiter.api.Assertions.assertFalse(facts.containsKey("mspt"));
    }
}
