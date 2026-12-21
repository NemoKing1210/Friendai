package dev.friendai.server.agent;

import dev.friendai.FriendaiMod;
import dev.friendai.agent.goal.Criterion;
import dev.friendai.agent.goal.GoalService;
import dev.friendai.agent.recover.FailureHandler;
import dev.friendai.agent.recover.RecoveryAdvisor;
import dev.friendai.agent.verify.Fact;
import dev.friendai.agent.verify.Outcome;
import dev.friendai.agent.verify.OutcomeChecker;
import dev.friendai.agent.verify.VerifiedEvidence;
import dev.friendai.agent.verify.WorldSnapshot;
import dev.friendai.debug.DebugService;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.log.TaskLogCorrelation;
import dev.friendai.foundation.diagnostics.LogCategory;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.foundation.diagnostics.LogLevel;
import dev.friendai.foundation.diagnostics.LogRecord;
import dev.friendai.task.queue.CompanionGuardFacts;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The verified outcome of one companion's task or plan event: what the world showed before and after, the goal
 * criteria that evidence meets, the diagnosis and remedy a failure earns, and the durable record an investigator
 * reads. It never starts, stops or speaks anything; it turns one event into the facts and goal bookkeeping the
 * session's task-event sink needs.
 *
 * <p>One instance per companion session, constructed by {@code CompanionSessions.create} and called only from that
 * session's listener callbacks. Every call runs on the server thread, which is also the only thread that reads the
 * companion, its goal board and its queue.
 */
final class SessionEvents {
    /** A terminal goal this event finished, posted as a teaching outcome by the owning session. */
    @FunctionalInterface
    interface GoalOutcome {
        void posted(long goalId, boolean success, String text);
    }

    private final UUID owner;
    private final CompanionEntity companion;
    private final CompanionSession session;
    private final GoalService goals;
    private final GoalOutcomeRecorder goalOutcomes;
    private final DebugService debug;
    private final GoalOutcome goalOutcome;
    /** Retires a goal's lookahead once it closes, so no draft is prepared for a goal that already ended. */
    private Runnable retirement = () -> {};

    private final FailureHandler handler;
    private final Map<Long, WorldSnapshot> starts = new LinkedHashMap<>();

    SessionEvents(
            UUID owner,
            CompanionEntity companion,
            CompanionSession session,
            GoalService goals,
            GoalOutcomeRecorder goalOutcomes,
            DebugService debug,
            GoalOutcome goalOutcome) {
        this.owner = owner;
        this.companion = companion;
        this.session = session;
        this.goals = goals;
        this.goalOutcomes = goalOutcomes;
        this.debug = debug;
        this.goalOutcome = goalOutcome;
        // The coordinator owns the counters this handler feeds: a repeated remedy shows up in the owner's
        // debug-log loop window, not in a private tally nobody reads.
        this.handler = new FailureHandler(
                new RecoveryAdvisor(), companion.executionCoordinator().loopMetrics(), incident -> {
                    var facts = incident.facts();
                    debug.pipeline()
                            .emit(new LogRecord(
                                    0L,
                                    0L,
                                    LogLevel.DEBUG,
                                    LogCategory.TASK,
                                    dev.friendai.foundation.diagnostics.LogKind.TASK,
                                    LogEvents.DIAGNOSTIC_LOOP,
                                    owner,
                                    companion.getUUID(),
                                    session.logSession(),
                                    0L,
                                    0L,
                                    0L,
                                    0L,
                                    incident.tool(),
                                    0L,
                                    -1L,
                                    "repeated blocker: " + incident.attempts() + " attempts over "
                                            + incident.elapsedMillis() + " ms (" + incident.kind() + ")",
                                    facts,
                                    null));
                });
    }

    /** Sets what retires a closed goal's lookahead, supplied by the owner of the driver. */
    void onGoalClosed(Runnable retirement) {
        this.retirement = retirement == null ? () -> {} : retirement;
    }

    /** Records a task's committed irreversible events for the owning goal before any stage check reads them. */
    private void recordCommittedEvents(
            Optional<TaskWorkResult> workResult, long owningGoal, dev.friendai.agent.goal.GoalBoard board) {
        if (workResult.isEmpty() || workResult.get().committedEvents().isEmpty()) return;
        long committedGoal = owningGoal > 0
                ? owningGoal
                : board.primary().map(dev.friendai.agent.goal.Goal::id).orElse(0L);
        if (committedGoal <= 0) return;
        for (dev.friendai.execution.queue.CommittedEvent event :
                workResult.get().committedEvents()) {
            board.recordCommitted(committedGoal, event);
        }
    }

    /**
     * Closes the primary goal whose criteria the world already proves, right after a successful task. The close is
     * the same validated finish the model would ask for, recorded through the goal outcome path; a free-form
     * criterion, an unmet check or an uncovered order leaves it open.
     */
    private void autoCloseProvenGoal(long planId, String text) {
        var board = goals.board(owner);
        var primary = board.primary().orElse(null);
        if (primary == null || primary.status() != dev.friendai.agent.goal.GoalStatus.ACTIVE) return;
        // Only the goal this companion's own finished plan belongs to, never a sibling's. A plan link is released at
        // the plan boundary, so the goal may legitimately carry plan id 0 by the time this runs — but a goal whose
        // live plan is owned by another companion's queue is not this body's to close.
        if (planId > 0 && primary.planId() != 0 && primary.planId() != planId) return;
        var self = companion.companionId().orElse(null);
        if (planId > 0
                && primary.planOwner() != null
                && self != null
                && !primary.planOwner().equals(self)) return;
        var facts = new CompanionGuardFacts(companion);
        facts.refresh();
        var verdict = dev.friendai.agent.goal.GoalCompletion.check(primary, facts);
        if (!verdict.complete()) return;
        var result = board.finish(primary.id(), true, "every criterion confirmed in the world");
        if (result.ok()) {
            companion.executionCoordinator().loopMetrics().goalVerified();
            goalOutcome.posted(primary.id(), true, text);
        }
    }

    /** Captures the server-thread evidence window when the existing task lifecycle publishes its start. */
    void started(long execution) {
        if (execution <= 0) return;
        starts.remove(execution);
        starts.put(execution, OutcomeFacts.snapshot(companion));
        while (starts.size() > TaskLogCorrelation.MAX_EXECUTIONS) {
            starts.remove(starts.keySet().iterator().next());
        }
    }

    /** Drops a cancelled execution's evidence window; its partial receipts remain in task.cancel diagnostics. */
    void cancelled(long execution) {
        if (execution > 0) starts.remove(execution);
    }

    /** Records the queued activation's evidence without running plan recovery or updating goal criteria. */
    void jobSettled(
            TaskDisposition disposition,
            long execution,
            long planId,
            long jobId,
            String tool,
            Optional<TaskWorkResult> workResult) {
        WorldSnapshot before = starts.remove(execution);
        if (disposition == TaskDisposition.CANCELLED || execution <= 0) return;
        try {
            WorldSnapshot after = OutcomeFacts.snapshot(companion);
            boolean succeeded = disposition == TaskDisposition.SUCCESS;
            Outcome outcome = OutcomeChecker.check(
                    before == null ? after : before, after, succeeded, List.of(), null, workResult, false);
            emitOutcomeCheck(outcome, succeeded, List.of(), execution, planId, jobId, tool);
        } catch (RuntimeException e) {
            FriendaiMod.LOGGER.warn("Could not build queued task evidence", e);
        }
    }

    /** The text to append to an event line; empty when there is nothing verified to add. */
    String extra(boolean success, long planId, String tool, String text) {
        return extra(success, planId, tool, text, Optional.empty());
    }

    /** The text to append to an event line, with optional measured facts from the completed task. */
    String extra(boolean success, long planId, String tool, String text, Optional<TaskWorkResult> workResult) {
        return extra(success ? TaskDisposition.SUCCESS : TaskDisposition.FAILED, 0, planId, tool, text, workResult);
    }

    /** Builds facts against only the snapshot owned by this execution; a plan event has no task delta. */
    String extra(
            TaskDisposition disposition,
            long execution,
            long planId,
            String tool,
            String text,
            Optional<TaskWorkResult> workResult) {
        if (disposition == TaskDisposition.CANCELLED) {
            cancelled(execution);
            return "";
        }
        try {
            WorldSnapshot before = execution > 0 ? starts.remove(execution) : null;
            WorldSnapshot after = OutcomeFacts.snapshot(companion);
            if (before == null) before = after;
            var board = goals.board(owner);
            // The goal that owns this plan is what the task was for: its criteria are the proof to check.
            var owning = planId == 0
                    ? null
                    : board.all().stream()
                            .filter(goal -> CompanionSessions.goalMatchesPlan(owner, goal, planId, companion))
                            .findFirst()
                            .orElse(null);
            List<Criterion> criteria = owning == null ? List.of() : owning.criteria();
            var outcome = OutcomeChecker.check(
                    before,
                    after,
                    disposition == TaskDisposition.SUCCESS,
                    criteria,
                    new CompanionGuardFacts(companion),
                    workResult,
                    false);
            emitOutcomeCheck(outcome, disposition == TaskDisposition.SUCCESS, criteria, execution, planId, 0, tool);
            long now = companion.level().getGameTime();
            long owningGoal = owning == null ? 0L : owning.id();
            // Committed events belong to this boundary's facts before the stage is advanced: a stage whose done_when
            // is a committed event must be able to advance on the very task that produced it.
            recordCommittedEvents(workResult, owningGoal, board);
            String stageLine = "";
            if (owning != null && owning.stage() != null) {
                // The stage advances only on a live-fact confirmation; a failed or unknown check keeps it in place.
                var stageFacts = new CompanionGuardFacts(companion);
                // A committed proof belongs to this goal: another active goal's event at the same place must not
                // satisfy this stage's done_when.
                stageFacts.scopeCommittedTo(owning.id());
                stageFacts.refresh();
                if (board.advanceStage(owning.id(), stageFacts)) {
                    stageLine = "stage verified: " + owning.stage().objective();
                } else {
                    stageLine = "stage not verified: " + owning.stage().objective() + " ("
                            + owning.stage().doneWhen().describe() + ")";
                }
            }
            // One receipt per verified item, tagged with the goal and plan it proves, so a later planner call for
            // other work cannot inherit it. A delivery is history; a stock count must still be checked against the
            // live inventory when the planner asks.
            for (VerifiedEvidence receipt :
                    VerifiedEvidence.fromWorkResult(workResult.orElse(null), owningGoal, planId, now)) {
                session.noteVerified(receipt);
            }
            if (owning != null) {
                // Only the goal that owns this plan inherited this task, so only it may cite these facts.
                goalOutcomes.noteFacts(owner, owning.id(), outcome.facts());
            }
            String factsLine = outcome.factsLine();
            if (!outcome.unmetCriteria().isEmpty()) {
                // A criterion the world cannot show is not a completion, and the model must be told so.
                factsLine = (factsLine.isBlank() ? "" : factsLine + " ")
                        + "not proven yet: "
                        + String.join("; ", outcome.unmetCriteria())
                        + ".";
            }
            if (!stageLine.isEmpty()) {
                factsLine = (factsLine.isBlank() ? "" : factsLine + " ") + stageLine + ".";
            }
            var priorGoals = board.all();
            String extra;
            if (disposition == TaskDisposition.SUCCESS) {
                // A goal the world now proves complete closes at this task boundary even if the provider never
                // speaks: close it before the success line is composed, so that line cannot tell the model to call
                // finish_goal for a goal that is already closed.
                autoCloseProvenGoal(planId, text);
                var facts = new CompanionGuardFacts(companion);
                facts.scopeCommittedTo(owningGoal);
                facts.refresh();
                extra = handler.onSuccess(board, planId, companion.companionId().orElse(null), factsLine, facts);
            } else {
                extra = handler.onTerminal(
                        board, planId, companion.companionId().orElse(null), tool, disposition, text, factsLine);
            }
            goals.save(owner);
            boolean closedAny = false;
            for (var prior : priorGoals) {
                if (board.find(prior.id()).isEmpty()) {
                    handler.forget(prior.id());
                    goalOutcome.posted(prior.id(), disposition == TaskDisposition.SUCCESS, text);
                    closedAny = true;
                }
            }
            if (closedAny) {
                try {
                    retirement.run();
                } catch (RuntimeException ignored) {
                    // Diagnostics-adjacent cleanup must never undo the goal outcome.
                }
            }
            return extra;
        } catch (RuntimeException e) {
            FriendaiMod.LOGGER.warn("Could not build event facts", e);
            return "";
        }
    }

    /** A passive verdict record for the existing check; delivered speech is never treated as proof. */
    private void emitOutcomeCheck(
            Outcome outcome,
            boolean taskSucceeded,
            List<Criterion> criteria,
            long execution,
            long planId,
            long jobId,
            String tool) {
        Map<String, String> data = outcomeData(outcome, taskSucceeded, criteria, execution, planId);
        debug.pipeline()
                .emit(new LogRecord(
                        0L,
                        0L,
                        LogLevel.INFO,
                        LogCategory.TASK,
                        null,
                        LogEvents.OUTCOME_CHECK,
                        owner,
                        companion.getUUID(),
                        "",
                        0L,
                        planId,
                        jobId,
                        0L,
                        tool == null ? "" : tool,
                        0L,
                        -1L,
                        "outcome: " + data.get("verdict"),
                        data,
                        null));
    }

    /**
     * The verdict and facts of one outcome record. A queued job has no criteria of its own, so its success is
     * {@code unchecked} rather than {@code unknown}: the plan's own check names what it verified.
     */
    static Map<String, String> outcomeData(
            Outcome outcome, boolean taskSucceeded, List<Criterion> criteria, long execution, long planId) {
        String verdict;
        if (!taskSucceeded) {
            verdict = "unmet";
        } else if (criteria.isEmpty()) {
            verdict = "unchecked";
        } else {
            verdict = outcome.success() ? "met" : "unmet";
        }
        Map<String, String> data = new LinkedHashMap<>();
        data.put("verdict", verdict);
        data.put("subject", "companion");
        data.put("source", "outcome_checker");
        data.put("plan", Long.toString(planId));
        if (execution > 0) data.put("execution", Long.toString(execution));
        data.put("checked", Integer.toString(criteria.size()));
        data.put("criteria", criteria.stream().map(Criterion::text).collect(Collectors.joining("; ")));
        data.put("facts", outcome.facts().stream().map(Fact::text).collect(Collectors.joining("; ")));
        data.put("unmet", String.join("; ", outcome.unmetCriteria()));
        return data;
    }
}
