package dev.friendai.foundation.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LogDigestTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private static LogFileHeader header() {
        return new LogFileHeader(
                1,
                "7f3c",
                "New World",
                "0.160.0",
                "26.3",
                OWNER,
                "Alex",
                "normal",
                List.of("brain", "tool"),
                1_700_000_000_000L);
    }

    private static LogRecord record(
            long seq, LogLevel level, LogCategory category, LogKind kind, String event, long cause, String message) {
        return new LogRecord(
                seq,
                1_700_000_000_000L + seq,
                level,
                category,
                kind,
                event,
                OWNER,
                null,
                "abc",
                4L,
                0L,
                0L,
                0L,
                "",
                cause,
                -1L,
                message,
                Map.of(),
                null);
    }

    @Test
    void rendersAChainInOrderAndIndented() {
        LogRecord turn =
                record(1, LogLevel.INFO, LogCategory.BRAIN, LogKind.USER, LogEvents.TURN_START, 0, "mine 3 logs");
        LogRecord call =
                record(2, LogLevel.INFO, LogCategory.TOOL, LogKind.TOOL_CALL, LogEvents.TOOL_CALL, 1, "mine_block_at");
        LogRecord result =
                record(3, LogLevel.INFO, LogCategory.TOOL, LogKind.TOOL_RESULT, LogEvents.TOOL_RESULT, 2, "started");
        LogRecord error =
                record(4, LogLevel.ERROR, LogCategory.TASK, LogKind.ERROR, LogEvents.TASK_REJECT, 3, "no pickaxe");
        String text = LogDigest.render(header(), List.of(turn, call, result, error), 100_000);
        String detail = text.substring(text.indexOf("## What was asked"));
        int turnAt = detail.indexOf("mine 3 logs");
        int callAt = detail.indexOf("mine_block_at");
        int resultAt = detail.indexOf("started");
        int errorAt = detail.indexOf("no pickaxe");
        assertTrue(turnAt > 0 && turnAt < callAt && callAt < resultAt && resultAt < errorAt, detail);
        assertTrue(text.contains("\n  "));
        assertTrue(text.contains("## Errors and chains"));
    }

    @Test
    void anUnknownCausePrintsRoot() {
        LogRecord orphan =
                record(5, LogLevel.ERROR, LogCategory.TASK, LogKind.ERROR, LogEvents.TASK_REJECT, 99, "gone");
        String text = LogDigest.render(header(), List.of(orphan), 100_000);
        assertTrue(text.contains("(root)"));
        assertTrue(text.contains("gone"));
    }

    @Test
    void countersReportDroppedAndSkipped() {
        String text = LogDigest.render(
                header(),
                List.of(record(1, LogLevel.WARN, LogCategory.SERVER, null, LogEvents.SERVER_WARN, 0, "slow")),
                7,
                true,
                100_000);
        assertTrue(text.contains("dropped: 7"));
        assertTrue(text.contains("skipped lines: 1"));
        assertTrue(text.contains("warnings: 1"));
    }

    @Test
    void overviewListsRepeatedBlockersAndUnfinishedActivations() {
        LogRecord started = new LogRecord(
                1L,
                1_700_000_000_001L,
                LogLevel.INFO,
                LogCategory.TASK,
                LogKind.TASK,
                LogEvents.TASK_START,
                OWNER,
                UUID.fromString("00000000-0000-0000-0000-000000000002"),
                "abc",
                1L,
                0L,
                0L,
                0L,
                "build_structure",
                0L,
                -1L,
                "started",
                Map.of("execution", "7"),
                null);
        LogRecord warn1 = record(
                2,
                LogLevel.WARN,
                LogCategory.TASK,
                LogKind.ERROR,
                LogEvents.QUEUE_BLOCK,
                0,
                "the site isn't clear: minecraft:chest at 10 20 30");
        LogRecord warn2 = record(
                3,
                LogLevel.WARN,
                LogCategory.TASK,
                LogKind.ERROR,
                LogEvents.QUEUE_BLOCK,
                0,
                "the site isn't clear: minecraft:chest at 11 21 31");
        String text = LogDigest.render(header(), List.of(started, warn1, warn2), 100_000);
        assertTrue(text.contains("## Overview"), text);
        assertTrue(text.contains("2×"), "repeated blocker is grouped: " + text);
        assertTrue(text.contains("unfinished task build_structure at seq 1"), text);
        assertTrue(text.contains("unfinished activations: 1"), text);
    }

    @Test
    void anEmptySessionStillRendersEveryHeading() {
        String text = LogDigest.render(header(), List.of(), 100_000);
        for (String heading :
                List.of("## What was asked", "## What was done", "## Errors and chains", "## Outcome", "## Counters")) {
            assertTrue(text.contains(heading), heading);
        }
        assertTrue(text.contains("# Session 2023-11-14"));
    }

    @Test
    void aRecordWithoutAKindStillRenders() {
        String text = LogDigest.render(
                header(),
                List.of(record(1, LogLevel.INFO, LogCategory.SERVER, null, LogEvents.SERVER_START, 0, "booted")),
                100_000);
        assertTrue(text.contains("booted"));
        assertTrue(text.contains("## What was done"));
    }

    @Test
    void outputIsBoundedAndEndsWithTheMarker() {
        LogRecord longRecord = record(
                1, LogLevel.INFO, LogCategory.BRAIN, LogKind.ASSISTANT, LogEvents.ASSISTANT_TEXT, 0, "x".repeat(500));
        String text = LogDigest.render(header(), List.of(longRecord), 200);
        assertTrue(text.length() <= 200);
        assertTrue(text.endsWith("[truncated]"));
    }

    @Test
    void theHeaderNamesTheSession() {
        String text = LogDigest.render(header(), List.of(), 100_000);
        assertTrue(text.contains("7f3c"));
        assertTrue(text.contains("0.160.0"));
        assertTrue(text.contains("26.3"));
        assertTrue(text.contains("level: normal"));
        assertTrue(text.contains("Alex"));
        assertEquals(true, text.startsWith("# Session"));
    }

    @Test
    void modelUsageCountsEachRequestOnceByPurposeAndCompanion() {
        UUID companion = UUID.fromString("00000000-0000-0000-0000-000000000002");
        LogRecord usage = new LogRecord(
                1L,
                1_700_000_000_001L,
                LogLevel.DEBUG,
                LogCategory.BRAIN,
                LogKind.TOOL_RESULT,
                LogEvents.LLM_USAGE,
                OWNER,
                companion,
                "s",
                1L,
                0L,
                0L,
                0L,
                "",
                0L,
                -1L,
                "usage",
                Map.of(
                        "request",
                        "7",
                        "purpose",
                        "conversation",
                        "usageAvailable",
                        "true",
                        "inputTokens",
                        "100",
                        "outputTokens",
                        "20",
                        "cacheReadTokens",
                        "10",
                        "cacheWriteTokens",
                        "5"),
                null);
        LogRecord response = new LogRecord(
                2L,
                1_700_000_000_002L,
                LogLevel.DEBUG,
                LogCategory.BRAIN,
                LogKind.RESPONSE,
                LogEvents.LLM_RESPONSE,
                OWNER,
                companion,
                "s",
                1L,
                0L,
                0L,
                0L,
                "",
                1L,
                250L,
                "reply",
                Map.of(
                        "request",
                        "7",
                        "purpose",
                        "conversation",
                        "usageAvailable",
                        "true",
                        "inputTokens",
                        "100",
                        "outputTokens",
                        "20",
                        "cacheReadTokens",
                        "10",
                        "cacheWriteTokens",
                        "5"),
                null);
        LogRecord planner = new LogRecord(
                3L,
                1_700_000_000_003L,
                LogLevel.INFO,
                LogCategory.BRAIN,
                LogKind.PLANNER,
                LogEvents.PLANNER_ATTEMPT,
                OWNER,
                companion,
                "s",
                0L,
                0L,
                0L,
                0L,
                "",
                0L,
                400L,
                "planner",
                Map.of("purpose", "planner", "usageAvailable", "false"),
                null);

        String text = LogDigest.render(header(), List.of(usage, response, planner), 100_000);

        assertTrue(text.contains("## Model usage"), text);
        assertTrue(
                text.contains("conversation / " + companion + ": requests=1, knownUsage=1, inputTokens=100, "
                        + "outputTokens=20, cacheReadTokens=10, cacheWriteTokens=5, durationMs=250"),
                text);
        assertTrue(text.contains("planner / " + companion + ": requests=1, knownUsage=0, inputTokens=0"), text);
    }

    @Test
    void aFailedFinishCountsAsFailureEvenWhenOnlyTheMessageCarriesTheStatus() {
        UUID companion = UUID.fromString("00000000-0000-0000-0000-000000000002");
        LogRecord failed = new LogRecord(
                1L,
                1_700_000_000_001L,
                LogLevel.INFO,
                LogCategory.TASK,
                LogKind.TASK,
                LogEvents.TASK_FINISH,
                OWNER,
                companion,
                "s",
                0L,
                0L,
                0L,
                0L,
                "farm",
                0L,
                -1L,
                "farm: failed",
                Map.of(),
                null);

        String text = LogDigest.render(header(), List.of(failed), 100_000);

        assertTrue(text.contains("failed task terminals: 1"), text);
        assertTrue(text.contains("verified task successes: 0"), text);
        assertTrue(text.contains("tasksFailed=1"), text);
    }

    @Test
    void respawnedBodiesWithOneCompanionIdentityGroupTogether() {
        UUID firstBody = UUID.fromString("00000000-0000-0000-0000-000000000011");
        UUID secondBody = UUID.fromString("00000000-0000-0000-0000-000000000012");
        LogRecord first = new LogRecord(
                1L,
                1_700_000_000_001L,
                LogLevel.INFO,
                LogCategory.TASK,
                LogKind.TASK,
                LogEvents.SHIFT_WAIT,
                OWNER,
                firstBody,
                "s",
                0L,
                0L,
                0L,
                0L,
                "",
                0L,
                -1L,
                "waiting",
                Map.of("companionId", "stable-1"),
                null);
        LogRecord second = new LogRecord(
                2L,
                1_700_000_000_002L,
                LogLevel.INFO,
                LogCategory.TASK,
                LogKind.TASK,
                LogEvents.EFFECTIVENESS_WINDOW,
                OWNER,
                secondBody,
                "s",
                0L,
                0L,
                0L,
                0L,
                "",
                0L,
                -1L,
                "companion effectiveness",
                Map.of("companionId", "stable-1"),
                null);

        String text = LogDigest.render(header(), List.of(first, second), 100_000);

        assertTrue(text.contains("- companions: 1"), text);
        assertTrue(text.contains("  - stable-1: "), text);
        assertTrue(text.contains("- inactive companions (no task start or outcome): stable-1"), text);
    }

    @Test
    void overviewIdentifiesInactiveBodyPartialWorkAndLinkedIncidents() {
        UUID active = UUID.fromString("00000000-0000-0000-0000-000000000002");
        UUID idle = UUID.fromString("00000000-0000-0000-0000-000000000003");
        LogRecord start = new LogRecord(
                1L,
                1_700_000_000_001L,
                LogLevel.INFO,
                LogCategory.TASK,
                LogKind.TASK,
                LogEvents.TASK_START,
                OWNER,
                active,
                "s",
                0L,
                0L,
                0L,
                0L,
                "farm",
                0L,
                -1L,
                "started",
                Map.of("execution", "9"),
                null);
        LogRecord partial = new LogRecord(
                2L,
                1_700_000_000_002L,
                LogLevel.WARN,
                LogCategory.TASK,
                LogKind.TASK,
                LogEvents.TASK_FINISH,
                OWNER,
                active,
                "s",
                0L,
                0L,
                0L,
                0L,
                "farm",
                1L,
                20L,
                "farm: partial",
                Map.of("disposition", "partial"),
                null);
        LogRecord idleLine = new LogRecord(
                3L,
                1_700_000_000_003L,
                LogLevel.INFO,
                LogCategory.BRAIN,
                LogKind.TASK,
                LogEvents.EVENT_POSTED,
                OWNER,
                idle,
                "s",
                0L,
                0L,
                0L,
                0L,
                "",
                0L,
                -1L,
                "idle",
                Map.of(),
                null);
        LogRecord warn1 = record(
                4, LogLevel.WARN, LogCategory.TASK, LogKind.ERROR, LogEvents.QUEUE_BLOCK, 0, "site blocked at x");
        LogRecord warn2 = record(
                5, LogLevel.WARN, LogCategory.TASK, LogKind.ERROR, LogEvents.QUEUE_BLOCK, 0, "site blocked at x");

        String text = LogDigest.render(header(), List.of(start, partial, idleLine, warn1, warn2), 100_000);
        assertTrue(text.contains("partial task terminals: 1"), text);
        assertTrue(text.contains("failed task terminals: 0"), text);
        assertTrue(text.contains("inactive companions (no task start or outcome): " + idle), text);
        assertTrue(text.contains("top incidents:"), text);
        assertTrue(text.contains("[seq 4..5]"), text);
    }
}
