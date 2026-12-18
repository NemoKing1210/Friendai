package dev.friendai.presentation.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.friendai.foundation.diagnostics.LogEntry;
import dev.friendai.foundation.diagnostics.LogKind;
import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class LogBufferTest {
    private static LogEntry e(long id, LogKind kind) {
        return new LogEntry(id, id, kind, "t" + id);
    }

    @Test
    void skipsAlreadySeenIds() {
        LogBuffer buffer = new LogBuffer(10);
        buffer.append(List.of(e(1, LogKind.USER), e(2, LogKind.USER)));
        buffer.append(List.of(e(2, LogKind.USER), e(3, LogKind.USER)));
        assertEquals(
                List.of(1L, 2L, 3L),
                buffer.view(EnumSet.allOf(LogKind.class)).stream()
                        .map(LogEntry::id)
                        .toList());
    }

    @Test
    void evictsOldest() {
        LogBuffer buffer = new LogBuffer(2);
        buffer.append(List.of(e(1, LogKind.USER), e(2, LogKind.USER), e(3, LogKind.USER)));
        assertEquals(
                List.of(2L, 3L),
                buffer.view(EnumSet.allOf(LogKind.class)).stream()
                        .map(LogEntry::id)
                        .toList());
    }

    @Test
    void viewFiltersByKind() {
        LogBuffer buffer = new LogBuffer(10);
        buffer.append(List.of(e(1, LogKind.USER), e(2, LogKind.ERROR), e(3, LogKind.USER)));
        assertEquals(
                List.of(2L),
                buffer.view(EnumSet.of(LogKind.ERROR)).stream()
                        .map(LogEntry::id)
                        .toList());
    }

    @Test
    void clearForgetsSeenIds() {
        LogBuffer buffer = new LogBuffer(10);
        buffer.append(List.of(e(5, LogKind.USER)));
        buffer.clear();
        buffer.append(List.of(e(1, LogKind.USER)));
        assertEquals(1, buffer.view(EnumSet.allOf(LogKind.class)).size());
    }

    @Test
    void forensicFilterUsesBodySeverityEventTextAndTimeWindow() {
        LogBuffer buffer = new LogBuffer(10);
        buffer.append(List.of(
                new LogEntry(1, 1_000, LogKind.TASK, "mine stone", "task.start", "INFO", "nova", 10, 0, 0, 3),
                new LogEntry(2, 2_000, LogKind.ERROR, "site blocked", "queue.block", "WARN", "ember", 11, 10, 1, 0),
                new LogEntry(3, 3_000, LogKind.TASK, "mine stone", "task.finish", "ERROR", "ember", 12, 11, 1, 0)));
        assertEquals(
                List.of(2L),
                buffer
                        .view(new LogViewFilter(
                                EnumSet.allOf(LogKind.class), "ember", "WARN", "", "", 0L, Long.MAX_VALUE))
                        .stream()
                        .map(LogEntry::id)
                        .toList());
        assertEquals(
                List.of(1L),
                buffer
                        .view(new LogViewFilter(
                                EnumSet.allOf(LogKind.class), "", "", "task.start", "stone", 0L, Long.MAX_VALUE))
                        .stream()
                        .map(LogEntry::id)
                        .toList());
        assertEquals(
                List.of(2L, 3L),
                buffer.view(new LogViewFilter(EnumSet.allOf(LogKind.class), "", "", "", "", 1_500L, 3_000L)).stream()
                        .map(LogEntry::id)
                        .toList());
        assertEquals(List.of("nova", "ember"), buffer.companions(EnumSet.allOf(LogKind.class)));
        assertEquals(List.of("task.start", "queue.block", "task.finish"), buffer.events(EnumSet.allOf(LogKind.class)));
        assertEquals(
                11L,
                buffer.parentOf(buffer.view(EnumSet.allOf(LogKind.class)).get(2))
                        .orElseThrow()
                        .sourceSeq());
    }
}
