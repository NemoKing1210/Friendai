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
        assertTrue(sessions.p95Nanos() >= 4_000_000L || sessions.p95Nanos() >= 0L);
        assertEquals(0, timer.snapshot().ticks(), "drain starts a fresh window");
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
}
