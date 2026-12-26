package dev.friendai.transport.protocol;

import dev.friendai.foundation.companion.TurnPhase;
import dev.friendai.presentation.companion.CompanionSnapshot;
import dev.friendai.presentation.companion.CompanionVitals;
import dev.friendai.presentation.companion.QueueNote;
import dev.friendai.presentation.companion.QueueRow;
import dev.friendai.protocol.control.CompanionSnapshotView;
import java.util.List;

/** Maps the menu presentation model to and from its engine-owned wire representation. */
public final class CompanionSnapshotProtocolAdapter {
    private CompanionSnapshotProtocolAdapter() {}

    public static CompanionSnapshotView toProtocol(CompanionSnapshot snapshot) {
        return toProtocol(snapshot, null);
    }

    public static CompanionSnapshotView toProtocol(CompanionSnapshot snapshot, CompanionSnapshotView.Target target) {
        List<CompanionSnapshotView.QueueItem> queue = snapshot.queue().stream()
                .map(row -> new CompanionSnapshotView.QueueItem(
                        row.id(),
                        row.planId(),
                        row.planGoal(),
                        row.planStatus(),
                        row.tool(),
                        row.args(),
                        row.state(),
                        row.note(),
                        row.after(),
                        row.attempts(),
                        row.maxAttempts(),
                        row.priority(),
                        row.progressDone(),
                        row.progressTotal(),
                        toNote(row.noteMessage())))
                .toList();
        CompanionVitals vitals = snapshot.vitals();
        return new CompanionSnapshotView(
                snapshot.present(),
                snapshot.operator(),
                snapshot.companionName(),
                snapshot.provider(),
                snapshot.model(),
                snapshot.thinking(),
                snapshot.currentTask(),
                snapshot.history(),
                snapshot.newLog(),
                snapshot.perception(),
                snapshot.toolNames(),
                new CompanionSnapshotView.Vitals(
                        vitals.health(),
                        vitals.maxHealth(),
                        vitals.food(),
                        vitals.inventoryUsed(),
                        vitals.inventorySlots(),
                        vitals.protection(),
                        vitals.style(),
                        vitals.action(),
                        vitals.reason(),
                        vitals.paceMode(),
                        vitals.xpLevel(),
                        vitals.xpProgress()),
                queue,
                snapshot.autoRespawn(),
                snapshot.autoRespawnAvailable(),
                snapshot.creativeMode(),
                snapshot.creativeModeAvailable(),
                snapshot.freeTimeOn(),
                snapshot.freeTimeActivity(),
                snapshot.freeTimeWaiting(),
                snapshot.followMode(),
                snapshot.freeTimeNext(),
                snapshot.freeTimeBudget(),
                snapshot.freeTimeLast(),
                snapshot.freeTimePlannerModel(),
                snapshot.bondTier(),
                snapshot.bondReasons(),
                snapshot.goalText(),
                snapshot.goalCriteria(),
                snapshot.goalUnmet(),
                snapshot.workPaused(),
                snapshot.goalId(),
                snapshot.currentPhase(),
                snapshot.routine(),
                snapshot.outline(),
                snapshot.holdReason(),
                snapshot.turnPhase().token(),
                target,
                snapshot.pendingPlan() == null ? dev.friendai.agent.plan.PendingPlanView.NONE : snapshot.pendingPlan(),
                snapshot.followTarget());
    }

    public static CompanionSnapshot fromProtocol(CompanionSnapshotView view) {
        List<QueueRow> queue = view.queue().stream()
                .map(row -> new QueueRow(
                        row.id(),
                        row.planId(),
                        row.planGoal(),
                        row.planStatus(),
                        row.tool(),
                        row.args(),
                        row.state(),
                        row.note(),
                        row.after(),
                        row.attempts(),
                        row.maxAttempts(),
                        row.priority(),
                        row.done(),
                        row.total(),
                        fromNote(row.noteMessage())))
                .toList();
        CompanionSnapshotView.Vitals vitals = view.vitals();
        return new CompanionSnapshot(
                view.present(),
                view.operator(),
                view.companionName(),
                view.provider(),
                view.model(),
                view.thinking(),
                view.currentTask(),
                view.history(),
                view.newLog(),
                view.perception(),
                view.toolNames(),
                new CompanionVitals(
                        vitals.health(),
                        vitals.maxHealth(),
                        vitals.food(),
                        vitals.inventoryUsed(),
                        vitals.inventorySlots(),
                        vitals.protection(),
                        vitals.style(),
                        vitals.action(),
                        vitals.reason(),
                        vitals.paceMode(),
                        vitals.xpLevel(),
                        vitals.xpProgress()),
                queue,
                view.autoRespawn(),
                view.autoRespawnAvailable(),
                view.creativeMode(),
                view.creativeModeAvailable(),
                view.freeTimeOn(),
                view.freeTimeActivity(),
                view.freeTimeWaiting(),
                view.followMode(),
                view.freeTimeNext(),
                view.freeTimeBudget(),
                view.freeTimeLast(),
                view.freeTimePlannerModel(),
                view.bondTier(),
                view.bondReasons(),
                view.goalText(),
                view.goalCriteria(),
                view.goalUnmet(),
                view.workPaused(),
                view.goalId(),
                view.currentPhase(),
                view.routine(),
                view.outline(),
                view.holdReason(),
                TurnPhase.fromToken(view.turnPhase()),
                view.pendingPlan() == null ? dev.friendai.agent.plan.PendingPlanView.NONE : view.pendingPlan(),
                view.followTarget());
    }

    private static CompanionSnapshotView.QueueItem.NoteKey toNote(QueueNote note) {
        if (note == null || !note.present()) return null;
        return new CompanionSnapshotView.QueueItem.NoteKey(note.key(), note.args(), note.fallback());
    }

    private static QueueNote fromNote(CompanionSnapshotView.QueueItem.NoteKey note) {
        if (note == null) return QueueNote.EMPTY;
        return new QueueNote(note.key(), note.args(), note.fallback());
    }
}
