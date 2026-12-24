package dev.friendai.server.agent;

import dev.friendai.agent.autonomy.AwaySummary;
import dev.friendai.agent.autonomy.FreeTimeLogEvents;
import dev.friendai.agent.autonomy.FreeTimeService;
import dev.friendai.agent.autonomy.FreeTimeText;
import dev.friendai.agent.autonomy.NeedKind;
import dev.friendai.agent.autonomy.Shift;
import dev.friendai.agent.autonomy.ShiftBlocker;
import dev.friendai.agent.autonomy.ShiftStopWhen;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.turn.CompanionSpeechPolicy;
import dev.friendai.entity.CompanionEntity;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;

/**
 * Closes and reports one free-time shift: the end is saved once, written to the durable log and, when it is news,
 * told to the owner (or kept as an away line when they are not there).
 */
final class ShiftReporter {
    private final MinecraftServer server;
    private final FreeTimeService service;
    private final CompanionSessions brains;
    /** One unresolved notice per need per owner, independent of the small display history. */
    private final Map<UUID, Map<NeedKind, String>> reportedBlockers = new HashMap<>();

    ShiftReporter(MinecraftServer server, FreeTimeService service, CompanionSessions brains) {
        this.server = server;
        this.service = service;
        this.brains = brains;
    }

    /**
     * Closes a shift once: saves the end, writes the durable record and, when asked, tells the owner. Every path that
     * ends a shift goes through here, so no shift is left with a start and no end in the log.
     */
    void finish(
            UUID owner,
            CompanionEntity companion,
            Shift shift,
            boolean success,
            String summary,
            ShiftStopWhen stopWhen,
            long nowMillis,
            boolean report,
            String diagnosisKind) {
        var diagnosis = success || summary == null || summary.isBlank()
                ? null
                : new dev.friendai.agent.recover.RecoveryAdvisor().diagnose("", summary, Set.of());
        String kind = diagnosis == null ? "" : diagnosis.kind().name();
        String detail = diagnosis == null ? "" : diagnosis.detail();
        if (!success && diagnosisKind != null && !diagnosisKind.isBlank()) {
            // A known planner or admission failure code is the cause even when the task-text rules would call the
            // summary unclear; the detail stays the bounded summary and never includes a provider reply body.
            kind = diagnosisKind;
            if (detail.isBlank() || "unclear cause".equalsIgnoreCase(detail)) {
                detail = summary == null ? "" : summary;
            }
        }
        if (companion != null && companion.companionId().isPresent()) {
            service.finishShift(owner, companion.companionId().orElseThrow(), success, summary, nowMillis, stopWhen);
        } else {
            service.finishShift(owner, success, summary, nowMillis, stopWhen);
        }
        if (success && shift != null) clearBlocker(owner, shift.need());
        brains.logFreeTime(FreeTimeLogEvents.end(
                owner,
                companion.getUUID(),
                brains.logSession(companion),
                shift == null ? 0L : shift.planId(),
                success,
                stopWhen.name(),
                summary,
                kind,
                detail));
        if (report) {
            reportEnd(owner, companion, shift, success, summary, stopWhen);
        }
    }

    /** Records a newly encountered blocker in the diagnostic log. */
    private void reportEnd(
            UUID owner,
            CompanionEntity companion,
            Shift shift,
            boolean success,
            String summary,
            ShiftStopWhen stopWhen) {
        if (shift == null) {
            return;
        }
        if (success
                || !CompanionSpeechPolicy.shouldReportShiftFailure(
                        shift, summary, stopWhen, service.state(owner).history())) {
            return;
        }
        FreeTimeText.shiftFailureMessage(summary)
                .filter(line -> rememberBlocker(owner, shift.need(), summary))
                .ifPresent(line -> {
                    brains.logFreeTime(FreeTimeLogEvents.report(
                            owner, companion.getUUID(), brains.logSession(companion), shift.planId(), line.key()));
                    // The owner must hear the known failure, not only find it in the log: a present owner gets the
                    // grounded event through the brain, an absent one an English away fact for their return. The
                    // line is a fact, not a retired translation key, so the away report keeps it after a restart.
                    notice(
                            owner,
                            companion,
                            new BrainEvent.AutonomyNotice(
                                    BrainEvent.AutonomyNotice.Kind.SHIFT_FAILED,
                                    shift.goal() == null ? "" : shift.goal(),
                                    summary),
                            FreeTimeText.awayFailureFact(line, summary));
                });
    }

    private boolean rememberBlocker(UUID owner, NeedKind need, String summary) {
        Map<NeedKind, String> reported =
                reportedBlockers.computeIfAbsent(owner, ignored -> new EnumMap<>(NeedKind.class));
        String key = ShiftBlocker.key(summary);
        boolean first = !reported.containsValue(key);
        reported.put(need, key);
        return first;
    }

    private void clearBlocker(UUID owner, NeedKind need) {
        Map<NeedKind, String> reported = reportedBlockers.get(owner);
        if (reported == null) return;
        reported.remove(need);
        if (reported.isEmpty()) reportedBlockers.remove(owner);
    }

    /**
     * Offers a grounded conversational event to the companion brain when the owner is present; otherwise stores its
     * structured fact for the owner's return. The model phrases any spoken line, or stays silent with the fact in the
     * logs and away summary.
     */
    void notice(UUID owner, CompanionEntity companion, BrainEvent event, String awayFact) {
        if (owner == null || companion == null || event == null) return;
        if (companion.owner().isPresent()) {
            brains.post(owner, companion.companionId().orElse(null), event);
            return;
        }
        if (awayFact == null || awayFact.isBlank()) return;
        service.update(owner, s -> AwaySummary.add(s, awayFact));
        brains.logFreeTime(FreeTimeLogEvents.report(
                owner, companion.getUUID(), brains.logSession(companion), 0L, "friendai.freetime.away"));
    }
}
