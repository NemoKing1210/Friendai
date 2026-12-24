package dev.friendai.protocol.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.diagnostics.LogEntry;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.ProtocolVersion;
import dev.friendai.protocol.ProtocolView;
import dev.friendai.protocol.ProtocolViewCodec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class CompanionSnapshotProtocolCodecTest {
    @Test
    void ownerProjectionCannotLeakOperatorFieldsFromProducer() {
        CompanionSnapshotView producer = snapshot();

        byte[] encoded = CompanionSnapshotProtocolCodec.encodeForRecipient(producer, false, 14);
        String json = new String(
                encoded,
                ProtocolVersion.HEADER_BYTES,
                encoded.length - ProtocolVersion.HEADER_BYTES,
                StandardCharsets.UTF_8);
        assertFalse(json.contains("private perception"));
        assertFalse(json.contains("private tool"));
        assertFalse(json.contains("private log"));

        DecodeResult.Valid<ProtocolView<CompanionSnapshotView>> decoded =
                assertInstanceOf(DecodeResult.Valid.class, CompanionSnapshotProtocolCodec.decode(encoded));
        assertEquals(14, decoded.value().requestId());
        assertFalse(decoded.value().value().operator());
        assertTrue(decoded.value().value().newLog().isEmpty());
        assertEquals("", decoded.value().value().perception());
        assertTrue(decoded.value().value().toolNames().isEmpty());
    }

    @Test
    void operatorProjectionRetainsFieldsAndUsesExplicitLogKindId() {
        byte[] encoded = CompanionSnapshotProtocolCodec.encodeForRecipient(snapshot(), true, 3);
        String json = new String(
                encoded,
                ProtocolVersion.HEADER_BYTES,
                encoded.length - ProtocolVersion.HEADER_BYTES,
                StandardCharsets.UTF_8);
        assertTrue(json.contains("\"kind\":5"));
        DecodeResult.Valid<ProtocolView<CompanionSnapshotView>> decoded =
                assertInstanceOf(DecodeResult.Valid.class, CompanionSnapshotProtocolCodec.decode(encoded));
        assertEquals(LogKind.ERROR, decoded.value().value().newLog().getFirst().kind());
        assertEquals("private perception", decoded.value().value().perception());
    }

    @Test
    void aPeriodicSnapshotCarriesTheSelectionRequestSeparatelyFromItsFrameRequest() {
        CompanionSnapshotView.Target target = new CompanionSnapshotView.Target(UUID.randomUUID(), 42);
        byte[] encoded =
                CompanionSnapshotProtocolCodec.encodeForRecipient(snapshotWithLog(List.of(), target), false, 0);
        DecodeResult.Valid<ProtocolView<CompanionSnapshotView>> decoded =
                assertInstanceOf(DecodeResult.Valid.class, CompanionSnapshotProtocolCodec.decode(encoded));

        assertEquals(0, decoded.value().requestId());
        assertEquals(target, decoded.value().value().target());
    }

    @Test
    void deeplyNestedJsonBodyFailsAsInvalidFieldInsteadOfOverflowingTheStack() {
        int depth = 100_000;
        String json = "{\"unused\":" + "[".repeat(depth) + "]".repeat(depth) + "}";
        byte[] forged = ProtocolViewCodec.encode(ProtocolFamily.CONTROL, 128, 1, json.getBytes(StandardCharsets.UTF_8));

        DecodeResult<ProtocolView<CompanionSnapshotView>> decoded = CompanionSnapshotProtocolCodec.decode(forged);

        DecodeResult.Malformed<?> malformed = assertInstanceOf(DecodeResult.Malformed.class, decoded);
        assertEquals(DecodeResult.Reason.INVALID_FIELD, malformed.reason());
    }

    @Test
    void decoderRejectsOperatorFieldsOnPublicSnapshots() {
        byte[] operatorEncoded = CompanionSnapshotProtocolCodec.encodeForRecipient(snapshot(), true, 3);
        String json = new String(
                operatorEncoded,
                ProtocolVersion.HEADER_BYTES,
                operatorEncoded.length - ProtocolVersion.HEADER_BYTES,
                StandardCharsets.UTF_8);
        byte[] forged = ProtocolViewCodec.encode(
                ProtocolFamily.CONTROL,
                128,
                3,
                json.replace("\"operator\":true", "\"operator\":false").getBytes(StandardCharsets.UTF_8));
        assertInstanceOf(DecodeResult.Malformed.class, CompanionSnapshotProtocolCodec.decode(forged));
    }

    @Test
    void payloadWithoutTheFeelingsBlockDecodesAsEmpty() {
        String json = "{\"present\":true,\"operator\":false,\"companionName\":\"Friend\",\"provider\":\"p\","
                + "\"model\":\"m\",\"thinking\":false,\"currentTask\":\"\",\"history\":[],\"newLog\":[],"
                + "\"perception\":\"\",\"toolNames\":[],\"vitals\":{\"health\":0,\"maxHealth\":0,\"food\":0,"
                + "\"inventoryUsed\":0,\"inventorySlots\":0,\"protection\":\"\",\"style\":\"\",\"action\":\"\","
                + "\"reason\":\"\",\"paceMode\":\"\",\"xpLevel\":0,\"xpProgress\":0},\"queue\":[],"
                + "\"autoRespawn\":false,\"autoRespawnAvailable\":false,\"creativeMode\":false,"
                + "\"creativeModeAvailable\":false,\"freeTimeOn\":false,\"freeTimeActivity\":\"\","
                + "\"freeTimeWaiting\":false,\"followMode\":false,\"freeTimeNext\":\"\","
                + "\"freeTimeBudget\":\"\",\"freeTimeLast\":\"\",\"freeTimePlannerModel\":\"\"}";
        byte[] encoded =
                ProtocolViewCodec.encode(ProtocolFamily.CONTROL, 128, 9, json.getBytes(StandardCharsets.UTF_8));

        DecodeResult.Valid<ProtocolView<CompanionSnapshotView>> decoded =
                assertInstanceOf(DecodeResult.Valid.class, CompanionSnapshotProtocolCodec.decode(encoded));
        CompanionSnapshotView view = decoded.value().value();
        assertEquals("", view.bondTier());
        assertEquals(List.of(), view.bondReasons());
        assertEquals("", view.goalText());
        assertEquals(List.of(), view.goalCriteria());
        assertEquals(List.of(), view.goalUnmet());
        assertEquals("", view.routine(), "an old payload has no routine line");
        assertNull(view.target());
    }

    @Test
    void ownerReceivesTheFeelingsBlockAndOperatorFieldsStayOut() {
        CompanionSnapshotView producer = new CompanionSnapshotView(
                true,
                true,
                "Friend",
                "provider",
                "model",
                false,
                "idle",
                List.of(),
                List.of(),
                "",
                List.of(),
                new CompanionSnapshotView.Vitals(0, 0, 0, 0, 0, "", "", "none", "none", "", 0, 0),
                List.of(),
                true,
                true,
                false,
                false,
                false,
                "",
                false,
                true,
                "",
                "",
                "",
                "",
                "friend",
                List.of("shared work"),
                "build a shelter",
                List.of("gather wood", "put the roof on"),
                List.of("put the roof on"));

        byte[] encoded = CompanionSnapshotProtocolCodec.encodeForRecipient(producer, false, 4);
        DecodeResult.Valid<ProtocolView<CompanionSnapshotView>> decoded =
                assertInstanceOf(DecodeResult.Valid.class, CompanionSnapshotProtocolCodec.decode(encoded));
        CompanionSnapshotView view = decoded.value().value();
        assertFalse(view.operator());
        assertEquals("friend", view.bondTier());
        assertEquals(List.of("shared work"), view.bondReasons());
        assertEquals("build a shelter", view.goalText());
        assertEquals(List.of("gather wood", "put the roof on"), view.goalCriteria());
        assertEquals(List.of("put the roof on"), view.goalUnmet());
    }

    @Test
    void everyLogKindSurvivesTheSnapshotRoundTrip() {
        List<LogEntry> entries = new ArrayList<>();
        long id = 1;
        for (LogKind kind : LogKind.values()) {
            entries.add(new LogEntry(id++, 2, kind, "entry " + kind));
        }

        byte[] encoded = CompanionSnapshotProtocolCodec.encodeForRecipient(snapshotWithLog(entries), true, 5);
        DecodeResult.Valid<ProtocolView<CompanionSnapshotView>> decoded =
                assertInstanceOf(DecodeResult.Valid.class, CompanionSnapshotProtocolCodec.decode(encoded));
        assertEquals(
                Arrays.asList(LogKind.values()),
                decoded.value().value().newLog().stream().map(LogEntry::kind).toList());

        String json = new String(
                encoded,
                ProtocolVersion.HEADER_BYTES,
                encoded.length - ProtocolVersion.HEADER_BYTES,
                StandardCharsets.UTF_8);
        assertTrue(json.contains("\"kind\":9"));
        assertTrue(json.contains("\"kind\":10"));
    }

    @Test
    void aHoldReasonSurvivesTheSnapshotRoundTripAndAnOldPayloadHasNone() {
        CompanionSnapshotView producer = new CompanionSnapshotView(
                true,
                false,
                "Friend",
                "provider",
                "model",
                false,
                "idle",
                List.of(),
                List.of(),
                "",
                List.of(),
                new CompanionSnapshotView.Vitals(0, 0, 0, 0, 0, "", "", "none", "none", "", 0, 0),
                List.of(),
                true,
                true,
                false,
                false,
                false,
                "",
                false,
                true,
                "",
                "",
                "",
                "",
                "",
                List.of(),
                "",
                List.of(),
                List.of(),
                false,
                0,
                "",
                "morning · next in 1200 ticks · last: succeeded",
                true,
                "manual_pause");

        byte[] encoded = CompanionSnapshotProtocolCodec.encodeForRecipient(producer, false, 6);
        DecodeResult.Valid<ProtocolView<CompanionSnapshotView>> decoded =
                assertInstanceOf(DecodeResult.Valid.class, CompanionSnapshotProtocolCodec.decode(encoded));

        assertEquals(
                "morning · next in 1200 ticks · last: succeeded",
                decoded.value().value().routine());
        assertTrue(decoded.value().value().outline(), "the outline switch survives the snapshot round trip");
        assertEquals(
                "manual_pause",
                decoded.value().value().holdReason(),
                "the reason no work runs survives the snapshot round trip");
        assertEquals("", snapshot().holdReason(), "a payload written before the reason existed carries none");
    }

    @Test
    void aTurnPhaseSurvivesTheSnapshotRoundTripAndAnOldPayloadHasNone() {
        CompanionSnapshotView producer = snapshotWithPhase("planning");

        byte[] encoded = CompanionSnapshotProtocolCodec.encodeForRecipient(producer, false, 8);
        DecodeResult.Valid<ProtocolView<CompanionSnapshotView>> decoded =
                assertInstanceOf(DecodeResult.Valid.class, CompanionSnapshotProtocolCodec.decode(encoded));

        assertEquals("planning", decoded.value().value().turnPhase());
        assertEquals("", snapshot().turnPhase(), "a payload written before the phase existed carries none");
    }

    @Test
    void anInventedTurnPhaseIsRefused() {
        String json = "{\"present\":true,\"operator\":false,\"companionName\":\"Friend\",\"provider\":\"p\","
                + "\"model\":\"m\",\"thinking\":true,\"currentTask\":\"\",\"history\":[],\"newLog\":[],"
                + "\"perception\":\"\",\"toolNames\":[],\"vitals\":{\"health\":0,\"maxHealth\":0,\"food\":0,"
                + "\"inventoryUsed\":0,\"inventorySlots\":0,\"protection\":\"\",\"style\":\"\",\"action\":\"\","
                + "\"reason\":\"\",\"paceMode\":\"\",\"xpLevel\":0,\"xpProgress\":0},\"queue\":[],"
                + "\"autoRespawn\":false,\"autoRespawnAvailable\":false,\"creativeMode\":false,"
                + "\"creativeModeAvailable\":false,\"freeTimeOn\":false,\"freeTimeActivity\":\"\","
                + "\"freeTimeWaiting\":false,\"followMode\":false,\"freeTimeNext\":\"\","
                + "\"freeTimeBudget\":\"\",\"freeTimeLast\":\"\",\"freeTimePlannerModel\":\"\","
                + "\"bondTier\":\"\",\"bondReasons\":[],\"goalText\":\"\",\"goalCriteria\":[],\"goalUnmet\":[],"
                + "\"workPaused\":false,\"goalId\":0,\"currentPhase\":\"\",\"routine\":\"\",\"outline\":false,"
                + "\"holdReason\":\"\",\"turnPhase\":\"polishing_shoes\"}";
        byte[] encoded =
                ProtocolViewCodec.encode(ProtocolFamily.CONTROL, 128, 9, json.getBytes(StandardCharsets.UTF_8));

        assertInstanceOf(DecodeResult.Malformed.class, CompanionSnapshotProtocolCodec.decode(encoded));
    }

    @Test
    void anOldSnapshotWithoutARoutineDecodesEmpty() {
        DecodeResult.Valid<ProtocolView<CompanionSnapshotView>> decoded = assertInstanceOf(
                DecodeResult.Valid.class,
                CompanionSnapshotProtocolCodec.decode(
                        CompanionSnapshotProtocolCodec.encodeForRecipient(snapshot(), false, 7)));
        assertEquals("", decoded.value().value().routine());
    }

    private static CompanionSnapshotView snapshot() {
        return snapshotWithLog(List.of(new LogEntry(1, 2, LogKind.ERROR, "private log")));
    }

    private static CompanionSnapshotView snapshotWithLog(List<LogEntry> log) {
        return snapshotWithLog(log, null);
    }

    private static CompanionSnapshotView snapshotWithPhase(String phase) {
        CompanionSnapshotView base = snapshotWithLog(List.of());
        return new CompanionSnapshotView(
                base.present(),
                base.operator(),
                base.companionName(),
                base.provider(),
                base.model(),
                true,
                base.currentTask(),
                base.history(),
                base.newLog(),
                base.perception(),
                base.toolNames(),
                base.vitals(),
                base.queue(),
                base.autoRespawn(),
                base.autoRespawnAvailable(),
                base.creativeMode(),
                base.creativeModeAvailable(),
                base.freeTimeOn(),
                base.freeTimeActivity(),
                base.freeTimeWaiting(),
                base.followMode(),
                base.freeTimeNext(),
                base.freeTimeBudget(),
                base.freeTimeLast(),
                base.freeTimePlannerModel(),
                base.bondTier(),
                base.bondReasons(),
                base.goalText(),
                base.goalCriteria(),
                base.goalUnmet(),
                base.workPaused(),
                base.goalId(),
                base.currentPhase(),
                base.routine(),
                base.outline(),
                base.holdReason(),
                phase,
                null,
                dev.friendai.agent.plan.PendingPlanView.NONE);
    }

    private static CompanionSnapshotView snapshotWithLog(List<LogEntry> log, CompanionSnapshotView.Target target) {
        return new CompanionSnapshotView(
                true,
                true,
                "Friend",
                "provider",
                "model",
                false,
                "idle",
                List.of(),
                log,
                "private perception",
                List.of("private tool"),
                new CompanionSnapshotView.Vitals(0, 0, 0, 0, 0, "", "", "none", "none", "", 0, 0),
                List.of(),
                true,
                true,
                false,
                false,
                false,
                "",
                false,
                true,
                "",
                "",
                "",
                "",
                "",
                List.of(),
                "",
                List.of(),
                List.of(),
                false,
                0,
                "",
                "",
                false,
                "",
                "",
                target,
                dev.friendai.agent.plan.PendingPlanView.NONE);
    }
}
